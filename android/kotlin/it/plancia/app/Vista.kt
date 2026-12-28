package it.plancia.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.*
import android.text.*
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import kotlin.math.roundToInt

/** Gli stessi colori della versione per PC. */
object Colori {
    const val FONDO = 0xFF0C0E14.toInt(); const val CARTA = 0xFF141822.toInt(); const val RIALZO = 0xFF1C212D.toInt(); const val AVVISO = 0xFF262C3B.toInt()
    const val LINEA = 0x17FFFFFF; const val VELO = 0x12FFFFFF; const val SCELTO = 0x1AFFFFFF
    const val TESTO = 0xFFDDE2EE.toInt(); const val TENUE = 0xFF939CB0.toInt(); const val ACCENTO = 0xFF7CC4FF.toInt(); const val SU_ACCENTO = 0xFF08131F.toInt()
    const val OK = 0xFF7FD99A.toInt(); const val ATTENTO = 0xFFF0C674.toInt(); const val MALE = 0xFFFF7A85.toInt(); const val SU_MALE = 0xFF1D0508.toInt()
    /** Colori dei gruppi (src/shared/colors.ts). Nell'archivio va solo il nome. */
    private val GRUPPI = mapOf("rosso" to 0xFFE5484D, "arancio" to 0xFFEE7A2F, "giallo" to 0xFFCF9A12, "verde" to 0xFF3FA45B, "acqua" to 0xFF17A2A6, "blu" to 0xFF3E7BFA, "viola" to 0xFF8E5CF0, "rosa" to 0xFFDC4F9B)
    /** Tinta di un gruppo: la sua o quella del gruppo che lo contiene. */
    fun gruppo(a: Archivio, cartella: String): Int? {
        val m = a.tutte("gruppo").associate { it.s("path") to it.s("color") }; var p = cartella
        while (p.isNotEmpty()) { GRUPPI[m[p]]?.let { return it.toInt() }; p = p.substringBeforeLast('/', "") }; return null
    }
}

