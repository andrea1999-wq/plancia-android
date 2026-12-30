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

/** Il client VNC contro i server di server.mjs: finti per gli accessi rari, e un TigerVNC vero se c'è. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VncTest {
    private val porte: JSONObject? = System.getenv("PLANCIA_SERVER")?.let { JSONObject(File(it).readText()) }
    private inner class Filo(porta: Int, utente: String, password: String?, val accesso: (Boolean) -> Pair<String, String>? = { null }, codifiche: List<Int>? = null) {
        val s = Socket("127.0.0.1", porta).apply { soTimeout = 15000 }; val i = Immagine { }; var chiave = ""; val b = ByteArray(5000)
        val v = Vnc({ val n = s.getInputStream().read(b); if (n < 0) ByteArray(0) else b.copyOf(n) }, { s.getOutputStream().write(it) }, i, utente, password, accesso) { chiave = it; true }.apply { codifiche?.let { this.codifiche = it } }
        fun apri() = apply { v.collega(); Thread { try { v.gira() } catch (e: Exception) { errore = e } }.apply { isDaemon = true }.start() }
        @Volatile var errore: Exception? = null
        fun aspetta(cosa: String, si: () -> Boolean) { repeat(300) { errore?.let { if (!s.isClosed) throw AssertionError(cosa, it) }; if (si()) return; Thread.sleep(30) }; fail(cosa) }
        /** Quello che si vede, se PLANCIA_FOTO dice dove metterlo. */
        fun foto(nome: String) { System.getenv("PLANCIA_FOTO")?.let { d -> val f = android.graphics.Bitmap.createBitmap(tutto(), i.larga, i.alta, android.graphics.Bitmap.Config.ARGB_8888); File(d, "vnc-$nome-${System.nanoTime()}.png").outputStream().use { o -> f.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, o) } } }
        fun tutto() = IntArray(i.larga * i.alta) { i.colore(it % i.larga, it / i.larga) }
    }
    private fun colore(x: Int, y: Int) = 0xFF000000.toInt() or (x * 6 shl 16) or (y * 8 shl 8) or (x * y and 255)

    @Test fun accessiRari() {
        assumeTrue(porte != null); T.words = emptyMap(); val u = porte!!.getString("utente"); val p = porte.getString("password"); val f = porte.getJSONObject("finti")
        for (t in f.keys()) {
            val x = Filo(f.getInt(t), u, p).apri(); x.aspetta("schermo con accesso $t") { x.i.larga == 64 && x.i.colore(39, 29) == colore(39, 9) }
            for (y in 0 until 10) for (c in 0 until 40) assertEquals("sfumatura $c,$y", colore(c, y), x.i.colore(c, y + 20)); if (t == "6") { val righe = { File(porte.getString("impronte")).takeIf { it.exists() }?.readText().orEmpty().lines() }; for (i in 0 until 100) if (x.chiave in righe()) break else Thread.sleep(50); assertTrue("impronta come noVNC", x.chiave in righe()) }; x.s.close()
            val e = assertThrows(Vnc.Errore::class.java) { Filo(f.getInt(t), u, "sbagliata").apri() }; assertTrue(e.message, e.message!!.contains("chi va là"))
            // Quello che manca si chiede, e solo quello.
            var chiesto: Boolean? = null; Filo(f.getInt(t), if (t == "2") "" else u, null, { chiesto = it; "" to p }).apri().s.close(); assertEquals("chiede l'utente con $t", t != "2", chiesto); assertThrows(Vnc.Errore::class.java) { Filo(f.getInt(t), "", null).apri() }
        }
    }
    /** Chi si mette in mezzo sceglie cosa offrire: Plancia prende il più sicuro, e prima di mandare qualunque cosa chiede se va bene. */
    @Test fun sceltePrudenti() {
        fun prova(offerti: ByteArray, utente: String = ""): Pair<Int, String> {
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { l ->
                val visto = java.util.concurrent.CompletableFuture<String>()
                Thread { try { l.accept().use { c -> c.soTimeout = 3000; val i = c.getInputStream(); c.getOutputStream().write("RFB 003.008\n".toByteArray() + byteArrayOf(offerti.size.toByte()) + offerti); i.readNBytes(12); val t = i.read(); if (t == 19) { c.getOutputStream().write(byteArrayOf(0, 2)); i.readNBytes(2); c.getOutputStream().write(byteArrayOf(0, 1, 0, 0, 1, 0)); i.readNBytes(4) }; visto.complete("$t:" + String(i.readAllBytes(), Charsets.ISO_8859_1)) } } catch (e: Exception) { visto.complete("errore $e") } }.start()
                var tipo = 0; Socket("127.0.0.1", l.localPort).use { s -> val b = ByteArray(500); val v = Vnc({ val n = s.getInputStream().read(b); if (n < 0) ByteArray(0) else b.copyOf(n) }, { s.getOutputStream().write(it) }, Immagine { }, utente, "segreta", { null }, { tipo = it; throw Vnc.Errore("fermo") }) { true }; assertEquals("fermo", assertThrows(Vnc.Errore::class.java) { v.collega() }.message) }
                return tipo to visto.get()
            }
        }
        T.words = emptyMap(); assertEquals(6 to "6:", prova(byteArrayOf(2, 1, 19, 6))); assertEquals(2 to "2:", prova(byteArrayOf(1, 30, 2))); assertEquals(30 to "30:", prova(byteArrayOf(1, 2, 30), "mario")); assertEquals(1 to "1:", prova(byteArrayOf(19, 1)))
        // VeNCrypt con la sola password in chiaro: ci si ferma prima di scriverla.
        assertEquals(256 to "19:", prova(byteArrayOf(19), "mario")); assertTrue(256 in Vnc.IN_CHIARO && 129 in Vnc.IN_CHIARO && 2 !in Vnc.IN_CHIARO); assertEquals(setOf(30, 113), Vnc.SENZA_IDENTITA)
    }
    /** Gli accenti si controllano sui byte: TigerVNC aggiunge al volo i tasti che non ha, e il browser dall'altra parte a volte ne perde uno. */
    @Test fun byteGiusti() {
        assumeTrue(porte != null); val x = Filo(porte!!.getJSONObject("finti").getInt("2"), "", porte.getString("password")).apri(); x.aspetta("schermo") { x.i.larga == 64 }
        x.v.tasto('à'.code, true); x.v.tasto(0x01000000 or '€'.code, true); x.v.tasto(0xff0d, false); x.v.punta(300, 5, 4); x.aspetta("tasti e tocchi") { "0401" + "0000" + "000000e0" + "0401" + "0000" + "010020ac" + "0400" + "0000" + "0000ff0d" + "0504012c0005" in File(porte.getString("arrivati")).readText() }; x.s.close()
    }
    @Test fun immagineCopiata() {
        assumeTrue(porte != null); val x = Filo(porte!!.getJSONObject("finti").getInt("2"), "", porte.getString("password")); x.v.collega(); val prima = Immagine { }; prima.misura(40, 30); assertEquals(40, x.i.larga)
        prima.metti(IntArray(1200) { colore(it % 40, it / 40) }, 0, 0, 40, 30); prima.copia(0, 0, 5, 5, 20, 20); assertEquals(colore(19, 19), prima.colore(24, 24)); assertEquals(colore(0, 0), prima.colore(5, 5)); assertEquals(colore(30, 5), prima.colore(30, 5)); x.s.close()
    }
    private fun vero(nome: String) = porte?.getJSONObject("veri")?.optInt(nome)?.takeIf { it > 0 }
    @Test fun tigerVncCodifiche() {
        val p = vero("nessuno"); assumeTrue(p != null); fun prendi(vararg c: Int): IntArray { val x = Filo(p!!, "", null, codifiche = c.toList()).apri(); x.aspetta("immagine ${c.toList()}") { x.i.larga == 800 && x.i.colore(10, 110) and 0xffffff == 0x223344 }; Thread.sleep(600); assertNull(x.errore); return x.tutto().also { x.s.close() } }
        val vera = prendi(0); assertTrue("la pagina si vede", vera.toSet().size > 500)
        for ((n, c) in mapOf("hextile" to intArrayOf(5, 0), "zrle" to intArrayOf(16, 0), "tight" to intArrayOf(7, 0))) { val x = prendi(*c); assertEquals("$n: pixel diversi", 0, x.indices.count { x[it] != vera[it] }) }
        val foto = prendi(1, 7, 16, 5, 0, -26, -254); val media = foto.indices.sumOf { i -> listOf(16, 8, 0).sumOf { abs((foto[i] shr it and 255) - (vera[i] shr it and 255)) } } / (foto.size * 3.0); assertTrue("JPEG vicino all'originale: $media", media < 8)
    }
    @Test fun tigerVncMani() {
        val p = vero("nessuno"); assumeTrue(p != null); val x = Filo(p!!, "", null).apri(); x.aspetta("pagina") { x.i.larga == 800 && x.i.colore(10, 110) and 0xffffff == 0x223344 }; fun verde(a: Int) = x.i.colore(a, 50).let { (it shr 8 and 255) > 150 && (it shr 16 and 255) < 60 }
        fun clic(a: Int, b: Int, n: Int) { x.v.punta(a, b, 0); x.v.punta(a, b, n); Thread.sleep(40); x.v.punta(a, b, 0) }
        fun scrivi(t: String) = t.forEach { c -> val k = if (c.code < 0x100) c.code else 0x01000000 or c.code; x.v.tasto(k, true); x.v.tasto(k, false); Thread.sleep(30) }
        clic(100, 130, 1); Thread.sleep(300); x.v.tasto(0xffe3, true); x.v.tasto('a'.code, true); x.v.tasto('a'.code, false); x.v.tasto(0xffe3, false); x.v.tasto(0xffff, true); x.v.tasto(0xffff, false); Thread.sleep(100); scrivi("Ciao Ab"); try { x.aspetta("testo arrivato giusto") { verde(50) } } catch (e: AssertionError) { x.foto("testo"); throw e }
        clic(400, 50, 4); x.aspetta("tasto destro al punto giusto") { verde(150) }; clic(400, 400, 16); x.aspetta("rotella") { verde(250) }; x.s.close()
    }
    @Test fun tigerVncPassword() {
        for (n in listOf("normale", "vnc")) { val p = vero(n); assumeTrue(p != null); val x = Filo(p!!, "", "segreta1").apri(); x.aspetta("schermo") { x.i.larga == 800 }; x.s.close(); assertTrue(assertThrows(Vnc.Errore::class.java) { Filo(p, "", "no").apri() }.message!!.isNotEmpty()) }
    }
}
