package it.plancia.app

import android.graphics.*
import android.os.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.util.concurrent.*
import kotlin.math.*
import org.json.JSONObject

/** The RDP engine. After `close` it no longer answers, whatever thread calls it. */
private class RdpEngine(q: JSONObject) {
    private var h =
        Motore.desktopCreate(q.toString().toByteArray()).also {
            if (it == 0L) throw Exception(T.r("Connessione RDP non riuscita"))
        }

    @Synchronized fun greeting() = if (h == 0L) ByteArray(0) else Motore.desktopGreeting(h)

    /** Every step returns the bytes to send, preceded by what happened. */
    @Synchronized fun <R> use(perform: (Long) -> R): R? = if (h == 0L) null else perform(h)

    @Synchronized
    fun close() {
        if (h != 0L) Motore.desktopClose(h)
        h = 0
    }
}

/** An open remote desktop: Windows (RDP) or VNC. */
class Desk(private val m: MainActivity, val s: JSONObject, private val user: String, private var password: String?) :
    OpenSession {
    override var state = LinkState.OPENING
        private set

    var reason = ""
        private set

    var route = ""
        private set

    var input: RemoteInput? = null
        private set

    /** This desktop is the screen being looked at. */
    var inFront = true
        set(v) {
            if (v != field) {
                field = v
                input?.show(v)
            }
        }

    @Volatile private var channel: Feed? = null
    /** Changes at every connection: the old one must not touch the new one. */
    @Volatile private var round = 0
    val started
        get() = round > 0

    /** The image changed: whoever shows it redraws it. True = it has another size. */
    @Volatile var onChange: (Boolean) -> Unit = {}
    val image = RemoteImage { onChange(it) }
    override val name
        get() = s.name

    override val below
        get() =
            when (state) {
                LinkState.CLOSED -> reason
                LinkState.OPENING -> T.r("Collegamento…")
                else -> s.host
            }

    override fun page(m: MainActivity) = DeskPage(m, this)

    fun launch(wide: Int, tall: Int) {
        val n = ++round
        channel?.let { c -> Thread { c.close() }.start() }
        channel = null
        input = null
        state = LinkState.OPENING
        reason = ""
        route = ""
        m.refresh()
        fun isMine() = n == round
        var feed: Feed? = null
        fun finish(why: String) {
            feed?.let { m.connections.markDead(it) }
            if (isMine()) {
                state = LinkState.CLOSED
                reason = why
                input = null
                password = s.o("password")
                m.refresh()
            }
        }
        m.work(
            {
                val g = ServerPath.to(m.archive, s)
                val prompts =
                    Prompts(m.connections, s, g) { v ->
                        m.runOnUiThread {
                            if (isMine()) {
                                route = v
                                m.refresh()
                            }
                        }
                    }
                fun use(f: Feed) {
                    feed = f
                    channel = f
                    if (!isMine()) {
                        f.close()
                        throw Way.Trouble(T.r("Annullato"))
                    }
                    m.connections.markAlive(f)
                }
                fun opened(x: RemoteInput) {
                    m.runOnUiThread {
                        if (isMine()) {
                            input = x
                            if (!inFront) x.show(false)
                            state = LinkState.OPEN
                            m.refresh()
                        }
                    }
                    m.askNotifications()
                }
                try {
                    if (s.kind == "vnc") vnc(g, prompts, ::use, ::opened)
                    else rdp(g, prompts, wide, tall, ::use, ::opened)
                } finally {
                    feed?.close()
                }
            },
            { finish(it.message ?: it.javaClass.simpleName) },
        ) {
            finish(T.r("Sessione terminata"))
        }
    }

    private fun vnc(g: ServerPath, prompts: Prompts, use: (Feed) -> Unit, onOpen: (RemoteInput) -> Unit) {
        val f = Feed.Raw(Way(prompts, g.hops, g.vpn))
        use(f)
        f.open(s.host, s.port)
        val x =
            Vnc(
                { f.next() },
                { f.write(it) },
                image,
                user,
                password,
                { withUser ->
                    val u = withUser && user.isEmpty()
                    m.connections
                        .waitForAnswer {
                            Question(
                                T.r("Accesso a {0}", s.name),
                                fields =
                                    listOfNotNull(
                                        if (u) Question.Field(T.r("Utente"), false) else null,
                                        Question.Field(T.r("Password"), true),
                                    ),
                                ok = T.r("Collegati"),
                                outcome = it,
                            )
                        }
                        ?.let { (if (u) it[0] else user) to it.last() }
                },
                { kind -> m.connections.vnc(s, g.known[ServerPath.labelOf(s)], kind) },
            ) { now ->
                val known = g.known[ServerPath.labelOf(s)]
                known == now || m.connections.confirmIdentity(s, known, now)
            }
        try {
            x.connect()
            onOpen(
                object : RemoteInput() {
                    private var x0 = 0
                    private var y0 = 0
                    private var buttons = 0

                    override fun moveTo(x1: Int, y1: Int) {
                        x0 = x1
                        y0 = y1
                        x.pointer(x0, y0, buttons)
                    }

                    override fun button(n: Int, down: Boolean) {
                        val b = intArrayOf(1, 2, 4)[n]
                        buttons = if (down) buttons or b else buttons and b.inv()
                        x.pointer(x0, y0, buttons)
                    }

                    override fun wheel(amount: Int) {
                        x.pointer(x0, y0, buttons or if (amount > 0) 8 else 16)
                        x.pointer(x0, y0, buttons)
                    }

                    override fun press(k: Key, down: Boolean) = x.sendKey(k.symbol, down)

                    override fun character(c: Int) {
                        val d = if (Key.SHIFT in held) Character.toUpperCase(c) else c
                        val k = if (d < 0x100) d else 0x01000000 or d
                        x.sendKey(k, true)
                        x.sendKey(k, false)
                    }
                }
            )
            x.receiveUpdates()
        } finally {
            x.free()
        }
        if (f.why.isNotEmpty()) throw Way.Trouble(T.r("Connessione interrotta"))
    }

    private fun rdp(
        g: ServerPath,
        prompts: Prompts,
        wide: Int,
        tall: Int,
        use: (Feed) -> Unit,
        onOpen: (RemoteInput) -> Unit,
    ) {
        val r = Rdp(prompts, g.hops, g.vpn)
        use(r)
        val d = Regex("^([^\\\\]+)\\\\(.+)$").find(user)?.groupValues
        val engine =
            RdpEngine(
                JSONObject()
                    .put("server", s.host)
                    .put("utente", d?.get(2) ?: user)
                    .put("password", password ?: "")
                    .put("dominio", if (d != null && d[1] != ".") d[1] else s.s("domain"))
                    .put("larga", wide)
                    .put("alta", tall)
            )
        // Touches have a thread of their own: while a large image is arriving the phone's screen must not freeze.
        val worker = Executors.newSingleThreadExecutor()
        var ready = false
        fun step(b: ByteArray?) {
            if (b == null || b.isEmpty()) throw Way.Trouble(T.r("Connessione interrotta"))
            if (b[0].toInt() == 2) throw Way.Trouble(String(b, 1, b.size - 1))
            if (b.size > 1) r.write(b.copyOfRange(1, b.size))
            if (b[0].toInt() != 1) return
            engine
                .use { Motore.desktopChanged(it) }
                ?.let { c ->
                    if (c.size > 6) {
                        image.resize(c[0], c[1])
                        image.put(c, 6, c[2], c[3], c[4], c[5])
                        image.show()
                    }
                }
            if (!ready) {
                ready = true
                onOpen(
                    RdpInput { perform ->
                        try {
                            worker.execute { engine.use { h -> perform(h).let { if (it.isNotEmpty()) r.write(it) } } }
                        } catch (e: RejectedExecutionException) {
                            /* closed in the meantime */
                        }
                    }
                )
            }
        }
        try {
            r.open(s.host, s.port, engine.greeting(), s.optBoolean("legacy"))
            if (r.chain.isNotEmpty()) m.connections.nla(s, r.answer[15].toInt() and (2 or 8) != 0)
            step(engine.use { Motore.desktopSecure(it, r.answer, r.chain.firstOrNull() ?: ByteArray(0)) })
            while (true) {
                val x = r.next()
                if (x.isEmpty()) throw Way.Trouble(T.r("Connessione interrotta"))
                step(engine.use { Motore.desktopReceive(it, x) })
            }
        } finally {
            worker.shutdown()
            engine.close()
        }
    }

    private class RdpInput(private val perform: ((Long) -> ByteArray) -> Unit) : RemoteInput() {
        private fun events(vararg e: Int) = perform { Motore.desktopEvents(it, e) }

        override fun moveTo(x: Int, y: Int) = events(0, x, y)

        override fun button(n: Int, down: Boolean) = events(if (down) 1 else 2, n, 0)

        override fun wheel(amount: Int) = events(3, amount, 0)

        override fun press(k: Key, down: Boolean) = events(if (down) 4 else 5, k.code, 0)

        /** With Ctrl, Alt or Win held down the key's position counts, not the character. */
        override fun character(c: Int) {
            val combo = Key.CTRL in held || Key.ALT in held || Key.WIN in held
            val k = if (combo && c < 128) Key.LETTERS[c.toChar().lowercaseChar()] else null
            if (k != null) events(4, k, 0, 5, k, 0)
            else events(6, if (!combo && Key.SHIFT in held) Character.toUpperCase(c) else c, 0)
        }

        override fun resize(wide: Int, tall: Int) = perform { Motore.desktopResize(it, wide, tall) }

        override fun show(on: Boolean) = perform { Motore.desktopShow(it, if (on) 1 else 0) }

        fun sayGoodbye() = perform { Motore.desktopGoodbye(it) }
    }

    /** After a drop: a password that isn't saved must be asked for again. VNC asks for it by itself, if needed. */
    fun relink(wide: Int, tall: Int) {
        if (s.kind != "rdp" || s.o("password") != null) return launch(wide, tall)
        m.ask(
            Question(
                T.r("Accesso a {0}", s.name),
                fields = listOf(Question.Field(T.r("Password"), true)),
                ok = T.r("Collegati"),
            ) { r ->
                if (r != null) {
                    password = r[0]
                    launch(wide, tall)
                }
            }
        )
    }

    override fun close() {
        round++
        val c = channel
        channel = null
        (input as? RdpInput)?.sayGoodbye()
        input = null
        onChange = {}
        image.clear()
        // A moment for the goodbye to leave: this way Windows doesn't take the session as dropped.
        if (c != null) {
            m.connections.markDead(c)
            Thread {
                try {
                    Thread.sleep(150)
                } catch (e: InterruptedException) {
                    /* it closes straight away */
                }
                c.close()
            }
                .start()
        }
    }

    companion object {
        /**
         * What is missing to sign in to Windows is asked for beforehand. VNC asks for it only if the server wants it.
         */
        fun askFor(m: MainActivity, s: JSONObject, then: (String, String?) -> Unit) {
            val u = s.s("user")
            if (s.kind == "vnc" || u.isNotEmpty() && s.o("password") != null) return then(u, s.o("password"))
            m.ask(
                Question(
                    T.r("Accesso a {0}", s.name),
                    fields =
                        listOfNotNull(
                            if (u.isEmpty()) Question.Field(T.r("Utente"), false) else null,
                            Question.Field(T.r("Password"), true),
                        ),
                    ok = T.r("Collegati"),
                ) { r ->
                    if (r != null) then(u.ifEmpty { r[0] }, r.last())
                }
            )
        }
    }
}

