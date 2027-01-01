package it.plancia.app

import android.content.*
import android.net.Uri
import java.io.*
import java.security.SecureRandom
import java.util.concurrent.*
import org.json.*

/**
 * A vault of this phone. The first one has no id: it is where it has always been, and an earlier version of Plancia
 * still finds it. The others have a folder each. `entry` = its line in the list.
 */
class Vault(c: Context, private val p: Preferences, @Volatile var entry: JSONObject, isNew: Boolean = false) {
    val id = entry.s("id")
    private val place = if (id.isEmpty()) "" else "archivi/$id"
    val dir = File(c.filesDir, place)
    val file = File(dir, "archivio.plancia")
    /** The fingerprint: a file and a key of its own in the security chip. */
    val print = File(dir, "impronta.json")
    val alias = if (id.isEmpty()) "impronta" else "impronta-$id"
    /** Where Headscale keeps this phone's identity. */
    val home = File(c.noBackupFilesDir, place)
    /** Being added: until its file has been opened there is nothing of it on the phone. */
    @Volatile var isNew = isNew
    val name
        get() = entry.name

    val color
        get() = entry.s("color")

    /** The file on the drive. */
    val uri
        get() = if (id.isEmpty()) p.uri else entry.s("uri")

    val fileName
        get() = if (id.isEmpty()) p.fileName else entry.s("file")
}

/**
 * The vaults of this phone, for example "Work" and "Private": only one is open at a time. `archivi.json` holds their
 * names and colours, which one was opened last and the files of the others; it appears with the second one. The same
 * rules as src-tauri/src/vaults.rs.
 */
class Vaults(private val c: Context, private val p: Preferences) {
    private val list = File(c.filesDir, "archivi.json")
    private val known = HashMap<String, Vault>()
    private var last = ""
    /** This window has made way for another vault: what is still under way for it must not write any more. */
    private var over = false

    /** Those on the list, the first one included. */
    @Volatile
    var all: List<Vault> = emptyList()
        private set

    /** With one vault its name says nothing. */
    val several
        get() = all.size > 1

    init {
        synchronized(LOCK) {
            show(
                try {
                    read()
                } catch (e: IOException) {
                    recovered()
                }
            )
        }
    }

    // ---------- the list ----------
    private fun entry(id: String, name: String) = JSONObject().put("id", id).put("name", name)

    private fun entries(b: JSONObject): MutableList<JSONObject> =
        b.getJSONArray("vaults").let { l -> MutableList(l.length()) { l.getJSONObject(it) } }

    /** An id ends up in a path: nothing but what `add` makes, and none twice. The first vault is always there. */
    private fun tidy(b: JSONObject): JSONObject {
        val l = b.optJSONArray("vaults") ?: JSONArray()
        val ids = HashSet<String>()
        val good =
            (0 until l.length()).mapNotNull(l::optJSONObject).filter {
                (it.opt("id") == "" || ID.matches(it.s("id"))) && ids.add(it.s("id"))
            }
        val first = if ("" in ids) emptyList() else listOf(entry("", T.r("Principale")))
        return b.put("vaults", JSONArray(first + good))
    }

    private fun read(): JSONObject =
        if (!list.exists()) tidy(JSONObject())
        else
            try {
                tidy(JSONObject(list.readText()))
            } catch (e: JSONException) {
                recovered()
            }

    /** The list can't be read: the folders say which vaults there are. */
    private fun recovered(): JSONObject {
        val ids = File(c.filesDir, "archivi").list().orEmpty().filter { ID.matches(it) }.sorted()
        val l = ids.filter { Vault(c, p, entry(it, "")).file.exists() }
        return tidy(
            JSONObject().put("vaults", JSONArray(l.mapIndexed { i, id -> entry(id, T.r("Archivio {0}", i + 2)) }))
        )
    }

