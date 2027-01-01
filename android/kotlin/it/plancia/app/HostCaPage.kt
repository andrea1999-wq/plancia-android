package it.plancia.app

import android.view.*
import java.util.UUID
import org.json.JSONObject

/** The CAs that vouch for servers. */
class HostCaPage(m: MainActivity) : Page(m) {
    private val body = v.column(spacing = 14)
    override val view: View =
        v.column(
                v.header(
                    v.iconButton("chevron", T.r("Indietro")) { m.close(this) }.apply { scaleX = -1f },
                    v.label(T.r("CA dei server"), 20, strong = true, rows = 1).apply { layoutParams = v.fillRest() },
                    v.button(T.r("Aggiungi CA")) { m.go(HostCaEditPage(m, null)) },
                )
            )
            .apply {
                setBackgroundColor(Colors.BACKGROUND)
                addView(v.form(body), v.fillRest(false))
            }

    override fun refresh() {
        body.removeAllViews()
        val all = m.archive.allOf("hostca").sortedWith(compareBy(NaturalOrder) { it.name })
        val groups = groups(m.archive)
        if (all.isEmpty()) body.addView(v.label(T.r(NONE), 16, Colors.MUTED), v.wide())
        for (c in all) {
            val group = c.s("folder")
            val row =
                v.column(
                        v.label(c.name, 16, strong = true),
                        v.label("${shown(group)} · ${c.s("hosts")}", 13, Colors.MUTED),
                    )
                    .apply {
                        background = v.ripple(null, 11)
                        contentDescription = T.r("Modifica {0}", c.name)
                        setOnClickListener { m.go(HostCaEditPage(m, c)) }
                    }
            if (group.isNotEmpty() && group !in groups)
                row.addView(v.label(T.r("Questo gruppo non esiste più: la CA non conta"), 13, Colors.BAD))
            body.addView(row, v.wide())
        }
    }

    companion object {
        const val NONE = "Nessuna CA salvata: Plancia chiede conferma per ogni server"

        fun shown(group: String) = if (group.isEmpty()) T.r("Tutti i gruppi") else group.replace("/", " / ")

        /** All the groups, those above others too. */
        fun groups(a: Archive) =
            (a.allOf("gruppo").map { it.s("path") } + a.allOf("session").map { it.s("folder") })
                .flatMap { p ->
                    val x = p.split('/').filter { it.isNotEmpty() }
                    x.indices.map { x.take(it + 1).joinToString("/") }
                }
                .toSortedSet(NaturalOrder)
                .toList()
    }
}

class HostCaEditPage(m: MainActivity, before: JSONObject?) : Page(m) {
    private val a = m.archive
    private val f = JSONObject()
    private val form = v.column(spacing = 14)
    private val error = v.label("", 16, Colors.BAD).apply { visibility = View.GONE }
    private val scroller = v.form(form)
    override val view: View =
        v.column(
                v.header(
                    v.iconButton("x", T.r("Indietro")) { m.close(this) },
                    v.label(
                            if (before == null) T.r("Aggiungi CA") else T.r("Modifica {0}", before.name),
                            20,
                            strong = true,
                            rows = 1,
                        )
                        .apply { layoutParams = v.fillRest() },
                    v.button(T.r("Salva"), Widgets.Kind.FILLED) { save(before) },
                )
            )
            .apply {
                setBackgroundColor(Colors.BACKGROUND)
                addView(scroller, v.fillRest(false))
            }

    init {
        for (k in listOf("name", "publicKey", "hosts", "folder")) f.put(k, before?.s(k) ?: "")
        fun up(x: View) = form.addView(x, v.wide())
        fun textField(k: String, name: String, placeholder: String = "", note: String? = null) =
            up(v.labelled(name, v.field(f.s(k), placeholder = placeholder) { f.put(k, it) }, note))
        up(error)
        textField("name", T.r("Nome"))
        textField("publicKey", T.r("Chiave pubblica della CA"), "ssh-ed25519 AAAA…")
        textField(
            "hosts",
            T.r("Per quali server"),
            "*.example.com, 10.0.0.*",
            T.r(
                "Separati da virgola, per esempio *.example.com. Chi ha questa CA può garantire per tutti questi server: scrivi solo i suoi."
            ),
        )
        // Its own group may be gone: it has to stay visible that the CA is not for all of them.
        val groups = (listOf("") + HostCaPage.groups(a) + f.s("folder")).distinct()
        val place = v.column()
        fun group() {
            place.removeAllViews()
            place.addView(
                choice(
                    T.r("Gruppo"),
                    groups.map(HostCaPage::shown),
                    groups.indexOf(f.s("folder")),
                    HostCaPage.shown(f.s("folder")),
                    T.r(
                        "Scegli un gruppo se altri clienti usano gli stessi indirizzi. Li distingue solo se ogni cliente ha la sua CA."
                    ),
                ) {
                    f.put("folder", groups[it])
                    group()
                },
                v.wide(),
            )
        }
        group()
        up(place)
        if (before != null)
            up(
                v.button(T.r("Elimina"), Widgets.Kind.RED_TEXT) {
                    a.remove(before.id) { e -> if (e != null) m.runOnUiThread { m.tell(e) } }
                    m.close(this)
                }
            )
    }

    private fun showError(s: String) {
        error.text = s
        error.visibility = View.VISIBLE
        scroller.smoothScrollTo(0, 0)
    }

    private fun save(before: JSONObject?) {
        val (ca, question) =
            try {
                Motore.hostCa(f)
            } catch (e: Exception) {
                return showError(e.message ?: "")
            }
        error.visibility = View.GONE
        m.keyboard(false)
        m.confirm(T.r("Fidarti di questa CA?"), question, T.r("Mi fido")) {
            val o =
                JSONObject((a.item(before?.id) ?: JSONObject().put("id", UUID.randomUUID().toString())).toString())
                    .put("type", "hostca")
            for (k in ca.keys()) o.put(k, ca.get(k))
            if (o.s("folder").isEmpty()) o.remove("folder")
            a.put(o) { e -> m.runOnUiThread { if (e != null) showError(e) else m.close(this) } }
        }
    }
}
