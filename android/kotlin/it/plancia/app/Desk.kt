package it.plancia.app

import android.annotation.SuppressLint
import android.graphics.*
import android.os.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.util.concurrent.*
import kotlin.math.*
import org.json.JSONObject

/** I tasti che non sono lettere: posizione sulla tastiera per Windows, simbolo per VNC. */
enum class Tasto(val codice: Int, val simbolo: Int) {
    ESC(0x01, 0xff1b), INDIETRO(0x0e, 0xff08), TAB(0x0f, 0xff09), INVIO(0x1c, 0xff0d), CTRL(0x1d, 0xffe3), MAIUSC(0x2a, 0xffe1), ALT(0x38, 0xffe9), WIN(0xe05b, 0xffeb), INIZIO(0xe047, 0xff50), SU(0xe048, 0xff52), PAGSU(0xe049, 0xff55), SINISTRA(0xe04b, 0xff51), DESTRA(0xe04d, 0xff53), FINE(0xe04f, 0xff57), GIU(0xe050, 0xff54), PAGGIU(0xe051, 0xff56), CANC(0xe053, 0xffff),
    F1(0x3b, 0xffbe), F2(0x3c, 0xffbf), F3(0x3d, 0xffc0), F4(0x3e, 0xffc1), F5(0x3f, 0xffc2), F6(0x40, 0xffc3), F7(0x41, 0xffc4), F8(0x42, 0xffc5), F9(0x43, 0xffc6), F10(0x44, 0xffc7), F11(0x57, 0xffc8), F12(0x58, 0xffc9);
    companion object {
        /** Posizione delle lettere su una tastiera americana: serve per le combinazioni, il testo normale viaggia come Unicode. */
        val LETTERE: Map<Char, Int> = HashMap<Char, Int>().apply { for ((da, r) in listOf(0x02 to "1234567890-=", 0x10 to "qwertyuiop[]", 0x1e to "asdfghjkl;'`", 0x2c to "zxcvbnm,./")) r.forEachIndexed { i, c -> put(c, da + i) }; put(' ', 0x39); put('\\', 0x2b) }
    }
}

/** Quello che le dita fanno a un desktop remoto, uguale per Windows e VNC. Solo dal filo principale. */
abstract class Mano {
    protected val tenuti = HashSet<Tasto>(); private val dopo = Handler(Looper.getMainLooper())
    abstract fun muovi(x: Int, y: Int)
    abstract fun bottone(n: Int, giu: Boolean)
    abstract fun rotella(quanto: Int)
    protected abstract fun premi(k: Tasto, giu: Boolean)
    protected abstract fun carattere(c: Int)
    open fun misura(larga: Int, alta: Int) {}
    /** Lo schermo si vede o no: quando non si vede il server smette di mandare immagini. */
    open fun mostra(si: Boolean) {}
    fun clic(x: Int, y: Int, n: Int = 0) { muovi(x, y); bottone(n, true); dopo.postDelayed({ bottone(n, false) }, 30) }
    fun tieni(k: Tasto, si: Boolean) { if (if (si) tenuti.add(k) else tenuti.remove(k)) premi(k, si) }
    fun batti(k: Tasto) { premi(k, true); premi(k, false) }
    fun testo(t: String) = t.codePoints().forEach { c -> when (c) { 13, 10 -> batti(Tasto.INVIO); 127 -> batti(Tasto.INDIETRO); 9 -> batti(Tasto.TAB); else -> carattere(c) } }
    fun ctrlAltCanc() { val l = listOf(Tasto.CTRL, Tasto.ALT, Tasto.CANC); l.forEach { premi(it, true) }; l.reversed().forEach { premi(it, false) } }
}

