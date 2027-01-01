package it.plancia.app

import android.graphics.*
import android.os.Looper
import android.view.*
import java.io.File
import java.util.concurrent.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/**
 * What the tests against real servers have in common: the app with an empty vault, a connection with its questions, and
 * the screen. `servers` = their entry in PLANCIA_SERVER.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-w393dp-h851dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class TestConnections(servers: String) {
    protected val c = JSONObject(File(System.getenv("PLANCIA_SERVER")!!).readText()).optJSONObject(servers)
    protected val me
        get() = c!!.getString("me")

    protected lateinit var a: MainActivity
    protected lateinit var controller: org.robolectric.android.controller.ActivityController<MainActivity>

    protected fun port(name: String) = c!!.getJSONObject("ports").getInt(name)

    protected fun text(group: String, name: String) = c!!.getJSONObject(group).getString(name)

    protected fun log(server: String) = File(c!!.getString("dir"), "$server.log").readText()

    // ---------- the vault ----------
    protected fun put(vararg l: JSONObject) {
        for (x in l) a.archive.put(x) { e -> if (e != null) throw AssertionError(e) }
        settle()
    }

    protected fun drop(id: String) {
        a.archive.remove(id) { e -> if (e != null) throw AssertionError(e) }
        settle()
    }

    protected fun level(id: String) = Identity.protection(a.archive, a.archive.item(id)!!)

    protected fun saved(id: String) = a.archive.item(Identity.keyOf(a.archive.item(id)!!))?.s("fingerprint")

    protected fun remember(id: String, fingerprint: String) =
        put(
            JSONObject()
                .put("id", Identity.keyOf(a.archive.item(id)!!))
                .put("type", "hostkey")
                .put("fingerprint", fingerprint)
        )

    protected fun settle() {
        repeat(3) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            CompletableFuture<Unit>()
                .also { f -> a.onArchive({}) { f.complete(Unit) } }
                .let { f -> while (!f.isDone) Shadows.shadowOf(Looper.getMainLooper()).idle() }
            written(a)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    /** What was changed is on the phone, and whoever asked has been told. */
    protected fun written(x: MainActivity) {
        MainActivity::class.java.getDeclaredField("pen").run {
            isAccessible = true
            (get(x) as ExecutorService).submit {}.get()
        }
    }

    @Before
    fun open() {
        assumeTrue("mancano i server", c != null)
        val app = RuntimeEnvironment.getApplication()
        val sealed = Motore.seal(emptyList(), Motore.derive("prova".toByteArray(), Motore.newKdf()))
        for (f in listOf(File(app.filesDir, "archivio.plancia"), File(app.cacheDir, "drive.plancia"))) {
            f.parentFile!!.mkdirs()
            f.writeText(sealed)
        }
        Preferences(app).uri = android.net.Uri.fromFile(File(app.cacheDir, "drive.plancia")).toString()
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.HIDE_OVERLAY_WINDOWS)
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        a = controller.get()
        settle()
        unlock()
    }

    protected fun unlock() {
        a.onArchive({ a.archive.unlock("prova".toByteArray()) }, { throw AssertionError(it) }) {}
        while (a.archive.state != Archive.State.UNLOCKED) settle()
        settle()
    }

    @After
    fun close() {
        if (::a.isInitialized) {
            a.finish()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // ---------- a connection and its questions ----------
    protected val waiting
        get() =
            MainActivity::class.java.getDeclaredField("questions").run {
                isAccessible = true
                @Suppress("UNCHECKED_CAST") (get(a) as List<Question>).toList()
            }

    protected class Result(val out: String, val asked: List<Question>) {
        val titles
            get() = asked.map { it.title }

        override fun toString() = "$out ${asked.map { "${it.title} [${it.danger}] ${it.text}" }}"
    }

    /** Signs in and runs a command. `answer`: null = cancel. Afterwards the answers are in the vault. */
    protected fun connect(id: String, answer: (Question) -> List<String>? = { listOf() }): Result {
        val asked = ArrayList<Question>()
        val x = a.archive.item(id)!!
        val r = CompletableFuture.supplyAsync {
            try {
                a.connections.runRemote(x, "echo x$((6*7))", 20).out.trim()
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
        }
        val end = System.currentTimeMillis() + 60000
        while (!r.isDone) {
            assertTrue("troppo tempo: $asked", System.currentTimeMillis() < end)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            for (q in waiting) {
                asked += q
                val said = answer(q)
                a.withdraw(q)
                q.outcome(said)
            }
            Thread.sleep(5)
        }
        settle()
        return Result(r.get(), asked)
    }

    protected fun fails(id: String, vararg words: String, answer: (Question) -> List<String>? = { listOf() }): Result {
        val r = connect(id, answer)
        for (w in words) assertTrue("\"$w\" in $r", w in r.out)
        return r
    }

    protected fun quiet(id: String) = connect(id).let { assertEquals("$it", "x42" to 0, it.out to it.asked.size) }

    /** Exactly one question, red or not, with these words. */
    protected fun asks(id: String, danger: Boolean, vararg words: String): Result {
        val r = connect(id)
        assertEquals("$r", listOf("x42", "1", "$danger"), listOf(r.out, "${r.asked.size}", "${r.asked[0].danger}"))
        for (w in words) assertTrue("\"$w\" in $r", w in r.asked[0].title + "\n" + r.asked[0].text)
        return r
    }

    protected fun lines(server: String, words: String) = log(server).lines().count { Regex(words) in it }

    // ---------- the screens ----------
    protected fun views(v: View = a.window.decorView): Sequence<View> =
        sequenceOf(v) +
            if (v is ViewGroup) (0 until v.childCount).asSequence().flatMap { views(v.getChildAt(it)) }
            else emptySequence()

    protected fun shown() = views().filterIsInstance<android.widget.TextView>().map { it.text.toString() }.toList()

    protected fun touch(t: String) {
        val v = views().last { (it as? android.widget.TextView)?.text?.toString() == t }
        generateSequence(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick()
        settle()
    }

    protected fun type(i: Int, t: String) = views().filterIsInstance<android.widget.EditText>().toList()[i].setText(t)

    protected fun capture(name: String) {
        val d = System.getenv("PLANCIA_FOTO") ?: return
        val v = a.window.decorView
        val m = a.resources.displayMetrics
        val e = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        v.measure(e(m.widthPixels), e(m.heightPixels))
        v.layout(0, 0, m.widthPixels, m.heightPixels)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(d, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }
}
