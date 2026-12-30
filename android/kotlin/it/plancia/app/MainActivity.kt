package it.plancia.app

import android.Manifest
import android.app.Activity
import android.content.*
import android.net.Uri
import android.os.*
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.util.concurrent.Executors
import org.json.JSONObject

/** L'unica attività: le schermate stanno una sopra l'altra, le domande salgono dal basso. */
class MainActivity : Activity() {
    lateinit var v: Vista; private set
    lateinit var pref: Preferenze; private set
    lateinit var archivio: Archivio; private set
    lateinit var dita: Dita; private set
    lateinit var disco: Disco; private set
    val rete = Rete(this)
    /** Terminali, file e desktop aperti: restano collegati anche con Plancia bloccata. */
    val aperte = ArrayList<Aperta>()
    private val filo = Handler(Looper.getMainLooper())
    private val fondo = Executors.newSingleThreadExecutor()
    private lateinit var radice: FrameLayout; private lateinit var sotto: FrameLayout; private lateinit var sopra: FrameLayout
    private val pile = ArrayList<Pagina>(); private var blocco: Sblocco? = null
    private val domande = ArrayList<Domanda>(); private var mostrata: Any? = null; private var foglio: (() -> Unit)? = null
    private var via = 0L; private val scade = Runnable { archivio.blocca() }
    private var scelto: ((Intent?) -> Unit)? = null
    val cima get() = pile.lastOrNull()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b); val lib = applicationInfo.nativeLibraryDir; Vpn.program = "$lib/libvpn.so"; Vpn.openvpn = "$lib/libopenvpn.so"; Vpn.dir = cacheDir.path; Vpn.clean(); Vpn.mesh = "$lib/libheadscale.so"; Vpn.home = noBackupFilesDir.path; reti()
        Vpn.browse = java.util.function.Consumer { u -> runOnUiThread { try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u))) } catch (e: android.content.ActivityNotFoundException) { avvisa(T.r("Approva questo dispositivo: {0}", u)) } } }
        v = Vista(this); pref = Preferenze(this); disco = Disco(this, pref); dita = Dita(this); parla(); archivio = Archivio(disco, dita, fondo) { aggiorna() }; Update.say = java.util.function.Consumer { runOnUiThread { avvisa(it) } }
        sotto = FrameLayout(this); sopra = FrameLayout(this); radice = FrameLayout(this).apply { setBackgroundColor(Colori.FONDO); addView(sotto); addView(sopra); filterTouchesWhenObscured = true }
        setContentView(radice); window.decorView.setBackgroundColor(Colori.FONDO); scherma()
        if (Build.VERSION.SDK_INT >= 30) radice.setOnApplyWindowInsetsListener { w, i -> val x = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout()); w.setPadding(x.left, x.top, x.right, x.bottom); WindowInsets.CONSUMED }
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { indietro() }
        lavora({ archivio.avvia() }) {}
    }
    /** Headscale deve sapere su quale rete sta il telefono, anche quando passa dal Wi-Fi al 5G. */
    private fun reti() {
        val c = applicationContext.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        Vpn.network = java.util.concurrent.Callable { righe(c.getLinkProperties(c.activeNetwork)) }
        if (!ascolta) { ascolta = true; c.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() { override fun onLinkPropertiesChanged(n: android.net.Network, p: android.net.LinkProperties) = Vpn.changed() }) }
    }
    /** Password e server non devono finire in schermate, registrazioni, anteprime delle app recenti o sotto finestre di altre app. */
    fun scherma() { val f = WindowManager.LayoutParams.FLAG_SECURE; if (pref.schermate) window.clearFlags(f) else window.addFlags(f); if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true) }
    fun parla() { Motore.lingua(if (pref.lingua == "auto") java.util.Locale.getDefault().language else pref.lingua) }

    /** Un lavoro sul filo dell'archivio, uno alla volta. Gli errori si mostrano, se `male` non fa altro. */
    fun <R> archivia(fai: () -> R, male: (Exception) -> Unit = { avvisa(it.message ?: it.javaClass.simpleName) }, poi: (R) -> Unit) { fondo.execute { esegui(fai, male, poi) } }
    /** Un lavoro che può durare: non deve fermare i salvataggi. */
    fun <R> lavora(fai: () -> R, male: (Exception) -> Unit = { avvisa(it.message ?: it.javaClass.simpleName) }, poi: (R) -> Unit) { Thread({ esegui(fai, male, poi) }, "lavoro").start() }
    private fun <R> esegui(fai: () -> R, male: (Exception) -> Unit, poi: (R) -> Unit) { try { val r = fai(); runOnUiThread { if (!isDestroyed) poi(r) } } catch (e: Exception) { runOnUiThread { if (!isDestroyed) male(e) } } }

    // ---------- schermate ----------
    private var atteso = false
    /** Ridisegna quello che si vede. Più richieste vicine ne fanno una sola. */
    fun aggiorna() { synchronized(this) { if (atteso) return; atteso = true }; filo.post { synchronized(this) { atteso = false }; if (!isDestroyed) ridisegna() } }
    private fun ridisegna() {
        if (archivio.stato == Archivio.Stato.CARICA) return
        if (archivio.stato != Archivio.Stato.APERTO) {
            if (blocco == null) { tastiera(false); foglio?.invoke(); blocco = Sblocco(this); sotto.removeAllViews(); sotto.addView(blocco!!.vista) }
            // Quello che si stava modificando sparisce con il blocco; i collegamenti aperti no.
            pile.removeAll { it is Modifica || it is Impostazioni }; mostraDomanda(); blocco!!.aggiorna(); return
        }
        if (blocco != null || pile.isEmpty()) { blocco = null; if (pile.isEmpty()) { pile.add(Elenco(this)); if (Canale.BASE.isNotEmpty()) Novita.cerca(this, true) }; mostra() }
        cima!!.aggiorna(); mostraDomanda()
    }
    private fun mostra() { val p = cima!!; if (sotto.getChildAt(0) !== p.vista || sotto.childCount != 1) { sotto.removeAllViews(); (p.vista.parent as? ViewGroup)?.removeView(p.vista); sotto.addView(p.vista) }; p.entra() }
    fun vai(p: Pagina) { cima?.esce(); pile.remove(p); pile.add(p); mostra(); p.aggiorna() }
    fun chiudi(p: Pagina) { if (p !in pile) return; val era = p === cima; p.esce(); pile.remove(p); if (era && archivio.stato == Archivio.Stato.APERTO) { tastiera(false); if (pile.isEmpty()) pile.add(Elenco(this)); mostra(); cima!!.aggiorna() } }
    /** Dalla schermata di una cosa aperta si torna all'elenco, senza chiudere niente. */
    fun indietro() {
        if (foglio != null) return foglio!!.invoke(); if (blocco != null) { moveTaskToBack(true); return }
        val p = cima ?: return finish(); if (p.indietro()) return; if (pile.size > 1) chiudi(p) else moveTaskToBack(true)
    }
    /** I testi delle schermate già fatte sono nella lingua di prima: si rifanno. */
    fun lingua() { pile.indices.filter { pile[it] is Elenco }.forEach { pile[it] = Elenco(this) } }
    @Deprecated("Deprecated in Java") override fun onBackPressed() = indietro()

    fun apri(x: Aperta) { aperte.add(x); mostra(x) }
    fun mostra(x: Aperta) = vai(pile.find { it is DiAperta && it.di === x } ?: x.pagina(this))
    fun togli(x: Aperta) { x.chiudi(); aperte.remove(x); pile.filter { it is DiAperta && it.di === x }.forEach { chiudi(it) }; aggiorna() }

    // ---------- domande, menu e avvisi ----------
    fun chiedi(d: Domanda) { domande.add(d); mostraDomanda() }
    fun ritira(d: Domanda) { domande.remove(d); if (mostrata === d) { sopra.removeAllViews(); mostrata = null; foglio = null }; mostraDomanda() }
    fun conferma(titolo: String, testo: String, ok: String, pericolo: Boolean = false, si: () -> Unit) = chiedi(Domanda(titolo, testo, ok = ok, pericolo = pericolo) { if (it != null) si() })
    private fun mostraDomanda() {
        val aperto = archivio.stato == Archivio.Stato.APERTO; if (!aperto && mostrata != null) { sopra.removeAllViews(); mostrata = null; foglio = null }
        val d = domande.firstOrNull(); if (d == null || !aperto || mostrata != null) return; mostrata = d
        fun fine(r: List<String>?) { domande.remove(d); sopra.removeAllViews(); mostrata = null; foglio = null; tastiera(false); d.esito(r); mostraDomanda() }
        val valori = d.campi.map { it.valore }.toMutableList(); val campi = d.campi.mapIndexed { i, c -> v.campo(c.valore, if (c.segreto) Vista.Scrive.PASSWORD else Vista.Scrive.TESTO, fondo = Colori.FONDO) { valori[i] = it } }
        val dentro = v.colonna(v.testo(d.titolo, 19, if (d.pericolo) Colori.MALE else Colori.TESTO, true), spazio = 16)
        if (d.testo.isNotEmpty()) dentro.addView(v.testo(d.testo, 16, Colori.TENUE).apply { setTextIsSelectable(true) }, v.larga()); campi.forEachIndexed { i, c -> dentro.addView(v.etichetta(d.campi[i].nome, c), v.larga()); if (i == campi.size - 1) v.alla(c) { fine(valori) } }
        dentro.addView(v.fila(v.bottone(T.r("Annulla")) { fine(null) }, v.bottone(d.ok, if (d.pericolo) Vista.Tipo.ROSSO else Vista.Tipo.PIENO) { fine(valori) }, spazio = 10).apply { gravity = Gravity.END }, v.larga())
        velo(dentro) { fine(null) }; campi.firstOrNull()?.let { scrivi(it) }
    }
    private fun velo(dentro: View, via: () -> Unit) {
        tastiera(false); val f = ScrollView(this).apply { background = v.tondo(Colori.CARTA, 24); isClickable = true; dentro.setPadding(v.dp(20), v.dp(22), v.dp(20), v.dp(22)); addView(dentro) }
        sopra.removeAllViews(); sopra.addView(FrameLayout(this).apply { setBackgroundColor(0xBF05070C.toInt()); setOnClickListener { }; addView(f, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { topMargin = v.dp(40) }) }); foglio = via
    }
    /** Un foglio libero dal basso. Restituisce come chiuderlo. */
    fun foglio(fai: (chiudi: () -> Unit) -> View): () -> Unit { val segno = Any(); val via = { if (mostrata === segno) { sopra.removeAllViews(); mostrata = null; foglio = null; tastiera(false); mostraDomanda() } }; val d = fai(via); if (mostrata is Domanda) return {}; mostrata = segno; velo(d, via); return via }
    /** Un elenco di voci fra cui scegliere. */
    fun scegli(titolo: String, voci: List<String>, scelta: Int = -1, fai: (Int) -> Unit) = foglio { chiudi ->
        v.colonna(v.testo(titolo, 19, forte = true).apply { setPadding(0, 0, 0, v.dp(8)) }).apply { voci.forEachIndexed { i, s -> addView(v.testo(s, 16, if (i == scelta) Colori.ACCENTO else Colori.TESTO).apply { minHeight = v.dp(50); gravity = Gravity.CENTER_VERTICAL; background = v.tocco(null, 11); if (i == scelta) setCompoundDrawablesWithIntrinsicBounds(null, null, v.icona("check", 20, Colori.ACCENTO), null); setOnClickListener { chiudi(); fai(i) } }, v.larga()) } }
    }
    private var avviso: View? = null; private val zitto = Runnable { avviso?.let { radice.removeView(it) }; avviso = null }
    fun avvisa(s: String) { filo.removeCallbacks(zitto); zitto.run(); avviso = v.testo(s, 16).apply { background = v.tondo(Colori.AVVISO, 14); setPadding(v.dp(16), v.dp(14), v.dp(16), v.dp(14)); elevation = v.dp(8).toFloat(); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }; radice.addView(avviso, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(v.dp(16), 0, v.dp(16), v.dp(96)) }); filo.postDelayed(zitto, 5000) }
    fun tastiera(si: Boolean, su: View? = null) { val i = getSystemService(InputMethodManager::class.java); if (si && su != null) { su.requestFocus(); i.showSoftInput(su, 0) } else { i.hideSoftInputFromWindow(radice.windowToken, 0) } }
    private fun scrivi(e: EditText) { e.requestFocus(); e.post { tastiera(true, e) } }

    // ---------- finestre di Android ----------
    /** Apre una finestra di sistema e dà la risposta a `fai`; null = annullato. */
    fun sistema(i: Intent, fai: (Intent?) -> Unit) { scelto = fai; try { startActivityForResult(i, 1) } catch (e: ActivityNotFoundException) { scelto = null; avvisa(T.r("Selettore dei file non disponibile")); fai(null) } }
    @Deprecated("Deprecated in Java") override fun onActivityResult(codice: Int, esito: Int, d: Intent?) { if (codice != 1) return; val f = scelto ?: return; scelto = null; f(if (esito == RESULT_OK) d else null) }
    /** Sceglie il file dell'archivio, su un drive qualunque. */
    fun scegliFile(poi: () -> Unit) = sistema(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) { d -> d?.data?.let { u -> archivia({ disco.scelto(u) }) { poi() } } }
    fun sincronizza(dillo: Boolean) = archivia({ archivio.sincronizza() }) { if (dillo) avvisa(if (archivio.sync == Archivio.Sync.OK) T.r("Archivio sincronizzato") else archivio.messaggio) }
    /** Solo indirizzi web: altri tipi di collegamento potrebbero aprire app qualunque. */
    fun web(u: String): Boolean { if (!Regex("(?i)https?://.+").matches(u)) return false; try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addCategory(Intent.CATEGORY_BROWSABLE)) } catch (e: ActivityNotFoundException) { avvisa(T.r("Nessun browser trovato")) }; return true }
    /** Solo a collegamento riuscito, così non copre la conferma dell'identità del server. */
    fun notifiche() = runOnUiThread { if (Build.VERSION.SDK_INT >= 33 && !pref.notifiche && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0) { pref.notifiche = true; requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2) } }
    val versione: String get() = packageManager.getPackageInfo(packageName, 0).versionName ?: ""

    // ---------- apertura di una sessione ----------
    fun apri(s: JSONObject) {
        val k = Tipo.di(s.tipo)
        if (s.tipo == "browser") { if (!web(s.s("url"))) avvisa(T.r("Indirizzo non valido")) else if (s.s("vpnId").isNotEmpty() || s.s("jumpId").isNotEmpty()) avvisa(T.r("Il browser del telefono non passa dalla VPN o dal server ponte di Plancia")); return }
        if (s.tipo == "mosh") avvisa(T.r("Dal telefono si apre come SSH normale")) else if (s.tipo !in Tipo.QUI) return avvisa(T.r("{0} funziona solo dal PC", k.nome))
        when (k.come) { "file" -> apriFile(s); "desk" -> apriDesk(s); else -> apri(Scheda(this, s)) }
    }

    override fun onResume() { super.onResume(); filo.removeCallbacks(scade); val da = via; via = 0; if (da != 0L && SystemClock.elapsedRealtime() - da > pref.blocco * 60_000L) archivio.blocca() else if (da != 0L) { archivio.guarda(); if (archivio.stato == Archivio.Stato.APERTO) sincronizza(false) }; if (archivio.stato == Archivio.Stato.APERTO) (cima as? StatoPagina)?.davanti(true); aggiorna() }
    override fun onPause() { super.onPause(); (cima as? StatoPagina)?.davanti(false); via = SystemClock.elapsedRealtime(); filo.postDelayed(scade, pref.blocco * 60_000L) }
    // Con lo schermo diviso l'app può essere in pausa e vedersi ancora: qui conta solo se si vede.
    override fun onStart() { super.onStart(); (cima as? DeskPagina)?.di?.davanti = true }
    override fun onStop() { (cima as? DeskPagina)?.di?.davanti = false; super.onStop() }
    override fun onDestroy() { filo.removeCallbacksAndMessages(null); for (x in aperte) x.chiudi(); domande.toList().forEach { it.esito(null) }; Vpn.stopAll(); KeepAlive.set(applicationContext, 0); fondo.shutdown(); super.onDestroy() }
}
/** La schermata di una cosa aperta. */
interface DiAperta { val di: Aperta }

private var ascolta = false
/** Indirizzi e DNS di una rete, come li vuole il motore. Quelli validi solo sul cavo (fe80::) non servono. */
internal fun righe(p: android.net.LinkProperties?): String {
    if (p == null) return ""; fun nudo(a: java.net.InetAddress) = a.hostAddress!!.substringBefore('%')
    return (p.linkAddresses.filter { !it.address.isLinkLocalAddress && !it.address.isLoopbackAddress }.map { "address=${nudo(it.address)}/${it.prefixLength}" } + p.dnsServers.filter { !it.isLinkLocalAddress }.map { "dns=${nudo(it)}" }).joinToString("") { it + "\n" }
}
