package it.plancia.app

import android.os.*
import android.view.*
import android.widget.*

class ProxmoxPanel(m: MainActivity, t: TermTab, c: LinearLayout) : Panel(m, t, c) {
    private val d = PanelData(Panels.MACHINES, 10, read = Panels::machines).apply { load() }
    private var openMachine: Int? = null
    private var snapshots: PanelData<List<Panels.Snapshot>>? = null
    private var name = ""
    private var reason = ""
    private var query = ""

    private fun open(g: Panels.Machine) {
        snapshots?.halt()
        if (openMachine == g.num) {
            openMachine = null
            snapshots = null
        } else {
            openMachine = g.num
            name = Panels.snapshotName()
            reason = ""
            snapshots = PanelData(Panels.readSnapshots(g), 0, read = Panels::snapshots).apply { load() }
        }
        render(true)
    }

    private fun reload() {
        d.load()
        snapshots?.load()
    }

    override fun view(): List<View> {
        val x = d.now ?: return waiting(d)
        val l = x.machines
        val nodes = l.map { it.node }.distinct().size
        val q = query.trim().lowercase()
        val visible = l.filter {
            q.isEmpty() || q in "${it.num} ${it.name} ${it.tags.joinToString(" ")} ${it.node}".lowercase()
        }
        val search =
            if (l.size > 8)
                v.field(query, placeholder = T.r("Filtra")) { query = it }
                    .apply {
                        minHeight = v.dp(44)
                        v.onImeAction(this) {
                            clearFocus()
                            m.keyboard(false)
                            render(true)
                        }
                    }
            else null
        return listOfNotNull(
            head(x.host.ifEmpty { "Proxmox" }, T.r("{0} accese su {1}", l.count { it.state == "running" }, l.size), d),
            search,
            trouble(d),
            if (x.thinPools.any { it.level != Level.GOOD })
                r.card(
                    v.label(
                        T.r(
                            "Lo spazio dei dischi virtuali sta finendo. Se finisce si fermano tutte le macchine, e ogni snapshot ne usa ancora."
                        ),
                        14,
                    ),
                    *thinPools(x.thinPools).toTypedArray(),
                    border = 0x8CF0C674.toInt(),
                )
            else null,
            if (visible.isEmpty())
                r.empty(if (l.isEmpty()) T.r("Nessuna macchina virtuale") else T.r("Nessun risultato"))
            else group(visible.map { line(it, x, nodes) }),
        )
    }

    private fun line(g: Panels.Machine, x: Panels.Proxmox, nodes: Int): View {
        val running = g.state == "running"
        val k = "${g.num}"
        val isFree = !isBusy(k) && g.lockedBy.isEmpty()
        fun run(what: String) = perform(k, Panels.power(g, what)) { reload() }
        val below =
            listOfNotNull(
                    if (g.lxc) "CT ${g.num}" else "VM ${g.num}",
                    if (nodes > 1) g.node else null,
                    if (g.model) T.r("modello") else null,
                    if (isBusy(k)) T.r("in corso…")
                    else if (g.lockedBy.isNotEmpty()) T.r("occupata ({0})", g.lockedBy)
                    else if (running) T.r("accesa da {0}", Numbers.duration(g.uptime.toDouble()))
                    else if (g.state == "stopped") T.r("spenta") else g.state,
                )
                .joinToString(" · ")
        val buttons =
            if (g.model) emptyList()
            else
                listOfNotNull(
                    if (running && g.lxc && g.node == x.host)
                        iconButton("terminal", T.r("Terminale dentro {0}", g.name)) {
                            openInside(Panels.enter(g), g.title)
                        }
                    else null
                ) +
                    (if (running)
                        listOf(
                            iconButton("refresh", T.r("Riavvia {0}", g.name), isFree) { run("reboot") },
                            iconButton("power", T.r("Spegni {0}", g.name), isFree) { run("shutdown") },
                        )
                    else listOf(iconButton("play", T.r("Accendi {0}", g.name), isFree) { run("start") })) +
                    iconButton("camera", T.r("Snapshot di {0}", g.name), picked = openMachine == g.num) { open(g) }
        val f =
            itemRow(
                running,
                g.name,
                below,
                if (running) maxOf(Numbers.cpu(g.cpu), Numbers.mem(g.mem.share)) else Level.GOOD,
                if (running)
                    "CPU ${Numbers.pct(g.cpu)}   RAM ${Numbers.bytes(g.mem.used)} / ${Numbers.bytes(g.mem.total)}"
                else null,
                buttons,
            )
        if (openMachine == g.num) f.addView(snapshots(g, x, isFree, if (running) ({ run("stop") }) else null), v.wide())
        return f
    }

