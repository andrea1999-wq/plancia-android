package it.plancia.app

import android.view.*
import android.widget.*
import java.text.Collator
import org.json.JSONObject

/** Order as a person reads it: "server 2" before "server 10", accents in their place. */
object NaturalOrder : Comparator<String> {
    private val c = Collator.getInstance()
    private val pieces = Regex("\\d+|\\D+")

    override fun compare(a: String, b: String): Int {
        val x = pieces.findAll(a).map { it.value }.toList()
        val y = pieces.findAll(b).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val r =
                if (x[i][0].isDigit() && y[i][0].isDigit()) x[i].toBigInteger().compareTo(y[i].toBigInteger())
                else c.compare(x[i], y[i])
            if (r != 0) return r
        }
        return x.size - y.size
    }
}

/** The list of servers: open things, groups, search. */
class ServerList(m: MainActivity) : Page(m) {
    private val a = m.archive
    private var search = ""
    private var rows: List<Any> = emptyList()
    private val cloud = v.iconButton("cloud", T.r("Sincronizza")) { m.syncNow(true) }
    private val notice = FrameLayout(m)
    private var shown = ""
    private val head =
        v.header(
            FrameLayout(m).apply { layoutParams = v.fillRest() },
            cloud,
            v.iconButton("gear", T.r("Impostazioni")) { m.go(SettingsPage(m)) },
            v.iconButton("lock", T.r("Blocca")) { a.lock(true) },
        )
    private var who = ""
    private val searchBox =
        v.field(placeholder = T.r("Cerca un server"), fill = Colors.CARD) {
                search = it
                fill()
            }
            .apply {
                background = v.rounded(Colors.CARD, 14)
                setOnFocusChangeListener(null)
                setCompoundDrawablesWithIntrinsicBounds(v.icon("search", 18), null, null, null)
                compoundDrawablePadding = v.dp(10)
            }

    private class Heading(val name: String, val hue: Int?)

    private val adapter =
        object : BaseAdapter() {
            override fun getCount() = rows.size

            override fun getItem(i: Int) = rows[i]

            override fun getItemId(i: Int) = i.toLong()

            override fun isEnabled(i: Int) = false

            override fun areAllItemsEnabled() = false

            override fun getView(i: Int, x: View?, g: ViewGroup?): View =
                when (val r = rows[i]) {
                    is Heading -> title(r)
                    is OpenSession -> openRow(r)
                    is JSONObject -> serverRow(r, rows.getOrNull(i - 1) !is Heading)
                    else ->
                        v.label(r as String, 16, Colors.MUTED).apply {
                            gravity = Gravity.CENTER
                            setPadding(v.dp(24), v.dp(48), v.dp(24), v.dp(48))
                        }
                }
        }
    private val list =
        ListView(m).apply {
            adapter = this@ServerList.adapter
            divider = null
            clipToPadding = false
            setPadding(v.dp(16), 0, v.dp(16), v.dp(110))
            isVerticalScrollBarEnabled = false
            setSelector(android.R.color.transparent)
        }
    override val view: View =
        FrameLayout(m).apply {
            setBackgroundColor(Colors.BACKGROUND)
            addView(
                v.column(head, notice).apply {
                    addView(searchBox, v.wide(v.dp(46)).apply { setMargins(v.dp(16), 0, v.dp(16), v.dp(8)) })
                    addView(list, v.fillRest(false))
                }
            )
            addView(
                ImageView(m).apply {
                    setImageDrawable(v.icon("plus", 26, Colors.ON_ACCENT))
                    scaleType = ImageView.ScaleType.CENTER
                    background = v.ripple(v.rounded(Colors.ACCENT, 19), 19)
                    elevation = v.dp(8).toFloat()
                    contentDescription = T.r("Nuova sessione")
                    setOnClickListener { m.go(EditPage(m, null)) }
                },
                FrameLayout.LayoutParams(v.dp(58), v.dp(58), Gravity.BOTTOM or Gravity.END).apply {
                    setMargins(0, 0, v.dp(20), v.dp(24))
                },
            )
        }

    private fun title(t: Heading) =
        v.row(spacing = 9).apply {
            setPadding(v.dp(4), v.dp(14), v.dp(4), v.dp(6))
            t.hue?.let { addView(v.dot(it)) }
            addView(v.title(t.name))
        }

    private fun names(name: String, below: String) =
        v.column(v.label(name, 16, strong = true, rows = 1), v.label(below, 13, Colors.MUTED, rows = 1)).apply {
            layoutParams = v.fillRest()
        }

    private fun openRow(x: OpenSession) =
        v.row(
                v.dot(x.state.hue).apply {
                    (layoutParams as LinearLayout.LayoutParams).setMargins(v.dp(5), 0, v.dp(5), 0)
                },
                names(x.name, x.below),
                spacing = 14,
            )
            .apply {
                minimumHeight = v.dp(60)
                setPadding(v.dp(4), 0, v.dp(4), 0)
                background = v.ripple(null, 11)
                setOnClickListener { m.show(x) }
            }

