package it.plancia.app

import android.os.*
import android.view.*
import android.widget.*
import java.io.Closeable
import kotlin.math.max

/**
 * A server's status and its panels. In the background it reads nothing: it would use battery and network for a screen
 * that is off.
 */
class StatusPage(m: MainActivity, override val session: TermTab) : Page(m), SessionPage {
    private val r = Tiles(v)
    private val body = v.column(spacing = 12).apply { setPadding(v.dp(16), v.dp(10), v.dp(16), v.dp(40)) }
    private val scroller = ScrollView(m).apply { addView(body) }
    private val tabs = FrameLayout(m).apply { setPadding(v.dp(16), 0, v.dp(16), v.dp(4)) }
    private var picked = "stato"
    private var shownTabs = ""
    private var readings: List<Closeable> = emptyList()
    private var now: Stats? = null
    private var detailed: Detail? = null
    private var nothing = false
    private val history = ArrayDeque<Sample>()
    private var ram = false
    private var paused = false
    private var visible = false
    private var panel: Panel? = null
    override val view: View =
        v.column(
                v.row(
                        v.iconButton("chevron", T.r("Indietro")) { m.close(this) }.apply { scaleX = -1f },
                        v.column(
                                v.label(session.s.name, 17, strong = true, rows = 1),
                                v.label(session.s.host, 13, Colors.MUTED, rows = 1),
                            )
                            .apply { layoutParams = v.fillRest() },
                        v.iconButton("terminal", T.r("Vai al terminale")) { m.close(this) },
                        spacing = 10,
                    )
                    .apply {
                        minimumHeight = v.dp(60)
                        setPadding(v.dp(4), v.dp(8), v.dp(8), v.dp(8))
                    },
                tabs,
            )
            .apply {
                setBackgroundColor(Colors.BACKGROUND)
                addView(scroller, v.fillRest(false))
            }

    /** In the foreground and connected: that is when it reads. */
    fun inFront(on: Boolean) {
        if (on == visible) return
        visible = on
        stopReading()
        if (on) startReading()
    }

    override fun enter() = inFront(true)

    override fun onLeave() = inFront(false)

    private fun stopReading() {
        readings.forEach { it.close() }
        readings = emptyList()
        panel?.close()
        panel = null
    }

    private fun startReading() {
        if (session.state != LinkState.OPEN) return
        session.panels.let {
            if (it == null)
                m.work({ Panels.found(session.ssh!!.exec(Panels.FIND, 30)) }, {}) { l ->
                    session.panels = l
                    drawTabs()
                }
        }
        drawTabs()
        if (picked != "stato") {
            body.removeAllViews()
            panel = Panel.of(picked, m, session, body)
            return
        }
        history.clear()
        now = null
        nothing = false
        render()
        readings =
            listOf(
                StatsFollower(m, session, false) { x ->
                    if (x == null) {
                        now = null
                        nothing = true
                    } else {
                        val s = x as Stats
                        now = s
                        nothing = false
                        if (history.size >= StatsReader.KEPT) history.removeFirst()
                        history.addLast(Sample(s))
                    }
                    render()
                },
                StatsFollower(m, session, true) {
                    if (it != null) {
                        detailed = it as Detail
                        render()
                    }
                },
            )
    }

    private fun drawTabs() {
        val l = listOf("stato") + (session.panels ?: emptyList())
        val k = "$l $picked"
        if (k == shownTabs && tabs.childCount > 0) return
        shownTabs = k
        tabs.removeAllViews()
        if (l.size < 2 || session.state != LinkState.OPEN) return
        tabs.addView(
            r.group(
                l.map {
                    when (it) {
                        "stato" -> T.r("Stato")
                        "pve" -> "Proxmox"
                        "docker" -> T.r("Container")
                        else -> T.r("Dischi")
                    }
                },
                l.indexOf(picked),
            ) {
                picked = l[it]
                stopReading()
                scroller.scrollTo(0, 0)
                startReading()
            }
        )
    }

    private var before: LinkState? = null

