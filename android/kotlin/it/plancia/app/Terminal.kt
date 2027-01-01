package it.plancia.app

import android.annotation.SuppressLint
import android.graphics.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.util.UUID
import kotlin.math.*
import org.json.JSONObject

/** A terminal's screen, kept by the engine. After `close` it no longer answers, whatever thread calls it. */
class TermScreen(columns: Int, rows: Int) {
    private var h = Motore.create(columns, rows)

    @Synchronized fun write(b: ByteArray) = if (h == 0L) ByteArray(0) else Motore.write(h, b)

    @Synchronized
    fun resize(c: Int, r: Int) {
        if (h != 0L) Motore.resize(h, c, r)
    }

    @Synchronized fun render(back: Int) = if (h == 0L) IntArray(8) else Motore.render(h, back)

    @Synchronized
    fun text(y0: Int, x0: Int, y1: Int, x1: Int) =
        if (h == 0L) "" else String(Motore.screenText(h, y0, x0, y1, x1), Charsets.UTF_8)

    @Synchronized
    fun close() {
        if (h != 0L) Motore.close(h)
        h = 0
    }
}

/** An open terminal. `inside` = it starts from a command, for example in a container: command and name. */
class TermTab(private val m: MainActivity, val s: JSONObject, val inside: Pair<String, String>? = null) : OpenSession {
    val id = UUID.randomUUID().toString()
    var columns = 80
    var rows = 24
    val screen = TermScreen(columns, rows)
    override var state = LinkState.OPENING
        private set

    var reason = ""
        private set

    var route = ""
        private set

    @Volatile private var shell: Shell? = null
    /** Changes at every connection: the old one must not touch the new one. */
    @Volatile private var round = 0
    /** Something changed on the screen: whoever shows it redraws it. */
    @Volatile var onChange: () -> Unit = {}
    /** The panels already looked for on this server, while it stays connected. */
    var panels: List<String>? = null
    override val name
        get() = if (inside == null) s.name else "${s.name} › ${inside.second}"

    override val below
        get() =
            when (state) {
                LinkState.CLOSED -> reason
                LinkState.OPENING -> T.r("Collegamento…")
                else -> s.host
            }

    val ssh
        get() = shell as? Ssh

    /**
     * A whole server: not a container opened inside a server, and not an old device, which often accepts a single
     * channel.
     */
    val isWholeServer
        get() = (s.kind == "ssh" || s.kind == "mosh") && inside == null && !s.optBoolean("legacy")

    fun launch() {
        val n = ++round
        state = LinkState.OPENING
        reason = ""
        route = ""
        panels = null
        m.refresh()
        val c = columns
        val r = rows
        fun isMine() = n == round
        m.work(
            {
                val g = ServerPath.to(m.archive, s)
                val prompts =
                    object :
                        Prompts(
                            m.connections,
                            s,
                            g,
                            { v ->
                                m.runOnUiThread {
                                    if (isMine()) {
                                        route = v
                                        m.refresh()
                                    }
                                }
                            },
                        ) {
                        override fun data(text: String) {
                            val x = screen.write(text.toByteArray())
                            if (x.isNotEmpty()) shell?.write(String(x))
                            onChange()
                        }

                        override fun closed(why: String) {
                            shell?.let { m.connections.markDead(it) }
                            m.runOnUiThread {
                                if (isMine()) {
                                    state = LinkState.CLOSED
                                    reason = why
                                    m.refresh()
                                }
                            }
                        }
                    }
                val ready = Runnable {
                    m.runOnUiThread {
                        if (isMine()) {
                            state = LinkState.OPEN
                            shell?.resize(columns, rows)
                            m.refresh()
                        }
                    }
                    m.askNotifications()
                }
                fun begin(x: Shell) {
                    shell = x
                    // Closed in this very moment: whoever closed it has not seen it.
                    if (isMine()) m.connections.markAlive(x) else x.close()
                }
                if (!isMine()) return@work
                if (s.kind == "telnet") {
                    val t = Telnet(Way(prompts, g.hops, g.vpn), s.s("user"), s.o("password"))
                    begin(t)
                    t.run(s.host, s.port, c, r, ready)
                } else {
                    val x = Ssh(prompts, g.vpn)
                    begin(x)
                    val command =
                        inside?.first
                            ?: if (s.optBoolean("tmux"))
                                ServerPath.tmux(m.assets.open("tmux.sh").use { String(it.readBytes()) }, id)
                            else null
                    x.run(g.hops, command, c, r, ready)
                }
            },
            {
                if (isMine()) {
                    state = LinkState.CLOSED
                    reason = it.message ?: it.javaClass.simpleName
                    m.refresh()
                }
            },
        ) {}
    }

