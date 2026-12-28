package it.plancia.app

import android.app.Activity
import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.PersistableBundle
import android.provider.OpenableColumns
import java.io.*
import java.util.concurrent.*

/** Quello che resta su questo telefono, fuori dall'archivio. */
class Preferenze(c: Context) {
    private val p = c.getSharedPreferences("plancia", Context.MODE_PRIVATE)
    /** Minuti fuori dall'app prima del blocco. */
    var blocco get() = p.getInt("blocco", 5); set(n) = p.edit().putInt("blocco", n.coerceIn(1, 60)).apply()
    var schermate get() = p.getBoolean("schermate", false); set(s) = p.edit().putBoolean("schermate", s).apply()
    var uri get() = p.getString("uri", "")!!; set(s) = p.edit().putString("uri", s).apply()
    var nomeFile get() = p.getString("name", "")!!; set(s) = p.edit().putString("name", s).apply()
    var notifiche get() = p.getBoolean("notif", false); set(s) = p.edit().putBoolean("notif", s).apply()
    var lingua get() = p.getString("lang", "auto")!!; set(s) = p.edit().putString("lang", s).apply()
    var corpo get() = p.getInt("size", 13); set(n) = p.edit().putInt("size", n.coerceIn(8, 24)).apply()
    /** Aggiornamenti: quando si è cercato l'ultima volta e l'ultima versione proposta. */
    var cercato get() = p.getLong("cercato", 0); set(n) = p.edit().putLong("cercato", n).apply()
    var proposta get() = p.getString("proposta", "")!!; set(s) = p.edit().putString("proposta", s).apply()
}

fun leggiTutto(i: InputStream?): String {
    if (i == null) throw IOException(T.r("File non leggibile"))
    val o = ByteArrayOutputStream(); i.use { val b = ByteArray(16384); while (true) { val n = it.read(b); if (n < 0) break; o.write(b, 0, n); if (o.size() > 32 shl 20) throw IOException(T.r("File troppo grande")) } }
    return String(o.toByteArray(), Charsets.UTF_8)
}
fun ContentResolver.colonna(u: Uri, c: String): String? = try { query(u, arrayOf(c), null, null, null)?.use { q: Cursor -> if (q.moveToFirst() && !q.isNull(0)) q.getString(0) else null } } catch (e: RuntimeException) { null }

/** L'archivio sul telefono e quello scelto sul drive, uno qualunque di quelli che Android sa aprire. */
class Disco(private val c: Context, private val p: Preferenze) : Deposito {
    private val f = File(c.filesDir, "archivio.plancia")
    override fun leggi() = if (f.exists()) leggiTutto(FileInputStream(f)) else null
    override fun salva(t: String) { val x = File(c.filesDir, "archivio.tmp"); FileOutputStream(x).use { it.write(t.toByteArray()); it.fd.sync() }; if (!x.renameTo(f)) throw IOException(T.r("Salvataggio non riuscito")) }
    override fun leggiDrive() = leggiTutto(c.contentResolver.openInputStream(Uri.parse(p.uri)))
    override fun scriviDrive(t: String) {
        val u = Uri.parse(p.uri); val r = c.contentResolver
        val o = try { r.openOutputStream(u, "wt") } catch (e: Exception) { if (e is FileNotFoundException || e is IllegalArgumentException || e is UnsupportedOperationException) r.openOutputStream(u, "rwt") else throw e }
        (o ?: throw IOException(T.r("Questo drive non permette di scrivere il file: scegline un altro"))).use { it.write(t.toByteArray()) }
    }
    /** Tiene il permesso sul file scelto anche dopo un riavvio. Restituisce il nome. */
    fun scelto(u: Uri): String {
        val leggi = Intent.FLAG_GRANT_READ_URI_PERMISSION
        try { c.contentResolver.takePersistableUriPermission(u, leggi or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: SecurityException) { c.contentResolver.takePersistableUriPermission(u, leggi) }
        p.uri = u.toString(); p.nomeFile = c.contentResolver.colonna(u, OpenableColumns.DISPLAY_NAME) ?: "archivio"; return p.nomeFile
    }
}

/** Le finestre dell'impronta rispondono dopo: qui si aspetta, perché l'archivio lavora sul suo filo. */
class Dita(a: Activity) : Impronte {
    private val f = if (Finger.here()) Finger(a) else null
    /** Perché non si può usare. Vuoto = si può. */
    fun manca() = f?.missing() ?: "vecchio"
    fun aggiungi() { f?.add() }
    override fun stato(kdf: String) = f?.state(kdf) ?: "no"
    private fun aspetta(fai: (Finger.Done) -> Unit): ByteArray? {
        val r = CompletableFuture<ByteArray?>(); fai(Finger.Done { v, e -> if (e != null) r.completeExceptionally(Exception(e)) else r.complete(v) })
        return try { r.get(5, TimeUnit.MINUTES) } catch (e: ExecutionException) { throw e.cause ?: e } catch (e: TimeoutException) { null }
    }
    override fun accendi(chiave: ByteArray, kdf: String) { f?.let { x -> aspetta { x.on(chiave, kdf, it) } } }
    override fun apri(kdf: String) = f?.let { x -> aspetta { x.open(kdf, it) } }
    override fun scritta(kdf: String) { runCatching { f?.typed(kdf) } }
    override fun spegni() { f?.off() }
}

object Appunti {
    fun leggi(c: Context): String = try { c.getSystemService(ClipboardManager::class.java).primaryClip?.let { if (it.itemCount == 0) "" else it.getItemAt(0).coerceToText(c).toString() } ?: "" } catch (e: RuntimeException) { "" }
    /** Marcato come riservato: il sistema non ne mostra l'anteprima e le tastiere non lo conservano. */
    fun scrivi(c: Context, t: String) { val d = ClipData.newPlainText("Plancia", t); d.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }; c.getSystemService(ClipboardManager::class.java).setPrimaryClip(d) }
}
