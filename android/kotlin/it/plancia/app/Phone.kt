package it.plancia.app

import android.app.Activity
import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.PersistableBundle
import android.provider.OpenableColumns
import java.io.*
import java.util.concurrent.*

/** What stays on this phone, outside the vault. */
class Preferences(c: Context) {
    private val p = c.getSharedPreferences("plancia", Context.MODE_PRIVATE)
    /** Minutes away from the app before the lock. */
    var lockPage
        get() = p.getInt("blocco", 5)
        set(n) = p.edit().putInt("blocco", n.coerceIn(1, 60)).apply()

    /** Experimental post-quantum methods. */
    var pqc
        get() = p.getBoolean("pqc", false)
        set(s) {
            p.edit().putBoolean("pqc", s).apply()
            Ssh.pqc = s
        }

    init {
        Ssh.pqc = pqc
    }

    var screenshots
        get() = p.getBoolean("schermate", false)
        set(s) = p.edit().putBoolean("schermate", s).apply()

    /** The first vault's file on the drive. That of the others is in the list, see `Vaults`. */
    var uri
        get() = p.getString("uri", "")!!
        set(s) = p.edit().putString("uri", s).apply()

    var fileName
        get() = p.getString("name", "")!!
        set(s) = p.edit().putString("name", s).apply()

    /** Both are written down before anything else happens, or stay as they were. */
    fun choose(file: DriveFile) {
        val before = DriveFile(uri, fileName)
        fun write(f: DriveFile) = p.edit().putString("uri", f.uri).putString("name", f.name).commit()
        if (write(file)) return
        write(before)
        throw IOException(T.r("Salvataggio non riuscito"))
    }

    var askNotifications
        get() = p.getBoolean("notif", false)
        set(s) = p.edit().putBoolean("notif", s).apply()

    var language
        get() = p.getString("lang", "auto")!!
        set(s) = p.edit().putString("lang", s).apply()

    var fontSize
        get() = p.getInt("size", 13)
        set(n) = p.edit().putInt("size", n.coerceIn(8, 24)).apply()

    /** Updates: when they were last looked for and the last version offered. */
    var checkedAt
        get() = p.getLong("cercato", 0)
        set(n) = p.edit().putLong("cercato", n).apply()

    var proposed
        get() = p.getString("proposta", "")!!
        set(s) = p.edit().putString("proposta", s).apply()
}

fun readAll(i: InputStream?): String {
    if (i == null) throw IOException(T.r("File non leggibile"))
    val o = ByteArrayOutputStream()
    i.use {
        val b = ByteArray(16384)
        while (true) {
            val n = it.read(b)
            if (n < 0) break
            o.write(b, 0, n)
            if (o.size() > 32 shl 20) throw IOException(T.r("File troppo grande"))
        }
    }
    return String(o.toByteArray(), Charsets.UTF_8)
}

fun ContentResolver.column(u: Uri, c: String): String? =
    try {
        query(u, arrayOf(c), null, null, null)?.use { q: Cursor ->
            if (q.moveToFirst() && !q.isNull(0)) q.getString(0) else null
        }
    } catch (e: RuntimeException) {
        null
    }

/** The vault on the phone and the one chosen on the drive, any of those Android can open. */
class Disk(private val c: Context, private val vaults: Vaults, private val vault: Vault) : Storage {
    override fun read() = if (vault.file.exists()) readAll(FileInputStream(vault.file)) else null

    override fun save(t: String, first: () -> Unit) = vaults.save(vault, t, first)

    override fun readDrive() = vaults.readDrive(vault.next?.uri ?: vault.uri)

    override fun check(t: String) = vaults.free(vault, vault.next?.uri ?: vault.uri, t)

    override val undecided
        get() = vault.next != null

    override fun keep() = vaults.keep(vault)

    override fun back() = vaults.back(vault)

    override fun writeDrive(t: String) {
        val u = Uri.parse(vault.uri)
        val r = c.contentResolver
        val o =
            try {
                r.openOutputStream(u, "wt")
            } catch (e: Exception) {
                if (e is FileNotFoundException || e is IllegalArgumentException || e is UnsupportedOperationException)
                    r.openOutputStream(u, "rwt")
                else throw e
            }
        (o ?: throw IOException(T.r("Questo drive non permette di scrivere il file: scegline un altro"))).use {
            it.write(t.toByteArray())
        }
    }

    /** If the file is another vault's nothing changes. What can't be read now is looked at before it is used. */
    fun picked(u: Uri) {
        val f = DriveFile("$u", c.contentResolver.column(u, OpenableColumns.DISPLAY_NAME) ?: "archivio")
        val t = runCatching { vaults.readDrive(f.uri) }.getOrNull()
        vaults.free(vault, f.uri, t)
        vaults.choose(vault, f, t)
    }
}

/** The fingerprint windows answer later: here one waits, because the vault works on its own thread. */
class FingerprintSensor(a: Activity, v: Vault, who: () -> String?) : Fingerprints {
    private val f = if (Finger.here()) Finger(a, v.print, v.alias, who) else null

    /** Why it can't be used. Empty = it can. */
    fun missing() = f?.missing() ?: "vecchio"

    fun add() {
        f?.add()
    }

    override fun state(kdf: String) = f?.state(kdf) ?: "no"

    private fun askSensor(perform: (Finger.Done) -> Unit): ByteArray? {
        val r = CompletableFuture<ByteArray?>()
        perform(Finger.Done { v, e -> if (e != null) r.completeExceptionally(Exception(e)) else r.complete(v) })
        return try {
            r.get(5, TimeUnit.MINUTES)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: TimeoutException) {
            null
        }
    }

    override fun turnOn(key: ByteArray, kdf: String) {
        f?.let { x -> askSensor { x.on(key, kdf, it) } }
    }

    override fun open(kdf: String) = f?.let { x -> askSensor { x.open(kdf, it) } }

    override fun passwordTyped(kdf: String) {
        runCatching { f?.typed(kdf) }
    }

    override fun turnOff() {
        f?.off()
    }
}

object ClipboardText {
    fun read(c: Context): String =
        try {
            c.getSystemService(ClipboardManager::class.java).primaryClip?.let {
                if (it.itemCount == 0) "" else it.getItemAt(0).coerceToText(c).toString()
            } ?: ""
        } catch (e: RuntimeException) {
            ""
        }

    /** Marked as confidential: the system doesn't show a preview of it and keyboards don't keep it. */
    fun write(c: Context, t: String) {
        val d = ClipData.newPlainText("Plancia", t)
        d.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        c.getSystemService(ClipboardManager::class.java).setPrimaryClip(d)
    }
}