/** L'ultima immagine arrivata. Si scrive dal filo del collegamento e si disegna da quello principale. */
class Immagine(private val mosso: (nuova: Boolean) -> Unit) : Quadro {
    private var foto: Bitmap? = null
    var larga = 0; private set
    var alta = 0; private set
    @Synchronized override fun misura(larga: Int, alta: Int) { if (larga == this.larga && alta == this.alta) return; foto = Bitmap.createBitmap(larga, alta, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false); eraseColor(Color.BLACK) }; this.larga = larga; this.alta = alta; mosso(true) }
    @Synchronized override fun metti(px: IntArray, x: Int, y: Int, w: Int, h: Int) { foto?.setPixels(px, 0, w, x, y, w, h) }
    /** Come `metti`, con i colori che cominciano da `da`. */
    @Synchronized fun metti(px: IntArray, da: Int, x: Int, y: Int, w: Int, h: Int) { foto?.setPixels(px, da, w, x, y, w, h) }
    @Synchronized override fun copia(sx: Int, sy: Int, x: Int, y: Int, w: Int, h: Int) { val f = foto ?: return; val px = IntArray(w * h); f.getPixels(px, 0, w, sx, sy, w, h); f.setPixels(px, 0, w, x, y, w, h) }
    override fun foto(jpeg: ByteArray, x: Int, y: Int, w: Int, h: Int) {
        // La misura si guarda prima di aprirla: una foto finta potrebbe dichiararsi enorme.
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o); if (o.outWidth != w || o.outHeight != h) throw Vnc.Errore(T.r("Risposta VNC non valida"))
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: throw Vnc.Errore(T.r("Risposta VNC non valida")); val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); b.recycle(); metti(px, x, y, w, h)
    }
    override fun mostra() = mosso(false)
    @Synchronized fun disegna(c: Canvas, p: Paint) { foto?.let { c.drawBitmap(it, 0f, 0f, p) } }
    /** Copia dell'immagine, per le prove. */
    @Synchronized fun colore(x: Int, y: Int) = foto?.getPixel(x, y) ?: 0
    @Synchronized fun via() { foto = null; larga = 0; alta = 0 }
}

/** Il motore RDP. Dopo `chiudi` non risponde più, da qualunque filo lo si chiami. */
private class MotoreRdp(q: JSONObject) {
    private var h = Motore.desktopNuovo(q.toString().toByteArray()).also { if (it == 0L) throw Exception(T.r("Connessione RDP non riuscita")) }
    @Synchronized fun saluto() = if (h == 0L) ByteArray(0) else Motore.desktopSaluto(h)
    /** Ogni passo restituisce i byte da mandare, preceduti da cosa è successo. */
    @Synchronized fun <R> usa(fai: (Long) -> R): R? = if (h == 0L) null else fai(h)
    @Synchronized fun chiudi() { if (h != 0L) Motore.desktopChiudi(h); h = 0 }
}

/** Un desktop remoto aperto: Windows (RDP) o VNC. */
class Desk(private val m: MainActivity, val s: JSONObject, private val utente: String, private var password: String?) : Aperta {
    override var stato = Collegamento.APRE; private set
    var perche = ""; private set
    var via = ""; private set
    var mano: Mano? = null; private set
    /** Questo desktop è la schermata che si sta guardando. */
    var davanti = true; set(v) { if (v != field) { field = v; mano?.mostra(v) } }
    @Volatile private var canale: Feed? = null
    /** Cambia a ogni collegamento: quello vecchio non deve toccare quello nuovo. */
    @Volatile private var giro = 0
    val partita get() = giro > 0
    /** L'immagine è cambiata: chi la mostra la ridisegna. Vero = ha un'altra misura. */
    @Volatile var mosso: (Boolean) -> Unit = {}
    val immagine = Immagine { mosso(it) }
    override val nome get() = s.nome
    override val sotto get() = when (stato) { Collegamento.CHIUSA -> perche; Collegamento.APRE -> T.r("Collegamento…"); else -> s.host }
    override fun pagina(m: MainActivity) = DeskPagina(m, this)

    fun parti(larga: Int, alta: Int) {
        val n = ++giro; canale?.let { c -> Thread { c.close() }.start() }; canale = null; mano = null; stato = Collegamento.APRE; perche = ""; via = ""; m.aggiorna()
        fun mio() = n == giro
        var mio2: Feed? = null; fun fine(why: String) { mio2?.let { m.rete.morta(it) }; if (mio()) { stato = Collegamento.CHIUSA; perche = why; mano = null; password = s.o("password"); m.aggiorna() } }
        m.lavora({
            val g = Strada.per(m.archivio, s); val voce = Voce(m.rete, s, g) { v -> m.runOnUiThread { if (mio()) { via = v; m.aggiorna() } } }
            fun usa(f: Feed) { mio2 = f; canale = f; if (!mio()) { f.close(); throw Way.Trouble(T.r("Annullato")) }; m.rete.viva(f) }
            fun aperta(x: Mano) { m.runOnUiThread { if (mio()) { mano = x; if (!davanti) x.mostra(false); stato = Collegamento.APERTA; m.aggiorna() } }; m.notifiche() }
            try { if (s.tipo == "vnc") vnc(g, voce, ::usa, ::aperta) else rdp(g, voce, larga, alta, ::usa, ::aperta) } finally { mio2?.close() }
        }, { fine(it.message ?: it.javaClass.simpleName) }) { fine(T.r("Sessione terminata")) }
    }

