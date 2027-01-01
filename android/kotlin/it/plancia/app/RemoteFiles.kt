package it.plancia.app

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.*
import android.view.*
import android.widget.*
import java.io.*
import java.util.concurrent.*
import org.json.JSONObject

/** An open remote file store: SFTP, FTP or S3. One operation at a time, on its own thread. */
class RemoteFolder(
    private val m: MainActivity,
    val s: JSONObject,
    private val user: String,
    private val password: String?,
) : OpenSession {
    override var state = LinkState.OPENING
        private set

    var reason = ""
        private set

    var route = ""
        private set

    var dir = ""
        private set

    var items: List<Files.Entry> = emptyList()
        private set

    /** What it is doing, if it isn't a transfer. */
    var doing = ""
        private set

    class Job(val name: String, val done: Long, val all: Long)

    var job: Job? = null
        private set

    private var worker = Executors.newSingleThreadExecutor()
    @Volatile private var f: Files? = null
    /** Its way, already while it connects. */
    @Volatile private var way: Way? = null
    @Volatile private var halt = false
    @Volatile private var round = 0
    override val name
        get() = s.name

    override val below
        get() =
            when (state) {
                LinkState.CLOSED -> reason
                LinkState.OPENING -> T.r("Collegamento…")
                else -> dir
            }

    val isFree
        get() = state == LinkState.OPEN && doing.isEmpty() && job == null

    override fun page(m: MainActivity) = FilesPage(m, this)

    private fun <R> work(perform: () -> R, onError: (Exception) -> Unit, then: (R) -> Unit) {
        val g = round
        try {
            worker.execute {
                halt = false
                try {
                    val r = perform()
                    m.runOnUiThread { if (g == round) then(r) }
                } catch (e: Exception) {
                    m.runOnUiThread { if (g == round) onError(e) }
                }
            }
        } catch (e: RejectedExecutionException) {
            /* closed */
        }
    }

    fun launch() {
        round++
        state = LinkState.OPENING
        reason = ""
        route = ""
        doing = ""
        job = null
        m.refresh()
        val g = round
        if (worker.isShutdown) worker = Executors.newSingleThreadExecutor()
        work(
            {
                val r = ServerPath.to(m.archive, s)
                val prompts =
                    Prompts(m.connections, s, r) { v ->
                        m.runOnUiThread {
                            if (g == round) {
                                route = v
                                m.refresh()
                            }
                        }
                    }
                if (g != round) throw Way.Trouble(T.r("Annullato"))
                m.connections.markAlive(this)
                fun road() =
                    Way(prompts, r.hops, r.vpn).also {
                        way = it
                        if (g != round) it.close()
                    }
                val x =
                    when (s.kind) {
                        "ftp" ->
                            Ftp(
                                road(),
                                s.name,
                                s.host,
                                s.port,
                                user.ifEmpty { "anonymous" },
                                password ?: if (user.isEmpty()) "anonymous@" else "",
                                s.s("tls"),
                            )
                        "s3" ->
                            S3(
                                road(),
                                s.host,
                                s.port,
                                s.s("tls") == "none",
                                s.s("region"),
                                s.s("bucket"),
                                user,
                                password ?: "",
                            )
                        else -> Files.Sftp(prompts, r.hops, r.vpn)
                    }
                f = x
                if (g != round) {
                    x.close()
                    throw Way.Trouble(T.r("Annullato"))
                }
                x.home().also { m.askNotifications() }
            },
            ::connectionLost,
        ) { home ->
            state = LinkState.OPEN
            read(dir.ifEmpty { home })
        }
    }

    private fun connectionLost(e: Exception) {
        shutDown()
        state = LinkState.CLOSED
        reason = e.message ?: e.javaClass.simpleName
        m.refresh()
    }

    fun read(d: String, then: () -> Unit = {}) {
        doing = T.r("Leggo la cartella…")
        m.refresh()
        work(
            {
                f!!
                    .list(d)
                    .filter { it.name != "." && it.name != ".." }
                    .sortedWith(
                        compareBy<Files.Entry> { !it.dir }.then { a, b -> NaturalOrder.compare(a.name, b.name) }
                    )
            },
            {
                doing = ""
                m.tell(it.message ?: "")
                m.refresh()
            },
        ) {
            doing = ""
            dir = d
            items = it
            m.refresh()
            then()
        }
    }

    fun pathOf(n: String) = (if (dir.endsWith("/")) dir else "$dir/") + n

    /** Runs, reads the folder again and shows the error without closing the session. */
    private fun perform(what: (Files) -> String?) {
        doing = T.r("Un momento…")
        m.refresh()
        work(
            { what(f!!) },
            {
                doing = ""
                job = null
                m.tell(it.message ?: "")
                read(dir)
            },
        ) { r ->
            doing = ""
            job = null
            read(dir) { if (r != null) m.tell(r) }
        }
    }

    fun newFolder(n: String) = perform {
        it.mkdir(pathOf(n))
        null
    }

    fun rename(a: String, b: String) = perform {
        it.rename(pathOf(a), pathOf(b))
        null
    }

    fun remove(e: Files.Entry) = perform {
        it.remove(pathOf(e.name), e.dir)
        null
    }

    fun cancel() {
        halt = true
    }

    private fun progressOf(name: String, all: Long): Files.Progress {
        val g = round
        var last = 0L
        return Files.Progress { n ->
            val t = SystemClock.uptimeMillis()
            if (t - last > 200 || n == all) {
                last = t
                m.runOnUiThread {
                    if (g == round) {
                        doing = ""
                        job = Job(name, n, all)
                        m.refresh()
                    }
                }
            }
            !halt && g == round
        }
    }

    /** If something goes wrong no half file is left. */
    fun download(e: Files.Entry, u: Uri) = perform { x ->
        val r = m.contentResolver
        try {
            val step = progressOf(e.name, e.size)
            var received = 0L
            (r.openOutputStream(u, "w") ?: throw IOException(T.r("Salvataggio non riuscito"))).use {
                x.get(pathOf(e.name), it) { n ->
                    received = n
                    step.at(n)
                }
            }
            // A channel cut halfway must not look like a complete file. A file that grows in the meantime is fine.
            if (received < e.size && !e.link) throw IOException(T.r("{0} è arrivato incompleto: riprova", e.name))
        } catch (p: Exception) {
            runCatching { DocumentsContract.deleteDocument(r, u) }
            throw p
        }
        T.r("{0} scaricato", e.name)
    }

    fun upload(l: List<Uri>) = perform { x ->
        for (u in l) {
            val r = m.contentResolver
            val n = (r.column(u, OpenableColumns.DISPLAY_NAME) ?: "file").replace(Regex("[/\\x00-\\x1f]"), "_")
            var t = r.column(u, OpenableColumns.SIZE)?.toLongOrNull() ?: -1
            var copy: File? = null
            try {
                // Some apps don't say how big the file is: it is copied here first.
                if (t < 0) {
                    copy = File.createTempFile("carica", null, m.cacheDir)
                    (r.openInputStream(u) ?: throw IOException(T.r("File non leggibile"))).use { i ->
                        FileOutputStream(copy).use { o -> t = Files.copy(i, o) { !halt } }
                    }
                }
                (if (copy != null) FileInputStream(copy)
                    else r.openInputStream(u) ?: throw IOException(T.r("File non leggibile")))
                    .use { x.put(pathOf(n), it, t, progressOf(n, t)) }
            } finally {
                copy?.delete()
            }
        }
        T.r("File caricati: {0}", l.size)
    }

    private fun shutDown() {
        round++
        halt = true
        worker.shutdown()
        m.connections.markDead(this)
        val x = f
        val w = way
        f = null
        way = null
        if (x != null || w != null)
            Thread {
                x?.close()
                w?.close()
            }
                .start()
        doing = ""
        job = null
    }

    override fun close() = shutDown()

    companion object {
        fun sizeText(n: Long) = Numbers.bytes(n.toDouble())

        /** What is missing to sign in is asked for beforehand. */
        fun askFor(m: MainActivity, s: JSONObject, then: (String, String?) -> Unit) {
            val s3 = s.kind == "s3"
            val user = s.s("user")
            val fields = ArrayList<Question.Field>()
            if (s3 && user.isEmpty()) fields.add(Question.Field(T.r("Chiave di accesso"), false))
            if ((s3 || s.kind == "ftp" && user.isNotEmpty()) && s.o("password") == null)
                fields.add(Question.Field(if (s3) T.r("Chiave segreta") else T.r("Password"), true))
            if (fields.isEmpty()) then(user, s.o("password"))
            else
                m.ask(
                    Question(T.r("Accesso a {0}", s.name), fields = fields, ok = T.r("Collegati")) { r ->
                        if (r != null) then(user.ifEmpty { r[0] }, s.o("password") ?: r.last())
                    }
                )
        }
    }
}

