package it.plancia.app

import android.net.Uri
import android.view.*
import android.widget.*
import java.util.UUID
import org.json.JSONObject

/** Una sessione nuova o da modificare. Quello che qui non si vede resta com'era. */
class Modifica(m: MainActivity, prima: JSONObject?) : Pagina(m) {
    private val a = m.archivio; private val nuova = prima == null
    private val f = if (prima != null) JSONObject(prima.toString()) else JSONObject().put("id", UUID.randomUUID().toString()).put("type", "session").put("updatedAt", 0).put("kind", "ssh").put("name", "").put("folder", "").put("host", "").put("port", 22).put("user", "").put("auth", "password")
    private var porta = f.s("port"); private var password: String? = null; private val modulo = v.colonna(spazio = 14); private val scorre = v.modulo(modulo); private val errore = v.testo("", 16, Colori.MALE).apply { visibility = View.GONE }
    override val vista: View = v.colonna(v.testata(v.tasto("x", T.r("Indietro")) { m.chiudi(this) }, v.testo(if (nuova) T.r("Nuova sessione") else T.r("Modifica"), 20, forte = true, righe = 1).apply { layoutParams = v.resto() }, v.bottone(T.r("Salva"), Vista.Tipo.PIENO) { salva() })).apply { setBackgroundColor(Colori.FONDO); addView(scorre, v.resto(false)) }
    init { disegna() }

    private fun metti(k: String, x: Any?) { if (x == null || x == "") f.remove(k) else f.put(k, x) }
    private fun testo(k: String, nome: String, suggerimento: String = "", tipo: Vista.Scrive = Vista.Scrive.TESTO, nota: String? = null) = v.etichetta(nome, v.campo(f.s(k), tipo, suggerimento) { f.put(k, it) }, nota)
    private fun scelta(nome: String, voci: List<Pair<String, String>>, ora: String, nota: String? = null, cambia: (String) -> Unit): View {
        val i = voci.indexOfFirst { it.first == ora }
        return v.etichetta(nome, v.testo(voci.getOrNull(i)?.second ?: voci[0].second, 16, righe = 1).apply { minHeight = v.dp(48); gravity = Gravity.CENTER_VERTICAL; setPadding(v.dp(14), 0, v.dp(14), 0); background = v.tocco(v.tondo(Colori.CARTA, 13, Colori.LINEA), 13); setCompoundDrawablesWithIntrinsicBounds(null, null, v.icona("apre", 16), null); setOnClickListener { m.scegli(nome, voci.map { it.second }, i) { n -> cambia(voci[n].first); disegna() } } }, nota)
    }
    private fun spunta(k: String, nome: String, nota: String? = null) = v.spunta(nome, nota, f.optBoolean(k)) { metti(k, if (it) true else null); if (k == "legacy") return@spunta }

