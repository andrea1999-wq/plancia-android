package it.plancia.app

import android.view.*
import java.util.UUID
import org.json.JSONObject

/**
 * To add or change a step-ca: address, fingerprint and which provisioner signs the certificates. It is a key of the
 * vault: `done` gets its id, null if it was deleted. `session` = the one being edited, for its VPN.
 */
class StepCaPage(
    m: MainActivity,
    private val before: JSONObject?,
    private val session: JSONObject,
    private val done: (String?) -> Unit,
) : Page(m) {
    private val a = m.archive
    private val f = JSONObject()
    /** What was typed: null = the saved one stays. It is never shown. */
    private var password: String? = null
    /** Name and kind, once the CA has answered. */
    private var list: List<Pair<String, String>>? = null
    private var busy = false
    private val form = v.column(spacing = 14)
    private val scroller = v.form(form)
    private val error = v.label("", 16, Colors.BAD).apply { visibility = View.GONE }
    private val choices = v.column(spacing = 14)
    private val action = v.button("", Widgets.Kind.FILLED) { if (list == null) ask() else save() }
    override val view: View =
        v.column(
                v.header(
                    v.iconButton("x", T.r("Indietro")) { m.close(this) },
                    v.label(T.r("Certificato da step-ca"), 20, strong = true, rows = 1).apply {
                        layoutParams = v.fillRest()
                    },
                )
            )
            .apply {
                setBackgroundColor(Colors.BACKGROUND)
                addView(scroller, v.fillRest(false))
            }

    init {
        val conf = before?.optJSONObject("stepCa")
        f.put("name", before?.name ?: "")
        for (k in listOf("url", "fingerprint", "provisioner")) f.put(k, conf?.s(k) ?: "")
        render()
    }

    private fun render() {
        form.removeAllViews()
        fun up(x: View) = form.addView(x, v.wide())
        fun textField(k: String, name: String, placeholder: String, note: String?, kind: Widgets.InputKind) =
            up(
                v.labelled(
                    name,
                    v.field(f.s(k), kind, placeholder) {
                        if (it == f.s(k)) return@field
                        f.put(k, it)
                        // Another address may have other provisioners.
                        if (k != "name" && list != null) {
                            list = null
                            action.text = T.r("Continua")
                            choices.removeAllViews()
                        }
                    },
                    note,
                )
            )
        up(error)
        textField(
            "url",
            T.r("Indirizzo della CA"),
            "https://ca.example.com:9000",
            T.r("Scrivi l'indirizzo come nella configurazione della CA, senza alias."),
            Widgets.InputKind.ADDRESS,
        )
        textField(
            "fingerprint",
            T.r("Impronta della CA radice"),
            "",
            T.r(
                "Lo dice chi gestisce la CA: step certificate fingerprint root_ca.crt. Vuota solo se l'indirizzo ha un certificato valido per i browser."
            ),
            Widgets.InputKind.ADDRESS,
        )
        choices.removeAllViews()
        list?.let { l ->
            val i = l.indexOfFirst { it.first == f.s("provisioner") }
            val names = l.map { (n, kind) -> T.r(if (kind == "JWK") "{0} (password)" else "{0} (browser)", n) }
            choices.addView(
                choice(
                    T.r("Provisioner"),
                    names,
                    i,
                    names[i],
                    T.r("Il certificato vale per l'utente della sessione, se il provisioner non decide diversamente."),
                ) {
                    f.put("provisioner", l[it].first)
                    render()
                },
                v.wide(),
            )
            if (byPassword()) choices.addView(passwordField(), v.wide())
            choices.addView(
                v.labelled(T.r("Nome"), v.field(f.name, placeholder = f.s("provisioner")) { f.put("name", it) }),
                v.wide(),
            )
        }
        up(choices)
        action.text = T.r(if (list == null) "Continua" else "Salva")
        up(action)
        if (before != null) up(v.button(T.r("Elimina"), Widgets.Kind.RED_TEXT) { remove(before.id) })
    }

    private fun byPassword() = list?.find { it.first == f.s("provisioner") }?.second == "JWK"

    private fun passwordField(): View {
        fun saved() = password == null && !before?.s("password").isNullOrEmpty()
        val note = v.label("", 13, Colors.MUTED)
        lateinit var forget: View
        fun says() {
            note.text =
                T.r(
                    if (saved()) "Già salvata. Scrivi per cambiarla."
                    else
                        "Se la scrivi, resta nell'archivio. Vuota = te la chiede una volta, finché Plancia non si blocca."
                )
            forget.visibility = if (saved()) View.VISIBLE else View.GONE
        }
        val field =
            v.field(password ?: "", Widgets.InputKind.PASSWORD, if (saved()) "••••••••" else "") {
                password = it
                says()
            }
        forget =
            v.button(T.r("Dimentica")) {
                password = ""
                field.hint = ""
                says()
            }
        says()
        return v.column(
            v.labelled(T.r("Password del provisioner (facoltativa)"), field),
            note,
            v.row(forget),
            spacing = 5,
        )
    }

    private fun says(s: String) {
        error.text = s
        error.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE
        if (s.isNotEmpty()) scroller.smoothScrollTo(0, 0)
    }

    private fun ask() {
        if (busy) return
        busy = true
        m.keyboard(false)
        says("")
        action.alpha = 0.5f
        val asked = JSONObject(f.toString())
        fun over() {
            busy = false
            action.alpha = 1f
        }
        m.work(
            {
                val ui = Prompts(m.connections, session, ServerPath(emptyMap(), null, emptyList(), a))
                m.connections.stepCa.choices(asked.s("url"), asked.s("fingerprint"), ServerPath.vpn(a, session), ui)
            },
            {
                over()
                says(it.message ?: "")
            },
        ) {
            over()
            // Changed in the meantime: this answer is for another CA.
            if (listOf("url", "fingerprint").any { k -> asked.s(k) != f.s(k) }) return@work
            list = it
            if (it.none { p -> p.first == f.s("provisioner") }) f.put("provisioner", it[0].first)
            render()
        }
    }

    private fun save() {
        val old = a.item(before?.id)
        val n =
            try {
                // Without a password to type there is none to keep.
                val typed = JSONObject(f.toString()).put("password", if (byPassword()) password else "")
                Motore.stepCa("voce", "voce" to typed, "nuova" to (old == null)) as JSONObject
            } catch (e: Exception) {
                return says(e.message ?: "")
            }
        val o = JSONObject((old ?: JSONObject().put("id", UUID.randomUUID().toString())).toString()).put("type", "key")
        for (k in n.keys()) if (n.isNull(k)) o.remove(k) else o.put(k, n.get(k))
        a.put(o) { e -> m.runOnUiThread { if (e != null) says(e) else finish(o.id) } }
    }

    private fun remove(id: String) {
        if (a.allOf("session").any { it.s("keyId") == id && it.s("auth") == "key" })
            return says(T.r("La chiave è usata da almeno una sessione"))
        a.remove(id) { e -> m.runOnUiThread { if (e != null) says(e) else finish(null) } }
    }

    private fun finish(id: String?) {
        done(id)
        m.close(this)
    }
}