class FilesPage(m: MainActivity, override val session: RemoteFolder) : Page(m), SessionPage {
    private var showHidden = false
    private var rows: List<Files.Entry?> = emptyList()
    private var shownItems: Any? = null
    private val name = v.label(session.s.name, 20, strong = true, rows = 1)
    private val subtitle =
        v.label("", 13, Colors.MUTED, rows = 1).apply { ellipsize = android.text.TextUtils.TruncateAt.START }
    private val rowsAdapter =
        object : BaseAdapter() {
            override fun getCount() = rows.size

            override fun getItem(i: Int) = rows[i]

            override fun getItemId(i: Int) = i.toLong()

            override fun isEnabled(i: Int) = false

            override fun areAllItemsEnabled() = false

            override fun getView(i: Int, x: View?, g: ViewGroup?) = entryRow(rows[i], i > 0)
        }
    private val list =
        ListView(m).apply {
            adapter = rowsAdapter
            divider = null
            clipToPadding = false
            setPadding(v.dp(16), 0, v.dp(16), v.dp(110))
            setSelector(android.R.color.transparent)
        }
    private val emptyNote = v.label(T.r("Cartella vuota"), 16, Colors.MUTED).apply { gravity = Gravity.CENTER }
    private val above =
        v.column(spacing = 14).apply {
            background = v.rounded(Colors.RAISED, 18, Colors.LINE)
            setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
        }
    private val plusButton =
        ImageView(m).apply {
            setImageDrawable(v.icon("plus", 26, Colors.ON_ACCENT))
            scaleType = ImageView.ScaleType.CENTER
            background = v.ripple(v.rounded(Colors.ACCENT, 19), 19)
            elevation = v.dp(8).toFloat()
            contentDescription = T.r("Carica un file")
            setOnClickListener { upload() }
        }
    override val view: View =
        FrameLayout(m).apply {
            setBackgroundColor(Colors.BACKGROUND)
            addView(
                v.column(
                        v.row(
                                v.iconButton("chevron", T.r("Elenco server")) { m.goBack() }.apply { scaleX = -1f },
                                v.column(
                                        v.row(name, spacing = 9).apply {
                                            Colors.group(m.archive, session.s.s("folder"))?.let {
                                                addView(v.dot(it), 0)
                                            }
                                        },
                                        subtitle,
                                    )
                                    .apply { layoutParams = v.fillRest() },
                                v.iconButton("list", T.r("Altro")) { menu() },
                                spacing = 10,
                            )
                            .apply {
                                minimumHeight = v.dp(60)
                                setPadding(v.dp(8), v.dp(8), v.dp(8), v.dp(8))
                            }
                    )
                    .apply { addView(list, v.fillRest(false)) }
            )
            addView(emptyNote, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            addView(
                plusButton,
                FrameLayout.LayoutParams(v.dp(58), v.dp(58), Gravity.BOTTOM or Gravity.END).apply {
                    setMargins(0, 0, v.dp(20), v.dp(24))
                },
            )
            addView(
                above,
                FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(v.dp(12), 0, v.dp(12), v.dp(24)) },
            )
        }

