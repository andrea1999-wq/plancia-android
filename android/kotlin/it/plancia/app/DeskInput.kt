package it.plancia.app

import android.graphics.*
import android.os.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.util.concurrent.*
import kotlin.math.*

// What goes to a remote desktop, and its picture: shared by RDP and VNC.

/** The keys that aren't letters: position on the keyboard for Windows, symbol for VNC. */
enum class Key(val code: Int, val symbol: Int) {
    ESC(0x01, 0xff1b),
    BACKSPACE(0x0e, 0xff08),
    TAB(0x0f, 0xff09),
    ENTER(0x1c, 0xff0d),
    CTRL(0x1d, 0xffe3),
    SHIFT(0x2a, 0xffe1),
    ALT(0x38, 0xffe9),
    WIN(0xe05b, 0xffeb),
    HOME(0xe047, 0xff50),
    UP(0xe048, 0xff52),
    PAGE_UP(0xe049, 0xff55),
    LEFT(0xe04b, 0xff51),
    RIGHT(0xe04d, 0xff53),
    END(0xe04f, 0xff57),
    DOWN(0xe050, 0xff54),
    PAGE_DOWN(0xe051, 0xff56),
    DELETE(0xe053, 0xffff),
    F1(0x3b, 0xffbe),
    F2(0x3c, 0xffbf),
    F3(0x3d, 0xffc0),
    F4(0x3e, 0xffc1),
    F5(0x3f, 0xffc2),
    F6(0x40, 0xffc3),
    F7(0x41, 0xffc4),
    F8(0x42, 0xffc5),
    F9(0x43, 0xffc6),
    F10(0x44, 0xffc7),
    F11(0x57, 0xffc8),
    F12(0x58, 0xffc9);

    companion object {
        /** Position of the letters on an American keyboard: needed for combinations, normal text travels as Unicode. */
        val LETTERS: Map<Char, Int> =
            HashMap<Char, Int>().apply {
                for ((from, r) in
                    listOf(
                        0x02 to "1234567890-=",
                        0x10 to "qwertyuiop[]",
                        0x1e to "asdfghjkl;'`",
                        0x2c to "zxcvbnm,./",
                    )) r.forEachIndexed { i, c -> put(c, from + i) }
                put(' ', 0x39)
                put('\\', 0x2b)
            }
    }
}

/** What the fingers do to a remote desktop, the same for Windows and VNC. Only from the main thread. */
abstract class RemoteInput {
    protected val held = HashSet<Key>()
    private val after = Handler(Looper.getMainLooper())

    abstract fun moveTo(x: Int, y: Int)

    abstract fun button(n: Int, down: Boolean)

    abstract fun wheel(amount: Int)

    protected abstract fun press(k: Key, down: Boolean)

    protected abstract fun character(c: Int)

    open fun resize(wide: Int, tall: Int) {}

    /** Whether the screen is visible: when it isn't, the server stops sending images. */
    open fun show(on: Boolean) {}

    fun click(x: Int, y: Int, n: Int = 0) {
        moveTo(x, y)
        button(n, true)
        after.postDelayed({ button(n, false) }, 30)
    }

    fun hold(k: Key, on: Boolean) {
        if (if (on) held.add(k) else held.remove(k)) press(k, on)
    }

    fun tapKey(k: Key) {
        press(k, true)
        press(k, false)
    }

    fun typeText(t: String) =
        t.codePoints().forEach { c ->
            when (c) {
                13,
                10 -> tapKey(Key.ENTER)
                127 -> tapKey(Key.BACKSPACE)
                9 -> tapKey(Key.TAB)
                else -> character(c)
            }
        }

    fun ctrlAltDel() {
        val l = listOf(Key.CTRL, Key.ALT, Key.DELETE)
        l.forEach { press(it, true) }
        l.reversed().forEach { press(it, false) }
    }
}

/** The last image that arrived. It is written from the connection's thread and drawn from the main one. */
class RemoteImage(private val onChange: (isNew: Boolean) -> Unit) : FrameTarget {
    private var bitmap: Bitmap? = null
    var wide = 0
        private set

