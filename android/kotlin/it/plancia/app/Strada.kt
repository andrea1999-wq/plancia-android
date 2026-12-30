package it.plancia.app

import org.json.JSONObject

/** Un campo di testo: assente e null valgono "". */
fun JSONObject.s(k: String): String = if (isNull(k)) "" else optString(k)
/** Come `s`, ma null se il campo non c'è: una password vuota è diversa da una non salvata. */
fun JSONObject.o(k: String): String? = if (isNull(k)) null else optString(k)
val JSONObject.id get() = s("id"); val JSONObject.tipo get() = s("kind"); val JSONObject.nome get() = s("name"); val JSONObject.host get() = s("host"); val JSONObject.porta get() = optInt("port")
/** Chi parla SSH: qui Mosh si apre come SSH normale, con gli stessi dati. */
val JSONObject.ssh get() = tipo == "ssh" || tipo == "sftp" || tipo == "mosh"

/** Di quale server è un'identità già accettata: stesse regole di src-tauri/src/ident.rs. Ogni sessione ha la sua, perché due clienti possono avere un server allo stesso indirizzo. */
object Identita {
    /** Fino alla 0.5.8 contava solo l'indirizzo. */
    private fun vecchio(x: JSONObject) = "${if (x.ssh) "hk" else x.tipo}:${x.host}:${x.porta}"
    fun suo(x: JSONObject) = "${vecchio(x)}#${x.id}"
    /** Stesso gruppo e stessa strada: è lo stesso server salvato due volte, per esempio SSH e SFTP. */
    private fun insieme(a: JSONObject, b: JSONObject) = listOf("folder", "vpnId", "jumpId").all { a.s(it) == b.s(it) }
    private fun uguali(a: Archivio, x: JSONObject) = a.tutte("session").filter { it.id != x.id && vecchio(it) == vecchio(x) }
    /** Che protezione ha già usato questo server: "nla" = la password non arriva mai in chiaro, "tls" o "chiaro" = l'utente ha accettato di farne a meno. Le stesse voci del PC. */
    fun protezione(a: Archivio, x: JSONObject) = a.voce("sicurezza:" + suo(x))?.o("level")
    private fun segno(a: Archivio, id: String) = a.voce(id)?.o("fingerprint")
    /** Impronta già accettata. Quella vecchia, legata al solo indirizzo, vale se nessun altro server salvato ce l'ha uguale. */
    fun nota(a: Archivio, x: JSONObject): String? {
        val l = uguali(a, x); val vicini = l.filter { insieme(x, it) }
        return segno(a, suo(x)) ?: vicini.firstNotNullOfOrNull { segno(a, suo(it))?.ifEmpty { null } } ?: if (vicini.size == l.size) segno(a, vecchio(x)) else null
    }
    /** Un altro server salvato, allo stesso indirizzo ma altrove, che ha proprio questa identità. */
    fun gemello(a: Archivio, x: JSONObject, ora: String) = uguali(a, x).find { !insieme(x, it) && segno(a, suo(it)) == ora }?.let { if (it.s("folder").isEmpty()) it.nome else "${it.s("folder").replace("/", " / ")} / ${it.nome}" }
}

/** Tutto quello che serve per arrivare a un server: ponti SSH dal primo da raggiungere, identità note e VPN. Per SSH l'ultimo dei ponti è il server stesso. */
class Strada(val note: Map<String, String>, val vpn: Vpn.Profile?, val ponti: List<Ssh.Hop>) {
    companion object {
        /** Come la parte Java chiama un server quando chiede della sua identità. Per SSH c'è anche la sessione: ponte e server dietro possono avere lo stesso indirizzo, e l'identità di uno non deve valere per l'altro. */
        fun etichetta(h: JSONObject) = if (h.ssh) "${h.host}:${h.porta}#${h.id}" else "${h.tipo}:${h.host}:${h.porta}"
        /** Il server di questa strada (l'ultimo o un ponte) di cui parla la parte Java. */
        fun chi(a: Archivio, s: JSONObject, etichetta: String): JSONObject { var h: JSONObject? = s; var n = 0; while (h != null && n++ < 7) { if (etichetta(h) == etichetta) return h; h = a.voce(h.o("jumpId")) }; return s }

        fun per(a: Archivio, s: JSONObject): Strada {
            val l = ArrayDeque(listOf(s))
            while (l.first().s("jumpId").isNotEmpty()) {
                val j = a.voce(l.first().s("jumpId")); if (j == null || j.tipo != "ssh") throw Exception(T.r("Il server ponte non esiste più"))
                if (l.any { it.id == j.id } || l.size > 5) throw Exception(T.r("I server ponte formano un giro infinito")); l.addFirst(j)
            }
            val vpnId = l.first().s("vpnId").ifEmpty { s.s("vpnId") }; val note = HashMap<String, String>(); for (h in l) Identita.nota(a, h)?.let { note[etichetta(h)] = it }
            if (!s.ssh) l.removeLast()
            val vpn = if (vpnId.isEmpty()) null else {
                val v = a.voce(vpnId) ?: throw Exception(T.r("La VPN scelta non esiste più: modificala nella sessione"))
                Vpn.Profile().apply { id = v.id; name = v.nome; always = v.optBoolean("always"); user = v.s("user"); password = v.s("password"); wireguard = v.tipo == "wireguard"; headscale = v.tipo == "headscale"; if (headscale) conf = Motore.headscale(v.s("server"), v.s("config"), v.s("password"), android.os.Build.MODEL ?: "") else if (wireguard) { val (c, d) = Motore.wireguard(v.s("config")); conf = c; dns = d }
                    // Ripulito a ogni avvio, non solo quando lo si aggiunge: può arrivare da un archivio condiviso.
                    else conf = Motore.openvpn(v.s("config")); if (headscale) own = java.util.function.Predicate { Motore.stessoSito(v.s("server"), it) } }
            }
            return Strada(note, vpn, l.map { ponte(a, it) })
        }
        private fun ponte(a: Archivio, h: JSONObject): Ssh.Hop {
            val con = h.s("auth"); if (con == "agent") throw Exception(T.r("\"{0}\" usa l'agente SSH del PC: sul telefono serve una password o una chiave", h.nome))
            val k = if (con != "key") null else a.voce(h.o("keyId")) ?: throw Exception(T.r("Manca la chiave di \"{0}\"", h.nome))
            val chiave = k?.s("privateKey"); if (chiave != null && !chiave.startsWith("PuTTY-User-Key") && !chiave.contains("PRIVATE KEY")) throw Exception(T.r("Formato della chiave non riconosciuto"))
            return Ssh.Hop().apply { label = etichetta(h); place = if (h.s("folder").isEmpty()) h.nome else "${h.s("folder").replace("/", " / ")} / ${h.nome}"; host = h.host; port = h.porta; user = h.s("user"); name = h.nome; legacy = h.optBoolean("legacy"); password = h.o("password"); key = chiave; passphrase = k?.o("passphrase") }
        }

        /** Il comando che riapre la sessione tmux di questa scheda: lo stesso di src-tauri/src/term.rs. */
        fun tmux(script: String, id: String) = "sh -c '${script.replace("\r", "")}' plancia p${id.replace(Regex("[^A-Za-z0-9]"), "").take(12)} '${T.r("tmux non è installato su questo server: se cade la linea il lavoro non si può riprendere").replace("'", "'\\''")}'"
    }
}
