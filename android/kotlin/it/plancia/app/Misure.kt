package it.plancia.app

import android.annotation.SuppressLint
import android.graphics.*
import android.text.TextUtils
import android.view.*
import android.widget.*
import java.text.*
import java.util.*
import kotlin.math.*

/** Numeri scritti come sul PC (src/ui/vista.tsx). */
object Numeri {
    private val lingua get() = Locale.forLanguageTag(when { T.words.isEmpty() -> "it"; T.r("Annulla") == "Abbrechen" -> "de"; else -> "en" })
    fun num(n: Double, d: Int = 0): String = NumberFormat.getInstance(lingua).apply { maximumFractionDigits = d; roundingMode = java.math.RoundingMode.HALF_UP }.format(n)
    fun byte(x: Double): String { var n = x; var i = 0; while (n >= 1000 && i < 5) { n /= 1024; i++ }; return "${num(n, if (i > 0 && n < 10) 1 else 0)} ${listOf("B", "KB", "MB", "GB", "TB", "PB")[i]}" }
    fun ritmo(n: Double) = byte(n) + "/s"; fun pct(n: Double) = num(n) + "%"; fun gradi(n: Double) = num(n) + " °C"
    fun da(s: Double): String { val x = s.toLong(); val g = x / 86400; val h = x % 86400 / 3600; val m = x % 3600 / 60; return if (g > 0) T.r("{0} g {1} h", g, h) else if (h > 0) T.r("{0} h {1} min", h, m) else T.r("{0} min", m) }
    fun quando(ms: Long): String = if (ms <= 0) "" else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, lingua).format(Date(ms))

    fun livello(v: Double, attento: Int, male: Int) = if (v >= male) Livello.MALE else if (v >= attento) Livello.ATTENTO else Livello.BENE
    fun cpu(v: Double) = livello(v, 80, 95); fun mem(v: Double) = livello(v, 85, 95); fun disco(v: Double) = livello(v, 80, 90)
    /** I dischi soffrono il caldo prima del processore. */
    fun calore(t: Double, nome: String = "") = if ("drivetemp" in nome) livello(t, 50, 60) else if ("nvme" in nome) livello(t, 70, 80) else if (nome.startsWith("pch")) livello(t, 90, 100) else livello(t, 75, 88)
}

/** Colonne tutte uguali, quante ne stanno; i riquadri della stessa riga sono alti uguali. */
class Griglia(v: Vista, minimo: Number, distanza: Number) : ViewGroup(v.c) {
    private val min = v.dp(minimo); private val gap = v.dp(distanza)
    private fun colonne(w: Int) = max(1, (w + gap) / (min + gap)); private var alte = IntArray(0)
    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); val n = colonne(w); val cw = (w - gap * (n - 1)) / n; alte = IntArray((childCount + n - 1) / n); val cs = MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) { getChildAt(i).measure(cs, MeasureSpec.UNSPECIFIED); alte[i / n] = max(alte[i / n], getChildAt(i).measuredHeight) }
        for (i in 0 until childCount) getChildAt(i).measure(cs, MeasureSpec.makeMeasureSpec(alte[i / n], MeasureSpec.EXACTLY)); setMeasuredDimension(w, alte.sum() + gap * max(0, alte.size - 1))
    }
    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) { val n = colonne(r - l); val cw = (r - l - gap * (n - 1)) / n; var y = 0; for (i in 0 until childCount) { if (i > 0 && i % n == 0) y += alte[i / n - 1] + gap; val x = i % n * (cw + gap); getChildAt(i).layout(x, y, x + cw, y + alte[i / n]) } }
}

/** Una barra di riempimento. */
class Barra(v: Vista, private val quanto: Double, l: Livello, dice: String) : View(v.c) {
    private val alta = v.dp(6); private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val col = if (l == Livello.BENE) Colori.ACCENTO else l.colore
    init { contentDescription = "$dice: ${Numeri.pct(quanto)}" }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), alta)
    override fun onDraw(c: Canvas) { val r = height / 2f; p.color = col; p.alpha = 51; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p); p.alpha = 255; c.drawRoundRect(0f, 0f, (width * quanto.coerceIn(1.5, 100.0) / 100).toFloat(), height.toFloat(), r, r, p) }
}

