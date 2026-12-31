package it.plancia.app

import android.content.Intent
import android.net.Uri
import android.view.*
import android.widget.*
import java.util.UUID
import org.json.JSONObject

/** A session that is new or to be changed. What isn't shown here stays as it was. */
class EditPage(m: MainActivity, before: JSONObject?) : Page(m) {
    private val a = m.archive
    private val isNew = before == null
    private val f =
        if (before != null) JSONObject(before.toString())
        else
            JSONObject()
                .put("id", UUID.randomUUID().toString())
                .put("type", "session")
                .put("updatedAt", 0)
                .put("kind", "ssh")
                .put("name", "")
                .put("folder", "")
                .put("host", "")
                .put("port", 22)
                .put("user", "")
                .put("auth", "password")
    private var port = f.s("port")
    private var password: String? = null
    private var more = stepCa() != null
    private val form = v.column(spacing = 14)
    private val scroller = v.form(form)
    private val error = v.label("", 16, Colors.BAD).apply { visibility = View.GONE }
    override val view: View =
        v.column(
                v.header(
                    v.iconButton("x", T.r("Indietro")) { m.close(this) },
                    v.label(if (isNew) T.r("Nuova sessione") else T.r("Modifica"), 20, strong = true, rows = 1).apply {
                        layoutParams = v.fillRest()
                    },
                    v.button(T.r("Salva"), Widgets.Kind.FILLED) { save() },
                )
            )
            .apply {
                setBackgroundColor(Colors.BACKGROUND)
                addView(scroller, v.fillRest(false))
            }

    init {
        render()
    }

    private fun put(k: String, x: Any?) {
        if (x == null || x == "") f.remove(k) else f.put(k, x)
    }

    private fun textField(
        k: String,
        name: String,
        placeholder: String = "",
        kind: Widgets.InputKind = Widgets.InputKind.TEXT,
        note: String? = null,
    ) = v.labelled(name, v.field(f.s(k), kind, placeholder) { f.put(k, it) }, note)

    private fun choice(
        name: String,
        items: List<Pair<String, String>>,
        now: String,
        note: String? = null,
        change: (String) -> Unit,
    ): LinearLayout {
        val i = items.indexOfFirst { it.first == now }
        return v.labelled(
            name,
            v.label(items.getOrNull(i)?.second ?: items[0].second, 16, rows = 1).apply {
                minHeight = v.dp(48)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(v.dp(14), 0, v.dp(14), 0)
                background = v.ripple(v.rounded(Colors.CARD, 13, Colors.LINE), 13)
                setCompoundDrawablesWithIntrinsicBounds(null, null, v.icon("apre", 16), null)
                setOnClickListener {
                    m.choose(name, items.map { it.second }, i) { n ->
                        change(items[n].first)
                        render()
                    }
                }
            },
            note,
        )
    }

    private fun checkbox(k: String, name: String, note: String? = null, hue: Int = Colors.MUTED) =
        v.checkbox(name, note, f.optBoolean(k), hue = hue) {
            put(k, if (it) true else null)
            if (k == "legacy") return@checkbox
        }