class DeskPage(m: MainActivity, override val session: Desk) : Page(m), SessionPage {
    /** Keys of the bar that stay down until the next one. */
    private val sticky = LinkedHashSet<Key>()
    private val deskView =
        DeskView(m, session, ::write, ::tapKey) { fitButton.visibility = if (it) View.VISIBLE else View.GONE }
    private val name = v.label("", 17, strong = true, rows = 1)
    private val subtitle = v.label("", 13, Colors.MUTED, rows = 1)
    private val hue = v.dot(0)
    private val fitButton: TextView by lazy {
        v.button(T.r("Intero")) { deskView.fitAll() }
            .apply {
                textSize = 14f
                minHeight = v.dp(36)
                setPadding(v.dp(13), 0, v.dp(13), 0)
                visibility = View.GONE
            }
    }
    private val modifiers: Map<Key, TextView> =
        listOf(Key.CTRL to "Ctrl", Key.ALT to "Alt", Key.WIN to "Win", Key.SHIFT to T.r("Maiusc")).associate { (k, s) ->
            k to
                v.barButton(s) {
                    val on = sticky.add(k)
                    if (!on) sticky.remove(k)
                    session.input?.hold(k, on)
                    mark()
                }
        }
    private val endPanel =
        v.column(spacing = 14).apply {
            background = v.rounded(Colors.RAISED, 18, Colors.LINE)
            setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
            isClickable = true
        }
    private var said = ""

