package it.plancia.app

import android.graphics.*
import android.graphics.drawable.Drawable
import kotlin.math.*

/** The same icons as the PC and the site (src/ui/icons.tsx), drawn on a grid of 24. */
object Icons {
    private val PATHS =
        mapOf(
            "plug" to "M7 4v5M17 4v5M5 9h14v3a7 7 0 01-14 0zM12 19v3",
            "terminal" to "M4 17l6-5-6-5M12 19h8",
            "monitor" to "M3 4h18v12H3zM8 20h8M12 16v4",
            "folder" to "M3 6a1 1 0 011-1h5l2 3h9a1 1 0 011 1v9a1 1 0 01-1 1H4a1 1 0 01-1-1z",
            "folderPlus" to
                "M3 6a1 1 0 011-1h5l2 3h9a1 1 0 011 1v9a1 1 0 01-1 1H4a1 1 0 01-1-1zM12 11v5M9.500 13.500h5",
            "file" to "M6 3h8l4 4v14H6zM14 3v4h4",
            "plus" to "M12 5v14M5 12h14",
            "info" to "M12 3a9 9 0 100 18 9 9 0 000-18zM12 11v5M12 7.500v.5",
            "gauge" to "M4 17a8.500 8.500 0 1116 0M12 15.500l4-5M4 17h2M18 17h2M12 7V5.500",
            "x" to "M6 6l12 12M18 6L6 18",
            "search" to "M11 4a7 7 0 100 14 7 7 0 000-14zM20 20l-4-4",
            "lock" to "M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 017 0v3",
            "gear" to
                "M10.2 5.5L10.4 2.9L13.6 2.9L13.8 5.5L15.3 6.2L17.3 4.5L19.5 6.7L17.8 8.7L18.5 10.2L21.1 10.4L21.1 13.6L18.5 13.8L17.8 15.3L19.5 17.3L17.3 19.5L15.3 17.8L13.8 18.5L13.6 21.1L10.4 21.1L10.2 18.5L8.7 17.8L6.7 19.5L4.5 17.3L6.2 15.3L5.5 13.8L2.9 13.6L2.9 10.4L5.5 10.2L6.2 8.7L4.5 6.7L6.7 4.5L8.7 6.2zM12 9a3 3 0 100 6 3 3 0 000-6z",
            "split" to "M4 5h16v14H4zM12 5v14",
            "spark" to "M12 3l1.9 5.6L19.5 10.5l-5.6 1.9L12 18l-1.9-5.6L4.500 10.500l5.600-1.900zM19 16v4M17 18h4",
            "chevron" to "M9 6l6 6-6 6",
            "cloud" to "M7 18a4 4 0 01-.5-8 6 6 0 0111.300 1.500A3.300 3.300 0 0117.500 18z",
            "cloudOff" to "M7 18a4 4 0 01-.5-8 6 6 0 0111.300 1.500A3.300 3.300 0 0117.500 18zM4 4l16 16",
            "list" to "M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01",
            "up" to "M12 19V6M6 11l6-6 6 6",
            "apre" to "M6 9l6 6 6-6",
            "down" to "M12 5v13M6 13l6 6 6-6",
            "refresh" to "M20 11a8 8 0 10-2 6M20 5v6h-6",
            "edit" to "M4 20h4L19 9l-4-4L4 16z",
            "trash" to "M5 7h14M10 7V4h4v3M7 7l1 13h8l1-13",
            "import" to "M12 4v11M7 11l5 5 5-5M5 20h14",
            "tunnel" to "M4 8h11M11 4l4 4-4 4M20 16H9M13 12l-4 4 4 4",
            "code" to "M9 7l-5 5 5 5M15 7l5 5-5 5",
            "send" to "M4 6h9M4 12h9M4 18h9M16 8l4 4-4 4",
            "play" to "M7 5l12 7-12 7z",
            "globe" to "M12 3a9 9 0 100 18 9 9 0 000-18zM3 12h18M12 3c5 5 5 13 0 18M12 3c-5 5-5 13 0 18",
            "eye" to "M2 12s4-7 10-7 10 7 10 7-4 7-10 7-10-7-10-7zM12 9a3 3 0 100 6 3 3 0 000-6z",
            "eyeOff" to "M2 12s4-7 10-7 10 7 10 7-4 7-10 7-10-7-10-7zM12 9a3 3 0 100 6 3 3 0 000-6zM4 4l16 16",
            "power" to "M12 4v8M7.500 7a7 7 0 109 0",
            "camera" to "M4 8h3.500l1.500-3h6l1.500 3H20v11H4zM12 10a3.300 3.300 0 100 6.600 3.300 3.300 0 000-6.600z",
            "finger" to
                "M7 18c-1.500-2-2-4-2-6a7 7 0 0114 0c0 2-.2 3.500-.6 5M9 20c-1-2.500-1.300-5-1.300-8a4.300 4.300 0 018.600 0c0 3-.3 5-.9 7M12 12c0 3.500.2 6 1 8.500",
            "box" to "M4 8l8-4 8 4v8l-8 4-8-4zM4 8l8 4 8-4M12 12v8",
            "check" to "M5 12.500l4.500 4.500L19 7.500",
            "sidebar" to "M4 5h16v14H4zM9 5v14",
            "warn" to "M12 4l9 16H3zM12 10v4M12 17h.01",
            "key" to "M8 11a4 4 0 100 8 4 4 0 000-8zM11 12l9-9M16 7l3 3",
            "expand" to "M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5",
            "min" to "M5 12h14",
            "max" to "M5 5h14v14H5z",
            "download" to "M12 4v11M7 10l5 5 5-5M5 20h14",
            "shrink" to "M9 4v5H4M15 4v5h5M9 20v-5H4M15 20v-5h5",
            "shield" to "M12 3l7 3v6c0 4.500-3 7.500-7 9-4-1.500-7-4.500-7-9V6z",
        )
    private val cache = HashMap<String, Path>()

