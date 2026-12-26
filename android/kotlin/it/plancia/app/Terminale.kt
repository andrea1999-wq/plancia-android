package it.plancia.app

import android.annotation.SuppressLint
import android.graphics.*
import android.text.InputType
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.util.UUID
import kotlin.math.*
import org.json.JSONObject

/** Lo schermo di un terminale, tenuto dal motore. Dopo `chiudi` non risponde più, da qualunque filo lo si chiami. */
class Schermo(colonne: Int, righe: Int) {
    private var h = Motore.nuovo(colonne, righe)
    @Synchronized fun scrivi(b: ByteArray) = if (h == 0L) ByteArray(0) else Motore.scrivi(h, b)
    @Synchronized fun misura(c: Int, r: Int) { if (h != 0L) Motore.misura(h, c, r) }
    @Synchronized fun disegna(indietro: Int) = if (h == 0L) IntArray(8) else Motore.disegna(h, indietro)
    @Synchronized fun testo(y0: Int, x0: Int, y1: Int, x1: Int) = if (h == 0L) "" else String(Motore.testo(h, y0, x0, y1, x1), Charsets.UTF_8)
    @Synchronized fun chiudi() { if (h != 0L) Motore.chiudi(h); h = 0 }
}

/** Un terminale aperto. `dentro` = parte da un comando, per esempio in un container: comando e nome. */
class Scheda(private val m: MainActivity, val s: JSONObject, val dentro: Pair<String, String>? = null) : Aperta {
    val id = UUID.randomUUID().toString(); var colonne = 80; var righe = 24; val schermo = Schermo(colonne, righe)
    override var stato = Collegamento.APRE; private set
    var perche = ""; private set
    var via = ""; private set
    @Volatile private var guscio: Shell? = null
    /** Cambia a ogni collegamento: quello vecchio non deve toccare quello nuovo. */
    private var giro = 0
    /** Qualcosa è cambiato sullo schermo: chi lo mostra lo ridisegna. */
    @Volatile var mosso: () -> Unit = {}
    /** I pannelli già cercati su questo server, finché resta collegato. */
    var pannelli: List<String>? = null
    override val nome get() = if (dentro == null) s.nome else "${s.nome} › ${dentro.second}"
    override val sotto get() = when (stato) { Collegamento.CHIUSA -> perche; Collegamento.APRE -> T.r("Collegamento…"); else -> s.host }
    val ssh get() = guscio as? Ssh
    /** Un server intero: non un container aperto dentro a un server, e non un apparato vecchio, che spesso accetta un solo canale. */
    val intero get() = (s.tipo == "ssh" || s.tipo == "mosh") && dentro == null && !s.optBoolean("legacy")

    fun parti() {
        val n = ++giro; stato = Collegamento.APRE; perche = ""; via = ""; pannelli = null; m.aggiorna(); val c = colonne; val r = righe
        fun mio() = n == giro
        m.lavora({
            val g = Strada.per(m.archivio, s)
            val voce = object : Voce(m.rete, s, g, { v -> m.runOnUiThread { if (mio()) { via = v; m.aggiorna() } } }) {
                override fun data(text: String) { val x = schermo.scrivi(text.toByteArray()); if (x.isNotEmpty()) guscio?.write(String(x)); mosso() }
                override fun closed(why: String) { guscio?.let { m.rete.morta(it) }; m.runOnUiThread { if (mio()) { stato = Collegamento.CHIUSA; perche = why; m.aggiorna() } } }
            }
            val pronto = Runnable { m.runOnUiThread { if (mio()) { stato = Collegamento.APERTA; guscio?.resize(colonne, righe); m.aggiorna() } }; m.notifiche() }
            if (!mio()) return@lavora
            if (s.tipo == "telnet") { val t = Telnet(Way(voce, g.ponti, g.vpn), s.s("user"), s.o("password")); guscio = t; m.rete.viva(t); t.run(s.host, s.porta, c, r, pronto) }
            else { val x = Ssh(voce, g.vpn); guscio = x; m.rete.viva(x); val parte = dentro?.first ?: if (s.optBoolean("tmux")) Strada.tmux(m.assets.open("tmux.sh").use { String(it.readBytes()) }, id) else null; x.run(g.ponti, parte, c, r, pronto) }
        }, { if (mio()) { stato = Collegamento.CHIUSA; perche = it.message ?: it.javaClass.simpleName; m.aggiorna() } }) {}
    }
    fun scrivi(t: String) { if (stato == Collegamento.APERTA) guscio?.let { g -> g.write(t) } }
    fun misura(c: Int, r: Int) { if (c == colonne && r == righe) return; colonne = c; righe = r; schermo.misura(c, r); if (stato == Collegamento.APERTA) guscio?.resize(c, r) }
    /** Come incollare in un terminale vero: chi lo sa fare riceve il testo segnato, così non lo esegue da solo. */
    fun incolla(t: String) { val x = t.replace("\n", "\r"); scrivi(if (protetto) "\u001b[200~$x\u001b[201~" else x) }
    val protetto get() = schermo.disegna(0)[5] and 2 != 0
    /** La riga dove sta il cursore: di solito è il prompt, con il nome della macchina. */
    fun riga(): String { val d = schermo.disegna(0); return if (d[3] < 0) "" else schermo.testo(d[3], 0, d[3], d[0]) }
    override fun chiudi() { giro++; val g = guscio; if (g != null) { m.rete.morta(g); Thread { g.close() }.start() }; schermo.chiudi(); mosso = {} }
    override fun pagina(m: MainActivity) = Terminale(m, this)
}

