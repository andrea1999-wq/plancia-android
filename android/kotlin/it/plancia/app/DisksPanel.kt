package it.plancia.app

import android.os.*
import android.view.*
import android.widget.*

class DisksPanel(m: MainActivity, t: TermTab, c: LinearLayout) : Panel(m, t, c) {
    private val d = PanelData(Panels.DISKS, 0, 120, Panels::disks).apply { load() }

    private fun age(h: Long) =
        if (h >= 8766) T.r("{0} anni di lavoro", Numbers.num(h / 8766.0, 1))
        else T.r("{0} giorni di lavoro", Numbers.num(h / 24.0))

    private fun worst(l: List<Panels.Remark>) = l.maxOfOrNull { it.level } ?: Level.GOOD

    private fun stateLabel(s: String, bad: Boolean) = v.label(s, 16, if (bad) Colors.BAD else Colors.TEXT, true)

    private fun small(s: String) = v.label(s, 12.5, Colors.MUTED)

    private fun notes(l: List<Panels.Remark>) = l.map { r.note(it.text, it.level) }.toTypedArray()

    override fun view(): List<View> {
        val h = d.now ?: return waiting(d)
        val nothing = h.disks.isEmpty() && h.raid.isEmpty() && h.pools.isEmpty() && h.thinPools.isEmpty()
        val says =
            if (h.noRoot)
                T.r(
                    "Per leggere la salute dei dischi servono i permessi di amministratore: collegati come root, o permetti a questo utente sudo senza password"
                )
            else if (h.noSmart) T.r("Per leggere la salute dei dischi installa smartmontools sul server.") else ""
        return listOfNotNull(
            head(T.r("Salute dei dischi"), "", d),
            trouble(d),
            if (says.isEmpty()) null else r.note(says),
            if (nothing && says.isEmpty()) r.empty(T.r("Nessun disco leggibile")) else null,
        ) +
            h.disks.map { x ->
                r.card(
                    r.head(x.model.ifEmpty { x.dev }, worst(x.notes)),
                    small(
                        listOf(
                                x.dev,
                                x.kind,
                                if (x.size > 0) Numbers.bytes(x.size) else "",
                                x.hours?.let(::age) ?: "",
                            )
                            .filter { it.isNotEmpty() }
                            .joinToString(" · ")
                    ),
                    stateLabel(
                        if (x.asleep) T.r("Fermo: non lo sveglio per leggerlo")
                        else if (x.good == false) T.r("In guasto")
                        else if (worst(x.notes) != Level.GOOD) T.r("Da controllare")
                        else if (x.good == true) T.r("In salute") else T.r("Non dichiara il suo stato"),
                        x.good == false,
                    ),
                    x.degrees?.let {
                        r.usageRow(
                            T.r("Temperatura"),
                            "",
                            Numbers.degrees(it),
                            it,
                            Numbers.heat(it, if (x.kind == "NVMe") "nvme" else "drivetemp"),
                        )
                    },
                    x.wear?.let {
                        r.usageRow(T.r("Vita consumata"), "", Numbers.pct(it), it, Numbers.level(it, 90, 100))
                    },
                    *notes(x.notes),
                )
            } +
            h.raid.map { x ->
                r.card(
                    r.head("RAID ${x.name}", if (x.bad) Level.BAD else Level.GOOD),
                    small(listOf(x.kind, x.state).filter { it.isNotEmpty() }.joinToString(" · ")),
                    stateLabel(
                        if (x.bad) T.r("Manca un disco: sostituiscilo prima che se ne rompa un altro")
                        else T.r("Tutti i dischi al loro posto"),
                        x.bad,
                    ),
                    if (x.work.isEmpty()) null else r.note(x.work),
                )
            } +
            h.pools.map { x ->
                r.card(
                    r.head("ZFS ${x.name}", worst(x.notes)),
                    r.usageRow(
                        x.health,
                        "",
                        "${Numbers.bytes(x.usage.used)} / ${Numbers.bytes(x.usage.total)}",
                        x.usage.share,
                        Numbers.disk(x.usage.share),
                    ),
                    *notes(x.notes),
                    if (x.round.isEmpty()) null else small(x.round),
                )
            } +
            if (h.thinPools.isEmpty()) emptyList()
            else
                listOf(
                    r.card(
                        r.head(T.r("Volumi sottili")),
                        *thinPools(h.thinPools).toTypedArray(),
                        if (h.thinPools.any { it.level != Level.GOOD })
                            r.note(
                                T.r("Se questo spazio finisce si fermano tutte le macchine che lo usano."),
                                Level.WARN,
                            )
                        else null,
                    )
                )
    }
}