    fun pathOf(n: String) = cache.getOrPut(n) { read(PATHS.getValue(n)) }

    /** The commands used in the icons: M L H V C A Z, absolute and relative. */
    fun read(d: String): Path {
        val p = Path()
        var i = 0
        var x = 0f
        var y = 0f
        var x0 = 0f
        var y0 = 0f
        var c = ' '
        fun skip() {
            while (i < d.length && (d[i] == ' ' || d[i] == ',')) i++
        }
        fun num(): Float {
            skip()
            val a = i
            if (d[i] == '-') i++
            var dot = false
            while (i < d.length && (d[i].isDigit() || d[i] == '.' && !dot)) {
                if (d[i] == '.') dot = true
                i++
            }
            return d.substring(a, i).toFloat()
        }
        // In arcs the two flags are a single digit, even stuck to the number that follows.
        fun flag(): Boolean {
            skip()
            return d[i++] == '1'
        }
        while (true) {
            skip()
            if (i >= d.length) return p
            if (d[i].isLetter()) c = d[i++] else if (c == 'M') c = 'L' else if (c == 'm') c = 'l'
            val r = c.isLowerCase()
            val bx = if (r) x else 0f
            val by = if (r) y else 0f
            when (c.uppercaseChar()) {
                'M' -> {
                    x = bx + num()
                    y = by + num()
                    x0 = x
                    y0 = y
                    p.moveTo(x, y)
                }
                'L' -> {
                    x = bx + num()
                    y = by + num()
                    p.lineTo(x, y)
                }
                'H' -> {
                    x = bx + num()
                    p.lineTo(x, y)
                }
                'V' -> {
                    y = by + num()
                    p.lineTo(x, y)
                }
                'C' -> {
                    val a = FloatArray(6) { num() + if (it % 2 == 0) bx else by }
                    p.cubicTo(a[0], a[1], a[2], a[3], a[4], a[5])
                    x = a[4]
                    y = a[5]
                }
                'A' -> {
                    val rx = num()
                    num()
                    num()
                    val big = flag()
                    val clockwise = flag()
                    val nx = bx + num()
                    val ny = by + num()
                    arc(p, x, y, nx, ny, rx, big, clockwise)
                    x = nx
                    y = ny
                }
                'Z' -> {
                    p.close()
                    x = x0
                    y = y0
                }
                else -> error("icona: $c")
            }
        }
    }

    /** Arc of a circle between two points: in the icons the two radii are always equal. */
    private fun arc(
        p: Path,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float,
        big: Boolean,
        clockwise: Boolean,
    ) {
        val dx = (x2 - x1) / 2
        val dy = (y2 - y1) / 2
        val m = hypot(dx, dy)
        if (m == 0f) return
        val r = max(radius, m)
        val h = sqrt(max(0f, r * r - m * m)) * if (big == clockwise) -1 else 1
        val cx = (x1 + x2) / 2 - h * dy / m
        val cy = (y1 + y2) / 2 + h * dx / m
        val a = Math.toDegrees(atan2(y1 - cy, x1 - cx).toDouble()).toFloat()
        var g = Math.toDegrees(atan2(y2 - cy, x2 - cx).toDouble()).toFloat() - a
        if (clockwise && g < 0) g += 360 else if (!clockwise && g > 0) g -= 360
        p.arcTo(RectF(cx - r, cy - r, cx + r, cy + r), a, g)
    }
}

class IconDrawable(name: String, private val side: Int, hue: Int) : Drawable() {
    private val path = Icons.pathOf(name)
    private val pen =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = hue
        }

    override fun draw(c: Canvas) {
        val k = min(bounds.width(), bounds.height()) / 24f
        c.save()
        c.translate(bounds.left.toFloat(), bounds.top.toFloat())
        c.scale(k, k)
        c.drawPath(path, pen)
        c.restore()
    }

    override fun getIntrinsicWidth() = side

    override fun getIntrinsicHeight() = side

    override fun setAlpha(a: Int) {
        pen.alpha = a
    }

    override fun setColorFilter(f: ColorFilter?) {
        pen.colorFilter = f
    }

    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Plancia's mark: a light blue box with the prompt. `badge` = the colour of a vault, in the corner as on the PC. */
class Logo(private val side: Int, private val badge: Int? = null) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.ACCENT }
    private val spot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pen =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6.5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Colors.ON_ACCENT
        }
    private val path =
        Path().apply {
            moveTo(17f, 21f)
            lineTo(29f, 32f)
            lineTo(17f, 43f)
            moveTo(35f, 43f)
            lineTo(48f, 43f)
        }

    override fun draw(c: Canvas) {
        val k = bounds.width() / 64f
        c.save()
        c.translate(bounds.left.toFloat(), bounds.top.toFloat())
        c.scale(k, k)
        c.drawRoundRect(0f, 0f, 64f, 64f, 16f, 16f, fill)
        c.drawPath(path, pen)
        if (badge != null)
            for ((r, hue) in listOf(14f to Colors.BACKGROUND, 10.5f to badge)) {
                spot.color = hue
                c.drawCircle(50f, 50f, r, spot)
            }
        c.restore()
    }

    override fun getIntrinsicWidth() = side

    override fun getIntrinsicHeight() = side

    override fun setAlpha(a: Int) {}

    override fun setColorFilter(f: ColorFilter?) {}

    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