    var tall = 0
        private set

    @Synchronized
    override fun resize(wide: Int, tall: Int) {
        if (wide == this.wide && tall == this.tall) return
        bitmap =
            Bitmap.createBitmap(wide, tall, Bitmap.Config.ARGB_8888).apply {
                setHasAlpha(false)
                eraseColor(Color.BLACK)
            }
        this.wide = wide
        this.tall = tall
        onChange(true)
    }

    @Synchronized
    override fun put(px: IntArray, x: Int, y: Int, w: Int, h: Int) {
        bitmap?.setPixels(px, 0, w, x, y, w, h)
    }

    /** Like `put`, with the colours starting from `from`. */
    @Synchronized
    fun put(px: IntArray, from: Int, x: Int, y: Int, w: Int, h: Int) {
        bitmap?.setPixels(px, from, w, x, y, w, h)
    }

    @Synchronized
    override fun copy(sx: Int, sy: Int, x: Int, y: Int, w: Int, h: Int) {
        val f = bitmap ?: return
        val px = IntArray(w * h)
        f.getPixels(px, 0, w, sx, sy, w, h)
        f.setPixels(px, 0, w, x, y, w, h)
    }

    override fun drawJpeg(jpeg: ByteArray, x: Int, y: Int, w: Int, h: Int) {
        // The size is checked before opening it: a fake picture could declare itself enormous.
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        if (o.outWidth != w || o.outHeight != h) throw Vnc.Failure(T.r("Risposta VNC non valida"))
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: throw Vnc.Failure(T.r("Risposta VNC non valida"))
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        b.recycle()
        put(px, x, y, w, h)
    }

    override fun show() = onChange(false)

    @Synchronized
    fun render(c: Canvas, p: Paint) {
        bitmap?.let { c.drawBitmap(it, 0f, 0f, p) }
    }

    /** A copy of the image, for the tests. */
    @Synchronized fun hue(x: Int, y: Int) = bitmap?.getPixel(x, y) ?: 0

    @Synchronized
    fun clear() {
        bitmap = null
        wide = 0
        tall = 0
    }
}

/**
 * What comes from the on-screen keyboard, straight to the session: no corrections and no pending words. `onKeyEvent`
 * says what to do with a special key; null = Android takes care of it.
 */
class TypingConnection(
    v: View,
    e: EditorInfo,
    private val send: (String) -> Unit,
    private val onKeyEvent: (KeyEvent) -> (() -> Unit)?,
) : BaseInputConnection(v, false) {
    init {
        e.inputType =
            android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        e.imeOptions =
            EditorInfo.IME_ACTION_NONE or
                EditorInfo.IME_FLAG_NO_FULLSCREEN or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    private var composed = ""

    override fun commitText(s: CharSequence, p: Int): Boolean {
        composed = ""
        if (s.isNotEmpty()) send(s.toString().replace("\n", "\r"))
        return true
    }

    override fun setComposingText(s: CharSequence, p: Int): Boolean {
        composed = s.toString()
        return true
    }

    override fun finishComposingText(): Boolean {
        if (composed.isNotEmpty()) {
            val s = composed
            composed = ""
            send(s)
        }
        return true
    }

    // Enter, Delete and Tab take the same road as the letters: as key events they could overtake the last letter typed.
    override fun sendKeyEvent(k: KeyEvent): Boolean {
        val f = onKeyEvent(k) ?: return super.sendKeyEvent(k)
        if (k.action == KeyEvent.ACTION_DOWN) finishComposingText()
        f()
        return true
    }

    override fun performEditorAction(a: Int): Boolean {
        finishComposingText()
        send("\r")
        return true
    }

    override fun deleteSurroundingText(b: Int, a: Int): Boolean {
        if (composed.isNotEmpty()) composed = "" else send("\u007f".repeat(b.coerceIn(0, 64)))
        return true
    }
}
