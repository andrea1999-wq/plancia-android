package it.plancia.app

import android.annotation.SuppressLint
import android.graphics.*
import android.text.TextUtils
import android.view.*
import android.widget.*
import java.text.*
import java.util.*
import kotlin.math.*

/** Numbers written as on the PC (src/ui/view.tsx). */
object Numbers {
    private val language
        get() =
            Locale.forLanguageTag(
                when {
                    T.words.isEmpty() -> "it"
                    T.r("Annulla") == "Abbrechen" -> "de"
                    else -> "en"
                }
            )

    fun num(n: Double, d: Int = 0): String =
        NumberFormat.getInstance(language)
            .apply {
                maximumFractionDigits = d
                roundingMode = java.math.RoundingMode.HALF_UP
            }
            .format(n)

    fun bytes(x: Double): String {
        var n = x
        var i = 0
        while (n >= 1000 && i < 5) {
            n /= 1024
            i++
        }
        return "${num(n, if (i > 0 && n < 10) 1 else 0)} ${listOf("B", "KB", "MB", "GB", "TB", "PB")[i]}"
    }

    fun rate(n: Double) = bytes(n) + "/s"

    fun pct(n: Double) = num(n) + "%"

    fun degrees(n: Double) = num(n) + " °C"

    fun duration(s: Double): String {
        val x = s.toLong()
        val g = x / 86400
        val h = x % 86400 / 3600
        val m = x % 3600 / 60
        return if (g > 0) T.r("{0} g {1} h", g, h) else if (h > 0) T.r("{0} h {1} min", h, m) else T.r("{0} min", m)
    }

    fun whenText(ms: Long): String =
        if (ms <= 0) ""
        else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, language).format(Date(ms))

    fun level(v: Double, warnAt: Int, badAt: Int) =
        if (v >= badAt) Level.BAD else if (v >= warnAt) Level.WARN else Level.GOOD

    fun cpu(v: Double) = level(v, 80, 95)

    fun mem(v: Double) = level(v, 85, 95)

    fun disk(v: Double) = level(v, 80, 90)

    /** Disks suffer from heat before the processor does. */
    fun heat(t: Double, name: String = "") =
        if ("drivetemp" in name) level(t, 50, 60)
        else if ("nvme" in name) level(t, 70, 80)
        else if (name.startsWith("pch")) level(t, 90, 100) else level(t, 75, 88)
}

/** Columns all equal, as many as fit; the boxes of the same row have the same height. */
class Grid(v: Widgets, minimum: Number, spacing: Number) : ViewGroup(v.c) {
    private val min = v.dp(minimum)
    private val gap = v.dp(spacing)

    private fun columns(w: Int) = max(1, (w + gap) / (min + gap))

    private var heights = IntArray(0)

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        val n = columns(w)
        val cw = (w - gap * (n - 1)) / n
        heights = IntArray((childCount + n - 1) / n)
        val cs = MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) {
            getChildAt(i).measure(cs, MeasureSpec.UNSPECIFIED)
            heights[i / n] = max(heights[i / n], getChildAt(i).measuredHeight)
        }
        for (i in 0 until childCount) getChildAt(i)
            .measure(cs, MeasureSpec.makeMeasureSpec(heights[i / n], MeasureSpec.EXACTLY))
        setMeasuredDimension(w, heights.sum() + gap * max(0, heights.size - 1))
    }

    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = columns(r - l)
        val cw = (r - l - gap * (n - 1)) / n
        var y = 0
        for (i in 0 until childCount) {
            if (i > 0 && i % n == 0) y += heights[i / n - 1] + gap
            val x = i % n * (cw + gap)
            getChildAt(i).layout(x, y, x + cw, y + heights[i / n])
        }
    }
}

/** A fill bar. */
class Gauge(v: Widgets, private val amount: Double, l: Level, says: String) : View(v.c) {
    private val tall = v.dp(6)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val col = if (l == Level.GOOD) Colors.ACCENT else l.hue

    init {
        contentDescription = "$says: ${Numbers.pct(amount)}"
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), tall)

    override fun onDraw(c: Canvas) {
        val r = height / 2f
        p.color = col
        p.alpha = 51
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
        p.alpha = 255
        c.drawRoundRect(0f, 0f, (width * amount.coerceIn(1.5, 100.0) / 100).toFloat(), height.toFloat(), r, r, p)
    }
}

