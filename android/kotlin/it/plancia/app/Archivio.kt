package it.plancia.app

import java.util.concurrent.Executor
import org.json.JSONObject

/** Dove stanno i file: il telefono e il drive. Tutte le funzioni possono far aspettare. */
interface Deposito { fun leggi(): String?; fun salva(t: String); fun leggiDrive(): String; fun scriviDrive(t: String) }
/** Sblocco con l'impronta, senza la finestra di Android. */
interface Impronte { fun stato(kdf: String): String; fun accendi(chiave: String, kdf: String); fun apri(kdf: String): String?; fun scritta(kdf: String); fun spegni() }

/**
 * Copia sul telefono sempre utilizzabile, unita al file sul drive voce per voce: stessa logica del PC.
 * `fondo` fa un lavoro alla volta. Le voci sono JSON così come arrivano: quello che questa versione non conosce resta com'è, e non si modificano mai sul posto.
 */
class Archivio(private val dep: Deposito, private val dita: Impronte, private val fondo: Executor, private val cambiato: () -> Unit) {
    enum class Stato { CARICA, NUOVO, BLOCCATO, APERTO }
    enum class Sync { OK, ERRORE, PASSWORD, LAVORO }
    @Volatile var stato = Stato.CARICA; private set
    @Volatile var sync = Sync.LAVORO; private set
    @Volatile var messaggio = ""; private set
    @Volatile var impronta = "no"; private set
    /** L'impronta si chiede da sola una volta per blocco, e mai dopo un blocco voluto dall'utente. */
    @Volatile var proponi = true
    @Volatile private var voci: List<JSONObject> = emptyList()
    @Volatile private var chiave: Chiave? = null
    @Volatile private var password = ""
    @Volatile private var testo: String? = null
    /** Cambia a ogni blocco e sblocco: un lavoro cominciato prima non deve toccare l'archivio di adesso. */
    @Volatile private var era = 0
    private val nodo = Any()

    fun guarda() { impronta = testo?.let { runCatching { dita.stato(Motore.kdf(it).kdfId) }.getOrDefault("no") } ?: "no" }
    fun avvia() { testo = dep.leggi(); guarda(); stato = if (testo == null) Stato.NUOVO else Stato.BLOCCATO; cambiato() }

    fun tutte(tipo: String) = voci.filter { it.optString("type") == tipo && !it.optBoolean("deleted") }
    fun voce(id: String?) = if (id.isNullOrEmpty()) null else voci.find { it.optString("id") == id && !it.optBoolean("deleted") }

    // ---------- sblocco: da chiamare su `fondo` ----------
    private fun entra(v: List<JSONObject>, u: Chiave, pw: String) { synchronized(nodo) { era++; voci = v; chiave = u; password = pw; stato = Stato.APERTO }; cambiato() }
    /** La password è stata appena scritta: i 30 giorni ripartono, e se era cambiata l'impronta passa a quella nuova. */
    private fun scritta(u: Chiave) {
        guarda(); val k = u.kdf.kdfId
        when (impronta) { "vecchio" -> runCatching { dita.accendi(u.chiave, k) }; "acceso", "scaduto" -> dita.scritta(k) }
        guarda(); cambiato()
    }
    fun sblocca(pw: String) { val f = testo!!; val kdf = Motore.kdf(f); val u = Chiave(Motore.deriva(pw, kdf), kdf); entra(Motore.apri(f, u), u, pw); scritta(u); sincronizza() }
    /** Falso = l'utente ha annullato. */
    fun sbloccaImpronta(): Boolean = try {
        val f = testo!!; val kdf = Motore.kdf(f); val k = dita.apri(kdf.kdfId)
        if (k == null) false else { val u = Chiave(k, kdf); entra(Motore.apri(f, u), u, ""); sincronizza(); true }
    } finally { guarda(); cambiato() }
    fun accendiImpronta(pw: String) { val f = testo!!; val kdf = Motore.kdf(f); val u = Chiave(Motore.deriva(pw, kdf), kdf); Motore.apri(f, u); try { dita.accendi(u.chiave, kdf.kdfId) } finally { guarda(); cambiato() } }
    fun spegniImpronta() { dita.spegni(); guarda(); cambiato() }
    /** Primo avvio: il file scelto sul drive diventa anche quello del telefono. */
    fun adotta(pw: String) { val f = dep.leggiDrive(); val kdf = Motore.kdf(f); val u = Chiave(Motore.deriva(pw, kdf), kdf); val v = Motore.apri(f, u); salva(v, u); entra(v, u, pw); sync = Sync.OK; guarda(); cambiato() }
    /** Dopo un cambio della password sul PC. */
    fun ricollega(pw: String) {
        val e = era; val f = dep.leggiDrive(); val kdf = Motore.kdf(f); val u = Chiave(Motore.deriva(pw, kdf), kdf); val la = Motore.apri(f, u); if (e != era || stato != Stato.APERTO) return
        val prima = voci; val m = Motore.unisci(prima, la).voci; salva(m, u); if (!metti(e, prima, m, u, pw)) return; scritta(u); sincronizza()
    }