    private fun snapshots(g: Panels.Machine, x: Panels.Proxmox, isFree: Boolean, onTap: (() -> Unit)?): View {
        val d = snapshots!!
        val c = v.column(spacing = 9).apply { setPadding(0, v.dp(6), v.dp(8), v.dp(6)) }
        fun add(w: View) = c.addView(w, v.wide())
        val k = "${g.num}"
        val createButton =
            v.button(if (isFree) T.r("Crea snapshot") else T.r("Un momento…"), Widgets.Kind.FILLED) {
                m.keyboard(false)
                perform(k, Panels.takeSnapshot(g, name, reason.trim())) { ok ->
                    if (ok) {
                        name = Panels.snapshotName()
                        reason = ""
                    }
                    reload()
                }
            }
        val badName =
            v.label(T.r("Il nome comincia con una lettera e può avere lettere, numeri, - e _"), 14, Colors.BAD)
        fun refreshButton() {
            val b = Panels.isValidName(name)
            v.setEnabled(createButton, isFree && b)
            badName.visibility = if (b) View.GONE else View.VISIBLE
        }
        add(
            v.field(name, fill = Colors.BACKGROUND) {
                    name = it
                    refreshButton()
                }
                .apply { contentDescription = T.r("Nome dello snapshot") }
        )
        add(
            v.field(reason, placeholder = T.r("Perché lo fai (facoltativo)"), fill = Colors.BACKGROUND) {
                reason = it.take(200)
            }
        )
        add(createButton)
        add(badName)
        refreshButton()
        if (x.thinPools.any { it.level != Level.GOOD })
            add(
                r.note(
                    T.r("Lo spazio è quasi finito: prima di crearne altri elimina gli snapshot che non servono."),
                    Level.WARN,
                )
            )
        trouble(d)?.let { add(it) }
        val l = d.now
        if (l == null) {
            if (d.error.isEmpty()) add(v.label(T.r("Leggo…"), 14, Colors.MUTED))
        } else if (l.isEmpty()) add(v.label(T.r("Nessuno snapshot"), 14, Colors.MUTED))
        l?.forEach { s ->
            add(v.divider())
            add(
                v.row(
                    v.column(
                            v.label(s.name, 16, strong = true),
                            v.label(
                                listOfNotNull(
                                        Numbers.whenText(s.time),
                                        s.text,
                                        if (s.ram) T.r("con la memoria") else null,
                                    )
                                    .filter { it.isNotEmpty() }
                                    .joinToString(" · "),
                                12.5,
                                Colors.MUTED,
                            ),
                        )
                        .apply { layoutParams = v.fillRest() },
                    v.button(T.r("Torna qui")) { perform(k, Panels.rollBack(g, s)) { reload() } }
                        .apply { v.setEnabled(this, isFree) },
                    iconButton("trash", T.r("Elimina {0}", s.name), isFree) {
                        perform(k, Panels.deleteSnapshot(g, s)) { reload() }
                    },
                    spacing = 8,
                )
            )
        }
        if (onTap != null)
            add(
                v.label(T.r("Non si spegne? Spegni di colpo"), 15, Colors.BAD).apply {
                    minHeight = v.dp(44)
                    gravity = Gravity.CENTER_VERTICAL
                    if (isFree) setOnClickListener { onTap() } else alpha = .4f
                }
            )
        return c
    }
}

/**
 * A Proxmox snapshot before a command that changes something. The machine is suggested only when the name in the prompt
 * is exactly its own: when in doubt the user chooses.
 */