/** Andamento degli ultimi minuti: scala da zero, valore dove si tocca. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Andamento(private val v: Vista, private val dati: List<Double>, massimo: Double?, private val dice: (Double) -> String, nome: String, private val tocco: (Int?) -> Unit, private var qui: Int?) : View(v.c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val cima = massimo ?: (max(10240.0, dati.maxOrNull() ?: 0.0) * 1.1); private val linea = Path()
    init { contentDescription = "$nome: ${dati.lastOrNull()?.let(dice) ?: ""}" }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), v.dp(46))
    private fun x(i: Int) = v.dp(4) + (width - v.dp(8)).toFloat() * (Lettore.TENUTE - dati.size + i) / (Lettore.TENUTE - 1)
    private fun y(d: Double) = v.dp(4) + (height - v.dp(5)) * (1 - min(1.0, d / cima)).toFloat()
    override fun onDraw(c: Canvas) {
        p.style = Paint.Style.FILL; p.color = Colori.LINEA; c.drawRect(0f, height - v.dp(1).toFloat(), width.toFloat(), height.toFloat(), p); if (dati.isEmpty()) return; linea.rewind(); dati.forEachIndexed { i, d -> if (i == 0) linea.moveTo(x(i), y(d)) else linea.lineTo(x(i), y(d)) }
        p.color = Colori.ACCENTO; p.style = Paint.Style.STROKE; p.strokeWidth = v.dp(2).toFloat(); p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND; if (dati.size > 1) { c.drawPath(linea, p); linea.lineTo(x(dati.size - 1), height.toFloat()); linea.lineTo(x(0), height.toFloat()); p.style = Paint.Style.FILL; p.alpha = 26; c.drawPath(linea, p); p.alpha = 255 }
        val i = qui?.coerceIn(0, dati.size - 1); val k = i ?: (dati.size - 1); if (i != null) { p.color = Colori.TENUE; c.drawRect(x(i), 0f, x(i) + v.dp(1), height.toFloat(), p) }
        p.style = Paint.Style.FILL; p.color = Colori.CARTA; c.drawCircle(x(k), y(dati[k]), v.dp(6).toFloat(), p); p.color = Colori.ACCENTO; c.drawCircle(x(k), y(dati[k]), v.dp(4).toFloat(), p)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { qui = null; tocco(null); invalidate(); return true }
        val i = ((e.x - v.dp(4)) / (width - v.dp(8)) * (Lettore.TENUTE - 1)).roundToInt() - (Lettore.TENUTE - dati.size); qui = if (i in dati.indices) i else null; tocco(qui); invalidate(); return true
    }
}

/** I riquadri dello stato e dei pannelli. */
class Riquadri(private val v: Vista) {
    fun segno(l: Livello) = v.figura(v.icona("warn", 13, l.colore), 13).apply { contentDescription = if (l == Livello.MALE) T.r("Valore critico") else T.r("Valore alto") }
    fun carta(vararg x: View?, spazio: Number = 4, bordo: Int = Colori.LINEA) = v.colonna(*x.filterNotNull().toTypedArray(), spazio = spazio).apply { background = v.tondo(Colori.CARTA, 12, bordo); setPadding(v.dp(15), v.dp(13), v.dp(15), v.dp(13)) }
    fun capo(s: String, l: Livello = Livello.BENE, nota: String = "") = v.fila(v.testo(s, 12.5, Colori.TENUE, true), spazio = 7).apply { minimumHeight = v.dp(22); if (nota.isNotEmpty()) addView(v.testo(nota, 12.5, Colori.TENUE)); if (l != Livello.BENE) addView(segno(l)) }
    fun riga(nome: String, sotto: String, valore: String, quanto: Double, l: Livello) = v.colonna(v.fila(v.testo(if (sotto.isEmpty()) nome else android.text.SpannableStringBuilder("$nome  $sotto").apply { setSpan(android.text.style.ForegroundColorSpan(Colori.TENUE), nome.length, length, 0) }, 13.5, righe = 1).apply { layoutParams = v.resto() }, v.testo(valore, 13.5, forte = true), spazio = 8).apply { if (l != Livello.BENE) addView(segno(l)) }, Barra(v, quanto, l, nome), spazio = 4).apply { setPadding(0, v.dp(5), 0, v.dp(5)) }
    fun nota(s: String, l: Livello = Livello.BENE) = v.fila(spazio = 7).apply { if (l != Livello.BENE) addView(segno(l)); addView(v.testo(s, 13.5, if (l == Livello.MALE) Colori.MALE else Colori.TENUE).apply { layoutParams = v.resto() }) }
    fun vuoto(s: String) = v.testo(s, 16, Colori.TENUE).apply { gravity = Gravity.CENTER; setPadding(v.dp(16), v.dp(40), v.dp(16), v.dp(40)) }
    /** Prima colonna a sinistra, le altre a destra. */
    fun tabella(capi: List<String>, righe: List<List<String>>) = v.colonna().apply {
        fun una(l: List<String>, c: Int, primo: Boolean) = v.fila().apply { l.forEachIndexed { i, s -> addView(v.testo(s, 13.5, c, righe = 1).apply { gravity = if (i == 0) Gravity.START else Gravity.END; if (i == 0) ellipsize = TextUtils.TruncateAt.END; layoutParams = LinearLayout.LayoutParams(0, -2, if (i == 0) 1.9f else 1f) }) }; setPadding(0, v.dp(4), 0, v.dp(4)) }.let { if (primo) it else v.colonna(v.linea(), it) }
        addView(una(capi, Colori.TENUE, true)); righe.forEach { addView(una(it, Colori.TESTO, false), v.larga()) }
    }
    /** Scelta fra poche voci affiancate. */
    fun gruppo(voci: List<String>, scelta: Int, larghe: Boolean = true, fai: (Int) -> Unit) = v.fila(spazio = 4).apply { background = v.tondo(Colori.CARTA, 14); setPadding(v.dp(4), v.dp(4), v.dp(4), v.dp(4)); voci.forEachIndexed { i, s -> addView(v.testo(s, if (larghe) 16 else 13, if (i == scelta) Colori.TESTO else Colori.TENUE).apply { gravity = Gravity.CENTER; minHeight = v.dp(if (larghe) 40 else 34); setPadding(v.dp(13), 0, v.dp(13), 0); isSelected = i == scelta; background = v.tocco(if (i == scelta) v.tondo(Colori.SCELTO, 11) else null, 11); setOnClickListener { fai(i) } }, if (larghe) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-2, -2)) } }
}