    private fun entryRow(e: Files.Entry?, divider: Boolean): View {
        val up = e == null
        val t =
            v.row(
                    v.figure(v.icon(if (up || e!!.dir) "folder" else "file"), 20),
                    v.column(
                            v.label(if (up) ".." else e!!.name, 16, strong = true, rows = 1),
                            v.label(
                                if (up) T.r("Cartella superiore")
                                else
                                    listOf(
                                            if (e!!.dir) "" else RemoteFolder.sizeText(e.size),
                                            Numbers.whenText(e.mtime * 1000),
                                        )
                                        .filter { it.isNotEmpty() }
                                        .joinToString(" · "),
                                13,
                                Colors.MUTED,
                                rows = 1,
                            ),
                        )
                        .apply { layoutParams = v.fillRest() },
                    spacing = 14,
                )
                .apply {
                    minimumHeight = v.dp(60)
                    background = v.ripple(null, 11)
                    layoutParams = v.fillRest()
                    setOnClickListener {
                        if (session.isFree)
                            if (e == null) session.read(Files.up(session.dir))
                            else if (e.dir) open(session.pathOf(e.name)) else picked(e)
                    }
                }
        val f =
            v.row(t).apply {
                setPadding(v.dp(4), 0, 0, 0)
                if (e != null && e.dir)
                    addView(
                        v.iconButton("edit", T.r("Altro per {0}", e.name), side = 17) { if (session.isFree) picked(e) }
                    )
            }
        return if (divider) v.column(v.divider(), f) else f
    }

    private fun open(d: String) = session.read(d) { list.setSelection(0) }

