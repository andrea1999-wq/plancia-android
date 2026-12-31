package it.plancia.app

import java.io.File
import java.net.Socket
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*

/**
 * The VNC client against the servers of server.mjs: fake ones for the rare sign-ins, and a real TigerVNC if there is
 * one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VncTest {
    private val ports: JSONObject? = System.getenv("PLANCIA_SERVER")?.let { JSONObject(File(it).readText()) }

    private inner class VncThread(
        port: Int,
        user: String,
        password: String?,
        val signIn: (Boolean) -> Pair<String, String>? = { null },
        encodings: List<Int>? = null,
    ) {
        val s = Socket("127.0.0.1", port).apply { soTimeout = 15000 }
        val i = RemoteImage {}
        var key = ""
        val b = ByteArray(5000)
        val v =
            Vnc(
                    {
                        val n = s.getInputStream().read(b)
                        if (n < 0) ByteArray(0) else b.copyOf(n)
                    },
                    { s.getOutputStream().write(it) },
                    i,
                    user,
                    password,
                    signIn,
                ) {
                    key = it
                    true
                }
                .apply { encodings?.let { this.encodings = it } }

        fun open() = apply {
            v.connect()
            Thread {
                try {
                    v.receiveUpdates()
                } catch (e: Exception) {
                    error = e
                }
            }
                .apply { isDaemon = true }
                .start()
        }

        @Volatile var error: Exception? = null

        fun waitFor(what: String, on: () -> Boolean) {
            repeat(300) {
                error?.let { if (!s.isClosed) throw AssertionError(what, it) }
                if (on()) return
                Thread.sleep(30)
            }
            fail(what)
        }

        /** What is seen, if PLANCIA_FOTO says where to put it. */
        fun capture(name: String) {
            System.getenv("PLANCIA_FOTO")?.let { d ->
                val f =
                    android.graphics.Bitmap.createBitmap(
                        wholeImage(),
                        i.wide,
                        i.tall,
                        android.graphics.Bitmap.Config.ARGB_8888,
                    )
                File(d, "vnc-$name-${System.nanoTime()}.png").outputStream().use { o ->
                    f.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, o)
                }
            }
        }

        fun wholeImage() = IntArray(i.wide * i.tall) { i.hue(it % i.wide, it / i.wide) }
    }

    private fun hue(x: Int, y: Int) = 0xFF000000.toInt() or (x * 6 shl 16) or (y * 8 shl 8) or (x * y and 255)

    @Test
    fun rareSignIns() {
        assumeTrue(ports != null)
        T.words = emptyMap()
        val u = ports!!.getString("user")
        val p = ports.getString("password")
        val f = ports.getJSONObject("fake")
        for (t in f.keys()) {
            val x = VncThread(f.getInt(t), u, p).open()
            x.waitFor("schermo con accesso $t") { x.i.wide == 64 && x.i.hue(39, 29) == hue(39, 9) }
            for (y in 0 until 10) for (c in 0 until 40) assertEquals("sfumatura $c,$y", hue(c, y), x.i.hue(c, y + 20))
            if (t == "6") {
                val rows = { File(ports.getString("hashesFile")).takeIf { it.exists() }?.readText().orEmpty().lines() }
                for (i in 0 until 100) if (x.key in rows()) break else Thread.sleep(50)
                assertTrue("impronta come noVNC", x.key in rows())
            }
            x.s.close()
            val e = assertThrows(Vnc.Failure::class.java) { VncThread(f.getInt(t), u, "sbagliata").open() }
            assertTrue(e.message, e.message!!.contains("chi va là"))
            // What is missing is asked for, and only that.
            var asked: Boolean? = null
            VncThread(
                    f.getInt(t),
                    if (t == "2") "" else u,
                    null,
                    {
                        asked = it
                        "" to p
                    },
                )
                .open()
                .s
                .close()
            assertEquals("chiede l'utente con $t", t != "2", asked)
            assertThrows(Vnc.Failure::class.java) { VncThread(f.getInt(t), "", null).open() }
        }
    }

    /**
     * Someone in the middle chooses what to offer: Plancia takes the safest, and before sending anything asks if it is
     * all right.
     */
    @Test
    fun cautiousChoices() {
        fun dryRun(offered: ByteArray, user: String = ""): Pair<Int, String> {
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { l ->
                val answered = java.util.concurrent.CompletableFuture<String>()
                Thread {
                    try {
                        l.accept().use { c ->
                            c.soTimeout = 3000
                            val i = c.getInputStream()
                            c.getOutputStream()
                                .write("RFB 003.008\n".toByteArray() + byteArrayOf(offered.size.toByte()) + offered)
                            i.readNBytes(12)
                            val t = i.read()
                            if (t == 19) {
                                c.getOutputStream().write(byteArrayOf(0, 2))
                                i.readNBytes(2)
                                c.getOutputStream().write(byteArrayOf(0, 1, 0, 0, 1, 0))
                                i.readNBytes(4)
                            }
                            answered.complete("$t:" + String(i.readAllBytes(), Charsets.ISO_8859_1))
                        }
                    } catch (e: Exception) {
                        answered.complete("errore $e")
                    }
                }
                    .start()
                var kind = 0
                Socket("127.0.0.1", l.localPort).use { s ->
                    val b = ByteArray(500)
                    val v =
                        Vnc(
                            {
                                val n = s.getInputStream().read(b)
                                if (n < 0) ByteArray(0) else b.copyOf(n)
                            },
                            { s.getOutputStream().write(it) },
                            RemoteImage {},
                            user,
                            "segreta",
                            { null },
                            {
                                kind = it
                                throw Vnc.Failure("fermo")
                            },
                        ) {
                            true
                        }
                    assertEquals("fermo", assertThrows(Vnc.Failure::class.java) { v.connect() }.message)
                }
                return kind to answered.get()
            }
        }
        T.words = emptyMap()
        assertEquals(6 to "6:", dryRun(byteArrayOf(2, 1, 19, 6)))
        assertEquals(2 to "2:", dryRun(byteArrayOf(1, 30, 2)))
        assertEquals(30 to "30:", dryRun(byteArrayOf(1, 2, 30), "mario"))
        assertEquals(1 to "1:", dryRun(byteArrayOf(19, 1)))
        // VeNCrypt with only the password in the clear: it stops before writing it.
        assertEquals(256 to "19:", dryRun(byteArrayOf(19), "mario"))
        assertTrue(256 in Vnc.IN_CLEAR && 129 in Vnc.IN_CLEAR && 2 !in Vnc.IN_CLEAR)
        assertEquals(setOf(30, 113), Vnc.NO_IDENTITY)
    }

    /**
     * Accents are checked on the bytes: TigerVNC adds on the fly the keys it doesn't have, and the browser at the other
     * end sometimes loses one.
     */
    @Test
    fun rightBytes() {
        assumeTrue(ports != null)
        val x = VncThread(ports!!.getJSONObject("fake").getInt("2"), "", ports.getString("password")).open()
        x.waitFor("schermo") { x.i.wide == 64 }
        x.v.sendKey('à'.code, true)
        x.v.sendKey(0x01000000 or '€'.code, true)
        x.v.sendKey(0xff0d, false)
        x.v.pointer(300, 5, 4)
        x.waitFor("tasti e tocchi") {
            "0401" +
                "0000" +
                "000000e0" +
                "0401" +
                "0000" +
                "010020ac" +
                "0400" +
                "0000" +
                "0000ff0d" +
                "0504012c0005" in File(ports.getString("arrivedFile")).readText()
        }
        x.s.close()
    }

    @Test
    fun copiedImage() {
        assumeTrue(ports != null)
        val x = VncThread(ports!!.getJSONObject("fake").getInt("2"), "", ports.getString("password"))
        x.v.connect()
        val before = RemoteImage {}
        before.resize(40, 30)
        assertEquals(40, x.i.wide)
        before.put(IntArray(1200) { hue(it % 40, it / 40) }, 0, 0, 40, 30)
        before.copy(0, 0, 5, 5, 20, 20)
        assertEquals(hue(19, 19), before.hue(24, 24))
        assertEquals(hue(0, 0), before.hue(5, 5))
        assertEquals(hue(30, 5), before.hue(30, 5))
        x.s.close()
    }

    private fun realServer(name: String) = ports?.getJSONObject("real")?.optInt(name)?.takeIf { it > 0 }

    @Test
    fun tigerVncEncodings() {
        val p = realServer("nessuno")
        assumeTrue(p != null)
        fun take(vararg c: Int): IntArray {
            val x = VncThread(p!!, "", null, encodings = c.toList()).open()
            x.waitFor("immagine ${c.toList()}") { x.i.wide == 800 && x.i.hue(10, 110) and 0xffffff == 0x223344 }
            Thread.sleep(600)
            assertNull(x.error)
            return x.wholeImage().also { x.s.close() }
        }
        val realImage = take(0)
        assertTrue("la pagina si vede", realImage.toSet().size > 500)
        for ((n, c) in mapOf("hextile" to intArrayOf(5, 0), "zrle" to intArrayOf(16, 0), "tight" to intArrayOf(7, 0))) {
            val x = take(*c)
            assertEquals("$n: pixel diversi", 0, x.indices.count { x[it] != realImage[it] })
        }
        val capture = take(1, 7, 16, 5, 0, -26, -254)
        val average =
            capture.indices.sumOf { i ->
                listOf(16, 8, 0).sumOf { abs((capture[i] shr it and 255) - (realImage[i] shr it and 255)) }
            } / (capture.size * 3.0)
        assertTrue("JPEG vicino all'originale: $average", average < 8)
    }

    @Test
    fun tigerVncInput() {
        val p = realServer("nessuno")
        assumeTrue(p != null)
        val x = VncThread(p!!, "", null).open()
        x.waitFor("pagina") { x.i.wide == 800 && x.i.hue(10, 110) and 0xffffff == 0x223344 }
        fun isGreen(a: Int) = x.i.hue(a, 50).let { (it shr 8 and 255) > 150 && (it shr 16 and 255) < 60 }
        fun click(a: Int, b: Int, n: Int) {
            x.v.pointer(a, b, 0)
            x.v.pointer(a, b, n)
            Thread.sleep(40)
            x.v.pointer(a, b, 0)
        }
        fun write(t: String) = t.forEach { c ->
            val k = if (c.code < 0x100) c.code else 0x01000000 or c.code
            x.v.sendKey(k, true)
            x.v.sendKey(k, false)
            Thread.sleep(30)
        }
        click(100, 130, 1)
        Thread.sleep(300)
        x.v.sendKey(0xffe3, true)
        x.v.sendKey('a'.code, true)
        x.v.sendKey('a'.code, false)
        x.v.sendKey(0xffe3, false)
        x.v.sendKey(0xffff, true)
        x.v.sendKey(0xffff, false)
        Thread.sleep(100)
        write("Ciao Ab")
        try {
            x.waitFor("testo arrivato giusto") { isGreen(50) }
        } catch (e: AssertionError) {
            x.capture("testo")
            throw e
        }
        click(400, 50, 4)
        x.waitFor("tasto destro al punto giusto") { isGreen(150) }
        click(400, 400, 16)
        x.waitFor("rotella") { isGreen(250) }
        x.s.close()
    }

    @Test
    fun tigerVncPassword() {
        for (n in listOf("normale", "vnc")) {
            val p = realServer(n)
            assumeTrue(p != null)
            val x = VncThread(p!!, "", "segreta1").open()
            x.waitFor("schermo") { x.i.wide == 800 }
            x.s.close()
            assertTrue(assertThrows(Vnc.Failure::class.java) { VncThread(p, "", "no").open() }.message!!.isNotEmpty())
        }
    }
}