/** Disegna il terminale e raccoglie quello che si scrive. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Vetro(private val m: MainActivity, private val t: Scheda, private val scrive: (String) -> Unit) : View(m) {
    private val penna = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG); private val tinta = Paint(); private val d = m.resources.displayMetrics.density
    private val normale = Typeface.MONOSPACE; private val grasso = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private var cw = 1f; private var ch = 1f; private var base = 0f; private val sx = 8 * d; private val sy = 6 * d
    /** Righe sopra il fondo che si stanno guardando. */
    private var indietro = 0; private var resto = 0f; private var storia = 0; private var modi = 0
    /** Testo scelto con un tocco lungo: riga e colonna, contate dal fondo della storia. */
    private var sceltoDa: Pair<Int, Int>? = null; private var sceltoA: Pair<Int, Int>? = null; var scelta: (String?) -> Unit = {}
    private val lancio = OverScroller(m); private val lettere = StringBuilder()
    init { isFocusable = true; isFocusableInTouchMode = true; setBackgroundColor(Colori.FONDO); contentDescription = t.nome; importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO; corpo() }

    fun corpo() {
        penna.typeface = normale; penna.textSize = m.pref.corpo * m.resources.displayMetrics.scaledDensity; cw = penna.measureText("MMMMMMMMMM") / 10; val f = penna.fontMetrics; ch = ceil((f.descent - f.ascent) * 1.05f); base = -f.ascent + (ch - (f.descent - f.ascent)) / 2; adatta(); invalidate()
    }
    private var larga = 0; private var partita = false
    private val calma = Runnable { if (width > 0 && height > 0) { t.misura(max(2, ((width - sx - 2 * d) / cw).toInt()), max(2, ((height - sy) / ch).toInt())); if (!partita) { partita = true; if (t.stato == Collegamento.APRE) t.parti() }; invalidate() } }
    /** La tastiera che sale fa cambiare misura più volte di fila: al server ne arriva una. */
    private fun adatta() { removeCallbacks(calma); if (partita) postDelayed(calma, 60) else post(calma) }
    override fun onSizeChanged(w: Int, h: Int, a: Int, b: Int) { if (w != larga) togliScelta(); larga = w; indietro = 0; adatta() }

    override fun onDraw(c: Canvas) {
        val v = t.schermo.disegna(indietro); val w = v[0]; val h = v[1]; storia = v[2]; modi = v[5]; if (indietro > storia) indietro = storia; if (w == 0) return
        for (y in 0 until h) {
            val top = sy + y * ch; var x = 0
            while (x < w) { val f = v[8 + (y * w + x) * 4 + 2]; val a = x; while (x < w && v[8 + (y * w + x) * 4 + 2] == f) x++; if (f != FONDO) { tinta.color = f or NERO; c.drawRect(sx + a * cw, top, sx + x * cw, top + ch, tinta) } }
            scelti(y)?.let { (a, b) -> tinta.color = SCELTO; c.drawRect(sx + a * cw, top, sx + b * cw, top + ch, tinta) }
            if (v[3] == y && indietro == 0) cursore(c, sx + v[4] * cw, top, v[6])
            x = 0
            while (x < w) {
                val i = 8 + (y * w + x) * 4; val col = v[i + 1]; val st = v[i + 3]; val a = x; lettere.setLength(0)
                // Le lettere semplici con lo stesso stile si scrivono insieme; le altre una per una, così restano al loro posto.
                if (v[i] < 0x250 && st and LARGO == 0) while (x < w) { val j = 8 + (y * w + x) * 4; if (v[j] >= 0x250 || v[j + 1] != col || v[j + 3] != st) break; lettere.append(v[j].toChar()); x++ } else { lettere.appendCodePoint(v[i]); x += if (st and LARGO != 0) 2 else 1 }
                if (st == 0 && lettere.isBlank()) continue
                penna.color = if (v[3] == y && v[4] == a && x - a == 1 && indietro == 0 && isFocused && v[6] == 0) Colori.FONDO else col or NERO; penna.typeface = if (st and 1 != 0) grasso else normale; penna.textSkewX = if (st and 2 != 0) -.2f else 0f; penna.isUnderlineText = st and 4 != 0; penna.isStrikeThruText = st and 8 != 0
                c.drawText(lettere, 0, lettere.length, sx + a * cw, top + base, penna)
            }
        }
        if (indietro > 0) { tinta.color = 0x66FFFFFF; val tot = storia + h; val hh = max(24 * d, height * h / tot.toFloat()); val yy = (height - hh) * (storia - indietro) / storia; c.drawRoundRect(width - 4 * d, yy, width - d, yy + hh, 2 * d, 2 * d, tinta) }
    }
    private fun cursore(c: Canvas, x: Float, y: Float, forma: Int) {
        tinta.color = Colori.ACCENTO; if (!isFocused || forma == 0) tinta.alpha = if (isFocused) 200 else 90
        when (forma) { 1 -> c.drawRect(x, y, x + 2 * d, y + ch, tinta); 2 -> c.drawRect(x, y + ch - 2 * d, x + cw, y + ch, tinta); else -> c.drawRect(x, y, x + cw, y + ch, tinta) }; tinta.alpha = 255
    }

    // ---------- dita ----------
    private fun punto(e: MotionEvent) = Pair(((e.y - sy) / ch).toInt().coerceIn(0, t.righe - 1) - indietro, ((e.x - sx) / cw).toInt().coerceIn(0, t.colonne - 1))
    private fun scelti(y: Int): Pair<Int, Int>? { val p = sceltoDa ?: return null; val q = sceltoA ?: return null; val (a, b) = if (compareValuesBy(p, q, { it.first }, { it.second }) <= 0) p to q else q to p; val r = y - indietro; if (r < a.first || r > b.first) return null; return Pair(if (r == a.first) a.second else 0, if (r == b.first) b.second + 1 else t.colonne) }
    fun togliScelta() { if (sceltoDa == null) return; sceltoDa = null; sceltoA = null; scelta(null); invalidate() }
    private var tiene = false
    private val gesti = GestureDetector(m, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { lancio.forceFinished(true); return true }
        override fun onSingleTapUp(e: MotionEvent): Boolean { if (sceltoDa != null) togliScelta() else m.tastiera(true, this@Vetro); return true }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean { scorri(dy); return true }
        override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean { if (modi and 4 == 0) { ultimo = 0; lancio.fling(0, 0, 0, -vy.toInt(), 0, 0, -1_000_000, 1_000_000); postInvalidateOnAnimation() }; return true }
        override fun onLongPress(e: MotionEvent) {
            val (r, x) = punto(e); val riga = t.schermo.testo(r, 0, r, t.colonne); fun parola(i: Int) = i in riga.indices && !riga[i].isWhitespace()
            var a = x; var b = x; while (parola(a - 1) && parola(x)) a--; while (parola(b + 1) && parola(x)) b++
            tiene = true; sceltoDa = r to a; sceltoA = r to b; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); parent.requestDisallowInterceptTouchEvent(true); invalidate()
        }
    })
    private var ultimo = 0
    override fun computeScroll() { if (lancio.computeScrollOffset()) { val y = lancio.currY; scorri((y - ultimo).toFloat()); ultimo = y; postInvalidateOnAnimation() } }
    /** Nei programmi a schermo intero non c'è storia: scorrere manda le frecce, e con tmux una pagina alla volta. */
    private fun scorri(dy: Float) {
        resto += dy; if (modi and 4 != 0 && t.s.optBoolean("tmux")) { val p = height / 3f; while (abs(resto) >= p) { scrive(if (resto < 0) "\u001b[5~" else "\u001b[6~"); resto -= sign(resto) * p }; return }
        val n = (resto / ch).toInt(); if (n == 0) return; resto -= n * ch
        if (modi and 4 != 0) scrive((if (n < 0) freccia('A') else freccia('B')).repeat(min(abs(n), 20))) else { indietro = (indietro - n).coerceIn(0, storia); invalidate() }
    }
    private fun freccia(c: Char) = if (modi and 1 != 0) "\u001bO$c" else "\u001b[$c"
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (tiene) { when (e.actionMasked) { MotionEvent.ACTION_MOVE -> { sceltoA = punto(e); invalidate() }; MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { tiene = false; val (a, b) = sceltoDa!! to sceltoA!!; scelta(t.schermo.testo(a.first, a.second, b.first, b.second)) } }; gesti.onTouchEvent(e); return true }
        return gesti.onTouchEvent(e)
    }

    // ---------- tastiera ----------
    private fun manda(s: String) { togliScelta(); if (indietro != 0) { indietro = 0; invalidate() }; scrive(s) }
    /** Un tasto della barra: le frecce cambiano se il programma lo chiede. */
    fun tasto(s: String) = manda(if (modi and 1 != 0 && Regex("\u001b\\[[A-DHF]").matches(s)) s.replace('[', 'O') else s)
    override fun onCheckIsTextEditor() = true
    /** La tastiera non deve correggere né comporre: il testo va dritto alla sessione. */
    override fun onCreateInputConnection(e: EditorInfo): InputConnection = Battitura(this, e, ::manda) { k -> daTasto(k)?.let { s -> { if (k.action == KeyEvent.ACTION_DOWN) manda(s) } } }
    /** Tastiera fisica e tasti speciali di quella sullo schermo. */
    private fun daTasto(k: KeyEvent): String? {
        fun con(c: Char): String { val n = 1 + (if (k.isShiftPressed) 1 else 0) + (if (k.isAltPressed) 2 else 0) + if (k.isCtrlPressed) 4 else 0; return if (n > 1) "\u001b[1;$n$c" else freccia(c) }
        val s = when (k.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"; KeyEvent.KEYCODE_DEL -> "\u007f"; KeyEvent.KEYCODE_TAB -> if (k.isShiftPressed) "\u001b[Z" else "\t"; KeyEvent.KEYCODE_ESCAPE -> "\u001b"; KeyEvent.KEYCODE_FORWARD_DEL -> "\u001b[3~"; KeyEvent.KEYCODE_INSERT -> "\u001b[2~"
            KeyEvent.KEYCODE_DPAD_UP -> con('A'); KeyEvent.KEYCODE_DPAD_DOWN -> con('B'); KeyEvent.KEYCODE_DPAD_RIGHT -> con('C'); KeyEvent.KEYCODE_DPAD_LEFT -> con('D'); KeyEvent.KEYCODE_MOVE_HOME -> con('H'); KeyEvent.KEYCODE_MOVE_END -> con('F'); KeyEvent.KEYCODE_PAGE_UP -> "\u001b[5~"; KeyEvent.KEYCODE_PAGE_DOWN -> "\u001b[6~"
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F4 -> "\u001bO" + ('P' + (k.keyCode - KeyEvent.KEYCODE_F1)); in KeyEvent.KEYCODE_F5..KeyEvent.KEYCODE_F12 -> "\u001b[${intArrayOf(15, 17, 18, 19, 20, 21, 23, 24)[k.keyCode - KeyEvent.KEYCODE_F5]}~"
            else -> {
                val u = k.getUnicodeChar(k.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_ON).inv()); if (u and KeyCharacterMap.COMBINING_ACCENT != 0 || u < 32) return null; val x = String(Character.toChars(u))
                val y = if (k.isCtrlPressed) controllo(x) ?: return null else x; if (k.isAltPressed && k.metaState and KeyEvent.META_ALT_RIGHT_ON == 0) "\u001b$y" else y
            }
        }; return s
    }
    override fun onKeyDown(c: Int, k: KeyEvent): Boolean { if (c == KeyEvent.KEYCODE_BACK) return super.onKeyDown(c, k); manda(daTasto(k) ?: return super.onKeyDown(c, k)); return true }
    override fun onFocusChanged(f: Boolean, d: Int, r: Rect?) { super.onFocusChanged(f, d, r); invalidate() }

    companion object {
        private const val NERO = 0xFF000000.toInt(); private const val FONDO = 0x0C0E14; private const val LARGO = 16; private const val SCELTO = 0xFF2F4A6B.toInt()
        /** Ctrl con una lettera o un segno. */
        fun controllo(s: String): String? { if (s.length != 1) return null; val c = s[0].lowercaseChar(); return if (c in 'a'..'z') (c - 'a' + 1).toChar().toString() else if (c in "@[\\]^_ ") (if (c == ' ') 0 else c.code and 31).toChar().toString() else null }
    }
}

class Terminale(m: MainActivity, override val di: Scheda) : Pagina(m), DiAperta {
    private var ctrl = false; private var alt = false; private val vetro = Vetro(m, di) { batti(it) }
    private val nome = v.testo("", 17, forte = true, righe = 1); private val sotto = v.testo("", 13, Colori.TENUE, righe = 1); private val colore = v.punto(0)
    private val stato = v.tasto("gauge", T.r("Stato del server")) { m.tastiera(false); m.vai(StatoPagina(m, di)) }
    private val bCtrl = v.barra("Ctrl") { ctrl = !ctrl; segna() }; private val bAlt = v.barra("Alt") { alt = !alt; segna() }
    private val fine = v.colonna(spazio = 14).apply { background = v.tondo(Colori.RIALZO, 18, Colori.LINEA); setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16)); visibility = View.GONE; isClickable = true }
    private val copia = v.fila(spazio = 10).apply { visibility = View.GONE; background = v.tondo(Colori.RIALZO, 14, Colori.LINEA); setPadding(v.dp(6), v.dp(6), v.dp(6), v.dp(6)) }
    private fun invia(s: String, t: String, dice: String = s) = v.barra(s, dice) { vetro.tasto(t) }
    private val tasti = run {
        val segni = listOf("/", "-", "|", "~", "_", "*", "$", "\"").map { invia(it, it) }
        val l = listOf(invia("Esc", "\u001b"), invia("Tab", "\t"), bCtrl, bAlt, invia("←", "\u001b[D", T.r("Sinistra")), invia("↑", "\u001b[A", T.r("Su")), invia("↓", "\u001b[B", T.r("Giù")), invia("→", "\u001b[C", T.r("Destra")), invia("^C", "\u0003"), v.barra(T.r("Incolla")) { incolla() }) + segni + listOf(invia(T.r("Inizio"), "\u001b[H"), invia(T.r("Fine"), "\u001b[F"), invia(T.r("Pag↑"), "\u001b[5~"), invia(T.r("Pag↓"), "\u001b[6~"))
        v.striscia(l)
    }
    override val vista: View = v.colonna().apply {
        setBackgroundColor(Colori.FONDO)
        addView(v.fila(v.tasto("chevron", T.r("Elenco server")) { m.indietro() }.apply { scaleX = -1f }, v.colonna(v.fila(colore, nome, spazio = 9), sotto).apply { layoutParams = v.resto() }, stato, v.tasto("list", T.r("Altro")) { menu() }, spazio = 10).apply { minimumHeight = v.dp(52); setPadding(v.dp(4), v.dp(4), v.dp(4), v.dp(4)) }, v.larga()); addView(v.linea())
        addView(FrameLayout(m).apply { addView(vetro); addView(fine, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(v.dp(12), 0, v.dp(12), v.dp(12)) }); addView(copia, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = v.dp(8) }) }, v.resto(false)); addView(v.linea()); addView(tasti, v.larga())
    }
    init {
        di.mosso = { vetro.postInvalidateOnAnimation() }
        vetro.scelta = { t -> copia.removeAllViews(); copia.visibility = if (t.isNullOrBlank()) View.GONE else View.VISIBLE; if (!t.isNullOrBlank()) { copia.addView(v.bottone(T.r("Copia"), Vista.Tipo.PIENO) { Appunti.scrivi(m, t); vetro.togliScelta(); m.avvisa(T.r("Copiato")) }); copia.addView(v.bottone(T.r("Annulla")) { vetro.togliScelta() }) } }
    }
    private fun segna() { v.accesa(bCtrl, ctrl); v.accesa(bAlt, alt) }
    /** Tutto quello che si digita passa di qui: Ctrl e Alt della barra valgono per il tasto successivo. */
    private fun batti(s: String) { if (di.stato != Collegamento.APERTA) return; var x = s; if (ctrl) Vetro.controllo(x)?.let { x = it }; if (alt) x = "\u001b$x"; if (ctrl || alt) { ctrl = false; alt = false; segna() }; di.scrivi(x) }
    /** Dagli appunti passa solo testo: un comando nascosto non può uscire dall'incolla protetto, e più righe in un server che le esegue subito si vedono prima. */
    private fun incolla() {
        val x = Appunti.leggi(m).replace(Regex("\r\n?"), "\n").replace(Regex("[\\x00-\\x08\\x0b-\\x1f\\x7f-\\x9f]"), ""); if (x.isEmpty() || di.stato != Collegamento.APERTA) return; if (di.protetto || '\n' !in x) return di.incolla(x)
        val l = x.trimEnd().lines(); val n = l.size; m.conferma(if (n > 1) T.r("Incollare {0} righe?", n) else T.r("Incollare anche l'Invio?"), T.r("Il server le eseguirà subito.\n\n{0}{1}", l.take(12).joinToString("\n").take(1200), if (n > 12) T.r("\n… altre {0} righe", n - 12) else ""), T.r("Incolla")) { di.incolla(x) }
    }
    private fun menu() = v.tendina(vista) { voce ->
        fun zoom(n: Int) { m.pref.corpo += n; vetro.corpo() }
        voce(T.r("Comandi salvati"), Colori.TESTO, true) { Comandi(m, di).apri() }; if (di.dentro == null && di.s.ssh) voce(T.r("File"), Colori.TESTO, true) { m.apri(JSONObject(di.s.toString()).put("kind", "sftp")) }
        voce(T.r("Testo più grande"), Colori.TESTO, false) { zoom(1) }; voce(T.r("Testo più piccolo"), Colori.TESTO, false) { zoom(-1) }
        voce(T.r("Copia le ultime righe"), Colori.TESTO, true) { Appunti.scrivi(m, di.schermo.testo(di.righe - 200, 0, di.righe - 1, di.colonne).trimEnd()); m.avvisa(T.r("Ultime righe copiate")) }; voce(T.r("Chiudi sessione"), Colori.MALE, true) { m.togli(di) }
    }
    override fun entra() { vetro.corpo(); vetro.requestFocus() }
    override fun aggiorna() {
        nome.text = di.dentro?.second ?: di.s.nome; val c = Colori.gruppo(m.archivio, di.s.s("folder")); colore.visibility = if (c == null) View.GONE else View.VISIBLE; c?.let { colore.background = v.tondo(it, 99) }
        sotto.text = when (di.stato) { Collegamento.APERTA -> (if (di.via.isEmpty()) "" else "VPN ${di.via} · ") + if (di.dentro != null) di.s.nome else di.s.host; Collegamento.APRE -> T.r("Collegamento…"); else -> T.r("Disconnesso") }
        stato.visibility = if (di.intero && di.stato == Collegamento.APERTA) View.VISIBLE else View.GONE; val chiusa = di.stato == Collegamento.CHIUSA; if (!chiusa) fine.removeAllViews()
        if (chiusa && fine.childCount == 0) {
            val b = v.fila(v.bottone(T.r("Chiudi")) { m.togli(di) }, spazio = 10).apply { gravity = Gravity.END }; if (di.s.s("mac").isNotEmpty() && di.dentro == null) b.addView(v.bottone(T.r("Accendi")) { m.rete.accendi(di.s) }); b.addView(v.bottone(T.r("Ricollega"), Vista.Tipo.PIENO) { di.parti() }); fine.addView(v.testo(di.perche, 16, forte = true), v.larga()); fine.addView(b, v.larga())
        }; fine.visibility = if (chiusa) View.VISIBLE else View.GONE; vetro.invalidate()
    }
}