class SnapshotFirst(private val m: MainActivity, private val t: TermTab, private val onDone: () -> Unit) :
    LinearLayout(m) {
    private val v = m.v

    private class Found(
        val from: TermTab,
        val g: Panels.Machine,
        val thinPools: List<Panels.ThinPool>,
        val host: String,
    )

    init {
        orientation = VERTICAL
        showDividers = SHOW_DIVIDER_MIDDLE
        dividerDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(0)
                setSize(1, v.dp(8))
            }
        begin(false)
    }

    private fun begin(search: Boolean) {
        removeAllViews()
        addView(
            v.label(
                    if (search) T.r("Cerco la macchina su Proxmox…") else T.r("Fai prima uno snapshot"),
                    16,
                    Colors.ACCENT,
                )
                .apply {
                    minHeight = v.dp(44)
                    gravity = Gravity.CENTER_VERTICAL
                    compoundDrawablePadding = v.dp(8)
                    setCompoundDrawablesWithIntrinsicBounds(v.icon("camera", 16, Colors.ACCENT), null, null, null)
                    if (!search) setOnClickListener { search() }
                },
            v.wide(),
        )
    }

    private fun search() {
        begin(true)
        val here = Regex("@([\\w-]+)").find(t.currentLine())?.groupValues?.get(1)?.lowercase()
        val tabs = m.openSessions.filterIsInstance<TermTab>().filter { it.state == LinkState.OPEN && it.isWholeServer }
        m.work({
            val seen = HashSet<String>()
            tabs
                .flatMap { s ->
                    runCatching {
                            val x = s.ssh!!
                            val p = s.panels ?: Panels.found(x.exec(Panels.FIND, 30)).also { s.panels = it }
                            if ("pve" !in p) emptyList()
                            else {
                                val o = x.exec(Panels.MACHINES, 30)
                                val r = Panels.machines(o)
                                r.machines
                                    .filter { !it.model }
                                    .map { Found(s, it, if (it.node == r.host) r.thinPools else emptyList(), r.host) }
                            }
                        }
                        .getOrDefault(emptyList())
                }
                .filter { seen.add("${it.from.s.id}/${it.g.node}/${it.g.lxc}/${it.g.num}/${it.g.name}") }
        }) { l ->
            val u = l.indices.filter { here != null && l[it].g.name.lowercase().substringBefore('.') == here }
            show(l, if (u.size == 1) u[0] else -1, here, false)
        }
    }

    private fun note(s: String, c: Int = Colors.WARN) = addView(v.label(s, 13.5, c), v.wide())

    private fun show(l: List<Found>, i: Int, here: String?, doing: Boolean) {
        removeAllViews()
        if (l.isEmpty())
            return note(T.r("Nessun Proxmox collegato: apri prima la sessione del nodo che ospita questo server."))
        val f = l.getOrNull(i)
        // The choice is in here and not in another sheet: this is already a sheet.
        addView(
            Spinner(m).apply {
                background = v.rounded(Colors.BACKGROUND, 13, Colors.LINE)
                minimumHeight = v.dp(48)
                contentDescription = T.r("Macchina")
                isEnabled = !doing
                adapter =
                    ArrayAdapter(
                        m,
                        android.R.layout.simple_spinner_dropdown_item,
                        listOf(T.r("Scegli la macchina…")) + l.map { "${it.g.title} · ${it.from.name}" },
                    )
                setSelection(i + 1)
                onItemSelectedListener =
                    object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(a: AdapterView<*>?, w: View?, n: Int, id: Long) {
                            if (n - 1 != i) show(l, n - 1, here, false)
                        }

                        override fun onNothingSelected(a: AdapterView<*>?) {}
                    }
            },
            v.wide(),
        )
        addView(
            v.button(if (doing) T.r("Un momento…") else T.r("Crea snapshot")) {
                    show(l, i, here, true)
                    val name = Panels.snapshotName()
                    val a = Panels.takeSnapshot(f!!.g, name, T.r("Prima di un comando dato da Plancia"))
                    m.work(
                        {
                            val e = Panels.failure(f.from.ssh!!.exec(a.script, a.seconds))
                            if (e.isNotEmpty()) throw Exception(e)
                            // It isn't enough for the job to say "OK": the snapshot must really appear in the machine's
                            // list.
                            if (
                                Panels.snapshots(f.from.ssh!!.exec(Panels.readSnapshots(f.g), 60)).none {
                                    it.name == name
                                }
                            )
                                throw Exception(
                                    T.r("Proxmox dice di aver creato lo snapshot {0}, ma nell'elenco non c'è", name)
                                )
                        },
                        {
                            m.tell(it.message ?: "")
                            show(l, i, here, false)
                        },
                    ) { // The server that receives the command can't guarantee by itself that it has a restore point:
                        // the tick stays with the user.
                        if (f.from.s.id == t.s.id) {
                            m.tell(
                                T.r(
                                    "Lo snapshot lo conferma lo stesso server su cui parte il comando: controllalo tu e metti la spunta a mano"
                                )
                            )
                            begin(false)
                        } else {
                            m.tell(T.r("Snapshot {0} di {1} creato", name, f.g.title))
                            onDone()
                        }
                    }
                }
                .apply { v.setEnabled(this, f != null && !doing) },
            v.wide(),
        )
        if (l.any { it.from === t && it.host.lowercase() == here })
            note(
                T.r(
                    "Questo comando parte sul Proxmox stesso: lo snapshot protegge solo la macchina che scegli, non il nodo."
                ),
                Colors.BAD,
            )
        if (f?.thinPools?.any { it.level != Level.GOOD } == true)
            note(T.r("Lo spazio dei dischi virtuali è quasi finito e lo snapshot ne usa ancora."), Colors.BAD)
    }
}
