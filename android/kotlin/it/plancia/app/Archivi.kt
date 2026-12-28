package it.plancia.app

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.*
import android.view.*
import android.widget.*
import java.io.*
import java.util.concurrent.*
import org.json.JSONObject

/** Un archivio remoto aperto: SFTP, FTP o S3. Un'operazione alla volta, sul suo filo. */
class Cartella(private val m: MainActivity, val s: JSONObject, private val utente: String, private val password: String?) : Aperta {
    override var stato = Collegamento.APRE; private set
    var perche = ""; private set
    var via = ""; private set
    var dir = ""; private set
    var voci: List<Files.Entry> = emptyList(); private set
    /** Cosa sta facendo, se non è un trasferimento. */ var fa = ""; private set
    class Lavoro(val nome: String, val fatti: Long, val tutti: Long)
    var lavoro: Lavoro? = null; private set
    private var filo = Executors.newSingleThreadExecutor(); @Volatile private var f: Files? = null; @Volatile private var ferma = false; private var giro = 0
    override val nome get() = s.nome
    override val sotto get() = when (stato) { Collegamento.CHIUSA -> perche; Collegamento.APRE -> T.r("Collegamento…"); else -> dir }
    val libera get() = stato == Collegamento.APERTA && fa.isEmpty() && lavoro == null
    override fun pagina(m: MainActivity) = FilePagina(m, this)