    private fun show(b: JSONObject) {
        last = b.s("last")
        all =
            entries(b)
                .filter { it.s("id").isEmpty() || !it.optBoolean("hidden") }
                .map { e -> known.getOrPut(e.s("id")) { Vault(c, p, e) }.also { it.entry = e } }
    }

    private fun check() {
        if (over) throw Exception(T.r("Annullato"))
    }

    /** What a later version wrote and this one doesn't know stays. */
    private fun <R> change(perform: (MutableList<JSONObject>, JSONObject) -> R): R =
        synchronized(LOCK) {
            check()
            val b = read()
            val was = if (list.exists()) b.toString() else ""
            val l = entries(b)
            val r = perform(l, b)
            b.put("vaults", JSONArray(l))
            if (b.toString() != was) replace(list, b.toString(1))
            show(b)
            r
        }

    private fun List<JSONObject>.of(v: Vault) =
        find { it.s("id") == v.id && !it.optBoolean("hidden") }
            ?: throw Exception(T.r("Questo archivio non è più nell'elenco"))

    private fun goodName(l: List<JSONObject>, id: String?, name: String): String {
        val n = name.trim().replace(Regex("\\s+"), " ")
        if (n.isEmpty() || n.codePointCount(0, n.length) > 40 || n.any(Char::isISOControl))
            throw Exception(T.r("Scrivi un nome per l'archivio, fino a 40 caratteri"))
        if (l.any { !it.optBoolean("hidden") && it.s("id") != id && it.name.lowercase() == n.lowercase() })
            throw Exception(T.r("C'è già un archivio che si chiama così"))
        return n
    }

    // ---------- which one ----------
    /** `id` = the one that was in front, if the window is made again. Otherwise the last one opened. */
    fun chosen(id: String?): Vault =
        all.find { it.id == id } ?: all.find { it.id == last && it.file.exists() } ?: all.first { it.id.isEmpty() }

    /** A phone with one vault doesn't need the list. */
    fun opened(v: Vault) {
        if (list.exists() && last != v.id) change { _, b -> b.put("last", v.id) }
    }

    fun close() = synchronized(LOCK) { over = true }

    // ---------- to add, change and take away ----------
    /**
     * With the name of one taken off the list, that one comes back. Otherwise a new one, which so far exists only here.
     */
    fun add(name: String, color: String): Vault {
        val l = synchronized(LOCK) { entries(read()) }
        val n = goodName(l, null, name)
        val back = l.find { it.optBoolean("hidden") && it.name.lowercase() == n.lowercase() }
        if (back != null) {
            change { now, _ -> now.find { it.s("id") == back.s("id") }?.put("hidden", null)?.put("color", color) }
            return all.find { it.id == back.s("id") } ?: throw Exception(T.r("Questo archivio non è più nell'elenco"))
        }
        val id = ByteArray(6).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        return Vault(c, p, entry(id, n).put("color", color), true)
    }

    /** The one being added, if the window is made again in the meantime. */
    fun again(entry: String) = runCatching {
        JSONObject(entry)
    }
        .getOrNull()
        ?.takeIf { ID.matches(it.s("id")) }
        ?.let { Vault(c, p, it, true) }

    fun edit(v: Vault, name: String, color: String) = change { l, _ ->
        l.of(v).put("name", goodName(l, v.id, name)).put("color", color)
    }

    /**
     * Takes a vault off the list. Its copy on the phone stays, and its file on the drive is free again. `open` = the
     * one in use.
     */
    fun remove(v: Vault, open: Vault) {
        if (v.id.isEmpty() || v.id == open.id) throw Exception(T.r("Prima chiudi questo archivio"))
        val uri = v.uri
        change { l, _ ->
            val e = l.of(v)
            if (v.file.exists()) e.put("hidden", true).put("uri", null).put("file", null)
            else {
                l.remove(e)
                forget(v)
            }
        }
        letGo(uri)
    }

    private fun forget(v: Vault) {
        // The first one's folder is that of everything.
        if (v.id.isEmpty()) return
        v.dir.deleteRecursively()
        v.home.deleteRecursively()
    }

