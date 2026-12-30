package it.plancia.app

import org.json.JSONArray
import org.json.JSONObject

/** Password principale sbagliata: chi la chiede lo distingue dagli altri errori. */
class PasswordErrata(m: String) : Exception(m)

/** Il motore comune in Rust (engine/): archivio cifrato, unione, rischio dei comandi, terminale e desktop remoto. */
object Motore {
    init { System.loadLibrary("motore") }
    @JvmStatic external fun chiedi(q: ByteArray): ByteArray
    @JvmStatic external fun chiediCon(q: ByteArray, chiave: ByteArray): ByteArray
    @JvmStatic external fun ricava(password: ByteArray, kdf: ByteArray): ByteArray
    @JvmStatic external fun nuovo(colonne: Int, righe: Int): Long
    @JvmStatic external fun chiudi(h: Long)
    @JvmStatic external fun scrivi(h: Long, dati: ByteArray): ByteArray
    @JvmStatic external fun misura(h: Long, colonne: Int, righe: Int)
    @JvmStatic external fun disegna(h: Long, indietro: Int): IntArray
    @JvmStatic external fun testo(h: Long, y0: Int, x0: Int, y1: Int, x1: Int): ByteArray
    @JvmStatic external fun desktopNuovo(q: ByteArray): Long
    @JvmStatic external fun desktopChiudi(h: Long)
    @JvmStatic external fun desktopSaluto(h: Long): ByteArray
    @JvmStatic external fun desktopSicuro(h: Long, risposta: ByteArray, cert: ByteArray): ByteArray
    @JvmStatic external fun desktopArrivo(h: Long, dati: ByteArray): ByteArray
    @JvmStatic external fun desktopEventi(h: Long, eventi: IntArray): ByteArray
    @JvmStatic external fun desktopMisura(h: Long, larga: Int, alta: Int): ByteArray
    @JvmStatic external fun desktopMostra(h: Long, si: Int): ByteArray
    @JvmStatic external fun desktopSaluta(h: Long): ByteArray
    @JvmStatic external fun desktopCambiato(h: Long): IntArray

    /** Una domanda in JSON. Gli errori previsti diventano eccezioni con un testo già pronto da mostrare. */
    private fun fai(cosa: String, vararg v: Pair<String, Any?>) = fai(null, cosa, *v)
    private fun fai(u: Chiave?, cosa: String, vararg v: Pair<String, Any?>): Any {
        val q = JSONObject().put("cosa", cosa); for ((k, x) in v) q.put(k, x); val d = q.toString().toByteArray()
        val b = try { if (u == null) chiedi(d) else u.usa { chiediCon(d, it) } } finally { d.fill(0) }; val r = try { JSONObject(String(b, Charsets.UTF_8)) } finally { b.fill(0) }
        if (r.has("errore")) throw errore(r); return r.get("ok")
    }
    private fun errore(r: JSONObject): Exception { val m = r.getString("errore"); return if (r.optBoolean("password")) PasswordErrata(m) else Exception(m) }
    /** Lingua dei testi: "it", "de" o "en". Vale anche per i messaggi scritti in Java e per quelli del motore. */
    fun lingua(codice: String): String {
        val l = fai("lingua", "codice" to codice) as String; val d = fai("dizionario") as JSONObject
        T.words = d.keys().asSequence().associateWith { d.getString(it) }; return l
    }
    fun kdf(file: String) = fai("kdf", "file" to file) as JSONObject
    fun kdfNuovo() = fai("kdfNuovo") as JSONObject
    /** La password (UTF-8) la cancella chi chiama. */
    fun deriva(password: ByteArray, kdf: JSONObject): Chiave { val r = ricava(password, kdf.toString().toByteArray()); try { if (r[0].toInt() != 0) throw errore(JSONObject(String(r, 1, r.size - 1, Charsets.UTF_8))); return Chiave(r.copyOfRange(1, r.size), kdf) } finally { r.fill(0) } }
    fun apri(file: String, u: Chiave) = voci(fai(u, "apri", "file" to file, "kdf" to u.kdf))
    fun sigilla(voci: List<JSONObject>, u: Chiave) = fai(u, "sigilla", "voci" to JSONArray(voci), "kdf" to u.kdf) as String
    class Unione(val voci: List<JSONObject>, val comeA: Boolean, val comeB: Boolean)
    fun unisci(a: List<JSONObject>, b: List<JSONObject>): Unione { val o = fai("unisci", "a" to JSONArray(a), "b" to JSONArray(b)) as JSONObject; return Unione(voci(o.get("voci")), o.getBoolean("comeA"), o.getBoolean("comeB")) }
    /** "lettura", "modifica" o "pericoloso". */
    fun rischio(comando: String) = (fai("rischio", "comando" to comando) as JSONObject).getString("rischio")
    /** Profilo WireGuard già controllato, nella forma che vuole il motore VPN; e se ha un DNS suo. */
    fun wireguard(profilo: String): Pair<String, Boolean> { val o = fai("wireguard", "profilo" to profilo) as JSONObject; return o.getString("motore") to o.getBoolean("dns") }
    /** Profilo OpenVPN con le sole righe permesse. */
    fun openvpn(profilo: String) = fai("openvpn", "profilo" to profilo) as String
    /** La pagina di approvazione sta sullo stesso server Headscale? */
    fun stessoSito(server: String, pagina: String) = fai("stessoSito", "server" to server, "pagina" to pagina) as Boolean
    /** Righe per il motore Headscale, già controllate. */
    fun headscale(server: String, segreto: String, chiave: String, telefono: String) = fai("headscale", "server" to server, "segreto" to segreto, "chiave" to chiave, "telefono" to telefono) as String
    private fun voci(a: Any) = (a as JSONArray).let { l -> List(l.length()) { l.getJSONObject(it) } }
}

/** La chiave dell'archivio con i parametri da cui è nata. In byte e non come testo, così dopo il blocco si cancella davvero. */
class Chiave(private val byte: ByteArray, val kdf: JSONObject) {
    private var finita = false
    /** Dà una copia che vive quanto `fai`: un blocco a metà lavoro non deve far cifrare niente con una chiave già cancellata. */
    fun <R> usa(fai: (ByteArray) -> R): R { val c = synchronized(this) { if (finita) throw Exception(T.r("Plancia è bloccata")); byte.copyOf() }; try { return fai(c) } finally { c.fill(0) } }
    fun cancella() = synchronized(this) { finita = true; byte.fill(0) }
}
/** Uguale a `kdfId` del PC e della versione con la pagina web: è scritto anche in impronta.json. */
val JSONObject.kdfId get() = listOf("name", "N", "r", "p", "salt").joinToString("|") { get(it).toString() }