    private fun k(s: String, k: Key, says: String = s) = v.barButton(s, says) { tapKey(k) }

    override val view: View =
        v.column().apply {
            setBackgroundColor(Colors.BACKGROUND)
            addView(
                v.row(
                        v.iconButton("chevron", T.r("Elenco server")) { m.goBack() }.apply { scaleX = -1f },
                        v.column(v.row(hue, name, spacing = 9), subtitle).apply { layoutParams = v.fillRest() },
                        fitButton,
                        v.iconButton("list", T.r("Altro")) { menu() },
                        spacing = 10,
                    )
                    .apply {
                        minimumHeight = v.dp(52)
                        setPadding(v.dp(4), v.dp(4), v.dp(4), v.dp(4))
                    },
                v.wide(),
            )
            addView(v.divider())
            addView(
                FrameLayout(m).apply {
                    addView(deskView)
                    addView(
                        endPanel,
                        FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                            setMargins(v.dp(12), 0, v.dp(12), v.dp(12))
                        },
                    )
                },
                v.fillRest(false),
            )
            addView(v.divider())
            addView(
                v.strip(
                    listOf(v.barButton(T.r("Tastiera")) { m.keyboard(true, deskView) }) +
                        modifiers.values +
                        listOf(
                            k("Esc", Key.ESC),
                            k("Tab", Key.TAB),
                            k(T.r("Canc"), Key.DELETE),
                            k("←", Key.LEFT, T.r("Sinistra")),
                            k("↑", Key.UP, T.r("Su")),
                            k("↓", Key.DOWN, T.r("Giù")),
                            k("→", Key.RIGHT, T.r("Destra")),
                            v.barButton(T.r("Incolla")) {
                                val x = ClipboardText.read(m)
                                if (x.isNotEmpty()) write(x.replace(Regex("\r?\n"), "\r"))
                            },
                            k(T.r("Inizio"), Key.HOME),
                            k(T.r("Fine"), Key.END),
                            k(T.r("Pag↑"), Key.PAGE_UP),
                            k(T.r("Pag↓"), Key.PAGE_DOWN),
                        )
                ),
                v.wide(),
            )
        }

    init {
        session.onChange = { isNew ->
            if (isNew) deskView.post { deskView.settle() } else deskView.postInvalidateOnAnimation()
        }
    }

    private fun mark() = modifiers.forEach { (k, b) -> v.setLit(b, k in sticky) }

    private fun release() {
        if (sticky.isEmpty()) return
        sticky.forEach { session.input?.hold(it, false) }
        sticky.clear()
        mark()
    }

    private fun write(s: String) {
        session.input?.typeText(s)
        release()
    }

    private fun tapKey(k: Key) {
        session.input?.tapKey(k)
        release()
    }

    private fun menu() =
        v.dropdown(view) { item ->
            item(T.r("Ctrl+Alt+Canc"), Colors.TEXT, true) { session.input?.ctrlAltDel() }
            item(T.r("Alt+F4 (chiudi finestra)"), Colors.TEXT, true) {
                session.input?.run {
                    hold(Key.ALT, true)
                    tapKey(Key.F4)
                    hold(Key.ALT, false)
                }
            }
            item(T.r("Chiudi sessione"), Colors.BAD, true) { m.remove(session) }
        }

    override fun enter() {
        session.inFront = true
        deskView.requestFocus()
        deskView.settle()
    }

    override fun onLeave() {
        session.inFront = false
        m.keyboard(false)
    }

    override fun refresh() {
        name.text = session.name
        val c = Colors.group(m.archive, session.s.s("folder"))
        hue.visibility = if (c == null) View.GONE else View.VISIBLE
        c?.let { hue.background = v.rounded(it, 99) }
        subtitle.text =
            when (session.state) {
                LinkState.OPEN -> (if (session.route.isEmpty()) "" else "VPN ${session.route} · ") + session.s.host
                LinkState.OPENING -> T.r("Collegamento…")
                else -> T.r("Disconnesso")
            }
        if (session.state != LinkState.OPEN && sticky.isNotEmpty()) {
            sticky.clear()
            mark()
        }
        val now =
            when (session.state) {
                LinkState.OPEN -> ""
                LinkState.OPENING -> T.r("Mi collego a {0}…", session.name)
                else -> session.reason
            }
        endPanel.visibility = if (session.state == LinkState.OPEN) View.GONE else View.VISIBLE
        val key = "${session.state} $now"
        if (key == said) return
        said = key
        endPanel.removeAllViews()
        if (now.isEmpty()) return
        val b =
            if (session.state == LinkState.OPENING) v.row(v.button(T.r("Annulla")) { m.remove(session) })
            else
                v.row(
                    v.button(T.r("Chiudi")) { m.remove(session) },
                    v.button(T.r("Ricollega"), Widgets.Kind.FILLED) {
                        deskView.applySize().let { (w, h) -> session.relink(w, h) }
                    },
                    spacing = 10,
                )
        b.gravity = Gravity.END
        endPanel.addView(v.label(now, 16, strong = true), v.wide())
        endPanel.addView(b, v.wide())
    }
}
