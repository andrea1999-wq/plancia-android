package it.plancia.app

import android.content.*
import android.net.Uri
import java.io.*
import java.security.SecureRandom
import java.util.concurrent.*
import org.json.*

/** A file on the drive: its address and its name. */
class DriveFile(val uri: String, val name: String)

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

    /** Chosen in its place. As long as nobody knows whether this vault is in it, the one above stays. */
    @Volatile var next: DriveFile? = null
    /** Being added next to the only one there is: the name and the colour which that one gets with it. */
    val first: JSONObject?
        get() = entry.optJSONObject("first")

    /** The name of the one in use, the chosen one included. */
    val fileName
        get() = next?.name ?: if (id.isEmpty()) p.fileName else entry.s("file")
}

/** The name for a new vault is that of one taken off the list. */
class TakenOff :
    Exception(
        T.r(
            "Un archivio con questo nome è stato tolto dall'elenco. Puoi riprenderlo con la password che aveva, poi ricolleghi il suo file. Per un altro archivio scegli un altro nome."
        )
    )

/**
 * The vaults of this phone, for example "Work" and "Private": only one is open at a time. `archivi.json` holds their
 * names and colours, which one was opened last and the files of the others; it appears with the second one. The same
 * rules as src-tauri/src/vaults.rs.
 */
class Vaults(private val c: Context, private val p: Preferences) {
    private val list = File(c.filesDir, "archivi.json")
    private val known = HashMap<String, Vault>()
    /** Those off the list too. */
    private var ids: Set<String> = emptySet()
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
    /**
     * `at` = when name and colour were chosen, see `agree`: 0 = nobody has, 1 = only what it was called here at first.
     */
    private fun entry(id: String, name: String, at: Long = 0) =
        JSONObject().put("id", id).put("name", name).put("at", at)

    private val JSONObject.at
        get() = optLong("at", 1)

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
        ids = entries(b).map { it.s("id") }.toSet()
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

    private fun List<JSONObject>.off(name: String) = find {
        it.optBoolean("hidden") && it.name.lowercase() == name.lowercase()
    }