    private fun vnc(g: Strada, voce: Voce, usa: (Feed) -> Unit, aperta: (Mano) -> Unit) {
        val f = Feed.Raw(Way(voce, g.ponti, g.vpn)); usa(f); f.open(s.host, s.porta)
        val x = Vnc({ f.next() }, { f.write(it) }, immagine, utente, password, { conUtente ->
            val u = conUtente && utente.isEmpty()
            m.rete.aspetta { Domanda(T.r("Accesso a {0}", s.nome), campi = listOfNotNull(if (u) Domanda.Campo(T.r("Utente"), false) else null, Domanda.Campo(T.r("Password"), true)), ok = T.r("Collegati"), esito = it) }?.let { (if (u) it[0] else utente) to it.last() }
        }, { tipo -> m.rete.vnc(s, g.note[Strada.etichetta(s)], tipo) }) { ora -> val nota = g.note[Strada.etichetta(s)]; nota == ora || m.rete.fidati(s, nota, ora) }
        try {
            x.collega()
            aperta(object : Mano() {
                private var x0 = 0; private var y0 = 0; private var bottoni = 0
                override fun muovi(x1: Int, y1: Int) { x0 = x1; y0 = y1; x.punta(x0, y0, bottoni) }
                override fun bottone(n: Int, giu: Boolean) { val b = intArrayOf(1, 2, 4)[n]; bottoni = if (giu) bottoni or b else bottoni and b.inv(); x.punta(x0, y0, bottoni) }
                override fun rotella(quanto: Int) { x.punta(x0, y0, bottoni or if (quanto > 0) 8 else 16); x.punta(x0, y0, bottoni) }
                override fun premi(k: Tasto, giu: Boolean) = x.tasto(k.simbolo, giu)
                override fun carattere(c: Int) { val d = if (Tasto.MAIUSC in tenuti) Character.toUpperCase(c) else c; val k = if (d < 0x100) d else 0x01000000 or d; x.tasto(k, true); x.tasto(k, false) }
            }); x.gira()
        } finally { x.libera() }
        if (f.why.isNotEmpty()) throw Way.Trouble(T.r("Connessione interrotta"))
    }