    private fun disegna() {
        val y = scorre.scrollY; m.tastiera(false); modulo.removeAllViews(); fun su(x: View) = modulo.addView(x, v.larga())
        val tipo = f.tipo; fun e(vararg k: String) = tipo in k
        val k = Tipo.di(tipo); val ssh = f.ssh; val pc = tipo !in Tipo.QUI && tipo != "mosh"; val web = e("browser")
        su(errore); if (nuova) su(scelta(T.r("Tipo di sessione"), Tipo.QUI.map { it to if (it == "rdp") T.r("Desktop remoto") + " (RDP)" else Tipo.di(it).nome }, tipo) { f.put("kind", it).put("auth", "password"); porta = Tipo.di(it).porta.toString(); f.remove("tls") })
        if (pc) su(v.testo(T.r("{0} funziona solo dal PC", k.nome), 16, Colori.TENUE)); su(testo("name", T.r("Nome")))
        if (web) su(testo("url", T.r("Indirizzo della pagina"), "https://192.0.2.10:8006", Vista.Scrive.INDIRIZZO))
        else if (!pc) su(v.fila(testo("host", T.r("Server"), tipo = Vista.Scrive.INDIRIZZO).apply { layoutParams = v.resto() }, v.etichetta(T.r("Porta"), v.campo(porta, Vista.Scrive.NUMERO) { porta = it }).apply { layoutParams = LinearLayout.LayoutParams(v.dp(92), -2) }, spazio = 10))
        su(testo("folder", T.r("Gruppo"), T.r("Usa / per i sottogruppi")))
        if (!web && !pc) su(testo("user", if (e("s3")) T.r("Chiave di accesso") else if (e("vnc")) T.r("Utente (facoltativo)") else T.r("Utente"), if (e("ftp")) T.r("Vuoto = accesso anonimo") else ""))
        if (ssh) { su(scelta(T.r("Accesso con"), listOfNotNull("password" to T.r("Password"), "key" to T.r("Chiave SSH"), if (f.s("auth") == "agent") "agent" to T.r("Agente SSH (solo PC)") else null), f.s("auth")) { f.put("auth", it) }); if (f.s("auth") == "key") su(scelta(T.r("Chiave (si importa dal PC)"), listOf("" to T.r("Scegli…")) + a.tutte("key").map { it.id to it.nome }, f.s("keyId")) { metti("keyId", it) }) }
        if (e("ftp")) su(scelta(T.r("Cifratura"), listOf("" to T.r("Automatica (FTPS)"), "implicit" to T.r("FTPS implicito"), "none" to T.r("Nessuna")), f.s("tls")) { metti("tls", it); if (it == "implicit" && porta == "21") porta = "990" else if (it != "implicit" && porta == "990") porta = "21" })
        if (e("s3")) { su(scelta(T.r("Cifratura"), listOf("" to "HTTPS", "none" to T.r("Nessuna") + " (HTTP)"), f.s("tls")) { metti("tls", it); if (it.isNotEmpty() && porta == "443") porta = "80" else if (it.isEmpty() && porta == "80") porta = "443" }); su(testo("region", T.r("Regione (facoltativa)"), "eu-central-1")); su(testo("bucket", T.r("Bucket (facoltativo)"), T.r("Vuoto = li mostra tutti"))) }
        if (!web && !pc) su(v.etichetta(if (e("s3")) T.r("Chiave segreta") else T.r("Password"), v.campo(password ?: "", Vista.Scrive.PASSWORD, if (f.s("password").isNotEmpty()) T.r("Già salvata") else T.r("Vuota = la chiede ogni volta")) { password = it }))
        if (e("rdp")) su(testo("domain", T.r("Dominio (facoltativo)")))
        if (!web && !pc) {
            val vpn = a.tutte("vpn"); su(scelta("VPN", listOf("" to if (vpn.isEmpty()) T.r("Nessuna (si importano dal PC)") else T.r("Nessuna")) + vpn.map { it.id to "${it.nome} (${when (it.tipo) { "wireguard" -> "WireGuard"; "headscale" -> "Headscale"; else -> "OpenVPN" }})" }, f.s("vpnId"), if (f.s("vpnId").isEmpty()) null else if (ssh || e("rdp")) T.r("Plancia l'accende solo se serve e la spegne da sola") else T.r("Plancia l'accende e la spegne da sola")) { metti("vpnId", it) })
            su(scelta(T.r("Server ponte"), listOf("" to T.r("Nessuno")) + a.tutte("session").filter { it.tipo == "ssh" && it.id != f.id }.sortedWith(compareBy(Ordine) { it.nome }).map { it.id to it.nome }, f.s("jumpId")) { metti("jumpId", it) })
        }
        if (ssh || e("rdp")) su(spunta("legacy", T.r("Permetti cifrature vecchie (solo per apparati datati)")))
        if (e("ssh")) su(spunta("tmux", T.r("Riprendi se cade la linea"), T.r("Usa tmux sul server: i programmi restano accesi e li ritrovi quando riapri. Per finire davvero scrivi exit.")))
        if (ssh || e("rdp", "vnc")) su(testo("mac", T.r("Indirizzo MAC, per accenderlo da spento"), "aa:bb:cc:dd:ee:ff", nota = T.r("Wake-on-LAN: va attivato nel BIOS. Il segnale parte dal telefono, che deve stare nella stessa rete, o dal server ponte se ce n'è uno.")))
        if ((k.chiaro || f.s("tls") == "none") && f.s("vpnId").isEmpty() && f.s("jumpId").isEmpty() && !pc) su(v.testo(T.r("Viaggia senza cifratura: fuori da una rete fidata usa una VPN o un server ponte."), 16, Colori.TENUE))
        if (!nuova) su(v.bottone(T.r("Elimina sessione"), Vista.Tipo.TESTO_ROSSO) { m.conferma(T.r("Elimina sessione"), f.nome, T.r("Elimina davvero"), true) { a.togli(f.id) { e -> if (e != null) m.runOnUiThread { m.avvisa(e) } }; m.chiudi(this) } })
        scorre.post { scorre.scrollTo(0, y) }
    }
    private fun male(s: String) { errore.text = s; errore.visibility = View.VISIBLE; scorre.smoothScrollTo(0, 0) }
    private fun salva() {
        val tipo = f.tipo; val o = JSONObject(f.toString()); val host = f.s("host").trim(); o.put("name", f.nome.trim().ifEmpty { host }).put("folder", f.s("folder").trim().trim('/'))
        if (tipo == "browser") {
            val t = f.s("url").trim(); val u = Uri.parse(if (Regex("(?i)^https?://.*").matches(t)) t else "https://$t"); val h = u.host
            if (h.isNullOrEmpty() || Regex("\\s").containsMatchIn(t) || u.scheme?.lowercase() !in listOf("http", "https") || u.userInfo != null) return male(T.r("Indirizzo non valido"))
            o.put("url", u.toString()).put("host", h).put("port", if (u.port > 0) u.port else if (u.scheme.equals("http", true)) 80 else 443); if (f.nome.isBlank()) o.put("name", h)
        } else if (tipo in Tipo.QUI || tipo == "mosh") {
            val c = f.s("mac").trim(); val mac = Rete.mac(c); if (c.isNotEmpty() && mac == null) return male(T.r("Indirizzo MAC non valido")); if (mac == null) o.remove("mac") else o.put("mac", mac); if (tipo != "ssh") o.remove("tmux")
            if (host.isEmpty() || Regex("[\\s/]").containsMatchIn(host)) return male(T.r("Indirizzo non valido")); val p = porta.toIntOrNull(); if (p == null || p !in 1..65535) return male(T.r("Porta non valida"))
            if (f.ssh && f.s("auth") == "key" && f.s("keyId").isEmpty()) return male(T.r("Scegli una chiave")); o.put("host", host).put("port", p).put("user", f.s("user").trim())
        }
        for (k in listOf("domain", "region", "bucket")) if (o.s(k).isBlank()) o.remove(k)
        password?.let { if (it.isEmpty()) o.remove("password") else o.put("password", it) }
        a.metti(o) { e -> m.runOnUiThread { if (e != null) male(e) else m.chiudi(this) } }
    }
}