    override fun refresh() {
        if (session.state == before) return
        before = session.state
        stopReading()
        if (session.state == LinkState.OPEN) {
            if (visible) startReading()
            return
        }
        tabs.removeAllViews()
        body.removeAllViews()
        body.addView(
            r.empty(
                if (session.state == LinkState.OPENING) T.r("Collegamento…")
                else session.reason.ifEmpty { T.r("Disconnesso") }
            ),
            v.wide(),
        )
        body.addView(
            v.button(T.r("Vai al terminale")) { m.close(this) },
            LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL },
        )
    }

    private fun render() {
        // While a chart is being touched it isn't redrawn: the value under the finger would run away.
        if (picked != "stato" || paused) return
        body.removeAllViews()
        fun add(x: View) = body.addView(x, v.wide())
        val s =
            now
                ?: return add(
                    r.empty(if (nothing) T.r("Questo server non fornisce dati") else T.r("Leggo lo stato del server…"))
                )
        val d = detailed
        val h = history.toList()
        add(
            v.column(
                    v.label(s.host.ifEmpty { session.s.name }, 19, strong = true),
                    v.label(
                        listOf(s.os, s.kernel, T.r("acceso da {0}", Numbers.duration(s.uptime)))
                            .filter { it.isNotEmpty() }
                            .joinToString(" · "),
                        13.5,
                        Colors.MUTED,
                    ),
                    spacing = 4,
                )
                .apply {
                    if (d?.rebootNeeded == true)
                        addView(r.note(T.r("Riavvio richiesto dagli aggiornamenti"), Level.WARN), v.wide())
                    if (!d?.failedUnits.isNullOrEmpty())
                        addView(
                            r.note(
                                T.r(
                                    "Servizi fermi per errore: {0}",
                                    d!!.failedUnits.take(3).joinToString(", ") +
                                        if (d.failedUnits.size > 3) "…" else "",
                                ),
                                Level.WARN,
                            ),
                            v.wide(),
                        )
                }
        )
        fun chart(
            name: String,
            value: String,
            below: String,
            l: Level,
            data: List<Double>?,
            max: Double?,
            says: (Double) -> String,
        ): View {
            val t = v.label(value, 21, strong = true)
            val n = v.label(below.ifEmpty { " " }, 12.5, Colors.MUTED, rows = 1)
            val g = data?.let {
                Chart(
                    v,
                    it,
                    max,
                    says,
                    name,
                    { i ->
                        paused = i != null
                        if (i == null) {
                            t.text = value
                            n.text = below.ifEmpty { " " }
                        } else {
                            t.text = says(it[i])
                            val s2 = (it.size - 1 - i) * StatsReader.STEP
                            n.text =
                                if (s2 == 0) T.r("adesso")
                                else
                                    T.r(
                                        "{0} fa",
                                        if (s2 < 60) "$s2 s"
                                        else "${s2 / 60} min" + if (s2 % 60 > 0) " ${s2 % 60} s" else "",
                                    )
                        }
                    },
                    null,
                )
            }
            return r.card(r.head(name, l), t, n).apply {
                if (g != null) addView(g, v.wide().apply { topMargin = v.dp(8) })
            }
        }
        val heats = heatSensors(s)
        val processorHeat = heats.find { it.c == s.degrees }
        val g = Grid(v, 158, 10)
        val pm = s.mem.share
        g.addView(
            chart(
                T.r("Processore"),
                Numbers.pct(s.cpu),
                s.model,
                Numbers.cpu(s.cpu),
                h.map { it.cpu },
                100.0,
                Numbers::pct,
            )
        )
        g.addView(
            chart(
                T.r("Memoria"),
                Numbers.pct(pm),
                T.r("{0} di {1}", Numbers.bytes(s.mem.used), Numbers.bytes(s.mem.total)) +
                    if (s.swap.total > 0) " · swap ${Numbers.bytes(s.swap.used)}" else "",
                Numbers.mem(pm),
                h.map { it.mem },
                100.0,
                Numbers::pct,
            )
        )
        if (s.degrees != null)
            g.addView(
                chart(
                    T.r("Temperatura"),
                    Numbers.degrees(s.degrees),
                    processorHeat?.let { c -> heatName(c).toList().filter { it.isNotEmpty() }.joinToString(" · ") }
                        ?: "",
                    Numbers.heat(s.degrees, processorHeat?.name ?: ""),
                    h.map { it.degrees },
                    100.0,
                    Numbers::degrees,
                )
            )
        else
            g.addView(
                chart(
                    T.r("Temperatura"),
                    "–",
                    if (s.virt.isNotEmpty() && s.virt != "none")
                        T.r("È una macchina virtuale: guarda quella del server fisico")
                    else T.r("Il server non ha sensori leggibili"),
                    Level.GOOD,
                    null,
                    null,
                    Numbers::degrees,
                )
            )
        s.load?.let { c ->
            fun x(i: Int) = Numbers.num(c.getOrElse(i) { 0.0 }, 2)
            g.addView(
                chart(
                    T.r("Carico"),
                    x(0),
                    T.r("{0} in 5 min · {1} in 15 min · {2} core", x(1), x(2), s.cores.size),
                    Level.GOOD,
                    h.map { it.load },
                    max(max(1.0, s.cores.size.toDouble()), h.maxOfOrNull { it.load } ?: 0.0),
                ) {
                    Numbers.num(it, 2)
                }
            )
        }
        g.addView(
            chart(
                T.r("Rete in arrivo"),
                Numbers.rate(s.network.down),
                s.network.name,
                Level.GOOD,
                h.map { it.down },
                null,
                Numbers::rate,
            )
        )
        g.addView(
            chart(
                T.r("Rete in uscita"),
                Numbers.rate(s.network.up),
                s.network.name,
                Level.GOOD,
                h.map { it.up },
                null,
                Numbers::rate,
            )
        )
        g.addView(
            chart(
                T.r("Lettura dai dischi"),
                Numbers.rate(s.readRate),
                "",
                Level.GOOD,
                h.map { it.readRate },
                null,
                Numbers::rate,
            )
        )
        g.addView(
            chart(
                T.r("Scrittura sui dischi"),
                Numbers.rate(s.writeRate),
                "",
                Level.GOOD,
                h.map { it.writeRate },
                null,
                Numbers::rate,
            )
        )
        add(g)
        add(v.label(T.r("I grafici mostrano gli ultimi 6 minuti."), 13.5, Colors.MUTED))
        add(
            r.card(
                r.head(T.r("Dischi")),
                *s.disks
                    .map {
                        r.usageRow(
                            it.where,
                            it.kind,
                            "${Numbers.bytes(it.usage.used)} / ${Numbers.bytes(it.usage.total)}",
                            it.usage.share,
                            Numbers.disk(it.usage.share),
                        )
                    }
                    .toTypedArray(),
                if (s.disks.isEmpty()) v.label(T.r("Nessun disco leggibile"), 14, Colors.MUTED) else null,
            )
        )
        if (heats.isNotEmpty())
            add(
                r.card(
                    r.head(T.r("Temperature")),
                    *heats
                        .take(12)
                        .map { c ->
                            val (n, x) = heatName(c)
                            r.usageRow(n, x, Numbers.degrees(c.c), c.c, Numbers.heat(c.c, c.name))
                        }
                        .toTypedArray(),
                )
            )
        if (s.cores.isNotEmpty())
            add(
                r.card(
                    r.head(T.r("Core del processore"), note = "${s.cores.size}"),
                    Grid(v, 52, 8).apply {
                        s.cores.forEachIndexed { i, x ->
                            addView(
                                FrameLayout(m).apply {
                                    setPadding(0, v.dp(4), 0, v.dp(4))
                                    addView(Gauge(v, x, Numbers.cpu(x), T.r("Core {0}", i)))
                                }
                            )
                        }
                    },
                )
            )
        for (x in s.gpu) add(
            r.card(
                r.head(x.name),
                r.usageRow("GPU", "", "${Numbers.pct(x.usage)} · ${Numbers.degrees(x.c)}", x.usage, Numbers.heat(x.c)),
                r.usageRow(
                    T.r("Memoria"),
                    "",
                    "${Numbers.bytes(x.mem.used)} / ${Numbers.bytes(x.mem.total)}",
                    x.mem.share,
                    Numbers.mem(x.mem.share),
                ),
            )
        )
        val p = if (ram) d?.biggest ?: s.biggest else d?.top ?: s.top
        add(
            r.card(
                v.row(
                    r.head(T.r("Processi"), note = d?.let { Numbers.num(it.processCount.toDouble()) } ?: "").apply {
                        layoutParams = v.fillRest()
                    },
                    r.group(listOf("CPU", "RAM"), if (ram) 1 else 0, false) {
                        ram = it == 1
                        render()
                    },
                ),
                if (p.isEmpty()) v.label(T.r("Leggo i processi…"), 14, Colors.MUTED)
                else
                    r.table(
                        listOf(T.r("Nome"), "PID", "CPU", "RAM"),
                        p.map {
                            listOf(it.name, it.pid.toString(), Numbers.num(it.cpu, 1) + "%", Numbers.bytes(it.mem))
                        },
                    ),
            )
        )
        if (s.networks.size > 1)
            add(
                r.card(
                    r.head(T.r("Schede di rete")),
                    r.table(
                        listOf(T.r("Nome"), "↓", "↑"),
                        s.networks.take(12).map { listOf(it.name, Numbers.rate(it.down), Numbers.rate(it.up)) },
                    ),
                )
            )
    }

    /**
     * The single cores matter only if the reading of the whole processor is missing; for an NVMe the overall value
     * counts, not the inner sensors.
     */
    private fun heatSensors(s: Stats): List<Stats.HeatSensor> {
        val hasPackage = s.heat.any { Regex("^(Package|Tctl|Tdie)").containsMatchIn(it.label) }
        return s.heat
            .filter {
                !(hasPackage && Regex("^Core \\d+$").matches(it.label)) &&
                    !(it.name == "nvme" && it.label.startsWith("Sensor"))
            }
            .sortedByDescending { it.c }
    }

    private fun heatName(t: Stats.HeatSensor): Pair<String, String> {
        val k =
            when {
                t.name in listOf("coretemp", "k10temp", "zenpower", "x86_pkg_temp", "cpu_thermal") -> "CPU"
                t.name == "nvme" -> "NVMe"
                t.name == "drivetemp" -> T.r("Disco")
                t.name == "acpitz" -> T.r("Scheda madre")
                t.name in listOf("amdgpu", "nouveau", "i915") -> "GPU"
                t.name.startsWith("pch") -> "Chipset"
                Regex("wifi|wlan").containsMatchIn(t.name) -> "Wi-Fi"
                else -> t.name
            }
        val core = Regex("^Core (\\d+)$").find(t.label)
        val isPackage = t.label.startsWith("Package")
        return (if (core != null) T.r("Core {0}", core.groupValues[1]) else if (isPackage) "CPU" else k) to
            if (core != null || isPackage) ""
            else
                listOf(t.model, if (t.label == "Composite") "" else t.label)
                    .filter { it.isNotEmpty() }
                    .joinToString(" · ")
    }
}
