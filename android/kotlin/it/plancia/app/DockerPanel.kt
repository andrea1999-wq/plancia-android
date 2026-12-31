package it.plancia.app

import android.graphics.Typeface
import android.os.*
import android.view.*
import android.widget.*

class DockerPanel(m: MainActivity, t: TermTab, c: LinearLayout) : Panel(m, t, c) {
    private val d = PanelData(Panels.CONTAINERS, 10, read = Panels::containers).apply { load() }
    private val usage = PanelData(Panels.USAGE, 15, read = Panels::usage).apply { load() }
    private var log: PanelData<String>? = null
    private var session: Panels.Container? = null

    override fun view(): List<View> {
        log?.let { l ->
            return listOfNotNull(
                head(
                    session!!.name,
                    T.r("ultime 400 righe"),
                    l,
                    v.button(T.r("Indietro")) {
                        l.halt()
                        log = null
                        session = null
                        render(true)
                    },
                ),
                trouble(l),
                if (l.now == null) (if (l.error.isEmpty()) r.empty(T.r("Leggo…")) else null)
                else
                    r.card(
                        v.label(l.now!!.trimEnd().ifEmpty { T.r("(nessun testo)") }, 12).apply {
                            typeface = Typeface.MONOSPACE
                            setTextIsSelectable(true)
                        }
                    ),
            )
        }
        val l = d.now ?: return waiting(d)
        val groups = l.groupBy { it.project }
        return listOfNotNull(
            head(T.r("Container"), T.r("{0} attivi su {1}", l.count { it.state == "running" }, l.size), d),
            trouble(d),
        ) +
            groups.map { (p, x) ->
                group(
                    x.map(::line),
                    if (p.isNotEmpty() || groups.size > 1) p.ifEmpty { T.r("Senza progetto") } else null,
                )
            } +
            if (l.isEmpty()) listOf(r.empty(T.r("Nessun container"))) else emptyList()
    }

    private fun line(b: Panels.Container): View {
        val running = b.state == "running"
        val isFree = !isBusy(b.name)
        val u = usage.now?.get(b.name)
        fun run(what: String) = perform(b.name, Panels.onContainer(b, what)) { d.load() }
        val buttons =
            listOf(
                iconButton("list", T.r("Log di {0}", b.name)) {
                    session = b
                    log = PanelData(Panels.logs(b), 0) { it.out }.apply { load() }
                    render(true)
                }
            ) +
                if (running)
                    listOf(
                        iconButton("terminal", T.r("Terminale dentro {0}", b.name)) {
                            openInside(Panels.enter(b), T.r("Container {0}", b.name))
                        },
                        iconButton("refresh", T.r("Riavvia {0}", b.name), isFree) { run("restart") },
                        iconButton("power", T.r("Ferma {0}", b.name), isFree) { run("stop") },
                    )
                else listOf(iconButton("play", T.r("Avvia {0}", b.name), isFree) { run("start") })
        return itemRow(
            running,
            b.name,
            listOf(
                    if (isFree) b.says else T.r("in corso…"),
                    if (b.ports.isEmpty()) "" else T.r("porte {0}", b.ports),
                    b.image,
                )
                .filter { it.isNotEmpty() }
                .joinToString(" · "),
            b.level,
            if (running && u != null) "CPU ${Numbers.num(u.cpu, 1)}%   RAM ${u.mem}" else null,
            buttons,
        )
    }
}