/** The trend of the last minutes: scale from zero, value where it is touched. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Chart(
    private val v: Widgets,
    private val data: List<Double>,
    maximum: Double?,
    private val says: (Double) -> String,
    name: String,
    private val onTouch: (Int?) -> Unit,
    private var here: Int?,
) : View(v.c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val top = maximum ?: (max(10240.0, data.maxOrNull() ?: 0.0) * 1.1)
    private val line = Path()

    init {
        contentDescription = "$name: ${data.lastOrNull()?.let(says) ?: ""}"
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), v.dp(46))

    private fun x(i: Int) =
        v.dp(4) + (width - v.dp(8)).toFloat() * (StatsReader.KEPT - data.size + i) / (StatsReader.KEPT - 1)

    private fun y(d: Double) = v.dp(4) + (height - v.dp(5)) * (1 - min(1.0, d / top)).toFloat()

    override fun onDraw(c: Canvas) {
        p.style = Paint.Style.FILL
        p.color = Colors.LINE
        c.drawRect(0f, height - v.dp(1).toFloat(), width.toFloat(), height.toFloat(), p)
        if (data.isEmpty()) return
        line.rewind()
        data.forEachIndexed { i, d -> if (i == 0) line.moveTo(x(i), y(d)) else line.lineTo(x(i), y(d)) }
        p.color = Colors.ACCENT
        p.style = Paint.Style.STROKE
        p.strokeWidth = v.dp(2).toFloat()
        p.strokeJoin = Paint.Join.ROUND
        p.strokeCap = Paint.Cap.ROUND
        if (data.size > 1) {
            c.drawPath(line, p)
            line.lineTo(x(data.size - 1), height.toFloat())
            line.lineTo(x(0), height.toFloat())
            p.style = Paint.Style.FILL
            p.alpha = 26
            c.drawPath(line, p)
            p.alpha = 255
        }
        val i = here?.coerceIn(0, data.size - 1)
        val k = i ?: (data.size - 1)
        if (i != null) {
            p.color = Colors.MUTED
            c.drawRect(x(i), 0f, x(i) + v.dp(1), height.toFloat(), p)
        }
        p.style = Paint.Style.FILL
        p.color = Colors.CARD
        c.drawCircle(x(k), y(data[k]), v.dp(6).toFloat(), p)
        p.color = Colors.ACCENT
        c.drawCircle(x(k), y(data[k]), v.dp(4).toFloat(), p)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            here = null
            onTouch(null)
            invalidate()
            return true
        }
        val i =
            ((e.x - v.dp(4)) / (width - v.dp(8)) * (StatsReader.KEPT - 1)).roundToInt() - (StatsReader.KEPT - data.size)
        here = if (i in data.indices) i else null
        onTouch(here)
        invalidate()
        return true
    }
}

/** The boxes of the status and of the panels. */
class Tiles(private val v: Widgets) {
    fun levelIcon(l: Level) =
        v.figure(v.icon("warn", 13, l.hue), 13).apply {
            contentDescription = if (l == Level.BAD) T.r("Valore critico") else T.r("Valore alto")
        }

    fun card(vararg x: View?, spacing: Number = 4, border: Int = Colors.LINE) =
        v.column(*x.filterNotNull().toTypedArray(), spacing = spacing).apply {
            background = v.rounded(Colors.CARD, 12, border)
            setPadding(v.dp(15), v.dp(13), v.dp(15), v.dp(13))
        }

    fun head(s: String, l: Level = Level.GOOD, note: String = "") =
        v.row(v.label(s, 12.5, Colors.MUTED, true), spacing = 7).apply {
            minimumHeight = v.dp(22)
            if (note.isNotEmpty()) addView(v.label(note, 12.5, Colors.MUTED))
            if (l != Level.GOOD) addView(levelIcon(l))
        }

    fun usageRow(name: String, below: String, value: String, amount: Double, l: Level) =
        v.column(
                v.row(
                        v.label(
                                if (below.isEmpty()) name
                                else
                                    android.text.SpannableStringBuilder("$name  $below").apply {
                                        setSpan(
                                            android.text.style.ForegroundColorSpan(Colors.MUTED),
                                            name.length,
                                            length,
                                            0,
                                        )
                                    },
                                13.5,
                                rows = 1,
                            )
                            .apply { layoutParams = v.fillRest() },
                        v.label(value, 13.5, strong = true),
                        spacing = 8,
                    )
                    .apply { if (l != Level.GOOD) addView(levelIcon(l)) },
                Gauge(v, amount, l, name),
                spacing = 4,
            )
            .apply { setPadding(0, v.dp(5), 0, v.dp(5)) }

    fun note(s: String, l: Level = Level.GOOD) =
        v.row(spacing = 7).apply {
            if (l != Level.GOOD) addView(levelIcon(l))
            addView(
                v.label(s, 13.5, if (l == Level.BAD) Colors.BAD else Colors.MUTED).apply {
                    layoutParams = v.fillRest()
                }
            )
        }

    fun empty(s: String) =
        v.label(s, 16, Colors.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(v.dp(16), v.dp(40), v.dp(16), v.dp(40))
        }

    /** First column on the left, the others on the right. */
    fun table(headers: List<String>, rows: List<List<String>>) =
        v.column().apply {
            fun line(l: List<String>, c: Int, first: Boolean) =
                v.row()
                    .apply {
                        l.forEachIndexed { i, s ->
                            addView(
                                v.label(s, 13.5, c, rows = 1).apply {
                                    gravity = if (i == 0) Gravity.START else Gravity.END
                                    if (i == 0) ellipsize = TextUtils.TruncateAt.END
                                    layoutParams = LinearLayout.LayoutParams(0, -2, if (i == 0) 1.9f else 1f)
                                }
                            )
                        }
                        setPadding(0, v.dp(4), 0, v.dp(4))
                    }
                    .let { if (first) it else v.column(v.divider(), it) }
            addView(line(headers, Colors.MUTED, true))
            rows.forEach { addView(line(it, Colors.TEXT, false), v.wide()) }
        }

    /** A choice between a few entries side by side. */
    fun group(items: List<String>, choice: Int, stretch: Boolean = true, perform: (Int) -> Unit) =
        v.row(spacing = 4).apply {
            background = v.rounded(Colors.CARD, 14)
            setPadding(v.dp(4), v.dp(4), v.dp(4), v.dp(4))
            items.forEachIndexed { i, s ->
                addView(
                    v.label(s, if (stretch) 16 else 13, if (i == choice) Colors.TEXT else Colors.MUTED).apply {
                        gravity = Gravity.CENTER
                        minHeight = v.dp(if (stretch) 40 else 34)
                        setPadding(v.dp(13), 0, v.dp(13), 0)
                        isSelected = i == choice
                        background = v.ripple(if (i == choice) v.rounded(Colors.SELECTED, 11) else null, 11)
                        setOnClickListener { perform(i) }
                    },
                    if (stretch) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-2, -2),
                )
            }
        }
}