    private fun render() {
        val y = scroller.scrollY
        m.keyboard(false)
        form.removeAllViews()
        fun up(x: View) = form.addView(x, v.wide())
        val kind = f.kind
        fun e(vararg k: String) = kind in k
        val k = Kind.of(kind)
        val ssh = f.ssh
        val pc = kind !in Kind.HERE && kind != "mosh"
        val isWeb = e("browser")
        up(error)
        if (isNew)
            up(
                choice(
                    T.r("Tipo di sessione"),
                    Kind.HERE.map { it to if (it == "rdp") T.r("Desktop remoto") + " (RDP)" else Kind.of(it).name },
                    kind,
                ) {
                    f.put("kind", it).put("auth", "password")
                    port = Kind.of(it).port.toString()
                    f.remove("tls")
                }
            )
        if (pc) up(v.label(T.r("{0} funziona solo dal PC", k.name), 16, Colors.MUTED))
        up(textField("name", T.r("Nome")))
        if (isWeb)
            up(textField("url", T.r("Indirizzo della pagina"), "https://192.0.2.10:8006", Widgets.InputKind.ADDRESS))
        else if (!pc)
            up(
                v.row(
                    textField("host", T.r("Server"), kind = Widgets.InputKind.ADDRESS).apply {
                        layoutParams = v.fillRest()
                    },
                    v.labelled(T.r("Porta"), v.field(port, Widgets.InputKind.NUMBER) { port = it }).apply {
                        layoutParams = LinearLayout.LayoutParams(v.dp(92), -2)
                    },
                    spacing = 10,
                )
            )
        up(textField("folder", T.r("Gruppo"), T.r("Usa / per i sottogruppi")))
        if (!isWeb && !pc)
            up(
                textField(
                    "user",
                    if (e("s3")) T.r("Chiave di accesso")
                    else if (e("vnc")) T.r("Utente (facoltativo)") else T.r("Utente"),
                    if (e("ftp")) T.r("Vuoto = accesso anonimo") else "",
                )
            )
        if (ssh) {
            up(
                choice(
                    T.r("Accesso con"),
                    listOfNotNull(
                        "password" to T.r("Password"),
                        "key" to T.r("Chiave SSH"),
                        if (f.s("auth") == "agent") "agent" to T.r("Agente SSH (solo PC)") else null,
                    ),
                    f.s("auth"),
                ) {
                    f.put("auth", it)
                }
            )
            if (f.s("auth") == "key")
                up(
                    choice(
                        T.r("Chiave (si importa dal PC)"),
                        listOf("" to T.r("Scegli…")) + a.allOf("key").map { it.id to it.name },
                        f.s("keyId"),
                    ) {
                        put("keyId", it)
                    }
                )
            if (f.s("auth") == "key" && stepCa() == null) a.item(f.o("keyId"))?.let { up(certificate(it)) }
        }
        if (e("ftp"))
            up(
                choice(
                    T.r("Cifratura"),
                    listOf(
                        "" to T.r("Automatica (FTPS)"),
                        "implicit" to T.r("FTPS implicito"),
                        "none" to T.r("Nessuna"),
                    ),
                    f.s("tls"),
                ) {
                    put("tls", it)
                    if (it == "implicit" && port == "21") port = "990"
                    else if (it != "implicit" && port == "990") port = "21"
                }
            )
        if (e("s3")) {
            up(
                choice(T.r("Cifratura"), listOf("" to "HTTPS", "none" to T.r("Nessuna") + " (HTTP)"), f.s("tls")) {
                    put("tls", it)
                    if (it.isNotEmpty() && port == "443") port = "80"
                    else if (it.isEmpty() && port == "80") port = "443"
                }
            )
            up(textField("region", T.r("Regione (facoltativa)"), "eu-central-1"))
            up(textField("bucket", T.r("Bucket (facoltativo)"), T.r("Vuoto = li mostra tutti")))
        }
        // With a step-ca the certificate is enough: only a password already there can be changed.
        if (!isWeb && !pc && (!ssh || stepCa() == null || f.s("password").isNotEmpty() || !password.isNullOrEmpty()))
            up(
                v.labelled(
                    if (e("s3")) T.r("Chiave segreta") else T.r("Password"),
                    v.field(
                        password ?: "",
                        Widgets.InputKind.PASSWORD,
                        if (f.s("password").isNotEmpty()) T.r("Già salvata") else T.r("Vuota = la chiede ogni volta"),
                    ) {
                        password = it
                    },
                )
            )
        if (e("rdp")) up(textField("domain", T.r("Dominio (facoltativo)")))
        if (!isWeb && !pc) {
            val vpn = a.allOf("vpn")
            up(
                choice(
                    "VPN",
                    listOf("" to if (vpn.isEmpty()) T.r("Nessuna (si importano dal PC)") else T.r("Nessuna")) +
                        vpn.map {
                            it.id to "${it.name} (${vpnKind(it.kind)})"
                        },
                    f.s("vpnId"),
                    if (f.s("vpnId").isEmpty()) null
                    else if (ssh || e("rdp")) T.r("Plancia l'accende solo se serve e la spegne da sola")
                    else T.r("Plancia l'accende e la spegne da sola"),
                ) {
                    put("vpnId", it)
                }
            )
            up(
                choice(
                    T.r("Server ponte"),
                    listOf("" to T.r("Nessuno")) +
                        a.allOf("session")
                            .filter { it.kind == "ssh" && it.id != f.id }
                            .sortedWith(compareBy(NaturalOrder) { it.name })
                            .map { it.id to it.name },
                    f.s("jumpId"),
                ) {
                    put("jumpId", it)
                }
            )
        }
        if (ssh || e("rdp"))
            up(
                checkbox(
                    "legacy",
                    T.r("Permetti cifrature vecchie"),
                    if (ssh) T.r("Solo per switch e apparati datati (SHA-1, CBC), sconsigliato")
                    else T.r("Solo per Windows fino a 7 / Server 2008 R2, sconsigliato"),
                    Colors.WARN,
                )
            )
        if (e("ssh"))
            up(
                checkbox(
                    "tmux",
                    T.r("Riprendi se cade la linea"),
                    T.r(
                        "Usa tmux sul server: i programmi restano accesi e li ritrovi quando riapri. Per finire davvero scrivi exit."
                    ),
                )
            )
        if (ssh || e("rdp", "vnc"))
            up(
                textField(
                    "mac",
                    T.r("Indirizzo MAC, per accenderlo da spento"),
                    "aa:bb:cc:dd:ee:ff",
                    note =
                        T.r(
                            "Wake-on-LAN: va attivato nel BIOS. Il segnale parte dal telefono, che deve stare nella stessa rete, o dal server ponte se ce n'è uno."
                        ),
                )
            )
        if ((k.isPlain || f.s("tls") == "none") && f.s("vpnId").isEmpty() && f.s("jumpId").isEmpty() && !pc)
            up(
                v.label(
                    T.r("Viaggia senza cifratura: fuori da una rete fidata usa una VPN o un server ponte."),
                    16,
                    Colors.MUTED,
                )
            )
        if (ssh) {
            if (more) up(stepCaChoice())
            else
                up(
                    v.button(T.r("Altre opzioni")) {
                        more = true
                        render()
                    }
                )
        }
        if (!isNew)
            up(
                v.button(T.r("Elimina sessione"), Widgets.Kind.RED_TEXT) {
                    m.confirm(T.r("Elimina sessione"), f.name, T.r("Elimina davvero"), true) {
                        a.remove(f.id) { e -> if (e != null) m.runOnUiThread { m.tell(e) } }
                        m.close(this)
                    }
                }
            )
        scroller.post { scroller.scrollTo(0, y) }
    }

