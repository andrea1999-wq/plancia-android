package it.plancia.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.*
import android.text.*
import android.util.TypedValue
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import kotlin.math.*

/** The same colours as the PC version. */
object Colors {
    const val BACKGROUND = 0xFF0C0E14.toInt()
    const val CARD = 0xFF141822.toInt()
    const val RAISED = 0xFF1C212D.toInt()
    const val NOTICE = 0xFF262C3B.toInt()
    const val LINE = 0x17FFFFFF
    const val VEIL = 0x12FFFFFF
    const val SELECTED = 0x1AFFFFFF
    const val TEXT = 0xFFDDE2EE.toInt()
    const val MUTED = 0xFF939CB0.toInt()
    const val ACCENT = 0xFF7CC4FF.toInt()
    const val ON_ACCENT = 0xFF08131F.toInt()
    const val OK = 0xFF7FD99A.toInt()
    const val WARN = 0xFFF0C674.toInt()
    const val BAD = 0xFFFF7A85.toInt()
    const val ON_BAD = 0xFF1D0508.toInt()
    /** Colours of the groups (src/shared/colors.ts). Only the name goes in the vault. */
    private val GROUPS =
        mapOf(
            "rosso" to 0xFFE5484D,
            "arancio" to 0xFFEE7A2F,
            "giallo" to 0xFFCF9A12,
            "verde" to 0xFF3FA45B,
            "acqua" to 0xFF17A2A6,
            "blu" to 0xFF3E7BFA,
            "viola" to 0xFF8E5CF0,
            "rosa" to 0xFFDC4F9B,
        )

    val names
        get() = GROUPS.keys

    /** In the order in which they are proposed for a vault, as on the PC: next to each other they are easy to tell. */
    val PROPOSED = listOf("blu", "verde", "arancio", "viola", "acqua", "rosa", "giallo", "rosso")

    /** The user's own, chosen on the PC, are written as they are: `#rrggbb`. */
    fun named(c: String) =
        GROUPS[c]?.toInt() ?: if (OWN.matches(c)) c.substring(1).toInt(16) or 0xFF000000.toInt() else null

    private val OWN = Regex("#[0-9a-fA-F]{6}")

    /** For those who use a screen reader. */
    fun says(c: String) =
        when (c) {
            "rosso" -> T.r("Rosso")
            "arancio" -> T.r("Arancio")
            "giallo" -> T.r("Giallo")
            "verde" -> T.r("Verde")
            "acqua" -> T.r("Acqua")
            "blu" -> T.r("Blu")
            "viola" -> T.r("Viola")
            "rosa" -> T.r("Rosa")
            else -> if (named(c) == null) T.r("Nessuno") else T.r("Un colore a scelta")
        }

    /** A group's tint: its own or that of the group that contains it. */
    fun group(a: Archive, folder: String): Int? {
        val m = a.allOf("gruppo").associate { it.s("path") to it.s("color") }
        var p = folder
        while (p.isNotEmpty()) {
            named(m[p] ?: "")?.let {
                return it
            }
            p = p.substringBeforeLast('/', "")
        }
        return null
    }
}

/** The pieces all the screens are made of. */
@SuppressLint("ViewConstructor")
class Widgets(val c: Context) {
    fun dp(n: Number) = (n.toFloat() * c.resources.displayMetrics.density).roundToInt()

    fun rounded(hue: Int, radius: Number, border: Int = 0) =
        GradientDrawable().apply {
            setColor(hue)
            cornerRadius = dp(radius).toFloat()
            if (border != 0) setStroke(dp(1), border)
        }