    fun write(t: String) {
        if (state == LinkState.OPEN) shell?.let { g -> g.write(t) }
    }

    fun resize(c: Int, r: Int) {
        if (c == columns && r == rows) return
        columns = c
        rows = r
        screen.resize(c, r)
        if (state == LinkState.OPEN) shell?.resize(c, r)
    }

    /**
     * Like pasting in a real terminal: programs that can handle it receive the text marked, so they don't run it by
     * themselves.
     */
    fun paste(t: String) {
        val x = t.replace("\n", "\r")
        write(if (protectedPaste) "\u001b[200~$x\u001b[201~" else x)
    }

    val protectedPaste
        get() = screen.render(0)[5] and 2 != 0

    /** The line the cursor is on: usually it is the prompt, with the machine's name. */
    fun currentLine(): String {
        val d = screen.render(0)
        return if (d[3] < 0) "" else screen.text(d[3], 0, d[3], d[0])
    }

    override fun close() {
        round++
        val g = shell
        if (g != null) {
            m.connections.markDead(g)
            Thread { g.close() }.start()
        }
        screen.close()
        onChange = {}
    }

    override fun page(m: MainActivity) = TerminalPage(m, this)
}

/** Draws the terminal and collects what is typed. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class TermView(private val m: MainActivity, private val t: TermTab, private val onType: (String) -> Unit) : View(m) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val brush = Paint()
    private val d = m.resources.displayMetrics.density
    private val normal = Typeface.MONOSPACE
    private val bold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private var cw = 1f
    private var ch = 1f
    private var base = 0f
    private val sx = 8 * d
    private val sy = 6 * d
    /** Lines above the bottom that are being looked at. */
    private var back = 0
    private var remainder = 0f
    private var history = 0
    private var modes = 0
    /** Text chosen with a long press: line and column, counted from the bottom of the history. */
    private var selectedFrom: Pair<Int, Int>? = null
    private var selectedTo: Pair<Int, Int>? = null
    var onSelect: (String?) -> Unit = {}
    private val fling = OverScroller(m)
    private val letters = StringBuilder()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(Colors.BACKGROUND)
        contentDescription = t.name
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        applyFontSize()
    }

    fun applyFontSize() {
        pen.typeface = normal
        pen.textSize = m.prefs.fontSize * m.resources.displayMetrics.scaledDensity
        cw = pen.measureText("MMMMMMMMMM") / 10
        val f = pen.fontMetrics
        ch = ceil((f.descent - f.ascent) * 1.05f)
        base = -f.ascent + (ch - (f.descent - f.ascent)) / 2
        adapt()
        invalidate()
    }

    private var wide = 0
    private var started = false
    private val settleSize = Runnable {
        if (width > 0 && height > 0) {
            t.resize(max(2, ((width - sx - 2 * d) / cw).toInt()), max(2, ((height - sy) / ch).toInt()))
            if (!started) {
                started = true
                if (t.state == LinkState.OPENING) t.launch()
            }
            invalidate()
        }
    }

    /** The keyboard coming up changes the size several times in a row: the server gets one. */
    private fun adapt() {
        removeCallbacks(settleSize)
        if (started) postDelayed(settleSize, 60) else post(settleSize)
    }

    override fun onSizeChanged(w: Int, h: Int, a: Int, b: Int) {
        if (w != wide) clearSelection()
        wide = w
        back = 0
        adapt()
    }

    override fun onDraw(c: Canvas) {
        val v = t.screen.render(back)
        val w = v[0]
        val h = v[1]
        history = v[2]
        modes = v[5]
        if (back > history) back = history
        if (w == 0) return
        for (y in 0 until h) {
            val top = sy + y * ch
            var x = 0
            while (x < w) {
                val f = v[8 + (y * w + x) * 4 + 2]
                val a = x
                while (x < w && v[8 + (y * w + x) * 4 + 2] == f) x++
                if (f != BACKGROUND) {
                    brush.color = f or BLACK
                    c.drawRect(sx + a * cw, top, sx + x * cw, top + ch, brush)
                }
            }
            selectedOn(y)?.let { (a, b) ->
                brush.color = SELECTED
                c.drawRect(sx + a * cw, top, sx + b * cw, top + ch, brush)
            }
            if (v[3] == y && back == 0) cursor(c, sx + v[4] * cw, top, v[6])
            x = 0
            while (x < w) {
                val i = 8 + (y * w + x) * 4
                val col = v[i + 1]
                val st = v[i + 3]
                val a = x
                letters.setLength(0)
                // Simple letters with the same style are written together; the others one by one, so they stay in their
                // place.
                if (v[i] < 0x250 && st and WIDEST == 0)
                    while (x < w) {
                        val j = 8 + (y * w + x) * 4
                        if (v[j] >= 0x250 || v[j + 1] != col || v[j + 3] != st) break
                        letters.append(v[j].toChar())
                        x++
                    }
                else {
                    letters.appendCodePoint(v[i])
                    x += if (st and WIDEST != 0) 2 else 1
                }
                if (st == 0 && letters.isBlank()) continue
                pen.color =
                    if (v[3] == y && v[4] == a && x - a == 1 && back == 0 && isFocused && v[6] == 0) Colors.BACKGROUND
                    else col or BLACK
                pen.typeface = if (st and 1 != 0) bold else normal
                pen.textSkewX = if (st and 2 != 0) -.2f else 0f
                pen.isUnderlineText = st and 4 != 0
                pen.isStrikeThruText = st and 8 != 0
                c.drawText(letters, 0, letters.length, sx + a * cw, top + base, pen)
            }
        }
        if (back > 0) {
            brush.color = 0x66FFFFFF
            val total = history + h
            val hh = max(24 * d, height * h / total.toFloat())
            val yy = (height - hh) * (history - back) / history
            c.drawRoundRect(width - 4 * d, yy, width - d, yy + hh, 2 * d, 2 * d, brush)
        }
    }

    private fun cursor(c: Canvas, x: Float, y: Float, shape: Int) {
        brush.color = Colors.ACCENT
        if (!isFocused || shape == 0) brush.alpha = if (isFocused) 200 else 90
        when (shape) {
            1 -> c.drawRect(x, y, x + 2 * d, y + ch, brush)
            2 -> c.drawRect(x, y + ch - 2 * d, x + cw, y + ch, brush)
            else -> c.drawRect(x, y, x + cw, y + ch, brush)
        }
        brush.alpha = 255
    }

    // ---------- fingers ----------
    private fun cellAt(e: MotionEvent) =
        Pair(
            ((e.y - sy) / ch).toInt().coerceIn(0, t.rows - 1) - back,
            ((e.x - sx) / cw).toInt().coerceIn(0, t.columns - 1),
        )

    private fun selectedOn(y: Int): Pair<Int, Int>? {
        val p = selectedFrom ?: return null
        val q = selectedTo ?: return null
        val (a, b) = if (compareValuesBy(p, q, { it.first }, { it.second }) <= 0) p to q else q to p
        val r = y - back
        if (r < a.first || r > b.first) return null
        return Pair(if (r == a.first) a.second else 0, if (r == b.first) b.second + 1 else t.columns)
    }

    fun clearSelection() {
        if (selectedFrom == null) return
        selectedFrom = null
        selectedTo = null
        onSelect(null)
        invalidate()
    }

    private var holding = false
    private val gestures =
        GestureDetector(
            m,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean {
                    fling.forceFinished(true)
                    return true
                }

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    if (selectedFrom != null) clearSelection() else m.keyboard(true, this@TermView)
                    return true
                }

                override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
                    scrollLines(dy)
                    return true
                }

                override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
                    if (modes and 4 == 0) {
                        last = 0
                        fling.fling(0, 0, 0, -vy.toInt(), 0, 0, -1_000_000, 1_000_000)
                        postInvalidateOnAnimation()
                    }
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    val (r, x) = cellAt(e)
                    val line = t.screen.text(r, 0, r, t.columns)
                    fun inWord(i: Int) = i in line.indices && !line[i].isWhitespace()
                    var a = x
                    var b = x
                    while (inWord(a - 1) && inWord(x)) a--
                    while (inWord(b + 1) && inWord(x)) b++
                    holding = true
                    selectedFrom = r to a
                    selectedTo = r to b
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    parent.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                }
            },
        )
    private var last = 0

    override fun computeScroll() {
        if (fling.computeScrollOffset()) {
            val y = fling.currY
            scrollLines((y - last).toFloat())
            last = y
            postInvalidateOnAnimation()
        }
    }

    /** In full screen programs there is no history: scrolling sends the arrows, and with tmux one page at a time. */
    private fun scrollLines(dy: Float) {
        remainder += dy
        if (modes and 4 != 0 && t.s.optBoolean("tmux")) {
            val p = height / 3f
            while (abs(remainder) >= p) {
                onType(if (remainder < 0) "\u001b[5~" else "\u001b[6~")
                remainder -= sign(remainder) * p
            }
            return
        }
        val n = (remainder / ch).toInt()
        if (n == 0) return
        remainder -= n * ch
        if (modes and 4 != 0) onType((if (n < 0) arrow('A') else arrow('B')).repeat(min(abs(n), 20)))
        else {
            back = (back - n).coerceIn(0, history)
            invalidate()
        }
    }

    private fun arrow(c: Char) = if (modes and 1 != 0) "\u001bO$c" else "\u001b[$c"

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (holding) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    selectedTo = cellAt(e)
                    invalidate()
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    holding = false
                    val (a, b) = selectedFrom!! to selectedTo!!
                    onSelect(t.screen.text(a.first, a.second, b.first, b.second))
                }
            }
            gestures.onTouchEvent(e)
            return true
        }
        return gestures.onTouchEvent(e)
    }

    // ---------- keyboard ----------
    private fun send(s: String) {
        clearSelection()
        if (back != 0) {
            back = 0
            invalidate()
        }
        onType(s)
    }

    /** A key of the bar: the arrows change if the program asks for it. */
    fun typeKey(s: String) =
        send(if (modes and 1 != 0 && Regex("\u001b\\[[A-DHF]").matches(s)) s.replace('[', 'O') else s)

    override fun onCheckIsTextEditor() = true

    /** The keyboard must neither correct nor compose: the text goes straight to the session. */
    override fun onCreateInputConnection(e: EditorInfo): InputConnection =
        TypingConnection(this, e, ::send) { k ->
            fromKey(k)?.let { s -> { if (k.action == KeyEvent.ACTION_DOWN) send(s) } }
        }

    /** Physical keyboard and special keys of the on-screen one. */
    private fun fromKey(k: KeyEvent): String? {
        fun arrowWith(c: Char): String {
            val n =
                1 + (if (k.isShiftPressed) 1 else 0) + (if (k.isAltPressed) 2 else 0) + if (k.isCtrlPressed) 4 else 0
            return if (n > 1) "\u001b[1;$n$c" else arrow(c)
        }
        val s =
            when (k.keyCode) {
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"
                KeyEvent.KEYCODE_DEL -> "\u007f"
                KeyEvent.KEYCODE_TAB -> if (k.isShiftPressed) "\u001b[Z" else "\t"
                KeyEvent.KEYCODE_ESCAPE -> "\u001b"
                KeyEvent.KEYCODE_FORWARD_DEL -> "\u001b[3~"
                KeyEvent.KEYCODE_INSERT -> "\u001b[2~"
                KeyEvent.KEYCODE_DPAD_UP -> arrowWith('A')
                KeyEvent.KEYCODE_DPAD_DOWN -> arrowWith('B')
                KeyEvent.KEYCODE_DPAD_RIGHT -> arrowWith('C')
                KeyEvent.KEYCODE_DPAD_LEFT -> arrowWith('D')
                KeyEvent.KEYCODE_MOVE_HOME -> arrowWith('H')
                KeyEvent.KEYCODE_MOVE_END -> arrowWith('F')
                KeyEvent.KEYCODE_PAGE_UP -> "\u001b[5~"
                KeyEvent.KEYCODE_PAGE_DOWN -> "\u001b[6~"
                in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F4 -> "\u001bO" + ('P' + (k.keyCode - KeyEvent.KEYCODE_F1))
                in KeyEvent.KEYCODE_F5..KeyEvent.KEYCODE_F12 ->
                    "\u001b[${intArrayOf(15, 17, 18, 19, 20, 21, 23, 24)[k.keyCode - KeyEvent.KEYCODE_F5]}~"
                else -> {
                    val u =
                        k.getUnicodeChar(
                            k.metaState and
                                (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_ON).inv()
                        )
                    if (u and KeyCharacterMap.COMBINING_ACCENT != 0 || u < 32) return null
                    val x = String(Character.toChars(u))
                    val y = if (k.isCtrlPressed) controlCode(x) ?: return null else x
                    if (k.isAltPressed && k.metaState and KeyEvent.META_ALT_RIGHT_ON == 0) "\u001b$y" else y
                }
            }
        return s
    }

    override fun onKeyDown(c: Int, k: KeyEvent): Boolean {
        if (c == KeyEvent.KEYCODE_BACK) return super.onKeyDown(c, k)
        send(fromKey(k) ?: return super.onKeyDown(c, k))
        return true
    }

    override fun onFocusChanged(f: Boolean, d: Int, r: Rect?) {
        super.onFocusChanged(f, d, r)
        invalidate()
    }

    companion object {
        private const val BLACK = 0xFF000000.toInt()
        private const val BACKGROUND = 0x0C0E14
        private const val WIDEST = 16
        private const val SELECTED = 0xFF2F4A6B.toInt()

        /** Ctrl with a letter or a sign. */
        fun controlCode(s: String): String? {
            if (s.length != 1) return null
            val c = s[0].lowercaseChar()
            return if (c in 'a'..'z') (c - 'a' + 1).toChar().toString()
            else if (c in "@[\\]^_ ") (if (c == ' ') 0 else c.code and 31).toChar().toString() else null
        }
    }
}

