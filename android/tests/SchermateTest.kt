package it.plancia.app

import android.app.Activity
import android.graphics.*
import android.os.*
import android.view.*
import android.widget.*
import java.io.File
import java.net.Socket
import java.time.Duration
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/** Le schermate vere, con il motore vero, contro i server di server.mjs. PLANCIA_FOTO: dove lasciare le immagini. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-w393dp-h851dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SchermateTest {
    private val porte = System.getenv("PLANCIA_SERVER")?.let { JSONObject(File(it).readText()) } ?: JSONObject()
    /** PLANCIA_RDP=indirizzo:porta di un server RDP di prova. Va detto apposta: sulla 3389 di questo PC potrebbe esserci la sessione di qualcuno. */
    private val rdp = System.getenv("PLANCIA_RDP")?.let { it.substringBeforeLast(':') to it.substringAfterLast(':').toInt() }
    private val c get() = RuntimeEnvironment.getApplication(); private val filo get() = Shadows.shadowOf(Looper.getMainLooper()); private lateinit var a: MainActivity; private lateinit var regista: org.robolectric.android.controller.ActivityController<MainActivity>

    // ---------- mani e occhi ----------
    private fun viste(v: View): Sequence<View> = sequenceOf(v) + if (v is ViewGroup) (0 until v.childCount).asSequence().flatMap { viste(v.getChildAt(it)) } else emptySequence()
    private fun View.siVede(): Boolean { var x: View? = this; while (x != null) { if (x.visibility != View.VISIBLE) return false; x = x.parent as? View }; return true }
    private fun tutte() = viste(a.window.decorView).filter { it.siVede() }
    private fun scritte() = tutte().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }.toList()
    private fun aspetta(cosa: String, s: Int = 20, si: () -> Boolean) { val fine = System.currentTimeMillis() + s * 1000; while (System.currentTimeMillis() < fine) { filo.idleFor(Duration.ofMillis(30)); if (si()) return; Thread.sleep(20) }; foto("errore"); fail("non succede: $cosa. A schermo: " + scritte().joinToString(" | ")) }
    private fun trova(t: String) = tutte().filter { it is TextView && it.text.toString().contains(t) || it.contentDescription?.toString() == t }.toList()
    private fun c(t: String) = trova(t).isNotEmpty()
    private fun tocca(t: String) { val v = trova(t).let { l -> l.lastOrNull { (it as? TextView)?.text?.toString() == t || it.contentDescription?.toString() == t } ?: l.lastOrNull() } ?: run { foto("errore"); throw AssertionError("manca \"$t\": " + scritte()) }; generateSequence(v) { it.parent as? View }.first { it.hasOnClickListeners() || it is CheckBox }.performClick(); filo.idle() }
    private fun campi() = tutte().filterIsInstance<EditText>().toList()
    private fun misura() { val v = a.window.decorView; val m = a.resources.displayMetrics; val e = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }; v.measure(e(m.widthPixels), e(m.heightPixels)); v.layout(0, 0, m.widthPixels, m.heightPixels); filo.idle() }
    private fun foto(nome: String) { val d = System.getenv("PLANCIA_FOTO") ?: return; misura(); val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b)); File(d, "$nome.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }

    /** Quello che si scrive in un campo password non si deve leggere. */
    private fun coperti() { val l = campi().filter { it.inputType and android.text.InputType.TYPE_MASK_VARIATION == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }; assertTrue("c'è un campo password", l.isNotEmpty()); l.forEach { assertTrue("password coperta", it.transformationMethod is android.text.method.PasswordTransformationMethod) } }

    // ---------- un archivio di prova ----------
    private fun s(id: String, nome: String, tipo: String, host: String, porta: Int, vararg altro: Pair<String, Any>) = JSONObject().put("id", id).put("type", "session").put("updatedAt", 1).put("name", nome).put("kind", tipo).put("host", host).put("port", porta).put("folder", "Casa").put("user", "").put("auth", "password").apply { altro.forEach { (k, v) -> put(k, v) } }
    private fun archivio(): String {
        val u = System.getProperty("user.name"); val ssh = porte.optInt("ssh", 22); val veri = porte.optJSONObject("veri"); val l = mutableListOf(
            s("a", "pve", "ssh", "127.0.0.1", ssh, "user" to u, "auth" to "key", "keyId" to "k"), s("b", "vps", "ssh", "vps.example", 22, "user" to "mario", "jumpId" to "a", "password" to "x"), s("c", "Server Windows", "rdp", rdp?.first ?: "127.0.0.1", rdp?.second ?: 3389, "folder" to "Clienti/Rossi", "user" to "nessuno", "password" to "segreta2", "domain" to "ROSSI"),
            s("t", "interruttore", "telnet", "10.7.0.9", 23, "folder" to "Reti", "vpnId" to "w"), s("f", "nas", "sftp", "127.0.0.1", ssh, "folder" to "Reti", "user" to u, "auth" to "key", "keyId" to "k"), s("v", "banco", "vnc", "127.0.0.1", veri?.optInt("nessuno", 5900) ?: 5900, "folder" to "Reti"), s("z", "console", "seriale", "COM3", 1, "folder" to "Reti"), s("g", "pagina", "browser", "pve.example", 443, "folder" to "Reti", "url" to "https://pve.example:8006/"),
            JSONObject().put("id", "k").put("type", "key").put("updatedAt", 1).put("name", "Chiave").put("privateKey", porte.optString("chiave", "PRIVATE KEY")), JSONObject().put("id", "w").put("type", "vpn").put("updatedAt", 1).put("name", "Ufficio").put("kind", "wireguard").put("config", "[Interface]"),
            JSONObject().put("id", "r").put("type", "gruppo").put("updatedAt", 1).put("path", "Clienti").put("color", "arancio"), JSONObject().put("id", "n1").put("type", "snippet").put("updatedAt", 1).put("name", "Stato servizio").put("command", "systemctl status {{servizio}}"), JSONObject().put("id", "n2").put("type", "snippet").put("updatedAt", 1).put("name", "Svuota").put("command", "rm -rf /srv/{{cartella}}"))
        return Motore.sigilla(l, Motore.deriva(PASSWORD.toByteArray(), Motore.kdfNuovo()))
    }
    private fun apri(sblocca: Boolean = true, nuovo: Boolean = false) {
        if (!nuovo) { val t = archivio(); File(c.filesDir, "archivio.plancia").apply { parentFile!!.mkdirs(); writeText(t) }; val f = File(c.cacheDir, "drive.plancia").apply { parentFile!!.mkdirs(); writeText(t) }; Preferenze(c).apply { uri = android.net.Uri.fromFile(f).toString(); nomeFile = "archivio.plancia" } }
        Shadows.shadowOf(c).grantPermissions(android.Manifest.permission.HIDE_OVERLAY_WINDOWS); regista = Robolectric.buildActivity(MainActivity::class.java).setup(); a = regista.get(); aspetta("sblocco") { campi().isNotEmpty() }; misura(); if (sblocca) { campi()[0].setText(PASSWORD); tocca("Sblocca"); aspetta("elenco") { c("Server Windows") } }
    }
    @After fun chiudi() { if (::a.isInitialized) { a.aperte.toList().forEach { a.togli(it) }; a.finish(); filo.idle() } }

    // ---------- prove ----------
    /** Android vieta la rete dal filo dell'interfaccia, Robolectric no: qui si controlla da quale filo partono tasti e misura, e che restino in ordine. */
    @Test fun reteFuoriDalFiloPrincipale() {
        val chi = java.util.Collections.synchronizedList(mutableListOf<Thread>()); val scritto = java.io.ByteArrayOutputStream()
        val fuori = object : java.io.OutputStream() { override fun write(b: Int) { chi += Thread.currentThread(); synchronized(scritto) { scritto.write(b) } } }
        val ui = object : Ssh.Ui { override fun known(l: String) = null; override fun trust(l: String, k: String?, n: String) = false; override fun ask(t: String, x: String, l: Array<String>, s: BooleanArray) = null; override fun data(t: String) {}; override fun closed(w: String) {} }
        fun metti(o: Any, campo: String, v: Any) = o.javaClass.getDeclaredField(campo).run { isAccessible = true; set(o, v) }
        fun arriva(n: Int) { val fine = System.currentTimeMillis() + 5000; while (synchronized(scritto) { scritto.size() } < n && System.currentTimeMillis() < fine) Thread.sleep(5) }
        val testo = (0 until 200).joinToString("") { ('a' + it % 26).toString() }
        val ssh = Ssh(ui, null); metti(ssh, "out", fuori); testo.forEach { ssh.write(it.toString()) }; arriva(200); assertEquals(testo, scritto.toString()); ssh.close(); ssh.write("x"); ssh.resize(90, 30)
        scritto.reset(); val tel = Telnet(Way(ui, emptyList(), null), "", null); metti(tel, "d", Way.Duct(java.io.ByteArrayInputStream(ByteArray(0)), fuori, null, null))
        (tel.javaClass.getDeclaredField("mine").run { isAccessible = true; get(tel) as Array<Any?> })[31] = true; tel.resize(90, 30); arriva(9); assertEquals(9, scritto.size()); tel.close()
        assertFalse("rete dal filo dell'interfaccia", Thread.currentThread() in chi)
    }
    @Test fun nuovo() { apri(sblocca = false, nuovo = true); assertTrue(c("I tuoi server, anche qui")); coperti(); foto("1-inizio") }
    @Test fun passwordSbagliata() { apri(sblocca = false); coperti(); campi()[0].setText("no"); tocca("Sblocca"); aspetta("errore") { a.archivio.stato == Archivio.Stato.BLOCCATO && scritte().any { "errata" in it || "sbagliata" in it } }; foto("1b-errore") }
    @Test fun elenco() {
        apri(); aspetta("sincronizzato") { a.archivio.sync != Archivio.Sync.LAVORO }; assertEquals(a.archivio.messaggio, Archivio.Sync.OK, a.archivio.sync); foto("2-elenco"); campi()[0].setText("rossi"); filo.idle(); assertTrue(c("Server Windows")); assertFalse(c("interruttore")); foto("2b-cerca")
    }
    @Test fun impostazioni() { apri(); tocca("Impostazioni"); foto("9-impostazioni"); tutte().filterIsInstance<ScrollView>().last().let { it.scrollTo(0, 100000) }; foto("9b-impostazioni-fondo") }
    @Test fun lingue() { for (l in listOf("de", "en")) { Preferenze(c).lingua = l; apri(sblocca = false); campi()[0].setText(PASSWORD); trova(if (l == "de") "Entsperren" else "Unlock").last().performClick(); aspetta("elenco $l") { c("Server Windows") }; foto("10-$l"); a.finish(); filo.idle() } }
    @Test fun modifica() {
        apri(); a.vai(Modifica(a, a.archivio.voce("c")!!)); filo.idle(); coperti(); foto("5-modifica"); a.indietro(); filo.idle(); a.vai(Modifica(a, a.archivio.voce("t")!!)); filo.idle(); foto("5b-modifica-telnet")
    }
    private fun entra(nome: String, senzaNla: Boolean = false) { tocca(nome); aspetta("fiducia o collegato") { c("Mi fido") || (a.aperte.last().stato != Collegamento.APRE) }; if (c("Mi fido")) { foto("3-fiducia-$nome"); tocca("Mi fido") }; if (senzaNla) { aspetta("avviso senza NLA") { c("Collegarsi a $nome senza NLA?") }; assertEquals(Collegamento.APRE, a.aperte.last().stato); tocca("Continua lo stesso") }; aspetta("collegato a $nome") { a.aperte.last().stato != Collegamento.APRE }; assertEquals(a.aperte.last().sotto, Collegamento.APERTA, a.aperte.last().stato) }
    @Test fun terminale() {
        assumeTrue(porte.has("ssh")); apri(); entra("pve"); val t = a.aperte[0] as Scheda; aspetta("prompt") { "anna@prova" in t.riga() }; t.scrivi("ls --color=always; printf '\\e[1;32mverde\\e[0m \\e[31mrosso\\e[0m è\\n'\r"); aspetta("uscita") { "relazione.pdf" in t.schermo.testo(0, 0, t.righe - 1, t.colonne) && "rosso è" in t.schermo.testo(0, 0, t.righe - 1, t.colonne) }; foto("4-terminale")
        tocca("Altro"); val p = Shadows.shadowOf(c).latestPopupWindow; assertTrue(viste(p.contentView).filterIsInstance<TextView>().any { it.text == "Chiudi sessione" }); p.dismiss()
        Comandi(a, t).apri(); filo.idle(); foto("4b-comandi"); a.indietro(); filo.idle()
        a.vai(StatoPagina(a, t)); aspetta("misure", 40) { c("Processore") || c("CPU") }; repeat(60) { filo.idleFor(Duration.ofMillis(100)); Thread.sleep(50) }; foto("6-stato"); tutte().filterIsInstance<ScrollView>().firstOrNull()?.scrollTo(0, 1500); foto("6b-stato-sotto"); a.indietro(); filo.idle()
        t.scrivi("exit\r"); aspetta("caduta") { t.stato == Collegamento.CHIUSA }; filo.idle(); foto("4c-chiuso"); assertTrue(c("Ricollega")); a.indietro(); filo.idle(); foto("2c-elenco-aperte"); tocca("pve")
    }
    @Test fun file() { assumeTrue(porte.has("ssh")); apri(); entra("nas"); aspetta("cartella") { c("nota.txt") }; assertTrue(c("documenti")); foto("7-file"); tocca("documenti"); aspetta("dentro") { !c("nota.txt") && c("Cartella superiore") }; tocca("Cartella superiore"); aspetta("fuori") { c("nota.txt") }; tocca("relazione.pdf"); filo.idle(); foto("7b-voce") }

    // ---------- desktop ----------
    private val tela get() = tutte().filterIsInstance<Tela>().first()
    private var ora = 0L
    private fun dito(azione: Int, vararg p: Pair<Float, Float>) { val n = p.size; val pr = Array(n) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }; val co = Array(n) { i -> MotionEvent.PointerCoords().apply { x = p[i].first; y = p[i].second; pressure = 1f; size = 1f } }; tela.dispatchTouchEvent(MotionEvent.obtain(ora, SystemClock.uptimeMillis(), azione, n, pr, co, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)) }
    private fun passa(ms: Long) { filo.idleFor(Duration.ofMillis(ms)) }
    /** Il punto del telefono dove si vede il punto (x, y) del server, a schermo intero. */
    private fun la(d: Desk, x: Int, y: Int): Pair<Float, Float> { val k = minOf(tela.width / d.immagine.larga.toFloat(), tela.height / d.immagine.alta.toFloat()); return (tela.width - d.immagine.larga * k) / 2 + x * k to (tela.height - d.immagine.alta * k) / 2 + y * k }
    @Test fun desktopVnc() {
        assumeTrue(porte.optJSONObject("veri")?.has("nessuno") == true); apri(); entra("banco"); val d = a.aperte[0] as Desk; aspetta("pagina") { d.immagine.larga == 800 && d.immagine.colore(10, 110) and 0xffffff == 0x223344 }; misura(); foto("8-vnc")
        fun verde(x: Int) = d.immagine.colore(x, 50).let { (it shr 8 and 255) > 150 && (it shr 16 and 255) < 60 }
        // Tocco lungo fermo = tasto destro; un dito che scorre verso l'alto = rotella in giù.
        val p = la(d, 400, 50); ora = SystemClock.uptimeMillis(); dito(MotionEvent.ACTION_DOWN, p); passa(500); dito(MotionEvent.ACTION_UP, p); passa(50); aspetta("tasto destro") { verde(150) }
        val q = la(d, 400, 400); ora = SystemClock.uptimeMillis(); dito(MotionEvent.ACTION_DOWN, q); for (i in 1..8) dito(MotionEvent.ACTION_MOVE, q.first to q.second - i * 20); dito(MotionEvent.ACTION_UP, q.first to q.second - 160); aspetta("rotella") { verde(250) }
        // Due dita: ingrandisce, e compare il pulsante per tornare intero.
        val (x, y) = q; ora = SystemClock.uptimeMillis(); dito(MotionEvent.ACTION_DOWN, x - 50 to y); dito(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), x - 50 to y, x + 50 to y); dito(MotionEvent.ACTION_MOVE, x - 150 to y, x + 150 to y); dito(MotionEvent.ACTION_POINTER_UP or (1 shl 8), x - 150 to y, x + 150 to y); dito(MotionEvent.ACTION_UP, x - 150 to y); filo.idle(); assertTrue(c("Intero")); foto("8b-vnc-ingrandito"); tocca("Intero"); assertFalse(c("Intero"))
        // Ctrl della barra vale per un tasto solo, poi si lascia.
        tocca("Ctrl"); assertTrue(trova("Ctrl").first().isSelected); tocca("Esc"); assertFalse(trova("Ctrl").first().isSelected)
    }
    @Test fun desktopWindows() {
        assumeTrue(rdp != null); apri(); entra("Server Windows", senzaNla = true); val d = a.aperte[0] as Desk; aspetta("immagine") { d.immagine.larga > 0 && (1 until 400).any { d.immagine.colore(it % 20 * d.immagine.larga / 20, it / 20 * d.immagine.alta / 20) and 0xffffff != 0 } }; misura(); foto("8c-rdp"); aspetta("scelta ricordata") { a.archivio.tutte("sicurezza").singleOrNull()?.s("level") == "tls" }
    }
    /** Con l'app dietro, o un'altra schermata davanti, il desktop resta collegato ma non chiede più immagini. */
    @Test fun desktopDietro() {
        apri(); tocca("banco"); val v = a.aperte[0] as Desk; assertTrue(v.davanti); regista.pause(); assertTrue("in pausa si può vedere ancora", v.davanti); regista.stop(); assertFalse(v.davanti); regista.restart().start().resume(); assertTrue(v.davanti); a.indietro(); filo.idle(); assertFalse(v.davanti); a.togli(v)
        assumeTrue(rdp != null); entra("Server Windows", senzaNla = true); val d = a.aperte[0] as Desk
        fun foto() = (0 until 2400).map { d.immagine.colore(it % 60 * d.immagine.larga / 60, it / 60 * d.immagine.alta / 40) }
        /** Vuole un server con qualcosa che si muove. */
        fun simuove(): Boolean { passa(700); Thread.sleep(700); val x = foto(); for (i in 1..15) { passa(100); Thread.sleep(100); if (foto() != x) return true }; return false }
        aspetta("immagine") { d.immagine.larga > 0 }; assumeTrue("serve un desktop che si muove", simuove()); regista.pause().stop(); assertFalse("dietro non arrivano immagini", simuove()); assertEquals(Collegamento.APERTA, d.stato); regista.restart().start().resume(); assertTrue("davanti riprendono", simuove())
    }
    companion object { private const val PASSWORD = "password-di-prova" }
}