    /** The user thought better of adding it: nothing of it is left. */
    fun discard(v: Vault) {
        synchronized(LOCK) {
            if (!v.isNew) change { l, _ -> l.removeAll { it.s("id") == v.id } }
            forget(v)
            over = true
        }
        letGo(v.uri)
    }

    // ---------- the files ----------
    /** A new vault gets its place on the phone and on the list with the first save, all at once. */
    fun save(v: Vault, t: String) {
        synchronized(LOCK) {
            check()
            v.dir.mkdirs()
            if (!v.isNew) return replace(v.file, t)
            try {
                replace(v.file, t)
                known[v.id] = v
                change { l, _ -> l.add(v.entry) }
                v.isNew = false
            } catch (e: Exception) {
                forget(v)
                throw e
            }
        }
    }

    fun readDrive(uri: String): String {
        if (uri.isEmpty()) throw Exception(T.r("Nessun file scelto sul drive."))
        return readAll(c.contentResolver.openInputStream(Uri.parse(uri)))
    }

    private fun salt(t: String?) = t?.let { runCatching { Motore.kdf(it).kdfId }.getOrNull() }

    private fun salt(v: Vault) = salt(if (v.file.exists()) v.file.readText() else null)

    /**
     * Refuses a file that is already another vault's: their servers would mix. The same file can have another address,
     * but inside it has the same salt. The password may have changed on the PC: then only the drive has the new one.
     */
    fun free(v: Vault, uri: String, t: String?) {
        val salt = salt(t)
        fun there(x: Vault) =
            try {
                CompletableFuture.supplyAsync { readDrive(x.uri) }.get(10, TimeUnit.SECONDS)
            } catch (e: Exception) {
                null
            }
        val others = all.filter { it.id != v.id }
        // A copy of this very vault, back on the list without a file on the drive, takes nothing away from it.
        val mine = salt != null && salt == salt(v)
        (others.find { it.uri == uri }
                ?: salt?.let { s ->
                    others.find { salt(it) == s && !(mine && it.uri.isEmpty()) } ?: others.find { salt(there(it)) == s }
                })
            ?.let {
                throw Exception(
                    T.r(
                        "Questo file è già dell'archivio \"{0}\": due archivi nello stesso file si mescolerebbero",
                        it.name,
                    )
                )
            }
    }

    /** From now on this is the vault's file on the drive. */
    fun link(v: Vault, uri: String, file: String) {
        val before = v.uri
        synchronized(LOCK) {
            check()
            if (v.id.isEmpty()) {
                p.uri = uri
                p.fileName = file
            } else if (v.isNew) v.entry = JSONObject(v.entry.toString()).put("uri", uri).put("file", file)
            else change { l, _ -> l.of(v).put("uri", uri).put("file", file) }
        }
        if (before != uri) letGo(before)
    }

    /** Gives back the permission for a file that no vault uses. */
    fun letGo(uri: String) {
        val used = runCatching { synchronized(LOCK) { entries(read()).map { it.s("uri") } + p.uri } }.getOrNull()
        if (used == null || uri in used) return
        for (x in c.contentResolver.persistedUriPermissions.filter { it.uri.toString() == uri }) runCatching {
            val read = if (x.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
            val write = if (x.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
            c.contentResolver.releasePersistableUriPermission(x.uri, read or write)
        }
    }

    companion object {
        private val ID = Regex("[0-9a-f]{12}")
        /** One writes at a time, also when a window is going and another is already there. */
        private val LOCK = Any()

        /** The whole file or nothing: half a file must never take the place of a good one. */
        private fun replace(f: File, t: String) {
            val x = File(f.parentFile, f.nameWithoutExtension + ".tmp")
            FileOutputStream(x).use {
                it.write(t.toByteArray())
                it.fd.sync()
            }
            if (!x.renameTo(f)) throw IOException(T.r("Salvataggio non riuscito"))
        }
    }
}
