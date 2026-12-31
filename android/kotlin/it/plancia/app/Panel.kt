package it.plancia.app

import android.os.*
import android.view.*
import android.widget.*
import java.io.Closeable
import kotlin.math.max

/**
 * A panel: reads, reads again every so many seconds and redraws. If a read fails the earlier data stays, with the error
 * next to it.
 */
abstract class Panel(protected val m: MainActivity, protected val t: TermTab, private val body: LinearLayout) :
    Closeable {
    protected val v = m.v
    protected val r = Tiles(v)
    private val handler = Handler(Looper.getMainLooper())
    private var isClosed = false
    private val busy = HashSet<String>()

    protected inner class PanelData<D>(
        private val script: String,
        private val every: Int,
        private val seconds: Int = 60,
        private val read: (Ssh.Out) -> D,
    ) {
        var now: D? = null
        var error = ""
        var reading = false
        private var paused = false
        private val again = Runnable { load() }

        fun load() {
            if (isClosed || paused || reading) return
            reading = true
            handler.removeCallbacks(again)
            fun finish() {
                reading = false
                if (isClosed || paused) return
                render()
                if (every > 0) handler.postDelayed(again, every * 1000L)
            }
            m.work(
                {
                    val o = (t.ssh ?: throw Exception(T.r("Connessione interrotta"))).exec(script, seconds)
                    if (o.code != 0) throw Exception(Panels.trouble(o))
                    read(o)
                },
                {
                    error = it.message ?: ""
                    finish()
                },
            ) {
                now = it
                error = ""
                finish()
            }
        }

        fun halt() {
            paused = true
            handler.removeCallbacks(again)
        }
    }

    protected fun isBusy(k: String) = k in busy

    /** One action at a time per row: while it lasts its buttons are still. It asks for confirmation when needed. */
    protected fun perform(k: String, a: Action, after: (Boolean) -> Unit) {
        fun begin() {
            if (!busy.add(k)) return
            render()
            fun finish(e: String) {
                busy.remove(k)
                m.tell(e.ifEmpty { T.r("Fatto") })
                if (!isClosed) {
                    after(e.isEmpty())
                    render()
                }
            }
            m.work(
                { Panels.failure((t.ssh ?: throw Exception(T.r("Connessione interrotta"))).exec(a.script, a.seconds)) },
                { finish(it.message ?: "?") },
            ) {
                finish(it)
            }
        }
        if (a.title == null) begin()
        else
            m.confirm(
                a.title,
                (if (a.text.isEmpty()) "" else a.text + "\n\n") + "${t.s.name} (${t.s.host})\n${a.cmd}",
                a.ok.ifEmpty { T.r("Continua") },
                a.danger,
            ) {
                begin()
            }
    }

    protected fun openInside(cmd: String, name: String) = m.open(TermTab(m, t.s, cmd to name))

    protected abstract fun view(): List<View>

    /** Whoever is typing in a field must not lose it because a read has arrived. */
    protected fun render(force: Boolean = false) {
        if (isClosed || !force && body.findFocus() is EditText) return
        body.removeAllViews()
        for (x in view()) body.addView(x, v.wide())
    }

    override fun close() {
        isClosed = true
        handler.removeCallbacksAndMessages(null)
    }

    protected fun iconButton(
        n: String,
        says: String,
        active: Boolean = true,
        picked: Boolean = false,
        perform: () -> Unit,
    ) =
        v.iconButton(n, says, if (picked) Colors.ACCENT else Colors.MUTED, 19, perform).apply {
            isEnabled = active
            if (!active) alpha = .35f
        }

    protected fun head(title: String, below: String, d: PanelData<*>, vararg x: View) =
        v.row(
            v.label(title, 19, strong = true),
            v.label(below, 12.5, Colors.MUTED, rows = 1).apply { layoutParams = v.fillRest() },
            *x,
            iconButton("refresh", T.r("Aggiorna"), !d.reading) {
                d.load()
                render()
            },
            spacing = 12,
        )

    protected fun waiting(d: PanelData<*>) =
        if (d.error.isEmpty()) listOf(r.empty(T.r("Leggo…")))
        else
            listOf(
                r.empty(d.error).apply { setTextColor(Colors.BAD) },
                v.button(T.r("Riprova")) {
                    d.error = ""
                    d.load()
                    render()
                },
            )

    protected fun trouble(d: PanelData<*>) = if (d.error.isEmpty()) null else v.label(d.error, 14, Colors.BAD)

    protected fun group(rows: List<View>, title: String? = null) =
        v.column().apply {
            background = v.rounded(Colors.CARD, 12, Colors.LINE)
            if (title != null)
                addView(
                    v.label(title, 12.5, Colors.MUTED, true).apply { setPadding(v.dp(15), v.dp(10), v.dp(15), v.dp(6)) }
                )
            rows.forEachIndexed { i, x ->
                if (i > 0) addView(v.divider())
                addView(x, v.wide())
            }
        }

    protected fun itemRow(
        on: Boolean,
        name: String,
        below: String,
        l: Level,
        usage: String?,
        buttons: List<View>,
    ) =
        v.column(
                v.row(
                    v.dot(if (on) Colors.OK else 0x8C939CB0.toInt()),
                    v.column(
                            v.row(v.label(name, 16, strong = true), spacing = 7).apply {
                                if (l != Level.GOOD) addView(r.levelIcon(l))
                            },
                            v.label(below, 12.5, Colors.MUTED),
                        )
                        .apply { layoutParams = v.fillRest() },
                    v.row(*buttons.toTypedArray()),
                    spacing = 11,
                ),
                spacing = 2,
            )
            .apply {
                setPadding(v.dp(14), v.dp(9), v.dp(6), v.dp(9))
                if (usage != null)
                    addView(v.label(usage, 13.5, Colors.MUTED).apply { setPadding(v.dp(21), 0, 0, 0) }, v.wide())
            }

    protected fun thinPools(l: List<Panels.ThinPool>) = l.map {
        r.usageRow(
            it.name,
            if (it.metadata > it.data) T.r("metadati") else Numbers.bytes(it.size),
            Numbers.pct(max(it.data, it.metadata)),
            max(it.data, it.metadata),
            it.level,
        )
    }

    companion object {
        fun of(k: String, m: MainActivity, t: TermTab, c: LinearLayout): Panel =
            (when (k) {
                    "pve" -> ProxmoxPanel(m, t, c)
                    "docker" -> DockerPanel(m, t, c)
                    else -> DisksPanel(m, t, c)
                })
                .apply { render(true) }
    }
}
