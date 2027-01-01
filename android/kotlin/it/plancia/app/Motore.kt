package it.plancia.app

import org.json.JSONArray
import org.json.JSONObject

/** Wrong master password: whoever asks for it tells it apart from other errors. */
class WrongPassword(m: String) : Exception(m)

/** The shared engine in Rust (engine/): encrypted vault, merge, risk of commands, terminal and remote desktop. */
object Motore {
    init {
        System.loadLibrary("motore")
    }

    @JvmStatic external fun askFor(q: ByteArray): ByteArray

    @JvmStatic external fun askWith(q: ByteArray, key: ByteArray): ByteArray

    @JvmStatic external fun deriveKey(password: ByteArray, kdf: ByteArray): ByteArray

    @JvmStatic external fun openProvisioner(password: ByteArray, jwe: ByteArray): ByteArray

    @JvmStatic external fun create(columns: Int, rows: Int): Long

    @JvmStatic external fun close(h: Long)

    @JvmStatic external fun write(h: Long, data: ByteArray): ByteArray

    @JvmStatic external fun resize(h: Long, columns: Int, rows: Int)

    @JvmStatic external fun render(h: Long, back: Int): IntArray

    @JvmStatic external fun screenText(h: Long, y0: Int, x0: Int, y1: Int, x1: Int): ByteArray

    @JvmStatic external fun desktopCreate(q: ByteArray): Long

    @JvmStatic external fun desktopClose(h: Long)

    @JvmStatic external fun desktopGreeting(h: Long): ByteArray

    @JvmStatic external fun desktopSecure(h: Long, answer: ByteArray, cert: ByteArray): ByteArray

    @JvmStatic external fun desktopReceive(h: Long, data: ByteArray): ByteArray

    @JvmStatic external fun desktopEvents(h: Long, events: IntArray): ByteArray

    @JvmStatic external fun desktopResize(h: Long, wide: Int, tall: Int): ByteArray

    @JvmStatic external fun desktopShow(h: Long, on: Int): ByteArray

    @JvmStatic external fun desktopGoodbye(h: Long): ByteArray

    @JvmStatic external fun desktopChanged(h: Long): IntArray

    /** A question in JSON. Expected errors become exceptions with a text ready to be shown. */
    private fun perform(what: String, vararg v: Pair<String, Any?>) = perform(null, what, *v)

    private fun perform(u: Secret?, what: String, vararg v: Pair<String, Any?>): Any {
        val q = JSONObject().put("cosa", what)
        for ((k, x) in v) q.put(k, x)
        val d = q.toString().toByteArray()
        val b =
            try {
                if (u == null) askFor(d) else u.use { askWith(d, it) }
            } finally {
                d.fill(0)
            }
        val r =
            try {
                JSONObject(String(b, Charsets.UTF_8))
            } finally {
                b.fill(0)
            }
        if (r.has("errore")) throw error(r)
        return r.get("ok")
    }

    private fun error(r: JSONObject): Exception {
        val m = r.getString("errore")
        return if (r.optBoolean("password")) WrongPassword(m) else Exception(m)
    }

    /**
     * Language of the texts: "it", "de" or "en". It applies to the messages written in Java and to those of the engine
     * too.
     */
    fun language(code: String): String {
        val l = perform("lingua", "codice" to code) as String
        val d = perform("dizionario") as JSONObject
        T.words = d.keys().asSequence().associateWith { d.getString(it) }
        return l
    }

    fun kdf(file: String) = perform("kdf", "file" to file) as JSONObject

    fun newKdf() = perform("kdfNuovo") as JSONObject

    /** Whoever calls erases the password (UTF-8). */
    fun derive(password: ByteArray, kdf: JSONObject) =
        opened(deriveKey(password, kdf.toString().toByteArray())) { VaultKey(it, kdf) }

    private fun <R> opened(r: ByteArray, use: (ByteArray) -> R): R {
        try {
            if (r[0].toInt() != 0) throw error(JSONObject(String(r, 1, r.size - 1, Charsets.UTF_8)))
            return use(r.copyOfRange(1, r.size))
        } finally {
            r.fill(0)
        }
    }

    /** The key of a step-ca provisioner. Whoever calls erases the password (UTF-8). */
    fun openProvisioner(password: ByteArray, jwe: String) =
        opened(openProvisioner(password, jwe.toByteArray()), ::Secret)

    /** Everything about a step-ca: the questions are in `step_ca` of engine/android/src/questions.rs. */
    fun stepCa(what: String, vararg v: Pair<String, Any?>, key: Secret? = null) = perform(key, "stepca:$what", *v)

    fun open(file: String, u: VaultKey) = items(perform(u, "apri", "file" to file, "kdf" to u.kdf))

    fun seal(items: List<JSONObject>, u: VaultKey) =
        perform(u, "sigilla", "voci" to JSONArray(items), "kdf" to u.kdf) as String

    class Merge(val items: List<JSONObject>, val sameAsA: Boolean, val sameAsB: Boolean)