/** I pezzi con cui sono fatte tutte le schermate. */
@SuppressLint("ViewConstructor")
class Vista(val c: Context) {
    fun dp(n: Number) = (n.toFloat() * c.resources.displayMetrics.density).roundToInt()
    fun tondo(colore: Int, raggio: Number, bordo: Int = 0) = GradientDrawable().apply { setColor(colore); cornerRadius = dp(raggio).toFloat(); if (bordo != 0) setStroke(dp(1), bordo) }
    /** Uno sfondo che risponde al tocco. */
    fun tocco(sotto: Drawable?, raggio: Number = 0): Drawable = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), sotto, tondo(Color.WHITE, raggio))
    fun icona(n: String, lato: Number = 20, colore: Int = Colori.TENUE) = Icona(n, dp(lato), colore)

    fun colonna(vararg figli: View, spazio: Number = 0) = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; distanza(this, spazio); figli.forEach { addView(it, larga()) } }
    fun fila(vararg figli: View, spazio: Number = 0) = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; distanza(this, spazio); figli.forEach { addView(it) } }
    private fun distanza(l: LinearLayout, n: Number) { if (dp(n) > 0) { l.showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE; l.dividerDrawable = GradientDrawable().apply { setColor(0); setSize(dp(n), dp(n)) } } }
    fun larga(alta: Int = -2) = LinearLayout.LayoutParams(-1, alta)
    /** Occupa lo spazio che resta: in una fila in larghezza, in una colonna in altezza. */
    fun resto(fila: Boolean = true) = if (fila) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, 0, 1f)
    fun quadro(lato: Number) = LinearLayout.LayoutParams(dp(lato), dp(lato))

    fun testo(s: CharSequence, sp: Number = 16, colore: Int = Colori.TESTO, forte: Boolean = false, righe: Int = 0) = TextView(c).apply {
        text = s; textSize = sp.toFloat(); setTextColor(colore); if (forte) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (righe > 0) { maxLines = righe; if (righe == 1) isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }
    }
    enum class Tipo { NORMALE, PIENO, ROSSO, TESTO_ROSSO }
    fun bottone(s: String, tipo: Tipo = Tipo.NORMALE, icona: String? = null, fai: () -> Unit) = TextView(c).apply {
        val col = when (tipo) { Tipo.PIENO -> Colori.SU_ACCENTO; Tipo.ROSSO -> Colori.SU_MALE; Tipo.TESTO_ROSSO -> Colori.MALE; else -> Colori.TESTO }
        text = s; textSize = 16f; gravity = Gravity.CENTER; setTextColor(col); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); isSingleLine = true; ellipsize = TextUtils.TruncateAt.END
        background = tocco(when (tipo) { Tipo.PIENO -> tondo(Colori.ACCENTO, 14); Tipo.ROSSO -> tondo(Colori.MALE, 14); else -> tondo(Colori.CARTA, 14, Colori.LINEA) }, 14)
        minHeight = dp(46); setPadding(dp(18), 0, dp(18), 0); clic(this, fai)
        if (icona != null) { setCompoundDrawablesWithIntrinsicBounds(icona(icona, 20, col), null, null, null); compoundDrawablePadding = dp(10) }
    }
    fun acceso(v: View, si: Boolean) { v.isEnabled = si; v.alpha = if (si) 1f else .4f }
    /** Pulsante con la sola icona: `dice` è il nome per chi usa un lettore dello schermo. */
    fun tasto(n: String, dice: String, colore: Int = Colori.TENUE, lato: Number = 20, fai: () -> Unit) = ImageView(c).apply { setImageDrawable(icona(n, lato, colore)); scaleType = ImageView.ScaleType.CENTER; contentDescription = dice; background = tocco(null, 12); layoutParams = quadro(44); clic(this, fai) }
    private fun clic(v: View, fai: () -> Unit) { v.isClickable = true; v.isFocusable = true; v.setOnClickListener { fai() } }
    fun figura(d: Drawable, lato: Number) = ImageView(c).apply { setImageDrawable(d); layoutParams = quadro(lato) }
    fun punto(colore: Int, lato: Number = 10) = View(c).apply { background = tondo(colore, 99); layoutParams = quadro(lato) }

    // ---------- moduli ----------
    enum class Scrive { TESTO, PASSWORD, NUMERO, INDIRIZZO }
    fun campo(valore: String = "", tipo: Scrive = Scrive.TESTO, suggerimento: String = "", fondo: Int = Colori.CARTA, tocca: () -> Unit = {}, cambia: ((String) -> Unit)? = null) = EditText(c).apply {
        // Prima "una riga sola": messo dopo, Android toglierebbe i pallini alle password.
        isSingleLine = true; inputType = when (tipo) { Scrive.PASSWORD -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; Scrive.NUMERO -> InputType.TYPE_CLASS_NUMBER; Scrive.INDIRIZZO -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        // Quello che si scrive qui sono server e password: la tastiera non deve impararlo.
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        typeface = Typeface.DEFAULT; textSize = 16f; setTextColor(Colori.TESTO); setHintTextColor(Colori.TENUE); hint = suggerimento; setText(valore); setSelection(text.length); minHeight = dp(48); setPadding(dp(14), 0, dp(14), 0)
        val a = tondo(fondo, 13, Colori.LINEA); val b = tondo(fondo, 13, Colori.ACCENTO); background = a; setOnFocusChangeListener { _, f -> background = if (f) b else a; setPadding(dp(14), 0, dp(14), 0) }
        addTextChangedListener(object : TextWatcher { override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}; override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}; override fun afterTextChanged(e: Editable) { cambia?.invoke(e.toString()); tocca() } })
    }
    /** Prende la password principale da un campo e lo svuota: il testo, che Java non sa cancellare, non si crea mai. Chi riceve i byte li azzera. */
    fun prendi(e: EditText): ByteArray {
        val t = e.text; val c = CharArray(t.length); t.getChars(0, t.length, c, 0); t.replace(0, t.length, "\u0000".repeat(t.length)); t.clear()
        val b = Charsets.UTF_8.newEncoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE).encode(java.nio.CharBuffer.wrap(c)); c.fill('\u0000'); return ByteArray(b.remaining()).also { b.get(it); b.array().fill(0) }
    }
    /** Cosa fa il tasto della tastiera in basso a destra. */
    fun alla(v: EditText, fai: () -> Unit) { v.imeOptions = v.imeOptions or EditorInfo.IME_ACTION_DONE; v.setOnEditorActionListener { _, _, _ -> fai(); true } }
    fun etichetta(nome: String, v: View, nota: String? = null) = colonna(testo(nome, 13, Colori.TENUE).apply { labelFor = (if (v.id == View.NO_ID) View.generateViewId().also { v.id = it } else v.id) }, v, spazio = 5).apply { if (nota != null) addView(testo(nota, 13, Colori.TENUE), larga()) }
    /** Una casella con il suo testo; si tocca tutta la riga. */
    fun spunta(nome: String, nota: String?, valore: Boolean, attiva: Boolean = true, cambia: (Boolean) -> Unit): CheckBox = CheckBox(c).apply {
        text = if (nota == null) nome else SpannableStringBuilder(nome + "\n").apply { val a = length; append(nota); setSpan(android.text.style.RelativeSizeSpan(.867f), a, length, 0); setSpan(android.text.style.ForegroundColorSpan(Colori.TENUE), a, length, 0) }
        textSize = 15f; setTextColor(Colori.TESTO); buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Colori.ACCENTO, Colori.TENUE)); minHeight = dp(44); setPadding(dp(10), dp(4), 0, dp(4)); gravity = if (nota == null) Gravity.CENTER_VERTICAL else Gravity.TOP
        isChecked = valore; isEnabled = attiva; if (!attiva) alpha = .6f; setOnCheckedChangeListener { _, s -> cambia(s) }
    }
    // ---------- barre delle sessioni ----------
    /** Un tasto della barra sotto un terminale o un desktop. Non prende il fuoco, che resta a chi scrive. */
    fun barra(s: String, dice: String = s, fai: () -> Unit) = testo(s, 14).apply { gravity = Gravity.CENTER; minWidth = dp(44); setPadding(dp(11), 0, dp(11), 0); background = tocco(tondo(Colori.VELO, 10), 10); contentDescription = dice; isFocusable = false; setOnClickListener { fai() }; layoutParams = LinearLayout.LayoutParams(-2, dp(42)) }
    /** Un tasto che resta premuto. */
    fun accesa(b: TextView, si: Boolean) { b.background = tocco(tondo(if (si) Colori.ACCENTO else Colori.VELO, 10), 10); b.setTextColor(if (si) Colori.SU_ACCENTO else Colori.TESTO); b.isSelected = si }
    fun striscia(l: List<View>) = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; setBackgroundColor(Colori.CARTA); addView(fila(*l.toTypedArray(), spazio = 5).apply { setPadding(dp(6), dp(6), dp(6), dp(6)) }) }
    /** Il menu in alto a destra. Ogni voce: testo, colore, se chiude il menu, cosa fa. */
    fun tendina(sotto: View, riempi: (voce: (String, Int, Boolean, () -> Unit) -> Unit) -> Unit) {
        val p = PopupWindow(c).apply { isFocusable = true; isOutsideTouchable = true; setBackgroundDrawable(tondo(Colori.RIALZO, 16, Colori.LINEA)); elevation = dp(12).toFloat() }; val l = colonna().apply { setPadding(dp(6), dp(6), dp(6), dp(6)) }
        riempi { s, colore, chiudi, fai -> l.addView(testo(s, 16, colore).apply { minHeight = dp(46); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0); background = tocco(null, 11); setOnClickListener { if (chiudi) p.dismiss(); fai() } }, larga()) }
        p.contentView = l; p.showAtLocation(sotto, Gravity.TOP or Gravity.END, dp(8), IntArray(2).also { sotto.getLocationInWindow(it) }[1] + dp(54))
    }
    fun titolo(s: String) = testo(s, 13, Colori.ACCENTO, true)
    fun linea() = View(c).apply { setBackgroundColor(Colori.LINEA); layoutParams = larga(dp(1)) }
    /** Contenuto che scorre, con i margini dei moduli. */
    fun modulo(dentro: LinearLayout) = ScrollView(c).apply { isFillViewport = true; dentro.setPadding(dp(16), dp(8), dp(16), dp(32)); addView(dentro) }
    fun testata(vararg v: View) = fila(*v, spazio = 10).apply { minimumHeight = dp(60); setPadding(dp(16), dp(8), dp(8), dp(8)) }
}