    /** The key of this session, if it takes its certificates from a step-ca. */
    private fun stepCa() =
        if (f.s("auth") != "key") null else a.item(f.o("keyId"))?.takeIf { it.optJSONObject("stepCa") != null }

    private fun stepCaChoice(): View {
        val now = stepCa()
        fun use(id: String?) {
            f.put("auth", if (id == null) "password" else "key")
            put("keyId", id)
        }
        return choice(
                T.r("Certificato da step-ca"),
                listOf("" to T.r("No")) +
                    a.allOf("key").mapNotNull { k ->
                        k.optJSONObject("stepCa")?.let { k.id to "${k.name} · ${it.s("url").removePrefix("https://")}" }
                    },
                now?.id ?: "",
                T.r("Plancia chiede alla tua CA un certificato di breve durata ogni volta che serve."),
            ) {
                use(it.ifEmpty { null })
            }
            .apply {
                val change =
                    v.button(T.r(if (now == null) "Configura…" else "Modifica")) {
                        m.go(
                            StepCaPage(m, now, f) {
                                use(it)
                                render()
                            }
                        )
                    }
                addView(change, v.wide())
            }
    }

    /** The user's certificate, next to the key. It belongs to the key and not to this session: it is saved at once. */
    private fun certificate(k: JSONObject): View {
        val text = k.o("certificate")
        val c = text?.let { runCatching { Motore.certificate(it, null, k.name) }.getOrNull() }
        fun change(x: String?) =
            // Again from the vault: it may have changed while the file was being chosen.
            JSONObject((a.item(k.id) ?: k).toString()).let { n ->
                if (x == null) n.remove("certificate") else n.put("certificate", x)
                a.put(n) { e ->
                    m.runOnUiThread {
                        if (e != null) return@runOnUiThread showError(e)
                        error.visibility = View.GONE
                        render()
                    }
                }
            }
        val row =
            v.row(
                v.label(
                        T.r(if (text == null) "Nessuno" else "Copia nell'archivio"),
                        16,
                        if (text == null) Colors.MUTED else Colors.TEXT,
                    )
                    .apply { layoutParams = v.fillRest() },
                v.button(T.r("Scegli…")) { chooseCertificate(k, ::change) },
                spacing = 10,
            )
        if (text != null) row.addView(v.button(T.r("Togli")) { change(null) })
        val says =
            when {
                c == null -> null
                c.why != null -> c.why
                c.end.isEmpty() -> T.r("Vale per: {0}", c.names)
                else -> T.r("Vale fino al {0}, per: {1}", c.end, c.names)
            }
        return v.labelled(
                T.r("Certificato (facoltativo)"),
                row,
                T.r(
                    "Il file -cert.pub firmato dalla tua CA. Plancia ne tiene una copia nell'archivio: quando scade, scegli quello nuovo."
                ),
            )
            .apply { if (says != null) addView(v.label(says, 13, if (c?.why != null) Colors.BAD else Colors.TEXT), 2) }
    }

    private fun chooseCertificate(k: JSONObject, then: (String) -> Unit) =
        m.startSystem(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")) { d ->
            val u = d?.data ?: return@startSystem
            m.work(
                {
                    // A file that is too long isn't one: the engine says so.
                    val text = readAll(m.contentResolver.openInputStream(u)).takeIf { it.length <= 65536 } ?: ""
                    Motore.certificate(text, Ssh.publicKey(k.s("privateKey"), k.o("passphrase")), k.name).text
                },
                { showError(it.message ?: "") },
                then,
            )
        }

    private fun showError(s: String) {
        error.text = s
        error.visibility = View.VISIBLE
        scroller.smoothScrollTo(0, 0)
    }

    private fun save() {
        val kind = f.kind
        val o = JSONObject(f.toString())
        val host = f.s("host").trim()
        o.put("name", f.name.trim().ifEmpty { host }).put("folder", f.s("folder").trim().trim('/'))
        if (kind == "browser") {
            val t = f.s("url").trim()
            val u = Uri.parse(if (Regex("(?i)^https?://.*").matches(t)) t else "https://$t")
            val h = u.host
            if (
                h.isNullOrEmpty() ||
                    Regex("\\s").containsMatchIn(t) ||
                    u.scheme?.lowercase() !in listOf("http", "https") ||
                    u.userInfo != null
            )
                return showError(T.r("Indirizzo non valido"))
            o.put("url", u.toString())
                .put("host", h)
                .put("port", if (u.port > 0) u.port else if (u.scheme.equals("http", true)) 80 else 443)
            if (f.name.isBlank()) o.put("name", h)
        } else if (kind in Kind.HERE || kind == "mosh") {
            val c = f.s("mac").trim()
            val mac = Connections.mac(c)
            if (c.isNotEmpty() && mac == null) return showError(T.r("Indirizzo MAC non valido"))
            if (mac == null) o.remove("mac") else o.put("mac", mac)
            if (kind != "ssh") o.remove("tmux")
            if (host.isEmpty() || Regex("[\\s/]").containsMatchIn(host)) return showError(T.r("Indirizzo non valido"))
            val p = port.toIntOrNull()
            if (p == null || p !in 1..65535) return showError(T.r("Porta non valida"))
            if (f.ssh && f.s("auth") == "key" && f.s("keyId").isEmpty()) return showError(T.r("Scegli una chiave"))
            o.put("host", host).put("port", p).put("user", f.s("user").trim())
        }
        for (k in listOf("domain", "region", "bucket")) if (o.s(k).isBlank()) o.remove(k)
        password?.let { if (it.isEmpty()) o.remove("password") else o.put("password", it) }
        a.put(o) { e -> m.runOnUiThread { if (e != null) showError(e) else m.close(this) } }
    }
}

private fun vpnKind(kind: String) =
    when (kind) {
        "wireguard" -> "WireGuard"
        "headscale" -> "Headscale"
        else -> "OpenVPN"
    }