    /** `voluto` = lo ha chiesto l'utente. Vale subito, da qualunque filo. */
    fun blocca(voluto: Boolean = false) { synchronized(nodo) { if (stato != Stato.APERTO) return; proponi = !voluto; era++; chiave = null; password = ""; voci = emptyList(); stato = Stato.BLOCCATO }; guarda(); cambiato() }

    // ---------- modifiche ----------
    private fun salva(v: List<JSONObject>, u: Chiave) { val t = Motore.sigilla(v, u); dep.salva(t); testo = t }
    /** Mette il risultato di un'unione. Se nel frattempo qualcosa è cambiato a mano lo unisce, se si è bloccato non tocca niente. */
    private fun metti(e: Int, prima: List<JSONObject>, m: List<JSONObject>, u: Chiave, pw: String? = null): Boolean = synchronized(nodo) {
        if (e != era) return false; voci = if (voci === prima) m else Motore.unisci(voci, m).voci; chiave = u; if (pw != null) password = pw; true
    }
    private fun dopo(vecchia: JSONObject?) = maxOf(System.currentTimeMillis(), (vecchia?.optLong("updatedAt") ?: 0) + 1)
    fun metti(voce: JSONObject, esito: (String?) -> Unit) { val v = voci.find { it.optString("id") == voce.getString("id") }; cambia(JSONObject(voce.toString()).put("updatedAt", dopo(v)), v, esito) }
    fun togli(id: String, esito: (String?) -> Unit) { val v = voce(id) ?: return esito(null); cambia(JSONObject().put("id", id).put("type", v.getString("type")).put("updatedAt", dopo(v)).put("deleted", true), v, esito) }
    /** Si vede subito; se il telefono non riesce a salvare torna com'era, e chi ha chiesto lo sa. */
    private fun cambia(ora: JSONObject, prima: JSONObject?, esito: (String?) -> Unit) {
        val e = era; val id = ora.getString("id")
        synchronized(nodo) { if (stato != Stato.APERTO) return esito(T.r("Plancia è bloccata")); voci = voci.filter { it.optString("id") != id } + ora }; cambiato()
        fondo.execute {
            try {
                val (v, u) = synchronized(nodo) { if (e != era) throw Exception(T.r("Plancia è bloccata")); voci to chiave!! }
                salva(v, u); esito(null); sincronizza()
            } catch (x: Exception) {
                synchronized(nodo) { if (e == era && voci.any { it === ora }) voci = voci.filter { it !== ora } + listOfNotNull(prima) }; cambiato(); esito(x.message ?: x.javaClass.simpleName)
            }
        }
    }

    // ---------- drive ----------
    /** Da chiamare su `fondo`. */
    fun sincronizza() {
        val (e, u0) = synchronized(nodo) { era to (chiave ?: return) }; fun via() = e != era
        sync = Sync.LAVORO; cambiato()
        try {
            val f = dep.leggiDrive(); val kdf = Motore.kdf(f); if (via()) return; var u = u0
            // Aperto con l'impronta la password qui non c'è: se sul PC è cambiata va scritta.
            if (kdf.kdfId != u.kdf.kdfId) { val pw = password; if (pw.isEmpty()) throw PasswordErrata(""); u = Chiave(Motore.deriva(pw, kdf), kdf) }
            val la = Motore.apri(f, u); if (via()) return
            val prima = voci; val m = Motore.unisci(prima, la)
            if (u !== u0 || !m.comeA) { salva(m.voci, u); if (!metti(e, prima, m.voci, u)) return }
            if (!m.comeB) { val t = Motore.sigilla(m.voci, u); if (via()) return; dep.scriviDrive(t) }
            if (via()) return; messaggio = ""; sync = Sync.OK
        } catch (x: PasswordErrata) { if (via()) return; messaggio = T.r("La password principale è cambiata sul PC."); sync = Sync.PASSWORD }
        catch (x: Exception) { if (via()) return; messaggio = x.message ?: x.javaClass.simpleName; sync = Sync.ERRORE }
        cambiato()
    }
}