    private fun rdp(g: Strada, voce: Voce, larga: Int, alta: Int, usa: (Feed) -> Unit, aperta: (Mano) -> Unit) {
        val r = Rdp(voce, g.ponti, g.vpn); usa(r); val d = Regex("^([^\\\\]+)\\\\(.+)$").find(utente)?.groupValues
        val motore = MotoreRdp(JSONObject().put("server", s.host).put("utente", d?.get(2) ?: utente).put("password", password ?: "").put("dominio", if (d != null && d[1] != ".") d[1] else s.s("domain")).put("larga", larga).put("alta", alta))
        // I tocchi hanno un filo loro: mentre arriva un'immagine grande lo schermo del telefono non deve fermarsi.
        val filo = Executors.newSingleThreadExecutor(); var pronta = false
        fun passo(b: ByteArray?) {
            if (b == null || b.isEmpty()) throw Way.Trouble(T.r("Connessione interrotta")); if (b[0].toInt() == 2) throw Way.Trouble(String(b, 1, b.size - 1)); if (b.size > 1) r.write(b.copyOfRange(1, b.size)); if (b[0].toInt() != 1) return
            motore.usa { Motore.desktopCambiato(it) }?.let { c -> if (c.size > 6) { immagine.misura(c[0], c[1]); immagine.metti(c, 6, c[2], c[3], c[4], c[5]); immagine.mostra() } }
            if (!pronta) { pronta = true; aperta(ManoRdp { fai -> try { filo.execute { motore.usa { h -> fai(h).let { if (it.isNotEmpty()) r.write(it) } } } } catch (e: RejectedExecutionException) { /* chiusa nel frattempo */ } }) }
        }
        try {
            r.open(s.host, s.porta, motore.saluto(), s.optBoolean("legacy")); if (r.chain.isNotEmpty()) m.rete.nla(s, r.answer[15].toInt() and (2 or 8) != 0); passo(motore.usa { Motore.desktopSicuro(it, r.answer, r.chain.firstOrNull() ?: ByteArray(0)) })
            while (true) { val x = r.next(); if (x.isEmpty()) throw Way.Trouble(T.r("Connessione interrotta")); passo(motore.usa { Motore.desktopArrivo(it, x) }) }
        } finally { filo.shutdown(); motore.chiudi() }
    }
    private class ManoRdp(private val fai: ((Long) -> ByteArray) -> Unit) : Mano() {
        private fun eventi(vararg e: Int) = fai { Motore.desktopEventi(it, e) }
        override fun muovi(x: Int, y: Int) = eventi(0, x, y)
        override fun bottone(n: Int, giu: Boolean) = eventi(if (giu) 1 else 2, n, 0)
        override fun rotella(quanto: Int) = eventi(3, quanto, 0)
        override fun premi(k: Tasto, giu: Boolean) = eventi(if (giu) 4 else 5, k.codice, 0)
        /** Con Ctrl, Alt o Win premuto conta la posizione del tasto, non il carattere. */
        override fun carattere(c: Int) {
            val combo = Tasto.CTRL in tenuti || Tasto.ALT in tenuti || Tasto.WIN in tenuti; val k = if (combo && c < 128) Tasto.LETTERE[c.toChar().lowercaseChar()] else null
            if (k != null) eventi(4, k, 0, 5, k, 0) else eventi(6, if (!combo && Tasto.MAIUSC in tenuti) Character.toUpperCase(c) else c, 0)
        }
        override fun misura(larga: Int, alta: Int) = fai { Motore.desktopMisura(it, larga, alta) }
        override fun mostra(si: Boolean) = fai { Motore.desktopMostra(it, if (si) 1 else 0) }
        fun saluta() = fai { Motore.desktopSaluta(it) }
    }

    /** Dopo una caduta: la password non salvata va chiesta di nuovo. VNC la chiede da solo, se serve. */
    fun ricollega(larga: Int, alta: Int) {
        if (s.tipo != "rdp" || s.o("password") != null) return parti(larga, alta)
        m.chiedi(Domanda(T.r("Accesso a {0}", s.nome), campi = listOf(Domanda.Campo(T.r("Password"), true)), ok = T.r("Collegati")) { r -> if (r != null) { password = r[0]; parti(larga, alta) } })
    }
    override fun chiudi() {
        giro++; val c = canale; canale = null; (mano as? ManoRdp)?.saluta(); mano = null; mosso = {}; immagine.via()
        // Un attimo perché il saluto parta: così Windows non tiene la sessione per caduta.
        if (c != null) { m.rete.morta(c); Thread { try { Thread.sleep(150) } catch (e: InterruptedException) { /* si chiude subito */ }; c.close() }.start() }
    }
    companion object {
        /** Quello che manca per entrare in Windows si chiede prima. VNC lo chiede solo se il server lo vuole. */
        fun chiedi(m: MainActivity, s: JSONObject, poi: (String, String?) -> Unit) {
            val u = s.s("user"); if (s.tipo == "vnc" || u.isNotEmpty() && s.o("password") != null) return poi(u, s.o("password"))
            m.chiedi(Domanda(T.r("Accesso a {0}", s.nome), campi = listOfNotNull(if (u.isEmpty()) Domanda.Campo(T.r("Utente"), false) else null, Domanda.Campo(T.r("Password"), true)), ok = T.r("Collegati")) { r -> if (r != null) poi(u.ifEmpty { r[0] }, r.last()) })
        }
    }
}