    /** `id` = whose name it will be, null = that of a new one. */
    private fun goodName(l: List<JSONObject>, id: String?, name: String): String {
        val n = name.trim().replace(Regex("\\s+"), " ")
        if (n.isEmpty() || n.codePointCount(0, n.length) > 40 || n.any(Char::isISOControl))
            throw Exception(T.r("Scrivi un nome per l'archivio, fino a 40 caratteri"))
        if (l.any { !it.optBoolean("hidden") && it.s("id") != id && it.name.lowercase() == n.lowercase() })
            throw Exception(T.r("C'è già un archivio che si chiama così"))
        // `add` would no longer find the one that was taken off.
        if (id != null && l.off(n) != null)
            throw Exception(T.r("Questo nome è di un archivio tolto dall'elenco: scegline un altro"))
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
    /** The first vault's. Nobody gave it one? Then it is in the language of now. */
    fun firstName(): String =
        synchronized(LOCK) { runCatching { entries(read()) }.getOrNull() ?: all.map { it.entry } }
            .first { it.s("id").isEmpty() }
            .name

    /** The first colour that no vault has, "" = all are taken. Alone, the first vault gets its own with the second. */
    fun freeColor(): String {
        val used = all.map { it.color }.map { if (several) it else it.ifEmpty { Colors.PROPOSED[0] } }
        return Colors.PROPOSED.find { it !in used } ?: ""
    }

    /**
     * With the name of one taken off the list, that one comes back: `back` = the user has been told, and wants it.
     * Otherwise a new one, which so far exists only here. `first` = what the first vault is called from now on: until
     * then it was alone, and its name said nothing. That and a colour it gets together with the new one, or not at all.
     */
    fun add(name: String, color: String, first: String? = null, back: Boolean = false): Vault {
        val l = synchronized(LOCK) { entries(read()) }
        val one = l.first { it.s("id").isEmpty() }
        if (first != null) {
            val n = goodName(l, "", first)
            if (n != one.name) one.put("at", System.currentTimeMillis())
            one.put("name", n)
            if (one.s("color").isEmpty()) one.put("color", Colors.PROPOSED.first { it != color })
        }
        val n = goodName(l, null, name)
        val given = if (first == null) null else entry("", one.name, one.at).put("color", one.s("color"))
        val off = l.off(n)
        if (off != null) {
            if (!back) throw TakenOff()
            change { now, _ ->
                now.find { it.s("id") == off.s("id") }?.put("hidden", null)?.put("color", color)
                give(now, given)
            }
            return all.find { it.id == off.s("id") } ?: throw Exception(T.r("Questo archivio non è più nell'elenco"))
        }
        val id = ByteArray(6).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        return Vault(c, p, entry(id, n, 1).put("color", color).put("first", given), true)
    }

    private fun give(l: List<JSONObject>, first: JSONObject?) {
        if (first != null)
            l.first { it.s("id").isEmpty() }.put("name", first.name).put("color", first.s("color")).put("at", first.at)
    }

    /**
     * The one being added, if the window is made again in the meantime. Android may have kept this from before it was
     * finished: then it is one like the others, and perhaps already off the list.
     */
    fun again(entry: String): Vault? {
        val e = runCatching { JSONObject(entry) }.getOrNull()?.takeIf { ID.matches(it.s("id")) } ?: return null
        return all.find { it.id == e.s("id") } ?: if (e.s("id") in ids) null else Vault(c, p, e, true)
    }

    fun edit(v: Vault, name: String, color: String) = change { l, _ ->
        val e = l.of(v)
        e.put("name", goodName(l, v.id, name))
            .put("color", color)
            .put("at", maxOf(System.currentTimeMillis(), e.at + 1))
    }

    /** Do the list and the vault say something different about its name? `own` = what the vault says. */
    fun differ(v: Vault, own: JSONObject?) = several && !v.isNew && v.entry.at != (own?.optLong("updatedAt") ?: 0)

    /**
     * Name and colour travel with the vault, so that it is called the same on every device. The list has them too, for
     * when it is locked. The newer of the two counts. Returns what has to be written in the vault, or null. The same as
     * `agree` in src-tauri/src/vaults.rs.
     */
    fun agree(v: Vault, own: JSONObject?): JSONObject? {
        val at = own?.optLong("updatedAt") ?: 0
        if (v.entry.at > at)
            return if (v.name == T.r("Principale")) null
            else JSONObject().put("id", LABEL).put("type", LABEL).put("name", v.name).put("color", v.color)
        change { l, _ ->
            val e = l.of(v).put("at", at)
            // Another vault may be called like that on this phone: then the name from here stays.
            runCatching { goodName(l, v.id, own!!.name) }.onSuccess { e.put("name", it) }
            own?.s("color")?.let { if (it.isEmpty() || Colors.named(it) != null) e.put("color", it) }
        }
        return null
    }

    /** Why this one can't be taken off the list now, or null. `open` = the one in use. */
    fun stays(v: Vault, open: Vault) =
        when (v.id) {
            // Its folder is the app's own.
            "" -> T.r("Il primo archivio resta sempre nell'elenco: lo usano anche le versioni precedenti di Plancia.")
            open.id -> T.r("Per toglierlo dall'elenco apri prima un altro archivio.")
            else -> null
        }

    /**
     * Takes a vault off the list. Its copy on the phone stays, and its file on the drive is free again. `open` = the
     * one in use.
     */
    fun remove(v: Vault, open: Vault) {
        stays(v, open)?.let { throw Exception(it) }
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
    /**
     * A new vault gets its place on the phone and on the list with the first save, all at once. `first`: see `Storage`.
     */
    fun save(v: Vault, t: String, first: () -> Unit = {}) {
        synchronized(LOCK) {
            check()
            v.dir.mkdirs()
            if (!v.isNew) return replace(v.file, t, first)
            try {
                replace(v.file, t, first)
                known[v.id] = v
                change { l, _ ->
                    give(l, v.first)
                    l.add(JSONObject(v.entry.toString()).apply { remove("first") })
                }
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
     * but inside it has the same salt, and so has a copy. The password may have changed on the PC: then only the drive
     * has the new one.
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
        fun called(x: Vault) = v.first?.takeIf { x.id.isEmpty() }?.name ?: x.name
        // A copy of this very vault, back on the list without a file on the drive, takes nothing away from it.
        val mine = salt != null && salt == salt(v)
        others
            .find { it.uri == uri }
            ?.let {
                throw Exception(
                    T.r(
                        "Questo file è già dell'archivio \"{0}\": due archivi nello stesso file si mescolerebbero",
                        called(it),
                    )
                )
            }
        if (salt == null) return
        (others.find { salt(it) == salt && !(mine && it.uri.isEmpty()) } ?: others.find { salt(there(it)) == salt })
            ?.let {
                throw Exception(
                    T.r(
                        "In questo file c'è l'archivio \"{0}\", che hai già qui. Se ne vuoi una copia separata, cambia prima la password principale di uno dei due",
                        called(it),
                    )
                )
            }
    }

    /**
     * Chosen by the user, `t` = what is in it if it can be read. It is the vault's at once if that is certain: there is
     * nothing of the vault here yet, or the salt is the same. Otherwise only the password says what is in it. Android's
     * permission lasts beyond a restart only if it is taken here.
     */
    fun choose(v: Vault, f: DriveFile, t: String?) {
        val certain = !v.file.exists() || f.uri == v.uri || t != null && salt(t) == salt(v)
        val before = v.next
        synchronized(LOCK) {
            check()
            hold(Uri.parse(f.uri))
            if (certain) link(v, f.uri, f.name)
            v.next = if (certain) null else f
        }
        if (before != null && before.uri != f.uri) letGo(before.uri)
    }

    /** The one chosen last is the vault's. */
    fun keep(v: Vault) {
        val f = v.next ?: return
        link(v, f.uri, f.name)
        v.next = null
    }

    /** It isn't: the one of before is in use again. */
    fun back(v: Vault) {
        val f = v.next ?: return
        v.next = null
        letGo(f.uri)
    }

    private fun hold(u: Uri) {
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        try {
            c.contentResolver.takePersistableUriPermission(u, read or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (e: SecurityException) {
            c.contentResolver.takePersistableUriPermission(u, read)
        }
    }

    /** From now on this is the vault's file on the drive. */
    fun link(v: Vault, uri: String, file: String) {
        val before = v.uri
        synchronized(LOCK) {
            check()
            if (v.id.isEmpty()) p.choose(DriveFile(uri, file))
            else if (v.isNew) v.entry = JSONObject(v.entry.toString()).put("uri", uri).put("file", file)
            else change { l, _ -> l.of(v).put("uri", uri).put("file", file) }
        }
        if (before != uri) letGo(before)
    }

    /** Those of the vaults off the list too. Null = the list can't be read, and so nobody knows. */
    private fun used(): List<String>? = runCatching {
        val l = if (list.exists()) JSONObject(list.readText()).getJSONArray("vaults") else JSONArray()
        (0 until l.length()).mapNotNull(l::optJSONObject).map { it.s("uri") } + p.uri
    }
        .getOrNull()

    /** Gives back the permission for a file that no vault uses. Null = for every one of these. */
    fun letGo(uri: String?) {
        synchronized(LOCK) {
            val used = used() ?: return
            val held = c.contentResolver.persistedUriPermissions
            for (x in held.filter { "${it.uri}" !in used && (uri == null || "${it.uri}" == uri) }) {
                val read = if (x.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
                val write = if (x.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
                runCatching { c.contentResolver.releasePersistableUriPermission(x.uri, read or write) }
            }
        }
    }

    companion object {
        private val ID = Regex("[0-9a-f]{12}")
        /** One writes at a time, also when a window is going and another is already there. */
        private val LOCK = Any()

        /**
         * The whole file or nothing: half a file must never take the place of a good one. `first` = as soon as it is
         * all there, before it takes that place.
         */
        private fun replace(f: File, t: String, first: () -> Unit = {}) {
            val x = File(f.parentFile, f.nameWithoutExtension + ".tmp")
            FileOutputStream(x).use {
                it.write(t.toByteArray())
                it.fd.sync()
            }
            first()
            if (!x.renameTo(f)) throw IOException(T.r("Salvataggio non riuscito"))
        }
    }
}