    fun merge(a: List<JSONObject>, b: List<JSONObject>): Merge {
        val o = perform("unisci", "a" to JSONArray(a), "b" to JSONArray(b)) as JSONObject
        return Merge(items(o.get("voci")), o.getBoolean("comeA"), o.getBoolean("comeB"))
    }

    /** "lettura" (read), "modifica" (change) or "pericoloso" (dangerous). */
    fun risk(command: String) = (perform("rischio", "comando" to command) as JSONObject).getString("rischio")

    /** A WireGuard profile already checked, in the form the VPN engine wants; and whether it has a DNS of its own. */
    fun wireguard(profile: String): Pair<String, Boolean> {
        val o = perform("wireguard", "profilo" to profile) as JSONObject
        return o.getString("motore") to o.getBoolean("dns")
    }

    /** An OpenVPN profile with only the lines allowed. */
    fun openvpn(profile: String) = perform("openvpn", "profilo" to profile) as String

    /** Is the approval page on the same Headscale server? */
    fun sameSite(server: String, page: String) = perform("stessoSito", "server" to server, "pagina" to page) as Boolean

    /** Lines for the Headscale engine, already checked. */
    fun headscale(server: String, secret: String, key: String, phone: String) =
        perform("headscale", "server" to server, "segreto" to secret, "chiave" to key, "telefono" to phone) as String

    /**
     * The CAs that may answer for a server: fingerprints and names. `unsure` = why one that covers it doesn't count.
     */
    class Cas(val keys: JSONArray, val names: String, val unsure: String?)

    /** `a` must be without passwords: it all goes to the engine as text. */
    fun cas(a: Items, x: JSONObject): Cas {
        val o =
            perform(
                "cas",
                "ca" to JSONArray(a.allOf("hostca")),
                "sessioni" to JSONArray(a.allOf("session")),
                "sessione" to x,
            )
                as JSONObject
        return Cas(o.getJSONArray("chiavi"), o.getString("nomi"), o.o("incerta"))
    }

    /** What is wrong with a server's certificate; null = nothing, and it vouches for exactly this key. */
    fun odd(certificate: ByteArray, key: ByteArray, cas: Cas, host: String): String? {
        val r =
            perform(
                "garante",
                "certificato" to encoded(certificate),
                "chiave" to encoded(key),
                "cas" to cas.keys,
                "host" to host,
            )
        return if (r == JSONObject.NULL) null else r as String
    }

    /**
     * A user's certificate (-cert.pub). `end` = "" if it never expires, `until` = the same in seconds since 1970; `why`
     * = why it can't be used now; `refused` = what to say if a server refuses it.
     */
    class UserCert(
        val type: String,
        val bytes: ByteArray,
        val text: String,
        val names: String,
        val end: String,
        val until: Long,
        val why: String?,
        val refused: String,
    ) {
        constructor(
            o: JSONObject
        ) : this(
            o.getString("tipo"),
            decoded(o.getString("dati")),
            o.getString("testo"),
            o.getString("nomi"),
            o.getString("fino"),
            o.getLong("scade"),
            o.o("perche"),
            o.getString("rifiutato"),
        )
    }

    /** `key` = the public key it must belong to, null if it can't be read. */
    fun certificate(text: String, key: ByteArray?, name: String) =
        UserCert(perform("certificato", "testo" to text, "chiave" to key?.let(::encoded), "nome" to name) as JSONObject)

    /** A CA about to be saved: its fields, clean, and the question to ask. */
    fun hostCa(v: JSONObject): Pair<JSONObject, String> {
        val o = perform("ca", "voce" to v) as JSONObject
        return o.getJSONObject("voce") to o.getString("domanda")
    }

    fun encoded(b: ByteArray): String = java.util.Base64.getEncoder().encodeToString(b)

    fun decoded(t: String): ByteArray = java.util.Base64.getDecoder().decode(t)

    private fun items(a: Any) = (a as JSONArray).let { l -> List(l.length()) { l.getJSONObject(it) } }
}

/** The vault's key with the parameters it was born from. */
class VaultKey(bytes: ByteArray, val kdf: JSONObject) : Secret(bytes)

/** A key in bytes and not as text, so after the lock it is really erased. */
open class Secret(private val bytes: ByteArray) {
    private var finished = false

    /**
     * Gives a copy that lives as long as `perform`: a lock halfway through a job must not make anything be encrypted
     * with a key already erased.
     */
    fun <R> use(perform: (ByteArray) -> R): R {
        val c =
            synchronized(this) {
                if (finished) throw Exception(T.r("Plancia è bloccata"))
                bytes.copyOf()
            }
        try {
            return perform(c)
        } finally {
            c.fill(0)
        }
    }

    fun copy() = use { Secret(it.copyOf()) }

    fun wipe() =
        synchronized(this) {
            finished = true
            bytes.fill(0)
        }
}

/** The same as `kdfId` on the PC and in the version with the web page: it is written in impronta.json too. */
val JSONObject.kdfId
    get() = listOf("name", "N", "r", "p", "salt").joinToString("|") { get(it).toString() }