    /** A background that responds to touch. */
    fun ripple(below: Drawable?, radius: Number = 0): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), below, rounded(Color.WHITE, radius))

    fun icon(n: String, side: Number = 20, hue: Int = Colors.MUTED) = IconDrawable(n, dp(side), hue)

    fun column(vararg children: View, spacing: Number = 0) =
        LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            spacing(this, spacing)
            children.forEach { addView(it, wide()) }
        }

    fun row(vararg children: View, spacing: Number = 0) =
        LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            spacing(this, spacing)
            children.forEach { addView(it) }
        }

    /** Buttons side by side, or one below the other if with large letters they don't fit: their words stay whole. */
    fun buttons(vararg children: View) =
        object : LinearLayout(c) {
                override fun onMeasure(w: Int, h: Int) {
                    var need = dp(10) * (childCount - 1)
                    for (i in 0 until childCount) need += getChildAt(i).run { measure(0, 0).let { measuredWidth } }
                    val now = if (need > MeasureSpec.getSize(w)) VERTICAL else HORIZONTAL
                    if (now != orientation) orientation = now
                    super.onMeasure(w, h)
                }
            }
            .apply {
                spacing(this, 10)
                children.forEach { addView(it) }
            }

    private fun spacing(l: LinearLayout, n: Number) {
        if (dp(n) > 0) {
            l.showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            l.dividerDrawable =
                GradientDrawable().apply {
                    setColor(0)
                    setSize(dp(n), dp(n))
                }
        }
    }

    fun wide(tall: Int = -2) = LinearLayout.LayoutParams(-1, tall)

    /** Takes up the space that is left: in a row its width, in a column its height. */
    fun fillRest(row: Boolean = true) =
        if (row) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, 0, 1f)

    fun square(side: Number) = LinearLayout.LayoutParams(dp(side), dp(side))

    fun label(s: CharSequence, sp: Number = 16, hue: Int = Colors.TEXT, strong: Boolean = false, rows: Int = 0) =
        TextView(c).apply {
            text = s
            textSize = sp.toFloat()
            setTextColor(hue)
            if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (rows > 0) {
                maxLines = rows
                if (rows == 1) isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
        }

    /** A title on one line: if there is little room its letters get smaller before any of them is left out. */
    fun shrinking(s: String, sp: Number) =
        object : TextView(c) {
                private val full
                    get() =
                        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp.toFloat(), resources.displayMetrics)

                override fun onMeasure(w: Int, h: Int) {
                    val need =
                        Paint(paint).run {
                            textSize = full
                            measureText("$text")
                        }
                    val room =
                        if (MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED) need else MeasureSpec.getSize(w) - 1f
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, full * (room / need).coerceIn(.65f, 1f))
                    super.onMeasure(w, h)
                }
            }
            .apply {
                text = s
                setTextColor(Colors.TEXT)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }

    enum class Kind {
        NORMAL,
        FILLED,
        RED,
        RED_TEXT,
    }

    fun button(s: String, kind: Kind = Kind.NORMAL, icon: String? = null, perform: () -> Unit) =
        TextView(c).apply {
            val col =
                when (kind) {
                    Kind.FILLED -> Colors.ON_ACCENT
                    Kind.RED -> Colors.ON_BAD
                    Kind.RED_TEXT -> Colors.BAD
                    else -> Colors.TEXT
                }
            text = s
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(col)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            background =
                ripple(
                    when (kind) {
                        Kind.FILLED -> rounded(Colors.ACCENT, 14)
                        Kind.RED -> rounded(Colors.BAD, 14)
                        else -> rounded(Colors.CARD, 14, Colors.LINE)
                    },
                    14,
                )
            minHeight = dp(46)
            setPadding(dp(18), 0, dp(18), 0)
            click(this, perform)
            if (icon != null) {
                setCompoundDrawablesWithIntrinsicBounds(icon(icon, 20, col), null, null, null)
                compoundDrawablePadding = dp(10)
            }
        }

    fun setEnabled(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else .4f
    }

    /** A button with only the icon: `says` is the name for those who use a screen reader. */
    fun iconButton(n: String, says: String, hue: Int = Colors.MUTED, side: Number = 20, perform: () -> Unit) =
        ImageView(c).apply {
            setImageDrawable(icon(n, side, hue))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = says
            background = ripple(null, 12)
            layoutParams = square(44)
            click(this, perform)
        }

    private fun click(v: View, perform: () -> Unit) {
        v.isClickable = true
        v.isFocusable = true
        v.setOnClickListener { perform() }
    }

    fun figure(d: Drawable, side: Number) =
        ImageView(c).apply {
            setImageDrawable(d)
            layoutParams = square(side)
        }

    fun dot(hue: Int, side: Number = 10) =
        View(c).apply {
            background = rounded(hue, 99)
            layoutParams = square(side)
        }

    /** The colours of the groups, and none, to choose from: in rows of equal length that fit in `wide` pixels. */
    fun hues(value: String, wide: Int, pick: (String) -> Unit): View {
        val all = HashMap<String, ImageView>()
        fun mark(now: String) = all.forEach { (k, x) ->
            x.isSelected = k == now
            x.setImageDrawable(
                LayerDrawable(
                        arrayOf(
                            rounded(0, 99, if (k == now) Colors.TEXT else 0),
                            rounded(Colors.named(k) ?: 0, 99, if (k.isEmpty()) Colors.MUTED else 0),
                        )
                    )
                    .apply {
                        setLayerSize(0, dp(36), dp(36))
                        setLayerInset(1, dp(5), dp(5), dp(5), dp(5))
                    }
            )
        }
        val l =
            (listOf("") + Colors.names + listOfNotNull(value.takeIf { it.startsWith("#") })).map { k ->
                ImageView(c).apply {
                    scaleType = ImageView.ScaleType.CENTER
                    contentDescription = Colors.says(k)
                    background = ripple(null, 99)
                    layoutParams = square(44)
                    click(this) {
                        mark(k)
                        pick(k)
                    }
                    all[k] = this
                }
            }
        mark(value)
        val rows = ceil(l.size / max(1f, floor(wide / dp(44).toFloat()))).toInt()
        return column().apply {
            for (r in l.chunked(ceil(l.size / rows.toFloat()).toInt())) addView(row(*r.toTypedArray()), wide())
        }
    }

    // ---------- forms ----------
    enum class InputKind {
        TEXT,
        PASSWORD,
        NUMBER,
        ADDRESS,
    }

    fun field(
        value: String = "",
        kind: InputKind = InputKind.TEXT,
        placeholder: String = "",
        fill: Int = Colors.CARD,
        touch: () -> Unit = {},
        change: ((String) -> Unit)? = null,
    ) =
        EditText(c).apply {
            // "A single line" first: set afterwards, Android would remove the dots from passwords.
            isSingleLine = true
            inputType =
                when (kind) {
                    InputKind.PASSWORD -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    InputKind.NUMBER -> InputType.TYPE_CLASS_NUMBER
                    InputKind.ADDRESS -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
            // What is typed here is servers and passwords: the keyboard must not learn it.
            imeOptions =
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                    EditorInfo.IME_FLAG_NO_FULLSCREEN or
                    EditorInfo.IME_FLAG_NO_EXTRACT_UI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            typeface = Typeface.DEFAULT
            textSize = 16f
            setTextColor(Colors.TEXT)
            setHintTextColor(Colors.MUTED)
            hint = placeholder
            setText(value)
            setSelection(text.length)
            minHeight = dp(48)
            setPadding(dp(14), 0, dp(14), 0)
            val a = rounded(fill, 13, Colors.LINE)
            val b = rounded(fill, 13, Colors.ACCENT)
            background = a
            setOnFocusChangeListener { _, f ->
                background = if (f) b else a
                setPadding(dp(14), 0, dp(14), 0)
            }
            addTextChangedListener(
                object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}

                    override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}

                    override fun afterTextChanged(e: Editable) {
                        change?.invoke(e.toString())
                        touch()
                    }
                }
            )
        }

    /**
     * Takes the master password from a field and empties it: the text, which Java can't erase, is never created.
     * Whoever receives the bytes zeroes them.
     */
    fun take(e: EditText): ByteArray {
        val t = e.text
        val c = CharArray(t.length)
        t.getChars(0, t.length, c, 0)
        t.replace(0, t.length, "\u0000".repeat(t.length))
        t.clear()
        val b =
            Charsets.UTF_8.newEncoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
                .encode(java.nio.CharBuffer.wrap(c))
        c.fill('\u0000')
        return ByteArray(b.remaining()).also {
            b.get(it)
            b.array().fill(0)
        }
    }

    /** What the bottom right key of the keyboard does. */
    fun onImeAction(v: EditText, perform: () -> Unit) {
        v.imeOptions = v.imeOptions or EditorInfo.IME_ACTION_DONE
        v.setOnEditorActionListener { _, _, _ ->
            perform()
            true
        }
    }

    fun labelled(name: String, v: View, note: String? = null) =
        column(
                label(name, 13, Colors.MUTED).apply {
                    labelFor = (if (v.id == View.NO_ID) View.generateViewId().also { v.id = it } else v.id)
                },
                v,
                spacing = 5,
            )
            .apply { if (note != null) addView(label(note, 13, Colors.MUTED), wide()) }

    /** A checkbox with its text; the whole row can be touched. */
    fun checkbox(
        name: String,
        note: String?,
        value: Boolean,
        enabled: Boolean = true,
        hue: Int = Colors.MUTED,
        change: (Boolean) -> Unit,
    ): CheckBox =
        CheckBox(c).apply {
            text =
                if (note == null) name
                else
                    SpannableStringBuilder(name + "\n").apply {
                        val a = length
                        append(note)
                        setSpan(android.text.style.RelativeSizeSpan(.867f), a, length, 0)
                        setSpan(android.text.style.ForegroundColorSpan(hue), a, length, 0)
                    }
            textSize = 15f
            setTextColor(Colors.TEXT)
            buttonTintList =
                ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(Colors.ACCENT, Colors.MUTED),
                )
            minHeight = dp(44)
            setPadding(dp(10), dp(4), 0, dp(4))
            gravity = if (note == null) Gravity.CENTER_VERTICAL else Gravity.TOP
            isChecked = value
            isEnabled = enabled
            if (!enabled) alpha = .6f
            setOnCheckedChangeListener { _, s -> change(s) }
        }

    // ---------- the sessions' bars ----------
    /**
     * A key of the bar below a terminal or a desktop. It doesn't take the focus, which stays with what is being typed
     * in.
     */
    fun barButton(s: String, says: String = s, perform: () -> Unit) =
        label(s, 14).apply {
            gravity = Gravity.CENTER
            minWidth = dp(44)
            setPadding(dp(11), 0, dp(11), 0)
            background = ripple(rounded(Colors.VEIL, 10), 10)
            contentDescription = says
            isFocusable = false
            setOnClickListener { perform() }
            layoutParams = LinearLayout.LayoutParams(-2, dp(42))
        }

    /** A key that stays down. */
    fun setLit(b: TextView, on: Boolean) {
        b.background = ripple(rounded(if (on) Colors.ACCENT else Colors.VEIL, 10), 10)
        b.setTextColor(if (on) Colors.ON_ACCENT else Colors.TEXT)
        b.isSelected = on
    }

    fun strip(l: List<View>) =
        HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Colors.CARD)
            addView(row(*l.toTypedArray(), spacing = 5).apply { setPadding(dp(6), dp(6), dp(6), dp(6)) })
        }

    /** The menu at the top right. Each entry: text, colour, whether it closes the menu, what it does. */
    fun dropdown(below: View, fill: (item: (String, Int, Boolean, () -> Unit) -> Unit) -> Unit) {
        val p =
            PopupWindow(c).apply {
                isFocusable = true
                isOutsideTouchable = true
                setBackgroundDrawable(rounded(Colors.RAISED, 16, Colors.LINE))
                elevation = dp(12).toFloat()
            }
        val l = column().apply { setPadding(dp(6), dp(6), dp(6), dp(6)) }
        fill { s, hue, close, perform ->
            l.addView(
                label(s, 16, hue).apply {
                    minHeight = dp(46)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), 0, dp(16), 0)
                    background = ripple(null, 11)
                    setOnClickListener {
                        if (close) p.dismiss()
                        perform()
                    }
                },
                wide(),
            )
        }
        p.contentView = l
        p.showAtLocation(
            below,
            Gravity.TOP or Gravity.END,
            dp(8),
            IntArray(2).also { below.getLocationInWindow(it) }[1] + dp(54),
        )
    }

    fun title(s: String) = label(s, 13, Colors.ACCENT, true)

    fun divider() =
        View(c).apply {
            setBackgroundColor(Colors.LINE)
            layoutParams = wide(dp(1))
        }

    /** Content that scrolls, with the margins of the forms. */
    fun form(inside: LinearLayout) =
        ScrollView(c).apply {
            isFillViewport = true
            inside.setPadding(dp(16), dp(8), dp(16), dp(32))
            addView(inside)
        }

    fun header(vararg v: View) =
        row(*v, spacing = 10).apply {
            minimumHeight = dp(60)
            setPadding(dp(16), dp(8), dp(8), dp(8))
        }
}