    private fun <R> lavora(fai: () -> R, male: (Exception) -> Unit, poi: (R) -> Unit) { val g = giro; try { filo.execute { ferma = false; try { val r = fai(); m.runOnUiThread { if (g == giro) poi(r) } } catch (e: Exception) { m.runOnUiThread { if (g == giro) male(e) } } } } catch (e: RejectedExecutionException) { /* chiusa */ } }
    fun parti() {
        giro++; stato = Collegamento.APRE; perche = ""; via = ""; fa = ""; lavoro = null; m.aggiorna(); val g = giro; if (filo.isShutdown) filo = Executors.newSingleThreadExecutor()
        lavora({
            val r = Strada.per(m.archivio, s); val voce = Voce(m.rete, s, r) { v -> m.runOnUiThread { if (g == giro) { via = v; m.aggiorna() } } }; m.rete.viva(this)
            val x = when (s.tipo) { "ftp" -> Ftp(Way(voce, r.ponti, r.vpn), s.nome, s.host, s.porta, utente.ifEmpty { "anonymous" }, password ?: if (utente.isEmpty()) "anonymous@" else "", s.s("tls")); "s3" -> S3(Way(voce, r.ponti, r.vpn), s.host, s.porta, s.s("tls") == "none", s.s("region"), s.s("bucket"), utente, password ?: ""); else -> Files.Sftp(voce, r.ponti, r.vpn) }
            f = x; if (g != giro) { x.close(); throw Way.Trouble(T.r("Annullato")) }; m.notifiche(); x.home()
        }, ::caduta) { casa -> stato = Collegamento.APERTA; leggi(dir.ifEmpty { casa }) }
    }
    private fun caduta(e: Exception) { spegni(); stato = Collegamento.CHIUSA; perche = e.message ?: e.javaClass.simpleName; m.aggiorna() }
    fun leggi(d: String, poi: () -> Unit = {}) {
        fa = T.r("Leggo la cartella…"); m.aggiorna()
        lavora({ f!!.list(d).filter { it.name != "." && it.name != ".." }.sortedWith(compareBy<Files.Entry> { !it.dir }.then { a, b -> Ordine.compare(a.name, b.name) }) }, { fa = ""; m.avvisa(it.message ?: ""); m.aggiorna() }) { fa = ""; dir = d; voci = it; m.aggiorna(); poi() }
    }
    fun dentro(n: String) = (if (dir.endsWith("/")) dir else "$dir/") + n
    /** Esegue, rilegge la cartella e mostra l'errore senza chiudere la sessione. */
    private fun fai(cosa: (Files) -> String?) { fa = T.r("Un momento…"); m.aggiorna(); lavora({ cosa(f!!) }, { fa = ""; lavoro = null; m.avvisa(it.message ?: ""); leggi(dir) }) { r -> fa = ""; lavoro = null; leggi(dir) { if (r != null) m.avvisa(r) } } }
    fun nuova(n: String) = fai { it.mkdir(dentro(n)); null }
    fun rinomina(a: String, b: String) = fai { it.rename(dentro(a), dentro(b)); null }
    fun togli(e: Files.Entry) = fai { it.remove(dentro(e.name), e.dir); null }
    fun annulla() { ferma = true }
    private fun avanti(nome: String, tutti: Long): Files.Progress { val g = giro; var ultimo = 0L; return Files.Progress { n -> val t = SystemClock.uptimeMillis(); if (t - ultimo > 200 || n == tutti) { ultimo = t; m.runOnUiThread { if (g == giro) { fa = ""; lavoro = Lavoro(nome, n, tutti); m.aggiorna() } } }; !ferma && g == giro } }
    /** Se qualcosa va storto non resta un file a metà. */
    fun scarica(e: Files.Entry, u: Uri) = fai { x -> val r = m.contentResolver; try {
        val passo = avanti(e.name, e.size); var arrivati = 0L; (r.openOutputStream(u, "w") ?: throw IOException(T.r("Salvataggio non riuscito"))).use { x.get(dentro(e.name), it) { n -> arrivati = n; passo.at(n) } }
        // Un canale tagliato a metà non deve sembrare un file completo. Un file che nel frattempo cresce va bene.
        if (arrivati < e.size && !e.link) throw IOException(T.r("{0} è arrivato incompleto: riprova", e.name)) } catch (p: Exception) { runCatching { DocumentsContract.deleteDocument(r, u) }; throw p }; T.r("{0} scaricato", e.name) }
    fun carica(l: List<Uri>) = fai { x ->
        for (u in l) {
            val r = m.contentResolver; val n = (r.colonna(u, OpenableColumns.DISPLAY_NAME) ?: "file").replace(Regex("[/\\x00-\\x1f]"), "_"); var t = r.colonna(u, OpenableColumns.SIZE)?.toLongOrNull() ?: -1; var copia: File? = null
            try {
                // Alcune app non dicono quanto è grande il file: lo si copia prima qui.
                if (t < 0) { copia = File.createTempFile("carica", null, m.cacheDir); (r.openInputStream(u) ?: throw IOException(T.r("File non leggibile"))).use { i -> FileOutputStream(copia).use { o -> t = Files.copy(i, o) { !ferma } } } }
                (if (copia != null) FileInputStream(copia) else r.openInputStream(u) ?: throw IOException(T.r("File non leggibile"))).use { x.put(dentro(n), it, t, avanti(n, t)) }
            } finally { copia?.delete() }
        }; T.r("File caricati: {0}", l.size)
    }
    private fun spegni() { giro++; ferma = true; filo.shutdown(); m.rete.morta(this); val x = f; f = null; if (x != null) Thread { x.close() }.start(); fa = ""; lavoro = null }
    override fun chiudi() = spegni()

    companion object {
        fun misura(n: Long) = Numeri.byte(n.toDouble())
        /** Quello che manca per entrare si chiede prima. */
        fun chiedi(m: MainActivity, s: JSONObject, poi: (String, String?) -> Unit) {
            val s3 = s.tipo == "s3"; val utente = s.s("user"); val campi = ArrayList<Domanda.Campo>(); if (s3 && utente.isEmpty()) campi.add(Domanda.Campo(T.r("Chiave di accesso"), false)); if ((s3 || s.tipo == "ftp" && utente.isNotEmpty()) && s.o("password") == null) campi.add(Domanda.Campo(if (s3) T.r("Chiave segreta") else T.r("Password"), true))
            if (campi.isEmpty()) poi(utente, s.o("password")) else m.chiedi(Domanda(T.r("Accesso a {0}", s.nome), campi = campi, ok = T.r("Collegati")) { r -> if (r != null) poi(utente.ifEmpty { r[0] }, s.o("password") ?: r.last()) })
        }
    }
}