class TerminalPage(m: MainActivity, override val session: TermTab) : Page(m), SessionPage {
    private var ctrl = false
    private var alt = false
    private val termView = TermView(m, session) { tapKey(it) }
    private val name = v.label("", 17, strong = true, rows = 1)
    private val subtitle = v.label("", 13, Colors.MUTED, rows = 1)
    private val hue = v.dot(0)
    private val statusButton =
        v.iconButton("gauge", T.r("Stato del server")) {
            m.keyboard(false)
            m.go(StatusPage(m, session))
        }
    private val bCtrl =
        v.barButton("Ctrl") {
            ctrl = !ctrl
            mark()
        }
    private val bAlt =
        v.barButton("Alt") {
            alt = !alt
            mark()
        }
    private val endPanel =
        v.column(spacing = 14).apply {
            background = v.rounded(Colors.RAISED, 18, Colors.LINE)
            setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
            visibility = View.GONE
            isClickable = true
        }
    private val copy =
        v.row(spacing = 10).apply {
            visibility = View.GONE
            background = v.rounded(Colors.RAISED, 14, Colors.LINE)
            setPadding(v.dp(6), v.dp(6), v.dp(6), v.dp(6))
        }

    private fun sendButton(s: String, t: String, says: String = s) = v.barButton(s, says) { termView.typeKey(t) }