    private fun serverRow(s: JSONObject, divider: Boolean): View {
        val k = Kind.of(s.kind)
        val touch =
            v.row(
                    v.figure(v.icon(k.icon), 20),
                    names(s.name, (if (s.kind == "ssh") "" else k.name + " · ") + Kind.destination(s)),
                    spacing = 14,
                )
                .apply {
                    minimumHeight = v.dp(60)
                    background = v.ripple(null, 11)
                    setOnClickListener { m.open(s) }
                    layoutParams = v.fillRest()
                }
        val f = v.row(touch).apply { setPadding(v.dp(4), 0, 0, 0) }
        if (s.s("mac").isNotEmpty())
            f.addView(v.iconButton("power", T.r("Accendi {0}", s.name), side = 17) { m.connections.turnOn(s) })
        f.addView(v.iconButton("edit", T.r("Modifica {0}", s.name), side = 17) { m.go(EditPage(m, s)) })
        return if (divider)
            v.column().apply {
                addView(v.divider())
                addView(f, v.wide())
            }
        else f
    }

    /** On the left of the bar: the app, and with several vaults which one it is. That leads to the others. */
    private fun name() {
        val x = m.vault
        val now = if (m.vaults.several) x.color + " " + x.name else "Plancia"
        if (now == who) return
        who = now
        (head.getChildAt(0) as FrameLayout).run {
            removeAllViews()
            val label = v.shrinking(if (m.vaults.several) x.name else "Plancia", 20)
            addView(
                if (m.vaults.several) v.vaultName(x, label) { m.chooseVault() }
                else v.row(v.figure(Logo(v.dp(28)), 28), label, spacing = 10),
                FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL),
            )
        }
    }

    private fun fill() {
        val l = ArrayList<Any>()
        val q = search.trim().lowercase()
        if (m.openSessions.isNotEmpty() && q.isEmpty()) {
            l.add(Heading(T.r("Aperte"), null))
            l.addAll(m.openSessions)
        }
        val groups =
            a.allOf("session")
                .filter { s ->
                    q.isEmpty() ||
                        q in listOf("name", "host", "folder", "user", "url").joinToString(" ") { s.s(it) }.lowercase()
                }
                .groupBy { it.s("folder") }
                .toSortedMap(NaturalOrder)
        for ((g, s) in groups) {
            l.add(Heading(if (g.isEmpty()) T.r("Senza gruppo") else g.replace("/", " / "), Colors.group(a, g)))
            l.addAll(s.sortedWith(compareBy(NaturalOrder) { it.name }))
        }
        if (groups.isEmpty())
            l.add(
                if (q.isNotEmpty()) T.r("Nessun server trovato") else T.r("Nessun server: aggiungine uno qui o sul PC.")
            )
        rows = l
        adapter.notifyDataSetChanged()
    }

    override fun refresh() {
        name()
        val s = a.sync
        val good = s == Archive.Sync.OK || s == Archive.Sync.WORKING
        cloud.setImageDrawable(
            v.icon(
                if (good) "cloud" else "cloudOff",
                20,
                if (s == Archive.Sync.OK) Colors.OK else if (good) Colors.ACCENT else Colors.BAD,
            )
        )
        // While retrying the notice stays: making it again would lose a half-typed password.
        val k = if (s == Archive.Sync.WORKING) shown else if (s == Archive.Sync.OK) "" else s.name + a.message
        if (k != shown) {
            shown = k
            notice.removeAllViews()
            if (k.isNotEmpty())
                notice.addView(
                    trouble(s),
                    FrameLayout.LayoutParams(-1, -2).apply { setMargins(v.dp(16), 0, v.dp(16), v.dp(10)) },
                )
        }
        fill()
    }

    /** The file has nothing in common with this vault: only the user knows what he wants. */
    private fun mix() =
        m.connections.waitForAnswer(over = { a.state != Archive.State.UNLOCKED }) {
            Question(
                T.r("Unire con questo file?"),
                T.r(
                    "In questo file c'è un archivio che non ha niente in comune con quello aperto: sembra un altro. Se unisci, i contenuti si mescolano qui e nel file."
                ),
                ok = T.r("Unisci"),
                danger = true,
                outcome = it,
            )
        } != null

    private fun trouble(s: Archive.Sync): View {
        val d =
            if (s == Archive.Sync.PASSWORD) {
                val pw = v.field(kind = Widgets.InputKind.PASSWORD)
                fun go() {
                    if (pw.text.isEmpty()) return
                    val p = v.take(pw)
                    m.onArchive({
                        try {
                            a.relink(p, ::mix)
                        } finally {
                            p.fill(0)
                        }
                    }) {
                        if (it) m.tell(T.r("Password aggiornata"))
                    }
                }
                v.onImeAction(pw, ::go)
                v.column(
                    v.label(a.message + " " + T.r("Scrivi quella nuova:"), 14),
                    v.row(
                        pw.apply { layoutParams = v.fillRest() },
                        v.button(T.r("Aggiorna"), Widgets.Kind.FILLED, perform = ::go),
                        spacing = 10,
                    ),
                    spacing = 10,
                )
            } else
                v.column(
                    v.label(T.r("File condiviso non raggiungibile: uso la copia sul telefono.") + " " + a.message, 14),
                    v.button(T.r("Scegli di nuovo il file")) { m.chooseFile { m.syncNow(false) } },
                    spacing = 10,
                )
        return d.apply {
            background = v.rounded(Colors.CARD, 14, Colors.WARN)
            setPadding(v.dp(14), v.dp(14), v.dp(14), v.dp(14))
        }
    }
}