/**
 * Lo schermo remoto e le dita: tocco = clic, due tocchi = doppio clic, tocco lungo = tasto destro o trascina, un dito = rotella (o sposta la vista, se ingrandita), due dita = ingrandisci.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Tela(private val m: MainActivity, private val t: Desk, private val scrive: (String) -> Unit, private val batte: (Tasto) -> Unit, private val ingrandita: (Boolean) -> Unit) : View(m) {
    private val d = m.resources.displayMetrics.density; private val penna = Paint(Paint.FILTER_BITMAP_FLAG)
    private var zoom = 1f; private var vx = 0f; private var vy = 0f
    /** Spazio senza la tastiera: su quello si misura lo schermo remoto, che così non si rimpicciolisce mentre si scrive. */
    private var pienaL = 0; private var pienaA = 0; private var ultimoY = 0
    init { isFocusable = true; isFocusableInTouchMode = true; if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false; setBackgroundColor(Color.BLACK); contentDescription = T.r("Schermo di {0}", t.nome); importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO }

    /** Lo schermo del PC segue l'orientamento del telefono; ruotando si adatta. */
    fun misure(): Pair<Int, Int> { val w = (if (width > 0) width / d else 400f); val h = (if (height > 0) height / d else 700f); val k = if (w > h) 760 / h else 820 / w; return min(2400, (w * k).roundToInt()) and 3.inv() to (min(2400, (h * k).roundToInt()) and 1.inv()) }
    private fun scala() = if (t.immagine.larga == 0) 1f else min(width / t.immagine.larga.toFloat(), pienaA / t.immagine.alta.toFloat())
    fun posa() {
        if (t.immagine.larga == 0) return invalidate(); val k = scala() * zoom; val w = t.immagine.larga * k; val h = t.immagine.alta * k
        fun entro(p: Float, grande: Float, posto: Int) = if (grande <= posto) (posto - grande) / 2 else max(posto - grande, min(0f, p))
        vx = entro(vx, w, width); vy = entro(vy, h, height); ingrandita(zoom > 1.02f); invalidate()
    }
    fun intera() { zoom = 1f; vx = 0f; vy = 0f; posa() }
    private val ruotata = Runnable { pienaA = height; val (w, h) = misure(); t.mano?.misura(w, h); posa(); removeCallbacks(ancora); postDelayed(ancora, 4200) }
    /** Se il telefono si gira due volte di fila la seconda misura aspetta la prima: qui si controlla che sia arrivata. */
    private val ancora = Runnable { val (w, h) = misure(); if (t.immagine.larga != w || t.immagine.alta != h) t.mano?.misura(w, h) }
    override fun onSizeChanged(w: Int, h: Int, pw: Int, ph: Int) {
        if (w == 0 || h == 0) return
        // Cambia la larghezza = telefono ruotato. Cambia solo l'altezza = tastiera.
        if (w != pienaL) { val prima = pienaL == 0; pienaL = w; pienaA = h; zoom = 1f; vx = 0f; vy = 0f; removeCallbacks(ruotata); if (!prima) postDelayed(ruotata, 400) }
        else { if (h < ph && ultimoY > 0) vy = h / 2f - ultimoY * scala() * zoom; pienaA = max(pienaA, h) }
        if (!t.partita) post { if (!t.partita) misure().let { (a, b) -> t.parti(a, b) } }; posa()
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(ruotata); removeCallbacks(ancora); removeCallbacks(lungo) }
    override fun onDraw(c: Canvas) { val k = scala() * zoom; c.translate(vx, vy); c.scale(k, k); t.immagine.disegna(c, penna) }

    // ---------- dita ----------
    private enum class Modo { NIENTE, TOCCO, SPOSTA, DUE, TRASCINA }
    private var modo = Modo.NIENTE; private var ax = 0f; private var ay = 0f; private var px = 0f; private var py = 0f; private var gira = 0f; private var trascinato = false
    private var toccoQuando = 0L; private var tx = 0f; private var ty = 0f; private var apertura = 1f; private var mx = 0f; private var my = 0f
    private fun la(x: Float, y: Float): Pair<Int, Int> { val k = scala() * zoom; return ((x - vx) / k).roundToInt().coerceIn(0, max(0, t.immagine.larga - 1)) to ((y - vy) / k).roundToInt().coerceIn(0, max(0, t.immagine.alta - 1)) }
    private fun muovi(x: Float, y: Float) { val (a, b) = la(x, y); t.mano?.muovi(a, b) }
    private val lungo = Runnable { if (modo == Modo.TOCCO) { modo = Modo.TRASCINA; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); muovi(ax, ay) } }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { requestFocus(); modo = Modo.TOCCO; ax = e.x; ay = e.y; px = ax; py = ay; gira = 0f; trascinato = false; removeCallbacks(lungo); postDelayed(lungo, 450) }
            MotionEvent.ACTION_POINTER_DOWN -> { removeCallbacks(lungo); if (e.pointerCount == 2) { if (trascinato) t.mano?.bottone(0, false); trascinato = false; modo = Modo.DUE; due(e) } }
            MotionEvent.ACTION_MOVE -> if (e.pointerCount == 2 && modo == Modo.DUE) {
                val a = apertura; val x = mx; val y = my; due(e); val z = (zoom * apertura / a).coerceIn(1f, 5f); val f = z / zoom; vx = mx - (x - vx) * f; vy = my - (y - vy) * f; zoom = z; posa()
            } else if (e.pointerCount == 1) {
                val lontano = hypot(e.x - ax, e.y - ay) / d; if (modo == Modo.TOCCO && lontano > 9) { removeCallbacks(lungo); modo = Modo.SPOSTA }
                if (modo == Modo.SPOSTA) { if (zoom > 1.02f || height < t.immagine.alta * scala() - 2) { vx += e.x - px; vy += e.y - py; posa() } else { gira += (e.y - py) / d; if (abs(gira) > 14) { muovi(ax, ay); t.mano?.rotella((gira * 3).roundToInt()); gira = 0f } } }
                if (modo == Modo.TRASCINA) { if (!trascinato && lontano > 6) { trascinato = true; t.mano?.bottone(0, true) }; if (trascinato) muovi(e.x, e.y) }
                px = e.x; py = e.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(lungo)
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    // Secondo tocco vicino e veloce: stessa posizione, così Windows lo vede come doppio clic.
                    if (modo == Modo.TOCCO) { val vicino = e.eventTime - toccoQuando < 400 && hypot(ax - tx, ay - ty) < 28 * d; if (!vicino) { tx = ax; ty = ay }; toccoQuando = if (vicino) 0 else e.eventTime; val (x, y) = la(tx, ty); ultimoY = y; t.mano?.clic(x, y) }
                    if (modo == Modo.TRASCINA && !trascinato) { val (x, y) = la(ax, ay); t.mano?.clic(x, y, 2) }
                }
                if (trascinato) t.mano?.bottone(0, false); trascinato = false; modo = Modo.NIENTE
            }
        }
        return true
    }
    private fun due(e: MotionEvent) { apertura = max(1f, hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))); mx = (e.getX(0) + e.getX(1)) / 2; my = (e.getY(0) + e.getY(1)) / 2 }

    // ---------- tastiera ----------
    override fun onCheckIsTextEditor() = true
    override fun onCreateInputConnection(e: EditorInfo): InputConnection = Battitura(this, e, scrive) { k -> if (tasto(k, true)) ({ tasto(k, false) }) else null }
    /** Anche le tastiere Bluetooth. `prova` = dice solo se il tasto è per il server. */
    private fun tasto(k: KeyEvent, prova: Boolean): Boolean {
        TENUTI[k.keyCode]?.let { if (!prova) t.mano?.tieni(it, k.action == KeyEvent.ACTION_DOWN); return true }
        val n = NOMI[k.keyCode]; val u = if (n != null) 0 else k.getUnicodeChar(k.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_ON or KeyEvent.META_META_MASK).inv())
        if (n == null && (u < 32 || u and KeyCharacterMap.COMBINING_ACCENT != 0)) return false; if (prova || k.action != KeyEvent.ACTION_DOWN) return true
        if (n != null) batte(n) else scrive(String(Character.toChars(u))); return true
    }
    override fun onKeyDown(c: Int, k: KeyEvent) = tasto(k, false) || super.onKeyDown(c, k)
    override fun onKeyUp(c: Int, k: KeyEvent) = tasto(k, false) || super.onKeyUp(c, k)
    companion object {
        private val TENUTI = mapOf(KeyEvent.KEYCODE_CTRL_LEFT to Tasto.CTRL, KeyEvent.KEYCODE_CTRL_RIGHT to Tasto.CTRL, KeyEvent.KEYCODE_ALT_LEFT to Tasto.ALT, KeyEvent.KEYCODE_META_LEFT to Tasto.WIN, KeyEvent.KEYCODE_META_RIGHT to Tasto.WIN, KeyEvent.KEYCODE_SHIFT_LEFT to Tasto.MAIUSC, KeyEvent.KEYCODE_SHIFT_RIGHT to Tasto.MAIUSC)
        private val NOMI = mapOf(KeyEvent.KEYCODE_ENTER to Tasto.INVIO, KeyEvent.KEYCODE_NUMPAD_ENTER to Tasto.INVIO, KeyEvent.KEYCODE_DEL to Tasto.INDIETRO, KeyEvent.KEYCODE_TAB to Tasto.TAB, KeyEvent.KEYCODE_ESCAPE to Tasto.ESC, KeyEvent.KEYCODE_FORWARD_DEL to Tasto.CANC, KeyEvent.KEYCODE_MOVE_HOME to Tasto.INIZIO, KeyEvent.KEYCODE_MOVE_END to Tasto.FINE, KeyEvent.KEYCODE_PAGE_UP to Tasto.PAGSU, KeyEvent.KEYCODE_PAGE_DOWN to Tasto.PAGGIU,
            KeyEvent.KEYCODE_DPAD_UP to Tasto.SU, KeyEvent.KEYCODE_DPAD_DOWN to Tasto.GIU, KeyEvent.KEYCODE_DPAD_LEFT to Tasto.SINISTRA, KeyEvent.KEYCODE_DPAD_RIGHT to Tasto.DESTRA) + (0..11).associate { KeyEvent.KEYCODE_F1 + it to Tasto.entries[Tasto.F1.ordinal + it] }
    }
}

