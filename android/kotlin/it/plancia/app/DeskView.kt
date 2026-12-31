package it.plancia.app

import android.annotation.SuppressLint
import android.graphics.*
import android.os.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.util.concurrent.*
import kotlin.math.*

/**
 * The remote screen and the fingers: tap = click, two taps = double click, long press = right button or drag, one
 * finger = wheel (or moves the view, if zoomed), two fingers = zoom.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class DeskView(
    private val m: MainActivity,
    private val t: Desk,
    private val onType: (String) -> Unit,
    private val onKey: (Key) -> Unit,
    private val onZoom: (Boolean) -> Unit,
) : View(m) {
    private val d = m.resources.displayMetrics.density
    private val pen = Paint(Paint.FILTER_BITMAP_FLAG)
    private var zoom = 1f
    private var vx = 0f
    private var vy = 0f
    /** Space without the keyboard: the remote screen is measured on that, so it doesn't shrink while typing. */
    private var fullWide = 0
    private var fullTall = 0
    private var lastY = 0

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        setBackgroundColor(Color.BLACK)
        contentDescription = T.r("Schermo di {0}", t.name)
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
    }

    /** The PC's screen follows the phone's orientation; it adapts when rotated. */
    fun applySize(): Pair<Int, Int> {
        val w = (if (width > 0) width / d else 400f)
        val h = (if (height > 0) height / d else 700f)
        val k = if (w > h) 760 / h else 820 / w
        return min(2400, (w * k).roundToInt()) and 3.inv() to (min(2400, (h * k).roundToInt()) and 1.inv())
    }

    private fun scale() =
        if (t.image.wide == 0) 1f else min(width / t.image.wide.toFloat(), fullTall / t.image.tall.toFloat())

    fun settle() {
        if (t.image.wide == 0) return invalidate()
        val k = scale() * zoom
        val w = t.image.wide * k
        val h = t.image.tall * k
        fun clamp(p: Float, big: Float, room: Int) = if (big <= room) (room - big) / 2 else max(room - big, min(0f, p))
        vx = clamp(vx, w, width)
        vy = clamp(vy, h, height)
        onZoom(zoom > 1.02f)
        invalidate()
    }

    fun fitAll() {
        zoom = 1f
        vx = 0f
        vy = 0f
        settle()
    }

    private val rotated = Runnable {
        fullTall = height
        val (w, h) = applySize()
        t.input?.resize(w, h)
        settle()
        removeCallbacks(again)
        postDelayed(again, 4200)
    }
    /** If the phone turns twice in a row the second size waits for the first: here it is checked that it arrived. */
    private val again = Runnable {
        val (w, h) = applySize()
        if (t.image.wide != w || t.image.tall != h) t.input?.resize(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, pw: Int, ph: Int) {
        if (w == 0 || h == 0) return
        // The width changes = the phone was rotated. Only the height changes = keyboard.
        if (w != fullWide) {
            val before = fullWide == 0
            fullWide = w
            fullTall = h
            zoom = 1f
            vx = 0f
            vy = 0f
            removeCallbacks(rotated)
            if (!before) postDelayed(rotated, 400)
        } else {
            if (h < ph && lastY > 0) vy = h / 2f - lastY * scale() * zoom
            fullTall = max(fullTall, h)
        }
        if (!t.started) post { if (!t.started) applySize().let { (a, b) -> t.launch(a, b) } }
        settle()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(rotated)
        removeCallbacks(again)
        removeCallbacks(longPress)
    }

    override fun onDraw(c: Canvas) {
        val k = scale() * zoom
        c.translate(vx, vy)
        c.scale(k, k)
        t.image.render(c, pen)
    }

    // ---------- fingers ----------
    private enum class Gesture {
        NONE,
        TOUCH,
        MOVE,
        TWO_FINGERS,
        DRAG,
    }

    private var gesture = Gesture.NONE
    private var ax = 0f
    private var ay = 0f
    private var px = 0f
    private var py = 0f
    private var wheelRest = 0f
    private var dragged = false
    private var touchedAt = 0L
    private var tx = 0f
    private var ty = 0f
    private var spread = 1f
    private var mx = 0f
    private var my = 0f

    private fun toRemote(x: Float, y: Float): Pair<Int, Int> {
        val k = scale() * zoom
        return ((x - vx) / k).roundToInt().coerceIn(0, max(0, t.image.wide - 1)) to
            ((y - vy) / k).roundToInt().coerceIn(0, max(0, t.image.tall - 1))
    }

    private fun moveTo(x: Float, y: Float) {
        val (a, b) = toRemote(x, y)
        t.input?.moveTo(a, b)
    }

    private val longPress = Runnable {
        if (gesture == Gesture.TOUCH) {
            gesture = Gesture.DRAG
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            moveTo(ax, ay)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                gesture = Gesture.TOUCH
                ax = e.x
                ay = e.y
                px = ax
                py = ay
                wheelRest = 0f
                dragged = false
                removeCallbacks(longPress)
                postDelayed(longPress, 450)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress)
                if (e.pointerCount == 2) {
                    if (dragged) t.input?.button(0, false)
                    dragged = false
                    gesture = Gesture.TWO_FINGERS
                    twoFingers(e)
                }
            }
            MotionEvent.ACTION_MOVE ->
                if (e.pointerCount == 2 && gesture == Gesture.TWO_FINGERS) {
                    val a = spread
                    val x = mx
                    val y = my
                    twoFingers(e)
                    val z = (zoom * spread / a).coerceIn(1f, 5f)
                    val f = z / zoom
                    vx = mx - (x - vx) * f
                    vy = my - (y - vy) * f
                    zoom = z
                    settle()
                } else if (e.pointerCount == 1) {
                    val distance = hypot(e.x - ax, e.y - ay) / d
                    if (gesture == Gesture.TOUCH && distance > 9) {
                        removeCallbacks(longPress)
                        gesture = Gesture.MOVE
                    }
                    if (gesture == Gesture.MOVE) {
                        if (zoom > 1.02f || height < t.image.tall * scale() - 2) {
                            vx += e.x - px
                            vy += e.y - py
                            settle()
                        } else {
                            wheelRest += (e.y - py) / d
                            if (abs(wheelRest) > 14) {
                                moveTo(ax, ay)
                                t.input?.wheel((wheelRest * 3).roundToInt())
                                wheelRest = 0f
                            }
                        }
                    }
                    if (gesture == Gesture.DRAG) {
                        if (!dragged && distance > 6) {
                            dragged = true
                            t.input?.button(0, true)
                        }
                        if (dragged) moveTo(e.x, e.y)
                    }
                    px = e.x
                    py = e.y
                }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    // A second tap, close and quick: same position, so Windows sees it as a double click.
                    if (gesture == Gesture.TOUCH) {
                        val near = e.eventTime - touchedAt < 400 && hypot(ax - tx, ay - ty) < 28 * d
                        if (!near) {
                            tx = ax
                            ty = ay
                        }
                        touchedAt = if (near) 0 else e.eventTime
                        val (x, y) = toRemote(tx, ty)
                        lastY = y
                        t.input?.click(x, y)
                    }
                    if (gesture == Gesture.DRAG && !dragged) {
                        val (x, y) = toRemote(ax, ay)
                        t.input?.click(x, y, 2)
                    }
                }
                if (dragged) t.input?.button(0, false)
                dragged = false
                gesture = Gesture.NONE
            }
        }
        return true
    }

    private fun twoFingers(e: MotionEvent) {
        spread = max(1f, hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)))
        mx = (e.getX(0) + e.getX(1)) / 2
        my = (e.getY(0) + e.getY(1)) / 2
    }

    // ---------- keyboard ----------
    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(e: EditorInfo): InputConnection =
        TypingConnection(this, e, onType) { k -> if (handleKey(k, true)) ({ handleKey(k, false) }) else null }

    /** Bluetooth keyboards too. `dryRun` = only says whether the key is for the server. */
    private fun handleKey(k: KeyEvent, dryRun: Boolean): Boolean {
        HELD[k.keyCode]?.let {
            if (!dryRun) t.input?.hold(it, k.action == KeyEvent.ACTION_DOWN)
            return true
        }
        val n = NAMES[k.keyCode]
        val u =
            if (n != null) 0
            else
                k.getUnicodeChar(
                    k.metaState and
                        (KeyEvent.META_CTRL_MASK or
                                KeyEvent.META_ALT_LEFT_ON or
                                KeyEvent.META_ALT_ON or
                                KeyEvent.META_META_MASK)
                            .inv()
                )
        if (n == null && (u < 32 || u and KeyCharacterMap.COMBINING_ACCENT != 0)) return false
        if (dryRun || k.action != KeyEvent.ACTION_DOWN) return true
        if (n != null) onKey(n) else onType(String(Character.toChars(u)))
        return true
    }

    override fun onKeyDown(c: Int, k: KeyEvent) = handleKey(k, false) || super.onKeyDown(c, k)

    override fun onKeyUp(c: Int, k: KeyEvent) = handleKey(k, false) || super.onKeyUp(c, k)

    companion object {
        private val HELD =
            mapOf(
                KeyEvent.KEYCODE_CTRL_LEFT to Key.CTRL,
                KeyEvent.KEYCODE_CTRL_RIGHT to Key.CTRL,
                KeyEvent.KEYCODE_ALT_LEFT to Key.ALT,
                KeyEvent.KEYCODE_META_LEFT to Key.WIN,
                KeyEvent.KEYCODE_META_RIGHT to Key.WIN,
                KeyEvent.KEYCODE_SHIFT_LEFT to Key.SHIFT,
                KeyEvent.KEYCODE_SHIFT_RIGHT to Key.SHIFT,
            )
        private val NAMES =
            mapOf(
                KeyEvent.KEYCODE_ENTER to Key.ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER to Key.ENTER,
                KeyEvent.KEYCODE_DEL to Key.BACKSPACE,
                KeyEvent.KEYCODE_TAB to Key.TAB,
                KeyEvent.KEYCODE_ESCAPE to Key.ESC,
                KeyEvent.KEYCODE_FORWARD_DEL to Key.DELETE,
                KeyEvent.KEYCODE_MOVE_HOME to Key.HOME,
                KeyEvent.KEYCODE_MOVE_END to Key.END,
                KeyEvent.KEYCODE_PAGE_UP to Key.PAGE_UP,
                KeyEvent.KEYCODE_PAGE_DOWN to Key.PAGE_DOWN,
                KeyEvent.KEYCODE_DPAD_UP to Key.UP,
                KeyEvent.KEYCODE_DPAD_DOWN to Key.DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT to Key.LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT to Key.RIGHT,
            ) + (0..11).associate { KeyEvent.KEYCODE_F1 + it to Key.entries[Key.F1.ordinal + it] }
    }
}