class FilePagina(m: MainActivity, override val di: Cartella) : Pagina(m), DiAperta {
    private var nascosti = false; private var righe: List<Files.Entry?> = emptyList(); private var vista0: Any? = null
    private val nome = v.testo(di.s.nome, 20, forte = true, righe = 1); private val sotto = v.testo("", 13, Colori.TENUE, righe = 1).apply { ellipsize = android.text.TextUtils.TruncateAt.START }
    private val dati = object : BaseAdapter() { override fun getCount() = righe.size; override fun getItem(i: Int) = righe[i]; override fun getItemId(i: Int) = i.toLong(); override fun isEnabled(i: Int) = false; override fun areAllItemsEnabled() = false; override fun getView(i: Int, x: View?, g: ViewGroup?) = riga(righe[i], i > 0) }
    private val lista = ListView(m).apply { adapter = dati; divider = null; clipToPadding = false; setPadding(v.dp(16), 0, v.dp(16), v.dp(110)); setSelector(android.R.color.transparent) }
    private val vuota = v.testo(T.r("Cartella vuota"), 16, Colori.TENUE).apply { gravity = Gravity.CENTER }; private val sopra = v.colonna(spazio = 14).apply { background = v.tondo(Colori.RIALZO, 18, Colori.LINEA); setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16)) }
    private val piu = ImageView(m).apply { setImageDrawable(v.icona("plus", 26, Colori.SU_ACCENTO)); scaleType = ImageView.ScaleType.CENTER; background = v.tocco(v.tondo(Colori.ACCENTO, 19), 19); elevation = v.dp(8).toFloat(); contentDescription = T.r("Carica un file"); setOnClickListener { carica() } }
    override val vista: View = FrameLayout(m).apply {
        setBackgroundColor(Colori.FONDO); addView(v.colonna(v.fila(v.tasto("chevron", T.r("Elenco server")) { m.indietro() }.apply { scaleX = -1f }, v.colonna(v.fila(nome, spazio = 9).apply { Colori.gruppo(m.archivio, di.s.s("folder"))?.let { addView(v.punto(it), 0) } }, sotto).apply { layoutParams = v.resto() }, v.tasto("list", T.r("Altro")) { menu() }, spazio = 10).apply { minimumHeight = v.dp(60); setPadding(v.dp(8), v.dp(8), v.dp(8), v.dp(8)) }).apply { addView(lista, v.resto(false)) })
        addView(vuota, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)); addView(piu, FrameLayout.LayoutParams(v.dp(58), v.dp(58), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, v.dp(20), v.dp(24)) }); addView(sopra, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(v.dp(12), 0, v.dp(12), v.dp(24)) })
    }
    private fun riga(e: Files.Entry?, linea: Boolean): View {
        val su = e == null; val t = v.fila(v.figura(v.icona(if (su || e!!.dir) "folder" else "file"), 20), v.colonna(v.testo(if (su) ".." else e!!.name, 16, forte = true, righe = 1), v.testo(if (su) T.r("Cartella superiore") else listOf(if (e!!.dir) "" else Cartella.misura(e.size), Numeri.quando(e.mtime * 1000)).filter { it.isNotEmpty() }.joinToString(" · "), 13, Colori.TENUE, righe = 1)).apply { layoutParams = v.resto() }, spazio = 14).apply {
            minimumHeight = v.dp(60); background = v.tocco(null, 11); layoutParams = v.resto(); setOnClickListener { if (di.libera) if (e == null) di.leggi(Files.up(di.dir)) else if (e.dir) apri(di.dentro(e.name)) else scelto(e) } }
        val f = v.fila(t).apply { setPadding(v.dp(4), 0, 0, 0); if (e != null && e.dir) addView(v.tasto("edit", T.r("Altro per {0}", e.name), lato = 17) { if (di.libera) scelto(e) }) }; return if (linea) v.colonna(v.linea(), f) else f
    }
    private fun apri(d: String) = di.leggi(d) { lista.setSelection(0) }
    private fun menu() = m.scegli(di.s.nome, listOf(T.r("Aggiorna"), if (nascosti) T.r("Nascondi i file nascosti") else T.r("Mostra i file nascosti"), T.r("Nuova cartella"), T.r("Chiudi sessione"))) { when (it) {
        0 -> if (di.libera) di.leggi(di.dir); 1 -> { nascosti = !nascosti; vista0 = null; aggiorna() }; 3 -> m.togli(di)
        else -> if (di.libera) m.chiedi(Domanda(T.r("Nuova cartella"), campi = listOf(Domanda.Campo(T.r("Nome"), false)), ok = T.r("Crea")) { r -> r?.get(0)?.trim()?.ifEmpty { null }?.let { di.nuova(it) } })
    } }
    private fun scelto(e: Files.Entry) { m.foglio { chiudi -> v.colonna(v.testo(e.name, 19, forte = true), spazio = 12).apply {
        if (!e.dir) { addView(v.testo(Cartella.misura(e.size), 16, Colori.TENUE), v.larga()); addView(v.bottone(T.r("Scarica"), Vista.Tipo.PIENO) { chiudi(); m.sistema(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, e.name)) { d -> d?.data?.let { di.scarica(e, it) } } }, v.larga()) }
        addView(v.bottone(T.r("Rinomina")) { chiudi(); m.chiedi(Domanda(T.r("Rinomina"), campi = listOf(Domanda.Campo(T.r("Nome nuovo"), false, e.name)), ok = T.r("Rinomina")) { r -> val n = r?.get(0)?.trim(); if (!n.isNullOrEmpty() && n != e.name) di.rinomina(e.name, n) }) }, v.larga())
        addView(v.bottone(T.r("Elimina"), Vista.Tipo.TESTO_ROSSO) { chiudi(); m.conferma(T.r("Eliminare {0}?", e.name), T.r("Non si può annullare."), T.r("Elimina"), true) { di.togli(e) } }, v.larga()); addView(v.bottone(T.r("Chiudi")) { chiudi() }, v.larga())
    } } }
    private fun carica() = m.sistema(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)) { d -> val c = d?.clipData; val l = if (c != null) (0 until c.itemCount).map { c.getItemAt(it).uri } else listOfNotNull(d?.data); if (l.isNotEmpty()) di.carica(l) }
    override fun indietro(): Boolean = false
    override fun aggiorna() {
        val aperta = di.stato == Collegamento.APERTA; sotto.text = (if (di.via.isEmpty()) "" else "VPN ${di.via} · ") + di.dir.ifEmpty { di.s.host }
        if (vista0 !== di.voci) { vista0 = di.voci; val l = di.voci.filter { nascosti || !it.name.startsWith(".") }; righe = (if (di.dir != "/" && di.dir.isNotEmpty()) listOf(null) else emptyList()) + l; dati.notifyDataSetChanged() }
        lista.alpha = if (di.libera) 1f else .6f; vuota.visibility = if (aperta && di.fa.isEmpty() && righe.none { it != null }) View.VISIBLE else View.GONE; piu.visibility = if (di.libera) View.VISIBLE else View.GONE
        sopra.removeAllViews(); val w = di.lavoro; fun su(x: View) = sopra.addView(x, v.larga())
        if (di.stato == Collegamento.CHIUSA) { su(v.testo(di.perche, 16, forte = true)); su(v.fila(v.bottone(T.r("Chiudi")) { m.togli(di) }, v.bottone(T.r("Ricollega"), Vista.Tipo.PIENO) { di.parti() }, spazio = 10).apply { gravity = Gravity.END }) }
        else if (w != null) { su(v.testo(w.nome, 16, forte = true, righe = 1)); su(Barra(v, if (w.tutti > 0) 100.0 * w.fatti / w.tutti else 0.0, Livello.BENE, w.nome)); su(v.fila(v.testo("${Cartella.misura(w.fatti)} / ${Cartella.misura(w.tutti)}", 13, Colori.TENUE).apply { layoutParams = v.resto() }, v.bottone(T.r("Annulla")) { di.annulla() })) }
        else if (di.stato == Collegamento.APRE) su(v.testo(T.r("Collegamento…"), 16)) else if (di.fa.isNotEmpty()) su(v.testo(di.fa, 16)); sopra.visibility = if (sopra.childCount == 0) View.GONE else View.VISIBLE
    }
    init { if (di.stato == Collegamento.APRE) di.parti() }
}