    private fun menu() =
        m.choose(
            session.s.name,
            listOf(
                T.r("Aggiorna"),
                if (showHidden) T.r("Nascondi i file nascosti") else T.r("Mostra i file nascosti"),
                T.r("Nuova cartella"),
                T.r("Chiudi sessione"),
            ),
        ) {
            when (it) {
                0 -> if (session.isFree) session.read(session.dir)
                1 -> {
                    showHidden = !showHidden
                    shownItems = null
                    refresh()
                }
                3 -> m.remove(session)
                else ->
                    if (session.isFree)
                        m.ask(
                            Question(
                                T.r("Nuova cartella"),
                                fields = listOf(Question.Field(T.r("Nome"), false)),
                                ok = T.r("Crea"),
                            ) { r ->
                                r?.get(0)?.trim()?.ifEmpty { null }?.let { session.newFolder(it) }
                            }
                        )
            }
        }

    private fun picked(e: Files.Entry) {
        m.sheet { close ->
            v.column(v.label(e.name, 19, strong = true), spacing = 12).apply {
                if (!e.dir) {
                    addView(v.label(RemoteFolder.sizeText(e.size), 16, Colors.MUTED), v.wide())
                    addView(
                        v.button(T.r("Scarica"), Widgets.Kind.FILLED) {
                            close()
                            m.startSystem(
                                Intent(Intent.ACTION_CREATE_DOCUMENT)
                                    .addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType("application/octet-stream")
                                    .putExtra(Intent.EXTRA_TITLE, e.name)
                            ) { d ->
                                d?.data?.let { session.download(e, it) }
                            }
                        },
                        v.wide(),
                    )
                }
                addView(
                    v.button(T.r("Rinomina")) {
                        close()
                        m.ask(
                            Question(
                                T.r("Rinomina"),
                                fields = listOf(Question.Field(T.r("Nome nuovo"), false, e.name)),
                                ok = T.r("Rinomina"),
                            ) { r ->
                                val n = r?.get(0)?.trim()
                                if (!n.isNullOrEmpty() && n != e.name) session.rename(e.name, n)
                            }
                        )
                    },
                    v.wide(),
                )
                addView(
                    v.button(T.r("Elimina"), Widgets.Kind.RED_TEXT) {
                        close()
                        m.confirm(T.r("Eliminare {0}?", e.name), T.r("Non si può annullare."), T.r("Elimina"), true) {
                            session.remove(e)
                        }
                    },
                    v.wide(),
                )
                addView(v.button(T.r("Chiudi")) { close() }, v.wide())
            }
        }
    }

    private fun upload() =
        m.startSystem(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        ) { d ->
            val c = d?.clipData
            val l = if (c != null) (0 until c.itemCount).map { c.getItemAt(it).uri } else listOfNotNull(d?.data)
            if (l.isNotEmpty()) session.upload(l)
        }

    override fun goBack(): Boolean = false

    override fun refresh() {
        val connected = session.state == LinkState.OPEN
        subtitle.text =
            (if (session.route.isEmpty()) "" else "VPN ${session.route} · ") + session.dir.ifEmpty { session.s.host }
        if (shownItems !== session.items) {
            shownItems = session.items
            val l = session.items.filter { showHidden || !it.name.startsWith(".") }
            rows = (if (session.dir != "/" && session.dir.isNotEmpty()) listOf(null) else emptyList()) + l
            rowsAdapter.notifyDataSetChanged()
        }
        list.alpha = if (session.isFree) 1f else .6f
        emptyNote.visibility =
            if (connected && session.doing.isEmpty() && rows.none { it != null }) View.VISIBLE else View.GONE
        plusButton.visibility = if (session.isFree) View.VISIBLE else View.GONE
        above.removeAllViews()
        val w = session.job
        fun up(x: View) = above.addView(x, v.wide())
        if (session.state == LinkState.CLOSED) {
            up(v.label(session.reason, 16, strong = true))
            up(
                v.row(
                        v.button(T.r("Chiudi")) { m.remove(session) },
                        v.button(T.r("Ricollega"), Widgets.Kind.FILLED) { session.launch() },
                        spacing = 10,
                    )
                    .apply { gravity = Gravity.END }
            )
        } else if (w != null) {
            up(v.label(w.name, 16, strong = true, rows = 1))
            up(Gauge(v, if (w.all > 0) 100.0 * w.done / w.all else 0.0, Level.GOOD, w.name))
            up(
                v.row(
                    v.label("${RemoteFolder.sizeText(w.done)} / ${RemoteFolder.sizeText(w.all)}", 13, Colors.MUTED)
                        .apply { layoutParams = v.fillRest() },
                    v.button(T.r("Annulla")) { session.cancel() },
                )
            )
        } else if (session.state == LinkState.OPENING) up(v.label(T.r("Collegamento…"), 16))
        else if (session.doing.isNotEmpty()) up(v.label(session.doing, 16))
        above.visibility = if (above.childCount == 0) View.GONE else View.VISIBLE
    }

    init {
        if (session.state == LinkState.OPENING) session.launch()
    }
}
