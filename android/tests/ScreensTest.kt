package it.plancia.app

import android.graphics.*
import android.os.*
import android.view.*
import android.widget.*
import java.io.File
import java.time.Duration
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/**
 * The real screens, with the real engine, against the servers of server.mjs. PLANCIA_FOTO: where to leave the pictures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-w393dp-h851dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    private val ports = System.getenv("PLANCIA_SERVER")?.let { JSONObject(File(it).readText()) } ?: JSONObject()
    /**
     * PLANCIA_RDP=address:port of a test RDP server. It must be said on purpose: on this PC's 3389 there could be
     * someone's session.
     */
    private val rdp =
        System.getenv("PLANCIA_RDP")?.let { it.substringBeforeLast(':') to it.substringAfterLast(':').toInt() }
    private val c
        get() = RuntimeEnvironment.getApplication()

    private val worker
        get() = Shadows.shadowOf(Looper.getMainLooper())

    private lateinit var a: MainActivity
    private lateinit var controller: org.robolectric.android.controller.ActivityController<MainActivity>

    // ---------- hands and eyes ----------
    private fun visible(v: View): Sequence<View> =
        sequenceOf(v) +
            if (v is ViewGroup) (0 until v.childCount).asSequence().flatMap { visible(v.getChildAt(it)) }
            else emptySequence()

    private fun View.onScreen(): Boolean {
        var x: View? = this
        while (x != null) {
            if (x.visibility != View.VISIBLE) return false
            x = x.parent as? View
        }
        return true
    }

    private fun allViews() = visible(a.window.decorView).filter { it.onScreen() }

    private fun shownTexts() =
        allViews().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }.toList()

    private fun waitFor(what: String, s: Int = 20, on: () -> Boolean) {
        val finish = System.currentTimeMillis() + s * 1000
        while (System.currentTimeMillis() < finish) {
            worker.idleFor(Duration.ofMillis(30))
            if (on()) return
            Thread.sleep(20)
        }
        capture("errore")
        fail("non succede: $what. A schermo: " + shownTexts().joinToString(" | "))
    }

    private fun find(t: String) =
        allViews()
            .filter { it is TextView && it.text.toString().contains(t) || it.contentDescription?.toString() == t }
            .toList()

    private fun c(t: String) = find(t).isNotEmpty()

    private fun touch(t: String) {
        val v =
            find(t).let { l ->
                l.lastOrNull { (it as? TextView)?.text?.toString() == t || it.contentDescription?.toString() == t }
                    ?: l.lastOrNull()
            }
                ?: run {
                    capture("errore")
                    throw AssertionError("manca \"$t\": " + shownTexts())
                }
        generateSequence(v) { it.parent as? View }.first { it.hasOnClickListeners() || it is CheckBox }.performClick()
        worker.idle()
    }

    private fun fields() = allViews().filterIsInstance<EditText>().toList()

    private fun layOut() {
        val v = a.window.decorView
        val m = a.resources.displayMetrics
        val e = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        v.measure(e(m.widthPixels), e(m.heightPixels))
        v.layout(0, 0, m.widthPixels, m.heightPixels)
        worker.idle()
    }

    private fun capture(name: String) {
        val d = System.getenv("PLANCIA_FOTO") ?: return
        layOut()
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(d, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    /** What is typed in a password field must not be readable. */
    private fun covered() {
        val l =
            fields().filter {
                it.inputType and android.text.InputType.TYPE_MASK_VARIATION ==
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
        assertTrue("c'è un campo password", l.isNotEmpty())
        l.forEach {
            assertTrue("password coperta", it.transformationMethod is android.text.method.PasswordTransformationMethod)
        }
    }

    // ---------- a test vault ----------
    private fun s(id: String, name: String, kind: String, host: String, port: Int, vararg other: Pair<String, Any>) =
        JSONObject()
            .put("id", id)
            .put("type", "session")
            .put("updatedAt", 1)
            .put("name", name)
            .put("kind", kind)
            .put("host", host)
            .put("port", port)
            .put("folder", "Casa")
            .put("user", "")
            .put("auth", "password")
            .apply { other.forEach { (k, v) -> put(k, v) } }

    private fun archive(): String {
        val u = System.getProperty("user.name")
        val ssh = ports.optInt("ssh", 22)
        val real = ports.optJSONObject("real")
        val l =
            mutableListOf(
                s("a", "pve", "ssh", "127.0.0.1", ssh, "user" to u, "auth" to "key", "keyId" to "k"),
                s("b", "vps", "ssh", "vps.example", 22, "user" to "mario", "jumpId" to "a", "password" to "x"),
                s(
                    "c",
                    "Server Windows",
                    "rdp",
                    rdp?.first ?: "127.0.0.1",
                    rdp?.second ?: 3389,
                    "folder" to "Clienti/Rossi",
                    "user" to "nessuno",
                    "password" to "segreta2",
                    "domain" to "ROSSI",
                ),
                s("t", "interruttore", "telnet", "10.7.0.9", 23, "folder" to "Reti", "vpnId" to "w"),
                s(
                    "f",
                    "nas",
                    "sftp",
                    "127.0.0.1",
                    ssh,
                    "folder" to "Reti",
                    "user" to u,
                    "auth" to "key",
                    "keyId" to "k",
                ),
                s("v", "banco", "vnc", "127.0.0.1", real?.optInt("nessuno", 5900) ?: 5900, "folder" to "Reti"),
                s("z", "console", "seriale", "COM3", 1, "folder" to "Reti"),
                s(
                    "g",
                    "pagina",
                    "browser",
                    "pve.example",
                    443,
                    "folder" to "Reti",
                    "url" to "https://pve.example:8006/",
                ),
                JSONObject()
                    .put("id", "k")
                    .put("type", "key")
                    .put("updatedAt", 1)
                    .put("name", "Chiave")
                    .put("privateKey", ports.optString("key", "PRIVATE KEY")),
                JSONObject()
                    .put("id", "w")
                    .put("type", "vpn")
                    .put("updatedAt", 1)
                    .put("name", "Ufficio")
                    .put("kind", "wireguard")
                    .put("config", "[Interface]"),
                JSONObject()
                    .put("id", "r")
                    .put("type", "gruppo")
                    .put("updatedAt", 1)
                    .put("path", "Clienti")
                    .put("color", "arancio"),
                JSONObject()
                    .put("id", "n1")
                    .put("type", "snippet")
                    .put("updatedAt", 1)
                    .put("name", "Stato servizio")
                    .put("command", "systemctl status {{servizio}}"),
                JSONObject()
                    .put("id", "n2")
                    .put("type", "snippet")
                    .put("updatedAt", 1)
                    .put("name", "Svuota")
                    .put("command", "rm -rf /srv/{{cartella}}"),
            )
        return Motore.seal(l, Motore.derive(PASSWORD.toByteArray(), Motore.newKdf()))
    }

    private fun open(unlock: Boolean = true, create: Boolean = false) {
        if (!create) {
            val t = archive()
            File(c.filesDir, "archivio.plancia").apply {
                parentFile!!.mkdirs()
                writeText(t)
            }
            val f =
                File(c.cacheDir, "drive.plancia").apply {
                    parentFile!!.mkdirs()
                    writeText(t)
                }
            Preferences(c).apply {
                uri = android.net.Uri.fromFile(f).toString()
                fileName = "archivio.plancia"
            }
        }
        Shadows.shadowOf(c).grantPermissions(android.Manifest.permission.HIDE_OVERLAY_WINDOWS)
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        a = controller.get()
        waitFor("sblocco") { fields().isNotEmpty() }
        layOut()
        if (unlock) {
            fields()[0].setText(PASSWORD)
            touch("Sblocca")
            waitFor("elenco") { c("Server Windows") }
        }
    }

    @After
    fun close() {
        if (::a.isInitialized) {
            a.openSessions.toList().forEach { a.remove(it) }
            a.finish()
            worker.idle()
        }
    }

    // ---------- tests ----------
    /**
     * Android forbids network access from the interface thread, Robolectric doesn't: here it is checked which thread
     * keys and size leave from, and that they stay in order.
     */
    @Test
    fun networkOffTheMainThread() {
        val who = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val writtenOut = java.io.ByteArrayOutputStream()
        val outside =
            object : java.io.OutputStream() {
                override fun write(b: Int) {
                    who += Thread.currentThread()
                    synchronized(writtenOut) { writtenOut.write(b) }
                }
            }
        val ui =
            object : Ssh.Ui {
                override fun known(l: String) = null

                override fun trust(l: String, k: String?, n: String) = false

                override fun ask(t: String, x: String, l: Array<String>, s: BooleanArray) = null

                override fun data(t: String) {}

                override fun closed(w: String) {}
            }
        fun put(o: Any, field: String, v: Any) =
            o.javaClass.getDeclaredField(field).run {
                isAccessible = true
                set(o, v)
            }
        fun receive(n: Int) {
            val finish = System.currentTimeMillis() + 5000
            while (synchronized(writtenOut) { writtenOut.size() } < n && System.currentTimeMillis() < finish) Thread
                .sleep(5)
        }
        val text = (0 until 200).joinToString("") { ('a' + it % 26).toString() }
        val ssh = Ssh(ui, null)
        put(ssh, "out", outside)
        text.forEach { ssh.write(it.toString()) }
        receive(200)
        assertEquals(text, writtenOut.toString())
        ssh.close()
        ssh.write("x")
        ssh.resize(90, 30)
        writtenOut.reset()
        val phone = Telnet(Way(ui, emptyList(), null), "", null)
        put(phone, "d", Way.Duct(java.io.ByteArrayInputStream(ByteArray(0)), outside, null, null))
        (phone.javaClass.getDeclaredField("mine").run {
            isAccessible = true
            get(phone) as Array<Any?>
        })[31] = true
        phone.resize(90, 30)
        receive(9)
        assertEquals(9, writtenOut.size())
        phone.close()
        assertFalse("rete dal filo dell'interfaccia", Thread.currentThread() in who)
    }

    @Test
    fun create() {
        open(unlock = false, create = true)
        assertTrue(c("I tuoi server, anche qui"))
        covered()
        capture("1-inizio")
    }

    @Test
    fun wrongPassword() {
        open(unlock = false)
        covered()
        fields()[0].setText("no")
        touch("Sblocca")
        waitFor("errore") {
            a.archive.state == Archive.State.LOCKED && shownTexts().any { "errata" in it || "sbagliata" in it }
        }
        capture("1b-errore")
    }

    @Test
    fun parseList() {
        open()
        waitFor("sincronizzato") { a.archive.sync != Archive.Sync.WORKING }
        assertEquals(a.archive.message, Archive.Sync.OK, a.archive.sync)
        capture("2-elenco")
        fields()[0].setText("rossi")
        worker.idle()
        assertTrue(c("Server Windows"))
        assertFalse(c("interruttore"))
        capture("2b-cerca")
    }

    @Test
    fun settings() {
        open()
        touch("Impostazioni")
        capture("9-impostazioni")
        allViews().filterIsInstance<ScrollView>().last().let { it.scrollTo(0, 100000) }
        capture("9b-impostazioni-fondo")
    }

    @Test
    fun languages() {
        for (l in listOf("de", "en")) {
            Preferences(c).language = l
            open(unlock = false)
            fields()[0].setText(PASSWORD)
            find(if (l == "de") "Entsperren" else "Unlock").last().performClick()
            waitFor("elenco $l") { c("Server Windows") }
            capture("10-$l")
            a.finish()
            worker.idle()
        }
    }

    /** From the unlock screen the language changes at once and stays chosen; the vault is still closed. */
    @Test
    fun languageBeforeUnlocking() {
        open(unlock = false)
        touch("Lingua: Come il telefono")
        touch("Deutsch")
        waitFor("tedesco") { c("Entsperren") }
        assertEquals("de", Preferences(c).language)
        assertEquals(Archive.State.LOCKED, a.archive.state)
        layOut()
        covered()
        capture("1c-lingua")
        fields()[0].setText(PASSWORD)
        touch("Entsperren")
        waitFor("elenco") { c("Server Windows") }
    }

    @Test
    fun edit() {
        open()
        a.go(EditPage(a, a.archive.item("c")!!))
        worker.idle()
        covered()
        capture("5-modifica")
        a.goBack()
        worker.idle()
        a.go(EditPage(a, a.archive.item("t")!!))
        worker.idle()
        capture("5b-modifica-telnet")
    }

    private fun enter(name: String, withoutNla: Boolean = false) {
        touch(name)
        waitFor("fiducia o collegato") { c("Mi fido") || (a.openSessions.last().state != LinkState.OPENING) }
        if (c("Mi fido")) {
            capture("3-fiducia-$name")
            touch("Mi fido")
        }
        if (withoutNla) {
            waitFor("avviso senza NLA") { c("Collegarsi a $name senza NLA?") }
            assertEquals(LinkState.OPENING, a.openSessions.last().state)
            touch("Continua lo stesso")
        }
        waitFor("collegato a $name") { a.openSessions.last().state != LinkState.OPENING }
        assertEquals(a.openSessions.last().below, LinkState.OPEN, a.openSessions.last().state)
    }

    @Test
    fun terminal() {
        assumeTrue(ports.has("ssh"))
        open()
        enter("pve")
        val t = a.openSessions[0] as TermTab
        waitFor("prompt") { "anna@prova" in t.currentLine() }
        t.write("ls --color=always; printf '\\e[1;32mverde\\e[0m \\e[31mrosso\\e[0m è\\n'\r")
        waitFor("uscita") {
            "relazione.pdf" in t.screen.text(0, 0, t.rows - 1, t.columns) &&
                "rosso è" in t.screen.text(0, 0, t.rows - 1, t.columns)
        }
        capture("4-terminale")
        touch("Altro")
        val p = Shadows.shadowOf(c).latestPopupWindow
        assertTrue(visible(p.contentView).filterIsInstance<TextView>().any { it.text == "Chiudi sessione" })
        p.dismiss()
        Commands(a, t).open()
        worker.idle()
        capture("4b-comandi")
        a.goBack()
        worker.idle()
        a.go(StatusPage(a, t))
        waitFor("misure", 40) { c("Processore") || c("CPU") }
        repeat(60) {
            worker.idleFor(Duration.ofMillis(100))
            Thread.sleep(50)
        }
        capture("6-stato")
        allViews().filterIsInstance<ScrollView>().firstOrNull()?.scrollTo(0, 1500)
        capture("6b-stato-sotto")
        a.goBack()
        worker.idle()
        t.write("exit\r")
        waitFor("caduta") { t.state == LinkState.CLOSED }
        worker.idle()
        capture("4c-chiuso")
        assertTrue(c("Ricollega"))
        a.goBack()
        worker.idle()
        capture("2c-elenco-aperte")
        touch("pve")
    }

    @Test
    fun file() {
        assumeTrue(ports.has("ssh"))
        open()
        enter("nas")
        waitFor("cartella") { c("nota.txt") }
        assertTrue(c("documenti"))
        capture("7-file")
        touch("documenti")
        waitFor("dentro") { !c("nota.txt") && c("Cartella superiore") }
        touch("Cartella superiore")
        waitFor("fuori") { c("nota.txt") }
        touch("relazione.pdf")
        worker.idle()
        capture("7b-voce")
    }

    // ---------- desktop ----------
    private val deskView
        get() = allViews().filterIsInstance<DeskView>().first()

    private var now = 0L

    private fun fingerprintButton(action: Int, vararg p: Pair<Float, Float>) {
        val n = p.size
        val pr =
            Array(n) {
                MotionEvent.PointerProperties().apply {
                    id = it
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
        val co =
            Array(n) { i ->
                MotionEvent.PointerCoords().apply {
                    x = p[i].first
                    y = p[i].second
                    pressure = 1f
                    size = 1f
                }
            }
        deskView.dispatchTouchEvent(
            MotionEvent.obtain(
                now,
                SystemClock.uptimeMillis(),
                action,
                n,
                pr,
                co,
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0,
            )
        )
    }

    private fun onStep(ms: Long) {
        worker.idleFor(Duration.ofMillis(ms))
    }

    /** The point of the phone where the server's point (x, y) is seen, in full screen. */
    private fun there(d: Desk, x: Int, y: Int): Pair<Float, Float> {
        val k = minOf(deskView.width / d.image.wide.toFloat(), deskView.height / d.image.tall.toFloat())
        return (deskView.width - d.image.wide * k) / 2 + x * k to (deskView.height - d.image.tall * k) / 2 + y * k
    }

    @Test
    fun desktopVnc() {
        assumeTrue(ports.optJSONObject("real")?.has("nessuno") == true)
        open()
        enter("banco")
        val d = a.openSessions[0] as Desk
        waitFor("pagina") { d.image.wide == 800 && d.image.hue(10, 110) and 0xffffff == 0x223344 }
        layOut()
        capture("8-vnc")
        fun isGreen(x: Int) = d.image.hue(x, 50).let { (it shr 8 and 255) > 150 && (it shr 16 and 255) < 60 }
        // A long press without moving = right button; a finger scrolling up = wheel down.
        val p = there(d, 400, 50)
        now = SystemClock.uptimeMillis()
        fingerprintButton(MotionEvent.ACTION_DOWN, p)
        onStep(500)
        fingerprintButton(MotionEvent.ACTION_UP, p)
        onStep(50)
        waitFor("tasto destro") { isGreen(150) }
        val q = there(d, 400, 400)
        now = SystemClock.uptimeMillis()
        fingerprintButton(MotionEvent.ACTION_DOWN, q)
        for (i in 1..8) fingerprintButton(MotionEvent.ACTION_MOVE, q.first to q.second - i * 20)
        fingerprintButton(MotionEvent.ACTION_UP, q.first to q.second - 160)
        waitFor("rotella") { isGreen(250) }
        // Two fingers: it zooms, and the button to go back to the whole appears.
        val (x, y) = q
        now = SystemClock.uptimeMillis()
        fingerprintButton(MotionEvent.ACTION_DOWN, x - 50 to y)
        fingerprintButton(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), x - 50 to y, x + 50 to y)
        fingerprintButton(MotionEvent.ACTION_MOVE, x - 150 to y, x + 150 to y)
        fingerprintButton(MotionEvent.ACTION_POINTER_UP or (1 shl 8), x - 150 to y, x + 150 to y)
        fingerprintButton(MotionEvent.ACTION_UP, x - 150 to y)
        worker.idle()
        assertTrue(c("Intero"))
        capture("8b-vnc-ingrandito")
        touch("Intero")
        assertFalse(c("Intero"))
        // The bar's Ctrl applies to one key only, then it is released.
        touch("Ctrl")
        assertTrue(find("Ctrl").first().isSelected)
        touch("Esc")
        assertFalse(find("Ctrl").first().isSelected)
    }

    @Test
    fun desktopWindows() {
        assumeTrue(rdp != null)
        open()
        enter("Server Windows", withoutNla = true)
        val d = a.openSessions[0] as Desk
        waitFor("immagine") {
            d.image.wide > 0 &&
                (1 until 400).any {
                    d.image.hue(it % 20 * d.image.wide / 20, it / 20 * d.image.tall / 20) and 0xffffff != 0
                }
        }
        layOut()
        capture("8c-rdp")
        waitFor("scelta ricordata") { a.archive.allOf("sicurezza").singleOrNull()?.s("level") == "tls" }
    }

    /** With the app behind, or another screen in front, the desktop stays connected but no longer asks for images. */
    @Test
    fun desktopInTheBackground() {
        open()
        touch("banco")
        val v = a.openSessions[0] as Desk
        assertTrue(v.inFront)
        controller.pause()
        assertTrue("in pausa si può vedere ancora", v.inFront)
        controller.stop()
        assertFalse(v.inFront)
        controller.restart().start().resume()
        assertTrue(v.inFront)
        a.goBack()
        worker.idle()
        assertFalse(v.inFront)
        a.remove(v)
        assumeTrue(rdp != null)
        enter("Server Windows", withoutNla = true)
        val d = a.openSessions[0] as Desk
        fun capture() = (0 until 2400).map { d.image.hue(it % 60 * d.image.wide / 60, it / 60 * d.image.tall / 40) }
        /** It needs a server with something moving. */
        fun moves(): Boolean {
            onStep(700)
            Thread.sleep(700)
            val x = capture()
            for (i in 1..15) {
                onStep(100)
                Thread.sleep(100)
                if (capture() != x) return true
            }
            return false
        }
        waitFor("immagine") { d.image.wide > 0 }
        assumeTrue("serve un desktop che si muove", moves())
        controller.pause().stop()
        assertFalse("dietro non arrivano immagini", moves())
        assertEquals(LinkState.OPEN, d.state)
        controller.restart().start().resume()
        assertTrue("davanti riprendono", moves())
    }

    companion object {
        private const val PASSWORD = "password-di-prova"
    }
}