/** Quello che arriva dalla tastiera a schermo, dritto alla sessione: niente correzioni e niente parole in sospeso. `tasto` dice cosa fare di un tasto speciale; null = ci pensa Android. */
class Battitura(v: View, e: EditorInfo, private val manda: (String) -> Unit, private val tasto: (KeyEvent) -> (() -> Unit)?) : BaseInputConnection(v, false) {
    init {
        e.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        e.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    private var composto = ""
    override fun commitText(s: CharSequence, p: Int): Boolean { composto = ""; if (s.isNotEmpty()) manda(s.toString().replace("\n", "\r")); return true }
    override fun setComposingText(s: CharSequence, p: Int): Boolean { composto = s.toString(); return true }
    override fun finishComposingText(): Boolean { if (composto.isNotEmpty()) { val s = composto; composto = ""; manda(s) }; return true }
    // Invio, Canc e Tab per la stessa strada delle lettere: come eventi tasto potrebbero superare l'ultima lettera scritta.
    override fun sendKeyEvent(k: KeyEvent): Boolean { val f = tasto(k) ?: return super.sendKeyEvent(k); if (k.action == KeyEvent.ACTION_DOWN) finishComposingText(); f(); return true }
    override fun performEditorAction(a: Int): Boolean { finishComposingText(); manda("\r"); return true }
    override fun deleteSurroundingText(b: Int, a: Int): Boolean { if (composto.isNotEmpty()) composto = "" else manda("\u007f".repeat(b.coerceIn(0, 64))); return true }
}

class DeskPagina(m: MainActivity, override val di: Desk) : Pagina(m), DiAperta {
    /** Tasti della barra che restano premuti fino al prossimo. */
    private val fissi = LinkedHashSet<Tasto>()
    private val tela = Tela(m, di, ::scrivi, ::batti) { intero.visibility = if (it) View.VISIBLE else View.GONE }
    private val nome = v.testo("", 17, forte = true, righe = 1); private val sotto = v.testo("", 13, Colori.TENUE, righe = 1); private val colore = v.punto(0)
    private val intero: TextView by lazy { v.bottone(T.r("Intero")) { tela.intera() }.apply { textSize = 14f; minHeight = v.dp(36); setPadding(v.dp(13), 0, v.dp(13), 0); visibility = View.GONE } }
    private val modi: Map<Tasto, TextView> = listOf(Tasto.CTRL to "Ctrl", Tasto.ALT to "Alt", Tasto.WIN to "Win", Tasto.MAIUSC to T.r("Maiusc")).associate { (k, s) -> k to v.barra(s) { val si = fissi.add(k); if (!si) fissi.remove(k); di.mano?.tieni(k, si); segna() } }
    private val fine = v.colonna(spazio = 14).apply { background = v.tondo(Colori.RIALZO, 18, Colori.LINEA); setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16)); isClickable = true }
    private var detto = ""
    private fun k(s: String, k: Tasto, dice: String = s) = v.barra(s, dice) { batti(k) }
    override val vista: View = v.colonna().apply {
        setBackgroundColor(Colori.FONDO)
        addView(v.fila(v.tasto("chevron", T.r("Elenco server")) { m.indietro() }.apply { scaleX = -1f }, v.colonna(v.fila(colore, nome, spazio = 9), sotto).apply { layoutParams = v.resto() }, intero, v.tasto("list", T.r("Altro")) { menu() }, spazio = 10).apply { minimumHeight = v.dp(52); setPadding(v.dp(4), v.dp(4), v.dp(4), v.dp(4)) }, v.larga()); addView(v.linea())
        addView(FrameLayout(m).apply { addView(tela); addView(fine, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(v.dp(12), 0, v.dp(12), v.dp(12)) }) }, v.resto(false)); addView(v.linea())
        addView(v.striscia(listOf(v.barra(T.r("Tastiera")) { m.tastiera(true, tela) }) + modi.values + listOf(k("Esc", Tasto.ESC), k("Tab", Tasto.TAB), k(T.r("Canc"), Tasto.CANC), k("←", Tasto.SINISTRA, T.r("Sinistra")), k("↑", Tasto.SU, T.r("Su")), k("↓", Tasto.GIU, T.r("Giù")), k("→", Tasto.DESTRA, T.r("Destra")),
            v.barra(T.r("Incolla")) { val x = Appunti.leggi(m); if (x.isNotEmpty()) scrivi(x.replace(Regex("\r?\n"), "\r")) }, k(T.r("Inizio"), Tasto.INIZIO), k(T.r("Fine"), Tasto.FINE), k(T.r("Pag↑"), Tasto.PAGSU), k(T.r("Pag↓"), Tasto.PAGGIU))), v.larga())
    }
    init { di.mosso = { nuova -> if (nuova) tela.post { tela.posa() } else tela.postInvalidateOnAnimation() } }
    private fun segna() = modi.forEach { (k, b) -> v.accesa(b, k in fissi) }
    private fun lascia() { if (fissi.isEmpty()) return; fissi.forEach { di.mano?.tieni(it, false) }; fissi.clear(); segna() }
    private fun scrivi(s: String) { di.mano?.testo(s); lascia() }
    private fun batti(k: Tasto) { di.mano?.batti(k); lascia() }
    private fun menu() = v.tendina(vista) { voce ->
        voce(T.r("Ctrl+Alt+Canc"), Colori.TESTO, true) { di.mano?.ctrlAltCanc() }; voce(T.r("Alt+F4 (chiudi finestra)"), Colori.TESTO, true) { di.mano?.run { tieni(Tasto.ALT, true); batti(Tasto.F4); tieni(Tasto.ALT, false) } }; voce(T.r("Chiudi sessione"), Colori.MALE, true) { m.togli(di) }
    }
    override fun entra() { di.davanti = true; tela.requestFocus(); tela.posa() }
    override fun esce() { di.davanti = false; m.tastiera(false) }
    override fun aggiorna() {
        nome.text = di.nome; val c = Colori.gruppo(m.archivio, di.s.s("folder")); colore.visibility = if (c == null) View.GONE else View.VISIBLE; c?.let { colore.background = v.tondo(it, 99) }
        sotto.text = when (di.stato) { Collegamento.APERTA -> (if (di.via.isEmpty()) "" else "VPN ${di.via} · ") + di.s.host; Collegamento.APRE -> T.r("Collegamento…"); else -> T.r("Disconnesso") }
        if (di.stato != Collegamento.APERTA && fissi.isNotEmpty()) { fissi.clear(); segna() }
        val ora = when (di.stato) { Collegamento.APERTA -> ""; Collegamento.APRE -> T.r("Mi collego a {0}…", di.nome); else -> di.perche }; fine.visibility = if (di.stato == Collegamento.APERTA) View.GONE else View.VISIBLE; val chiave = "${di.stato} $ora"; if (chiave == detto) return; detto = chiave; fine.removeAllViews(); if (ora.isEmpty()) return
        val b = if (di.stato == Collegamento.APRE) v.fila(v.bottone(T.r("Annulla")) { m.togli(di) }) else v.fila(v.bottone(T.r("Chiudi")) { m.togli(di) }, v.bottone(T.r("Ricollega"), Vista.Tipo.PIENO) { tela.misure().let { (w, h) -> di.ricollega(w, h) } }, spazio = 10); b.gravity = Gravity.END; fine.addView(v.testo(ora, 16, forte = true), v.larga()); fine.addView(b, v.larga())
    }
}