    private val keys = run {
        val tags = listOf("/", "-", "|", "~", "_", "*", "$", "\"").map { sendButton(it, it) }
        val l =
            listOf(
                sendButton("Esc", "\u001b"),
                sendButton("Tab", "\t"),
                bCtrl,
                bAlt,
                sendButton("←", "\u001b[D", T.r("Sinistra")),
                sendButton("↑", "\u001b[A", T.r("Su")),
                sendButton("↓", "\u001b[B", T.r("Giù")),
                sendButton("→", "\u001b[C", T.r("Destra")),
                sendButton("^C", "\u0003"),
                v.barButton(T.r("Incolla")) { paste() },
            ) +
                tags +
                listOf(
                    sendButton(T.r("Inizio"), "\u001b[H"),
                    sendButton(T.r("Fine"), "\u001b[F"),
                    sendButton(T.r("Pag↑"), "\u001b[5~"),
                    sendButton(T.r("Pag↓"), "\u001b[6~"),
                )
        v.strip(l)
    }
    override val view: View =
        v.column().apply {
            setBackgroundColor(Colors.BACKGROUND)
            addView(
                v.row(
                        v.iconButton("chevron", T.r("Elenco server")) { m.goBack() }.apply { scaleX = -1f },
                        v.column(v.row(hue, name, spacing = 9), subtitle).apply { layoutParams = v.fillRest() },
                        statusButton,
                        v.iconButton("list", T.r("Altro")) { menu() },
                        spacing = 10,
                    )
                    .apply {
                        minimumHeight = v.dp(52)
                        setPadding(v.dp(4), v.dp(4), v.dp(4), v.dp(4))
                    },
                v.wide(),
            )
            addView(v.divider())
            addView(
                FrameLayout(m).apply {
                    addView(termView)
                    addView(
                        endPanel,
                        FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                            setMargins(v.dp(12), 0, v.dp(12), v.dp(12))
                        },
                    )
                    addView(
                        copy,
                        FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                            topMargin = v.dp(8)
                        },
                    )
                },
                v.fillRest(false),
            )
            addView(v.divider())
            addView(keys, v.wide())
        }

    init {
        session.onChange = { termView.postInvalidateOnAnimation() }
        termView.onSelect = { t ->
            copy.removeAllViews()
            copy.visibility = if (t.isNullOrBlank()) View.GONE else View.VISIBLE
            if (!t.isNullOrBlank()) {
                copy.addView(
                    v.button(T.r("Copia"), Widgets.Kind.FILLED) {
                        ClipboardText.write(m, t)
                        termView.clearSelection()
                        m.tell(T.r("Copiato"))
                    }
                )
                copy.addView(v.button(T.r("Annulla")) { termView.clearSelection() })
            }
        }
    }

    private fun mark() {
        v.setLit(bCtrl, ctrl)
        v.setLit(bAlt, alt)
    }

    /** Everything typed goes through here: the bar's Ctrl and Alt apply to the next key. */
    private fun tapKey(s: String) {
        if (session.state != LinkState.OPEN) return
        var x = s
        if (ctrl) TermView.controlCode(x)?.let { x = it }
        if (alt) x = "\u001b$x"
        if (ctrl || alt) {
            ctrl = false
            alt = false
            mark()
        }
        session.write(x)
    }

    /**
     * Only text comes through the clipboard: a hidden command can't get out of the protected paste, and several lines
     * in a server that runs them at once are shown first.
     */
    private fun paste() {
        val x =
            ClipboardText.read(m)
                .replace(Regex("\r\n?"), "\n")
                .replace(Regex("[\\x00-\\x08\\x0b-\\x1f\\x7f-\\x9f]"), "")
        if (x.isEmpty() || session.state != LinkState.OPEN) return
        if (session.protectedPaste || '\n' !in x) return session.paste(x)
        val l = x.trimEnd().lines()
        val n = l.size
        m.confirm(
            if (n > 1) T.r("Incollare {0} righe?", n) else T.r("Incollare anche l'Invio?"),
            T.r(
                "Il server le eseguirà subito.\n\n{0}{1}",
                l.take(12).joinToString("\n").take(1200),
                if (n > 12) T.r("\n… altre {0} righe", n - 12) else "",
            ),
            T.r("Incolla"),
        ) {
            session.paste(x)
        }
    }

    private fun menu() =
        v.dropdown(view) { item ->
            fun zoom(n: Int) {
                m.prefs.fontSize += n
                termView.applyFontSize()
            }
            item(T.r("Comandi salvati"), Colors.TEXT, true) { Commands(m, session).open() }
            if (session.inside == null && session.s.ssh)
                item(T.r("File"), Colors.TEXT, true) { m.open(JSONObject(session.s.toString()).put("kind", "sftp")) }
            item(T.r("Testo più grande"), Colors.TEXT, false) { zoom(1) }
            item(T.r("Testo più piccolo"), Colors.TEXT, false) { zoom(-1) }
            item(T.r("Copia le ultime righe"), Colors.TEXT, true) {
                ClipboardText.write(
                    m,
                    session.screen.text(session.rows - 200, 0, session.rows - 1, session.columns).trimEnd(),
                )
                m.tell(T.r("Ultime righe copiate"))
            }
            item(T.r("Chiudi sessione"), Colors.BAD, true) { m.remove(session) }
        }

    override fun enter() {
        termView.applyFontSize()
        termView.requestFocus()
    }

    override fun refresh() {
        name.text = session.inside?.second ?: session.s.name
        val c = Colors.group(m.archive, session.s.s("folder"))
        hue.visibility = if (c == null) View.GONE else View.VISIBLE
        c?.let { hue.background = v.rounded(it, 99) }
        subtitle.text =
            when (session.state) {
                LinkState.OPEN ->
                    (if (session.route.isEmpty()) "" else "VPN ${session.route} · ") +
                        if (session.inside != null) session.s.name else session.s.host
                LinkState.OPENING -> T.r("Collegamento…")
                else -> T.r("Disconnesso")
            }
        statusButton.visibility =
            if (session.isWholeServer && session.state == LinkState.OPEN) View.VISIBLE else View.GONE
        val closed = session.state == LinkState.CLOSED
        if (!closed) endPanel.removeAllViews()
        if (closed && endPanel.childCount == 0) {
            val b = v.row(v.button(T.r("Chiudi")) { m.remove(session) }, spacing = 10).apply { gravity = Gravity.END }
            if (session.s.s("mac").isNotEmpty() && session.inside == null)
                b.addView(v.button(T.r("Accendi")) { m.connections.turnOn(session.s) })
            b.addView(v.button(T.r("Ricollega"), Widgets.Kind.FILLED) { session.launch() })
            endPanel.addView(v.label(session.reason, 16, strong = true), v.wide())
            endPanel.addView(b, v.wide())
        }
        endPanel.visibility = if (closed) View.VISIBLE else View.GONE
        termView.invalidate()
    }
}
