package it.plancia.app

import android.app.Activity
import android.content.*
import android.database.MatrixCursor
import android.hardware.biometrics.*
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import android.view.View
import android.widget.*
import java.io.*
import java.net.*
import java.security.*
import java.security.spec.AlgorithmParameterSpec
import java.util.*
import java.util.concurrent.*
import javax.crypto.*
import javax.crypto.spec.SecretKeySpec
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.robolectric.*
import org.robolectric.annotation.Config

/** A drive like those Android shows: the same file can have two addresses. */
class TestDrive : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(u: Uri, mode: String): ParcelFileDescriptor {
        gate?.await(20, TimeUnit.SECONDS)
        if (u.lastPathSegment in gone) throw FileNotFoundException("niente rete")
        if ("w" in mode) writes += u.lastPathSegment!!
        return ParcelFileDescriptor.open(file(u.lastPathSegment!!), ParcelFileDescriptor.parseMode(mode))
    }

    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(u.lastPathSegment)) }

    override fun getType(u: Uri) = null

    override fun insert(u: Uri, v: ContentValues?) = null

    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0

    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        /** As long as it is closed, every read and every write waits. */
        @Volatile var gate: CountDownLatch? = null
        /** Can't be reached now. */
        val gone: MutableSet<String> = Collections.synchronizedSet(HashSet())
        val writes: MutableList<String> = Collections.synchronizedList(ArrayList())

        fun file(n: String) = File(RuntimeEnvironment.getApplication().cacheDir, n)

        fun uri(n: String, road: String = "uno"): Uri = Uri.parse("content://prova.drive/$road/$n")
    }
}

/** The security chip, as far as the names of its keys go. */
class TestKeys : Provider("AndroidKeyStore", 1.0, "") {
    init {
        put("KeyStore.AndroidKeyStore", Store::class.java.name)
        put("KeyGenerator.AES", Maker::class.java.name)
    }

    class Store : KeyStoreSpi() {
        override fun engineLoad(s: InputStream?, p: CharArray?) {}

        override fun engineGetKey(a: String, p: CharArray?) = keys[a]

        override fun engineDeleteEntry(a: String) {
            keys.remove(a)
        }

        override fun engineAliases() = Collections.enumeration(keys.keys)

        override fun engineContainsAlias(a: String) = keys.containsKey(a)

        override fun engineSize() = keys.size

        override fun engineIsKeyEntry(a: String) = keys.containsKey(a)

        override fun engineIsCertificateEntry(a: String) = false

        override fun engineGetCertificateChain(a: String) = null

        override fun engineGetCertificate(a: String) = null

        override fun engineGetCreationDate(a: String) = null

        override fun engineGetCertificateAlias(c: java.security.cert.Certificate?) = null

        override fun engineSetKeyEntry(
            a: String,
            k: java.security.Key,
            p: CharArray?,
            c: Array<out java.security.cert.Certificate>?,
        ) {}

        override fun engineSetKeyEntry(a: String, k: ByteArray, c: Array<out java.security.cert.Certificate>?) {}

        override fun engineSetCertificateEntry(a: String, c: java.security.cert.Certificate?) {}

        override fun engineStore(s: OutputStream?, p: CharArray?) {}
    }

    class Maker : KeyGeneratorSpi() {
        private var name = ""

        override fun engineInit(r: SecureRandom?) {}

        override fun engineInit(n: Int, r: SecureRandom?) {}

        override fun engineInit(p: AlgorithmParameterSpec, r: SecureRandom?) {
            name = (p as android.security.keystore.KeyGenParameterSpec).keystoreAlias
        }

        override fun engineGenerateKey() = SecretKeySpec(ByteArray(32) { 1 }, "AES").also { keys[name] = it }
    }

    companion object {
        val keys = ConcurrentHashMap<String, SecretKey>()
    }
}

/** Android's window for the fingerprint: it waits until the test touches it. */
@org.robolectric.annotation.Implements(BiometricPrompt::class)
class TestPrompt {
    @org.robolectric.annotation.RealObject private lateinit var real: BiometricPrompt

    @org.robolectric.annotation.Implementation
    fun authenticate(
        o: BiometricPrompt.CryptoObject,
        c: CancellationSignal,
        e: Executor,
        back: BiometricPrompt.AuthenticationCallback,
    ) {
        shown += Shown(real.title.toString(), real.subtitle?.toString(), o, back)
    }

    class Shown(
        val title: String,
        val subtitle: String?,
        private val o: BiometricPrompt.CryptoObject,
        private val back: BiometricPrompt.AuthenticationCallback,
    ) {
        fun touch() =
            back.onAuthenticationSucceeded(
                BiometricPrompt.AuthenticationResult::class
                    .java
                    .getDeclaredConstructor(BiometricPrompt.CryptoObject::class.java, Int::class.java)
                    .run {
                        isAccessible = true
                        newInstance(o, BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC)
                    }
            )

        fun cancel() = back.onAuthenticationError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "")
    }

    companion object {
        val shown: MutableList<Shown> = Collections.synchronizedList(ArrayList())
    }
}

/** Several vaults on the phone: one is open at a time, and nothing of one gets into another. */
class VaultsTest : TestConnections("real") {
    private val all = JSONObject(File(System.getenv("PLANCIA_SERVER")!!).readText())
    private val app
        get() = RuntimeEnvironment.getApplication()

    private val files: File
        get() = app.filesDir

    private val list
        get() = File(files, "archivi.json")

    private fun idle() = Shadows.shadowOf(Looper.getMainLooper()).idle()

    private fun until(what: String, secs: Int = 20, ready: () -> Boolean) {
        val end = System.currentTimeMillis() + secs * 1000
        while (!ready()) {
            assertTrue("troppo tempo: $what. A schermo: ${seen()}", System.currentTimeMillis() < end)
            idle()
            Thread.sleep(5)
        }
    }

    private fun seen() =
        views()
            .filter { it.isShown }
            .filterIsInstance<TextView>()
            .map { it.text.toString() }
            .filter { it != "" }
            .toList()

    private fun found(t: String) =
        views()
            .filter { it.isShown }
            .lastOrNull {
                (it as? TextView)?.text?.toString() == t || it.contentDescription?.toString() == t
            }

    /** Touches it; afterwards the window can be another one. */
    private fun tap(t: String) {
        press(t)
        now()
    }

    private fun press(t: String) {
        val x = found(t) ?: throw AssertionError("manca \"$t\": ${seen()}")
        generateSequence(x) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick()
        idle()
    }

    /** Waits until the window in front has nothing more to do. Meanwhile it can become another one. */
    private fun now() {
        do {
            idle()
            a = controller.get()
            until("pronta") { a.isDestroyed || a.archive.state != Archive.State.LOADING }
        } while (!done(a))
        // What was still on its way to the screen.
        repeat(20) {
            idle()
            Thread.sleep(2)
        }
    }

    private fun done(x: MainActivity): Boolean {
        repeat(3) {
            val f = CompletableFuture<Unit>()
            try {
                x.onArchive({}) { f.complete(Unit) }
                written(x)
            } catch (e: RejectedExecutionException) {
                return false
            }
            until("finito") { f.isDone || x.isDestroyed }
            if (x.isDestroyed) return false
        }
        return true
    }

    private fun fields() = views().filter { it.isShown }.filterIsInstance<EditText>().toList()

    /** Those of the sheet or the page in front. */
    private fun form() = views(front()).filterIsInstance<EditText>().toList()

    private fun front() = views().filter { it.isShown }.filterIsInstance<ScrollView>().last()

    private fun session(id: String, kind: String = "ssh", vararg more: Pair<String, Any>) =
        JSONObject()
            .put("id", id)
            .put("type", "session")
            .put("name", id)
            .put("kind", kind)
            .put("host", "127.0.0.1")
            .put("port", all.optInt("ssh", 22))
            .put("folder", "")
            .put("user", System.getProperty("user.name"))
            .put("auth", "key")
            .put("keyId", "k")
            .put("updatedAt", 1)
            .apply { more.forEach { (k, v) -> put(k, v) } }

    private val key
        get() =
            JSONObject()
                .put("id", "k")
                .put("type", "key")
                .put("name", "Chiave")
                .put("privateKey", all.optString("key", "PRIVATE KEY"))
                .put("updatedAt", 1)

    private fun sealed(pw: String, vararg l: JSONObject) =
        Motore.seal(l.toList(), Motore.derive(pw.toByteArray(), Motore.newKdf()))

    private fun held() = app.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet()

    /** Everything there is on the phone, without what Android itself keeps. */
    private fun kept() = files.walk().filter { it.isFile }.map { it.relativeTo(files).path }.toSet()

    private fun names(x: MainActivity = a) = x.archive.allOf("session").map { it.id }.toSet()

    /** The first vault has its file on this drive, as after choosing it. */
    @Before
    fun prepare() {
        TestDrive.gate = null
        TestDrive.gone.clear()
        TestDrive.writes.clear()
        TestKeys.keys.clear()
        Security.removeProvider("AndroidKeyStore")
        Security.addProvider(TestKeys())
        Robolectric.buildContentProvider(TestDrive::class.java).create("prova.drive")
        File(files, "archivio.plancia").copyTo(TestDrive.file("casa"))
        TestDrive.file("ufficio").writeText(sealed("altra", session("lavoro"), key))
        a.onArchive({ a.disk.picked(TestDrive.uri("casa")) }, { throw AssertionError(it) }) {}
        settle()
        put(session("casa"), key)
        until("sincronizzato") { a.archive.sync == Archive.Sync.OK }
        // The view of a list has its rows only after a measure.
        screen()
    }

    private fun screen() {
        val m = a.resources.displayMetrics
        val e = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        a.window.decorView.measure(e(m.widthPixels), e(m.heightPixels))
        a.window.decorView.layout(0, 0, m.widthPixels, m.heightPixels)
        idle()
    }

    @After
    fun leave() {
        TestDrive.gate?.countDown()
        Vpn.stopAll()
        Security.removeProvider("AndroidKeyStore")
    }

    // ---------- what a person does ----------
    private fun choose(u: Uri?) {
        val i = Shadows.shadowOf(a).nextStartedActivityForResult.intent
        val code = if (u == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
        Shadows.shadowOf(a).receiveResult(i, code, u?.let { Intent().setData(it) })
    }

    private fun lock() {
        a.archive.lock(true)
        now()
    }

    private fun name(name: String, color: String? = null) {
        lock()
        tap(T.r("Altri archivi"))
        // With only one there is nothing to choose from.
        if (a.vaults.several) tap(T.r("Apri un altro archivio") + "…")
        form()[0].setText(name)
        color?.let(::tap)
    }

    private fun begin(name: String, color: String? = null) {
        name(name, color)
        tap(T.r("Continua"))
        until("pagina di $name") {
            a = controller.get()
            a.vault.name == name && found(T.r("Apri l'archivio {0}", name)) != null
        }
    }

    private fun add(name: String, file: String = "ufficio", pw: String = "altra", color: String? = null) {
        begin(name, color)
        adopt(TestDrive.uri(file), pw)
        until("$name aperto") { a.archive.state == Archive.State.UNLOCKED && found(T.r("Impostazioni")) != null }
        until("sincronizzato") { a.archive.sync == Archive.Sync.OK }
    }

    private fun adopt(u: Uri?, pw: String) {
        fields().last().setText(pw)
        tap(T.r("Scegli il file"))
        choose(u)
        now()
    }

    private fun goTo(name: String) {
        lock()
        tap("Altri archivi")
        tap(name)
    }

    private fun enter(pw: String) {
        fields().last().setText(pw)
        tap("Sblocca")
        until("aperto") { a.archive.state == Archive.State.UNLOCKED && found("Impostazioni") != null }
        until("sincronizzato") { a.archive.sync != Archive.Sync.WORKING }
    }

    /** The app closed and started again. */
    private fun restart(ready: () -> Unit = ::now) {
        a.finish()
        idle()
        controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        ready()
    }

    // ---------- one vault ----------
    /** Whoever has one vault has the files and the screens of before. */
    @Test
    fun withOne() {
        assertEquals(setOf("archivio.plancia"), kept())
        assertTrue("Plancia" in seen())
        lock()
        assertTrue("${seen()}", "Plancia è bloccata" in seen())
        assertNotNull(found("Altri archivi"))
        enter("prova")
        assertEquals(null to 0, a.vaultHue to edge())
        tap("Impostazioni")
        // Only where to add one, and nothing about this one.
        assertEquals(
            listOf("Archivi", "Apri un altro archivio…"),
            seen().run { subList(indexOf("Archivi"), indexOf("Aspetto")) },
        )
        assertTrue("casa" in seen())
        restart()
        enter("prova")
        assertEquals(setOf("archivio.plancia"), kept())
        assertEquals(setOf("uri", "name"), app.getSharedPreferences("plancia", 0).all.keys)
        assertFalse(File(files, "archivi").exists() || File(app.noBackupFilesDir, "archivi").exists())
    }

    // ---------- add, open, remember ----------
    @Test
    fun addAndSwitch() {
        val first = File(files, "archivio.plancia").readText()
        val settings = app.getSharedPreferences("plancia", 0).all.toMap()
        add("Lavoro", color = "Verde")
        assertEquals(setOf("lavoro"), names())
        assertTrue("${seen()}", "Lavoro" in seen() && "Plancia" !in seen())
        val id = a.vault.id
        assertTrue(id, Regex("[0-9a-f]{12}").matches(id))
        assertEquals(setOf("archivio.plancia", "archivi.json", "archivi/$id/archivio.plancia"), kept())
        assertEquals(setOf(TestDrive.uri("casa"), TestDrive.uri("ufficio")).map { "$it" }.toSet(), held())
        // An earlier version still finds the first one, as it was.
        assertEquals(first, File(files, "archivio.plancia").readText())
        assertEquals(settings, app.getSharedPreferences("plancia", 0).all)
        // What is added here goes into the file of this one.
        put(session("nuova"))
        until("sul drive") { "ufficio" in TestDrive.writes && a.archive.sync == Archive.Sync.OK }
        assertFalse("casa" in TestDrive.writes.drop(1))
        // The last one opened, not the last one looked at.
        restart()
        assertTrue("${seen()}", "Lavoro è bloccato" in seen())
        goTo("Principale")
        assertTrue("${seen()}", "Principale è bloccato" in seen())
        assertEquals("", a.vault.id)
        restart()
        assertEquals(id, a.vault.id)
        goTo("Principale")
        enter("prova")
        assertEquals(setOf("casa"), names())
        assertTrue("Principale" in seen())
        restart()
        assertEquals("", a.vault.id)
        // The password of one isn't that of the other.
        goTo("Lavoro")
        fields().last().setText("prova")
        tap("Sblocca")
        assertEquals(Archive.State.LOCKED, a.archive.state)
        enter("altra")
        assertEquals(setOf("lavoro", "nuova"), names())
    }

    /** The colour of the line on top, 0 = there is none. */
    private fun edge() =
        MainActivity::class.java.getDeclaredField("edge").run {
            isAccessible = true
            ((get(a) as View).background as? android.graphics.drawable.ColorDrawable)?.color ?: 0
        }

    private fun hue(c: String) = Colors.named(c)!!

    /** With the second vault the first gets a name and a colour, in the same step or not at all. */
    @Test
    fun theFirstGetsItsName() {
        fun listed() = a.vaults.all.map { it.name to it.color }
        name("Privato")
        assertEquals(listOf("Privato", "Principale"), form().map { "${it.text}" })
        // The first one will be blue.
        assertTrue(found("Verde")!!.isSelected)
        form()[1].setText("privato")
        tap("Continua")
        until("rifiutato") { "C'è già un archivio che si chiama così" in seen() }
        form()[1].setText(" Lavoro ")
        tap("Continua")
        until("pagina") {
            a = controller.get()
            found("Apri l'archivio Privato") != null
        }
        now()
        // So far there is nothing of it, also if the window is made again. But it is called that already.
        controller.recreate()
        now()
        assertEquals(setOf("archivio.plancia"), kept())
        assertEquals(listOf("Principale" to ""), listed())
        assertEquals(hue("verde"), edge())
        adopt(TestDrive.uri("casa"), "prova")
        assertTrue("${seen()}", taken.replace("Principale", "Lavoro") in seen())
        tap("Annulla")
        nothingLeft()
        assertEquals(0, edge())
        // Both at once. What was typed for the first one can be the name of before for the other.
        name("Principale")
        form()[1].setText("Lavoro")
        tap("Blu")
        tap("Continua")
        until("pagina") {
            a = controller.get()
            found("Apri l'archivio Principale") != null
        }
        adopt(TestDrive.uri("ufficio"), "altra")
        until("aperto") { a.archive.state == Archive.State.UNLOCKED }
        assertEquals(listOf("Lavoro" to "verde", "Principale" to "blu"), listed())
        assertFalse("\"first\"" in list.readText())
        assertEquals(hue("blu"), edge())
        // From the third on there is nothing to say about the first.
        name("Terzo")
        assertEquals(1, form().size)
        assertTrue(found("Arancio")!!.isSelected)
        tap("Annulla")
        // One that comes back does it too.
        goTo("Lavoro")
        enter("prova")
        a.vaults.remove(a.vaults.all.last(), a.vault)
        name("Principale")
        assertEquals("Lavoro", "${form()[1].text}")
        form()[1].setText("Ditta")
        tap("Viola")
        bringBack()
        until("tornato") {
            a = controller.get()
            found("Principale è bloccato") != null
        }
        assertEquals(listOf("Ditta" to "verde", "Principale" to "viola"), listed())
    }

    private fun sheetOpen() = "Apri un altro archivio…" in seen()

    /** Name and colour travel with the vault: the newer of list and vault counts. */
    @Test
    fun theNameTravels() {
        add("Lavoro")
        val own = { a.archive.item(LABEL)?.let { it.name to it.s("color") } }
        until("il nome nell'archivio") { own()?.first == "Lavoro" }
        fun elsewhere(name: String, color: String) {
            val at = System.currentTimeMillis() + 1000
            val now = Motore.derive("altra".toByteArray(), Motore.kdf(TestDrive.file("ufficio").readText()))
            val l = Motore.open(TestDrive.file("ufficio").readText(), now).filter { it.id != LABEL }
            val x = JSONObject().put("id", LABEL).put("type", LABEL).put("name", name).put("color", color)
            TestDrive.file("ufficio").writeText(Motore.seal(l + x.put("updatedAt", at), now))
            a.syncNow(false)
        }
        // Renamed on the PC, with a colour of its own.
        elsewhere("Ufficio", "#12ab34")
        until("il nome del PC") { a.vault.name == "Ufficio" && "Ufficio" in seen() }
        assertEquals(0xFF12AB34.toInt(), edge())
        // What another vault is called on this phone isn't taken, and nonsense isn't a colour.
        elsewhere("Principale", "url(x)")
        until("letto") { own()?.first == "Principale" }
        now()
        assertEquals("Ufficio" to "#12ab34", a.vault.name to a.vault.color)
        // Renamed here it goes back, as the newest.
        Thread.sleep(1100)
        a.vaults.edit(a.vault, "Studio", "verde")
        a.refresh()
        until("il nome nuovo") { own() == "Studio" to "verde" }
    }

    /** The name above the servers leads to the others. Until one is chosen nothing is locked. */
    @Test
    fun theNameLeadsToTheOthers() {
        add("Lavoro")
        val (id, old) = a.vault.id to a
        screen()
        assertEquals(hue("verde"), edge())
        tap("Lavoro")
        assertTrue("${seen()}", sheetOpen() && "Principale" in seen())
        // Back, or a touch next to it: everything as before.
        a.goBack()
        now()
        assertTrue("${seen()}", !sheetOpen() && "lavoro" in seen())
        tap("Lavoro")
        (front().parent as View).performClick()
        now()
        assertFalse(sheetOpen())
        assertEquals(Archive.State.UNLOCKED, a.archive.state)
        // Locked in the meantime, because the time is over: the choice goes, like any other sheet.
        tap("Lavoro")
        lock()
        assertTrue("${seen()}", !sheetOpen() && "Lavoro è bloccato" in seen())
        // The name on this page does the same.
        tap("Lavoro è bloccato")
        assertTrue(sheetOpen())
        (front().parent as View).performClick()
        now()
        assertFalse(sheetOpen())
        // But not where something has been typed.
        tap("Altri archivi")
        tap("Apri un altro archivio…")
        (front().parent as View).performClick()
        now()
        assertEquals(1, form().size)
        assertTrue("Apri un altro archivio" in seen())
        a.goBack()
        enter("altra")
        assertEquals(setOf("lavoro"), names())
        // Two touches, and the other one waits for its password: the field is ready.
        screen()
        tap("Lavoro")
        tap("Principale")
        assertNotSame(old, a)
        assertTrue(old.isDestroyed)
        assertEquals("" to hue("blu"), a.vault.id to edge())
        assertTrue("${seen()}", "Principale è bloccato" in seen())
        assertTrue(fields().single().hasFocus() && typing())
        enter("prova")
        assertEquals(setOf("casa"), names())
        // From the settings with one.
        tap("Impostazioni")
        tap("Passa a Lavoro")
        assertEquals(id, a.vault.id)
        enter("altra")
        // Locked by hand or started again, nobody has asked for the keyboard.
        restart()
        assertFalse(fields().single().hasFocus() || typing())
        // Another one can be added from the settings too.
        enter("altra")
        tap("Impostazioni")
        tap("Apri un altro archivio…")
        form()[0].setText("Terzo")
        tap("Continua")
        until("pagina") {
            a = controller.get()
            found("Apri l'archivio Terzo") != null
        }
        now()
        tap("Annulla")
        assertEquals(id, a.vault.id)
        assertEquals(Archive.State.LOCKED, a.archive.state)
    }

    private fun typing() =
        Shadows.shadowOf(app.getSystemService(android.view.inputmethod.InputMethodManager::class.java))
            .isSoftInputVisible

    /** Something is connected: touching the name closes nothing, and the question comes before the other vault. */
    @Test
    fun theNameAsksFirst() {
        add("Lavoro")
        a.connections.markAlive("x")
        idle()
        val old = a
        screen()
        tap("Lavoro")
        tap("Principale")
        assertTrue("${seen()}", "Aprire Principale?" in seen())
        tap("Annulla")
        assertSame(old, controller.get())
        assertEquals(Archive.State.UNLOCKED to true, a.archive.state to a.connections.busy)
        // The same from the settings.
        tap("Impostazioni")
        tap("Passa a Principale")
        assertTrue("${seen()}", "Aprire Principale?" in seen())
        tap("Annulla")
        assertEquals(Archive.State.UNLOCKED, a.archive.state)
        tap("Passa a Principale")
        tap("Chiudi e apri")
        assertNotSame(old, a)
        assertEquals(Archive.State.LOCKED to Archive.State.LOCKED, old.archive.state to a.archive.state)
        assertEquals("" to false, a.vault.id to a.connections.busy)
    }

    /** What is set on the phone holds for all. */
    @Test
    fun sharedSettings() {
        a.prefs.fontSize = 17
        a.prefs.lockPage = 30
        a.changeLanguage("de")
        now()
        lock()
        tap("Andere Tresore")
        form()[0].setText("Arbeit")
        tap("Weiter")
        until("pagina") {
            a = controller.get()
            found("Tresor „Arbeit“ öffnen") != null
        }
        assertEquals(listOf(17, 30), listOf(a.prefs.fontSize, a.prefs.lockPage))
        adopt(TestDrive.uri("ufficio"), "altra")
        until("aperto") { a.archive.state == Archive.State.UNLOCKED && found("Einstellungen") != null }
        tap("Einstellungen")
        assertTrue("${seen()}", listOf("Haupttresor", "Arbeit", "Jetzt offen", "Öffnen").all { it in seen() })
    }

    // ---------- thinking better of it ----------
    private fun nothingLeft() {
        a = controller.get()
        now()
        assertEquals("", a.vault.id)
        assertEquals(setOf("archivio.plancia"), kept())
        assertFalse(File(files, "archivi").list().orEmpty().isNotEmpty())
        assertEquals(setOf("${TestDrive.uri("casa")}"), held())
        assertTrue("${seen()}", "Plancia è bloccata" in seen())
    }

    @Test
    fun cancelled() {
        // In the sheet, with a name that isn't good first.
        name("  ")
        tap("Continua")
        until("rifiutato") { found("Scrivi un nome per l'archivio, fino a 40 caratteri") != null }
        form()[0].setText("PRINCIPALE")
        tap("Continua")
        until("rifiutato") { found("C'è già un archivio che si chiama così") != null }
        // Nor the one for the first, which is asked for too.
        form()[0].setText("Lavoro")
        form()[1].setText("")
        tap("Continua")
        until("rifiutato") { found("Scrivi un nome per l'archivio, fino a 40 caratteri") != null }
        tap("Annulla")
        nothingLeft()
        // On the page, with the button and with "back".
        begin("Lavoro")
        tap("Annulla")
        nothingLeft()
        begin("Lavoro")
        a.goBack()
        nothingLeft()
        // No file, the wrong password, something that isn't a vault.
        begin("Lavoro")
        adopt(null, "altra")
        adopt(TestDrive.uri("ufficio"), "sbagliata")
        assertEquals(Archive.State.NEW, a.archive.state)
        assertEquals(setOf("archivio.plancia"), kept())
        TestDrive.file("foto").writeText("x")
        adopt(TestDrive.uri("foto"), "altra")
        assertTrue("${seen()}", "Il file non è un archivio Plancia (o è incompleto)" in seen())
        // The file chosen before isn't this vault's any more.
        assertEquals(setOf(TestDrive.uri("casa"), TestDrive.uri("foto")).map { "$it" }.toSet(), held())
        tap("Annulla")
        nothingLeft()
        // And after all that it works.
        add("Lavoro")
        assertEquals(setOf("lavoro"), names())
    }

    /** The drive is slow: whoever cancels doesn't have to wait, and what arrives afterwards counts for nothing. */
    @Test
    fun cancelledWhileReading() {
        begin("Lavoro")
        fields().last().setText("altra")
        tap("Scegli il file")
        val old = a
        TestDrive.gate = CountDownLatch(1)
        choose(TestDrive.uri("ufficio"))
        until("legge") { found("Un momento…") != null }
        found("Annulla")!!.performClick()
        idle()
        a = controller.get()
        assertNotSame(old, a)
        TestDrive.gate!!.countDown()
        quiet(old)
        nothingLeft()
        // While the vault itself is being opened.
        begin("Lavoro")
        adopt(TestDrive.uri("ufficio"), "sbagliata")
        fields().last().setText("altra")
        val again = a
        TestDrive.gate = CountDownLatch(1)
        again.onArchive({ again.archive.adopt("altra".toByteArray()) }, {}) { fail("si è aperto") }
        again.dropVault()
        idle()
        TestDrive.gate!!.countDown()
        quiet(again)
        assertEquals(Archive.State.NEW, again.archive.state)
        nothingLeft()
    }

    private fun jobs(x: MainActivity) =
        listOf("queue", "pen").map { n ->
            MainActivity::class.java.getDeclaredField(n).run {
                isAccessible = true
                get(x) as ExecutorService
            }
        }

    /** The jobs of a window that has gone: all done. */
    private fun quiet(x: MainActivity) {
        for (q in jobs(x)) {
            assertTrue(q.isShutdown)
            assertTrue(q.awaitTermination(20, TimeUnit.SECONDS))
        }
        now()
    }

    /** Android closes the app while the file is being chosen: the page comes back, and nothing is written before. */
    @Test
    fun madeAgain() {
        begin("Lavoro", "Rosso")
        controller.recreate()
        now()
        assertEquals("Lavoro" to "rosso", a.vault.name to a.vault.color)
        assertTrue(a.vault.isNew && "Apri l'archivio Lavoro" in seen())
        assertEquals(setOf("archivio.plancia"), kept())
        adopt(TestDrive.uri("ufficio"), "altra")
        until("aperto") { a.archive.state == Archive.State.UNLOCKED }
        val id = a.vault.id
        goTo("Principale")
        controller.recreate()
        now()
        assertEquals("", a.vault.id)
        goTo("Lavoro")
        assertEquals(id, a.vault.id)
    }

    /** Android ends the app without a word, and starts it again with what the window had put `aside`. */
    private fun killed(aside: Bundle?) {
        controller = Robolectric.buildActivity(MainActivity::class.java)
        if (aside == null) controller.setup() else controller.setup(aside)
        now()
    }

    private fun aside() = Bundle().also { controller.pause().stop().saveInstanceState(it) }

    /**
     * Finished while another app was in front, with the window still kept as it was before: it is one like the others.
     */
    @Test
    fun finishedMeanwhile() {
        begin("Lavoro")
        fields().last().setText("altra")
        tap("Scegli il file")
        TestDrive.gate = CountDownLatch(1)
        choose(TestDrive.uri("ufficio"))
        val before = aside()
        TestDrive.gate!!.countDown()
        until("finito") { !a.vault.isNew }
        now()
        val id = a.vault.id
        val copy = File(files, "archivi/$id/archivio.plancia")
        val was = copy.readText()
        killed(before)
        assertEquals(id to false, a.vault.id to a.vault.isNew)
        assertTrue("${seen()}", "Lavoro è bloccato" in seen())
        assertNull(found("Annulla"))
        a.goBack()
        a.dropVault()
        now()
        assertEquals(was, copy.readText())
        enter("altra")
        assertEquals(setOf("lavoro"), names())
        assertEquals(listOf("", id), a.vaults.all.map { it.id })
        assertEquals(2, JSONObject(list.readText()).getJSONArray("vaults").length())
        // A save that fails isn't the first one: the good copy stays.
        File(a.vault.dir, "archivio.tmp").mkdir()
        assertThrows(Exception::class.java) { a.vaults.save(a.vault, "x") }
        assertEquals(was, copy.readText())
        File(a.vault.dir, "archivio.tmp").delete()
        // Meanwhile off the list: it isn't being added, and its copy isn't thrown away.
        goTo("Principale")
        a.vaults.remove(a.vaults.all.last(), a.vault)
        killed(before)
        assertEquals("" to false, a.vault.id to a.vault.isNew)
        assertEquals(was, copy.readText())
    }

    /** The app is closed while a vault is being added: afterwards nobody needs its file any more. */
    @Test
    fun permissionsLeftOver() {
        val (casa, ufficio) = listOf("casa", "ufficio").map { "${TestDrive.uri(it)}" }
        fun chosen() {
            begin("Lavoro")
            adopt(TestDrive.uri("ufficio"), "sbagliata")
            assertEquals(setOf(casa, ufficio), held())
        }
        chosen()
        // Android closes it, and it goes on where it was.
        controller.recreate()
        now()
        assertEquals(ufficio to setOf(casa, ufficio), a.vault.uri to held())
        // Swiped away, with the app still running or not.
        restart()
        assertEquals("" to setOf(casa), a.vault.id to held())
        chosen()
        killed(null)
        assertEquals("" to setOf(casa), a.vault.id to held())
        // Of the vaults nobody loses his file, not even one off the list that still has it.
        add("Lavoro")
        val b = JSONObject(list.readText())
        val off = JSONObject().put("id", "0123456789ab").put("name", "x").put("hidden", true)
        b.getJSONArray("vaults").put(off.put("uri", "${TestDrive.uri("tolto")}"))
        list.writeText("$b")
        for (n in listOf("tolto", "nessuno")) app.contentResolver.takePersistableUriPermission(
            TestDrive.uri(n),
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
        restart()
        val all = setOf(casa, ufficio, "${TestDrive.uri("tolto")}")
        assertEquals(all, held())
        // Nobody knows whose they are if the list can't be read.
        list.writeText("{")
        killed(null)
        assertEquals(all, held())
    }

    // ---------- one file each ----------
    private val copied =
        "In questo file c'è l'archivio \"Principale\", che hai già qui. Se ne vuoi una copia separata, cambia prima la password principale di uno dei due"

    private val taken =
        "Questo file è già dell'archivio \"Principale\": due archivi nello stesso file si mescolerebbero"

    @Test
    fun sameFile() {
        begin("Lavoro")
        // The same address, another address, another copy.
        TestDrive.file("casa").copyTo(TestDrive.file("copia"))
        for ((u, says) in
            listOf(
                TestDrive.uri("casa") to taken,
                TestDrive.uri("casa", "due") to copied,
                TestDrive.uri("copia") to copied,
            )) {
            adopt(u, "prova")
            assertTrue("$u ${seen()}", says in seen())
            assertEquals(Archive.State.NEW, a.archive.state)
            // The permission of the first one is still there, and no other.
            assertEquals(setOf("${TestDrive.uri("casa")}"), held())
        }
        // The password changed on the PC, and the phone doesn't know yet: only the drive says it is the same.
        TestDrive.file("casa").writeText(sealed("nuova", session("casa")))
        adopt(TestDrive.uri("casa", "due"), "nuova")
        assertTrue("${seen()}", copied in seen())
        assertEquals(setOf("archivio.plancia"), kept())
        // Out of reach: the address is enough, and so is the copy on the phone.
        File(files, "archivio.plancia").copyTo(TestDrive.file("casa"), true)
        TestDrive.gone += "casa"
        for ((u, says) in listOf(TestDrive.uri("casa") to taken, TestDrive.uri("copia") to copied)) {
            adopt(u, "prova")
            assertTrue("$u ${seen()}", says in seen())
            assertEquals(setOf("${TestDrive.uri("casa")}"), held())
        }
        // Not readable when it is chosen, but afterwards: it is looked at again.
        TestDrive.file("casa").writeText(sealed("nuova", session("casa")))
        fields().last().setText("nuova")
        tap("Scegli il file")
        choose(TestDrive.uri("casa", "due"))
        until("niente rete") { "niente rete" in seen() }
        TestDrive.gone.clear()
        a.onArchive({ a.archive.adopt("nuova".toByteArray()) }, { a.tell(it.message!!) }) {}
        until("rifiutato") { copied in seen() }
        assertEquals(Archive.State.NEW, a.archive.state)
        tap("Annulla")
        nothingLeft()
    }

    /** In the settings: "choose the file again". */
    @Test
    fun anotherFile() {
        add("Lavoro")
        val mine = "${TestDrive.uri("ufficio")}"
        val both = setOf("${TestDrive.uri("casa")}", mine)
        tap("Impostazioni")
        for ((u, says) in listOf(TestDrive.uri("casa") to taken, TestDrive.uri("casa", "due") to copied)) {
            tap("Scegli di nuovo il file")
            choose(u)
            now()
            assertTrue("$u ${seen()}", says in seen())
            assertEquals(mine, a.vault.uri)
            assertEquals(both, held())
        }
        // The same again, and a new place for the same vault: the old one is given back, that of the other isn't.
        tap("Scegli di nuovo il file")
        choose(TestDrive.uri("ufficio"))
        now()
        assertEquals(both, held())
        tap("Scegli di nuovo il file")
        choose(TestDrive.uri("ufficio", "due"))
        now()
        assertEquals("${TestDrive.uri("ufficio", "due")}", a.vault.uri)
        assertEquals(setOf("${TestDrive.uri("casa")}", a.vault.uri), held())
        // The file at this address becomes that of the other one: the password alone isn't enough to go along.
        TestDrive.file("casa").copyTo(TestDrive.file("ufficio"), true)
        a.syncNow(false)
        until("altra password") { a.archive.sync == Archive.Sync.PASSWORD }
        var said = ""
        a.onArchive({ a.archive.relink("prova".toByteArray()) }, { said = it.message!! }) { fail("mescolati") }
        until("rifiutato") { said.isNotEmpty() }
        assertEquals(copied, said)
        assertEquals(setOf("lavoro"), names())
        // A password changed on the PC is another matter.
        TestDrive.file("ufficio").writeText(sealed("altra ancora", session("lavoro"), session("dal-pc")))
        a.onArchive({ a.archive.relink("altra ancora".toByteArray()) }, { throw AssertionError(it) }) {}
        until("seguita") { names() == setOf("lavoro", "dal-pc") }
        // The first one is refused the other's file too.
        goTo("Principale")
        enter("prova")
        tap("Impostazioni")
        tap("Scegli di nuovo il file")
        choose(TestDrive.uri("ufficio", "due"))
        until("rifiutato") { seen().any { "già dell'archivio \"Lavoro\"" in it } }
        assertEquals("${TestDrive.uri("casa")}", a.vault.uri)
    }

    /** "Choose the file again", up to the password of what is in it. */
    private fun lookInto(u: Uri) {
        tap("Impostazioni")
        tap("Scegli di nuovo il file")
        choose(u)
        until("altra password") { a.archive.sync == Archive.Sync.PASSWORD }
        a.goBack()
        now()
        screen()
    }

    private fun asked(pw: String) {
        fields().first().setText(pw)
        found("Aggiorna")!!.performClick()
        until("domanda") { "Unire con questo file?" in seen() }
        assertTrue(
            "${seen()}",
            seen().any { it.startsWith("In questo file c'è un archivio che non ha niente in comune") },
        )
    }

    /** "Choose the file again", and it is that of a vault this phone doesn't know. */
    @Test
    fun strangersFile() {
        val (mine, theirs) = TestDrive.uri("casa") to TestDrive.uri("altrui")
        TestDrive.file("altrui").writeText(sealed("altra", session("lavoro")))
        val three = listOf(File(files, "archivio.plancia"), TestDrive.file("casa"), TestDrive.file("altrui"))
        fun texts() = three.map { it.readText() }
        val before = texts()
        fun chosen() = lookInto(theirs)
        fun typed(pw: String) {
            fields().first().setText(pw)
            tap("Aggiorna")
        }
        fun untouched() {
            assertEquals(before, texts())
            assertEquals(setOf("casa"), names())
            assertEquals("$mine", a.vault.uri)
            assertEquals("casa", a.vault.fileName)
            assertEquals(setOf("$mine"), held())
        }
        chosen()
        // Only looked at so far: a sync without the password mixes nothing, and the earlier file is still the vault's.
        a.syncNow(false)
        now()
        assertEquals(Archive.Sync.PASSWORD to "$mine", a.archive.sync to a.vault.uri)
        assertEquals(before, texts())
        typed("sbagliata")
        assertTrue("${seen()}", "Password principale errata" in seen())
        fun asked() = asked("altra")
        asked()
        tap("Annulla")
        until("come prima") { a.archive.sync == Archive.Sync.OK }
        untouched()
        assertFalse("${seen()}", "Aggiorna" in seen() || "Password aggiornata" in seen())
        // Locked in the middle of the question, or while it still waits behind another one: that is no answer.
        for (behind in listOf(false, true)) {
            chosen()
            if (behind) {
                a.ask(Question("prima", ok = "x") {})
                fields().first().setText("altra")
                found("Aggiorna")!!.performClick()
                until("domande") { waiting.size == 2 }
            } else asked()
            lock()
            assertFalse("${seen()}", "Unire con questo file?" in seen())
            enter("prova")
            assertEquals(emptyList<Question>(), waiting)
            untouched()
        }
        // The app closed before the password was typed.
        chosen()
        restart()
        enter("prova")
        untouched()
        // On purpose: then it is the vault's file, and the other one is given back.
        chosen()
        asked()
        capture("archivi-unire")
        tap("Unisci")
        until("unito") { a.archive.sync == Archive.Sync.OK }
        assertEquals(setOf("casa", "lavoro"), names())
        assertEquals("$theirs" to setOf("$theirs"), a.vault.uri to held())
        assertEquals(before[1], TestDrive.file("casa").readText())
        assertEquals(
            setOf("casa", "lavoro"),
            Motore.open(texts()[2], secret(a)).filter { it.s("type") == "session" }.map { it.id }.toSet(),
        )
        // The same vault in another place, with a password that was changed on the PC: nothing to ask.
        TestDrive.file("altrove").writeText(sealed("terza", session("casa"), session("dal-pc"), key))
        lookInto(TestDrive.uri("altrove"))
        typed("terza")
        until("seguita") { "dal-pc" in names() && a.archive.sync == Archive.Sync.OK }
        assertEquals("${TestDrive.uri("altrove")}" to setOf("${TestDrive.uri("altrove")}"), a.vault.uri to held())
        assertEquals(emptyList<Question>(), waiting)
    }

    /** "Merge", but the phone can't save: nothing has changed, and "no" still leads back to the file of before. */
    @Test
    fun strangersFileNotSaved() {
        add("Lavoro")
        val (settings, aside) = File(app.dataDir, "shared_prefs") to File(app.dataDir, "messe-da-parte")
        /** Room for that file, or none. */
        fun room(where: File, free: Boolean) =
            assertTrue(
                when {
                    where != settings -> if (free) where.delete() else where.mkdir()
                    free -> settings.delete() && aside.renameTo(settings)
                    else -> settings.renameTo(aside) && settings.createNewFile()
                }
            )
        for ((name, pw, mine) in listOf(Triple("Lavoro", "altra", "ufficio"), Triple("Principale", "prova", "casa"))) {
            if (a.vault.name != name) {
                goTo(name)
                enter(pw)
            }
            val theirs = TestDrive.uri("altrui-$mine")
            TestDrive.file("altrui-$mine").writeText(sealed("terza", session("altro")))
            val three = listOf(a.vault.file, TestDrive.file(mine), TestDrive.file("altrui-$mine"))
            fun inside() = three.map { it.readText() } to names()
            val all = held()
            // For the vault, or for writing down which file it has.
            val full = File(a.vault.dir, "archivio.tmp")
            for (where in listOf(full, if (name == "Lavoro") File(files, "archivi.tmp") else settings)) {
                val before = inside()
                lookInto(theirs)
                asked("terza")
                room(where, false)
                tap("Unisci")
                val says = if (where == settings) "Salvataggio non riuscito" else where.name
                assertTrue("$where ${seen()}", seen().any { says in it } && "Password aggiornata" !in seen())
                // So far it has only been looked at, and it can be tried again.
                assertEquals(before, inside())
                assertEquals("${TestDrive.uri(mine)}" to all + "$theirs", a.vault.uri to held())
                assertEquals(Archive.Sync.PASSWORD, a.archive.sync)
                room(where, true)
                asked("terza")
                tap("Annulla")
                until("come prima") { a.archive.sync == Archive.Sync.OK }
                assertEquals(before, inside())
                assertEquals("${TestDrive.uri(mine)}" to all, a.vault.uri to held())
                // What is changed here still goes into the file of before.
                put(session("mia-${where.name}"))
                until("sul drive") { a.archive.sync == Archive.Sync.OK }
                assertTrue(Motore.open(three[1].readText(), secret(a)).any { it.id == "mia-${where.name}" })
                assertEquals(before.first[2], three[2].readText())
            }
            lookInto(theirs)
            asked("terza")
            room(full, false)
            tap("Unisci")
            room(full, true)
            asked("terza")
            tap("Unisci")
            until("unito") { a.archive.sync == Archive.Sync.OK }
            assertTrue("altro" in names() && "mia-archivio.tmp" in names())
            assertEquals("$theirs" to all - "${TestDrive.uri(mine)}" + "$theirs", a.vault.uri to held())
        }
    }

    /**
     * What can't be read when it is chosen isn't the vault's file yet: another one's doesn't become it later either.
     */
    @Test
    fun chosenWithoutNetwork() {
        add("Lavoro")
        goTo("Principale")
        enter("prova")
        val mine = "${TestDrive.uri("casa")}"
        val both = setOf(mine, "${TestDrive.uri("ufficio")}")
        fun chosen(u: Uri) {
            TestDrive.gone += u.lastPathSegment!!
            a.onArchive({ a.disk.picked(u) }, { throw AssertionError(it) }) { a.syncNow(false) }
            until("niente rete") { a.archive.sync == Archive.Sync.ERROR }
            assertEquals(mine to both + "$u", a.vault.uri to held())
            TestDrive.gone.clear()
            a.syncNow(false)
            now()
        }
        // The same vault in another place: at the first chance it is its file.
        TestDrive.file("casa").copyTo(TestDrive.file("copia"))
        chosen(TestDrive.uri("copia"))
        assertEquals(Archive.Sync.OK, a.archive.sync)
        assertEquals("${TestDrive.uri("copia")}", a.vault.uri)
        assertEquals(both - mine + a.vault.uri, held())
        a.onArchive({ a.disk.picked(TestDrive.uri("casa")) }, { throw AssertionError(it) }) {}
        now()
        // That of the other vault.
        chosen(TestDrive.uri("ufficio", "due"))
        var said = ""
        a.onArchive({ a.archive.relink("altra".toByteArray()) { true } }, { said = it.message!! }) { fail("mescolati") }
        until("rifiutato") { said.isNotEmpty() }
        assertEquals(copied.replace("Principale", "Lavoro"), said)
        assertEquals(Archive.Sync.OK, a.archive.sync)
        assertEquals(mine to both, a.vault.uri to held())
        assertEquals(setOf("casa"), names())
        // And then the one of before after all.
        TestDrive.gone += "altrui"
        for (n in listOf("altrui", "casa")) a.onArchive(
            { a.disk.picked(TestDrive.uri(n)) },
            { throw AssertionError(it) },
        ) {}
        now()
        assertEquals(mine to both, a.vault.uri to held())
    }

    // ---------- names, colours, off the list ----------
    @Test
    fun editAndRemove() {
        add("Lavoro")
        val id = a.vault.id
        tap("Impostazioni")
        assertTrue(
            "${seen()}",
            listOf("Archivi", "Principale", "Lavoro", "Aperto adesso", "Apri").all { it in seen() },
        )
        // The first one can't be taken away, and the one in use not now: that is said, and how it can be done.
        fun edit(n: Int) = tap("Modifica ${a.vaults.all[n].name}")
        for (n in 0..1) {
            edit(n)
            assertNotNull(
                found(
                    "Nome e colore sono gli stessi su tutti i tuoi dispositivi e si leggono anche con Plancia bloccata."
                )
            )
            assertEquals(if (n == 0) null else false, found("Togli dall'elenco")?.isEnabled)
            assertEquals(listOf(n == 0, n == 1), listOf(STAYS, LATER).map { it in seen() })
            tap("Annulla")
        }
        for ((x, says) in a.vaults.all.zip(listOf(STAYS, LATER))) assertEquals(
            says,
            assertThrows(Exception::class.java) { a.vaults.remove(x, a.vault) }.message,
        )
        edit(0)
        fields().last().setText(" Casa   mia ")
        tap("Viola")
        tap("Salva")
        until("rinominato") { "Casa mia" in seen() }
        edit(1)
        fields().last().setText("casa MIA")
        tap("Salva")
        until("rifiutato") { "C'è già un archivio che si chiama così" in seen() }
        fields().last().setText("Ufficio")
        tap("Salva")
        until("rinominato") { "Ufficio" in seen() }
        a.goBack()
        now()
        assertTrue("${seen()}", "Ufficio" in seen())
        goTo("Casa mia")
        assertTrue("Casa mia è bloccato" in seen())
        enter("prova")
        tap("Impostazioni")
        edit(1)
        assertTrue(found("Togli dall'elenco")!!.isEnabled && LATER !in seen())
        tap("Togli dall'elenco")
        tap("Annulla")
        assertTrue("Ufficio" in seen())
        edit(1)
        tap("Togli dall'elenco")
        assertTrue("${seen()}", "Togliere Ufficio dall'elenco?" in seen())
        tap("Togli")
        until("tolto") { "Ufficio" !in seen() && "Togliere Ufficio dall'elenco?" !in seen() }
        // Alone again, as with one. Its copy stays, its file on the drive is free.
        assertFalse("${seen()}", "Aperto adesso" in seen() || "Casa mia" in seen())
        assertTrue("archivi/$id/archivio.plancia" in kept())
        assertEquals(setOf("${TestDrive.uri("casa")}"), held())
        restart()
        assertTrue("${seen()}", "Plancia è bloccata" in seen())
        // With the same name it is back, with its password and without its file on the drive.
        name("UFFICIO", "Blu")
        bringBack()
        until("tornato") {
            a = controller.get()
            a.vault.id == id && found("Ufficio è bloccato") != null
        }
        assertEquals("blu", a.vault.color)
        enter("altra")
        assertEquals(setOf("lavoro"), names())
        assertEquals("Nessun file scelto sul drive.", a.archive.message)
        tap("Scegli di nuovo il file")
        choose(TestDrive.uri("ufficio"))
        until("ricollegato") { a.archive.sync == Archive.Sync.OK }
        // Off the list it holds no file: another one can have it.
        goTo("Casa mia")
        enter("prova")
        a.vaults.remove(a.vaults.all.last(), a.vault)
        add("Altro")
        assertEquals(setOf("lavoro"), names())
        assertNotEquals(id, a.vault.id)
        // Two copies of one vault: only one of them has the file.
        val both = setOf(TestDrive.uri("casa"), TestDrive.uri("ufficio")).map { "$it" }.toSet()
        fun again(): String {
            tap("Impostazioni")
            tap("Scegli di nuovo il file")
            choose(TestDrive.uri("ufficio"))
            now()
            assertEquals(both, held())
            return a.vault.uri
        }
        lock()
        val back = a.vaults.add("Ufficio", "", back = true)
        assertEquals(id, back.id)
        enter("altra")
        assertEquals("${TestDrive.uri("ufficio")}", again())
        assertTrue("${seen()}", "Archivio sincronizzato" in seen())
        goTo("Ufficio")
        enter("altra")
        assertEquals("", again())
        assertTrue("${seen()}", seen().any { "già dell'archivio \"Altro\"" in it })
        // Nor if it can only be read later, at another address.
        TestDrive.gone += "ufficio"
        a.onArchive({ a.disk.picked(TestDrive.uri("ufficio", "due")) }, { throw AssertionError(it) }) {}
        now()
        TestDrive.gone.clear()
        a.syncNow(false)
        until("rifiutato") { a.archive.message.startsWith("In questo file c'è l'archivio \"Altro\"") }
        assertEquals("" to both, a.vault.uri to held())
    }

    /** In the form, with the name of one taken off the list: the first touch only says so. */
    private fun bringBack() {
        tap("Continua")
        until("detto") { found("Riprendi") != null }
        assertTrue("${seen()}", OFF in seen() && "Continua" !in seen())
        tap("Riprendi")
    }

    private fun takeOff(name: String) {
        a.vaults.remove(a.vaults.all.first { it.name == name }, a.vault)
        a.refresh()
        now()
    }

    private fun startsNew(name: String) =
        until("pagina") {
            a = controller.get()
            found("Apri l'archivio $name") != null
        }

    /** Its name leads back to it: nobody else gets it, and whoever wants a new one is told what is there. */
    @Test
    fun theOneTakenOff() {
        add("Lavoro")
        val id = a.vault.id
        TestDrive.file("terzo").writeText(sealed("terza", session("terzo")))
        add("Terzo", "terzo", "terza")
        goTo("Principale")
        enter("prova")
        takeOff("Lavoro")
        // For the others, as on the PC.
        val reserved = "Questo nome è di un archivio tolto dall'elenco: scegline un altro"
        for (x in a.vaults.all) assertEquals(
            reserved,
            assertThrows(Exception::class.java) { a.vaults.edit(x, " LAVORO ", "") }.message,
        )
        assertEquals(listOf("Principale", "Terzo"), a.vaults.all.map { it.name })
        takeOff("Terzo")
        // Nor for the one that so far had none.
        name("Nuovo")
        form()[1].setText("lavoro")
        tap("Continua")
        until("rifiutato") { reserved in seen() }
        assertTrue("Continua" in seen())
        // For a new one it is said, and nothing has happened yet.
        form()[1].setText("Casa")
        form()[0].setText("lavoro")
        val before = list.readText()
        tap("Continua")
        until("detto") { found("Riprendi") != null }
        assertTrue("${seen()}", OFF in seen() && "Continua" !in seen())
        assertEquals(before to false, list.readText() to a.vaults.several)
        // With another name it is a new one after all, and one that is off too is another question.
        form()[0].setText("Terzo")
        assertTrue("${seen()}", OFF !in seen() && "Riprendi" !in seen())
        tap("Continua")
        until("detto") { found("Riprendi") != null }
        // What has been said about one name doesn't count for what is typed while it is being looked up.
        form()[0].setText("lavoro")
        found("Continua")!!.performClick()
        form()[0].setText("Terzo")
        until("detto") { found("Riprendi") != null }
        tap("Riprendi")
        now()
        assertEquals(before to true, list.readText() to (OFF in seen()))
        form()[0].setText("Lavoro 2")
        tap("Continua")
        startsNew("Lavoro 2")
        now()
        tap("Annulla")
        assertEquals(before, list.readText())
        // And on purpose.
        name("Lavoro")
        form()[1].setText("Casa")
        bringBack()
        until("tornato") {
            a = controller.get()
            found("Lavoro è bloccato") != null
        }
        assertEquals(id to listOf("Casa", "Lavoro"), a.vault.id to a.vaults.all.map { it.name })
        enter("altra")
        assertEquals(setOf("lavoro"), names())
    }

    /** It is on the list again, but something is connected and it isn't opened now: that is seen at once. */
    @Test
    fun backButNotNow() {
        add("Lavoro")
        goTo("Principale")
        enter("prova")
        a.connections.markAlive("x")
        for ((n, leave) in listOf({ tap("Annulla") }, { a.goBack() }).withIndex()) {
            takeOff("Lavoro")
            assertEquals(0, edge())
            tap("Impostazioni")
            tap("Apri un altro archivio…")
            form()[0].setText("Lavoro")
            bringBack()
            until("domanda") { "Aprire Lavoro?" in seen() }
            leave()
            now()
            assertTrue("$n ${seen()}", listOf("Aperto adesso", "Lavoro", "Apri").all { it in seen() })
            assertEquals(a.vaultHue to a.vaultHue, edge() to hue(a.vault.color))
            a.goBack()
            now()
        }
        // On the lock screen too, where the names appear only now.
        takeOff("Lavoro")
        lock()
        assertTrue("${seen()}", "Plancia è bloccata" in seen())
        tap("Altri archivi")
        form()[0].setText("Lavoro")
        bringBack()
        until("domanda") { "Aprire Lavoro?" in seen() }
        tap("Annulla")
        assertTrue("${seen()}", "Principale è bloccato" in seen())
        tap("Altri archivi")
        assertTrue("${seen()}", "Lavoro" in seen())
    }

    /** The line on top shows the new colour as soon as it is saved, and not only after the next lock. */
    @Test
    fun anotherColour() {
        add("Lavoro")
        tap("Impostazioni")
        for ((name, c) in listOf("Rosso" to hue("rosso"), "Nessuno" to 0, "Viola" to hue("viola"))) {
            tap("Modifica Lavoro")
            tap(name)
            tap("Salva")
            until("salvato") { "Colore" !in seen() }
            now()
            assertEquals(name, c, edge())
        }
        a.goBack()
        now()
        assertEquals(hue("viola"), edge())
    }

    /**
     * A connection asks something while a vault is being chosen: the choice counts, and the question comes after it.
     */
    @Test
    fun askedMeanwhile() {
        add("Lavoro")
        a.connections.markAlive("x")
        idle()
        screen()
        fun asks() = a.ask(Question("Mi fido?", ok = "Sì") {})
        fun afterwards(asked: String) {
            until("domanda") { asked in seen() }
            assertFalse("${seen()}", "Mi fido?" in seen())
            tap("Annulla")
            assertTrue("${seen()}", "Mi fido?" in seen())
            tap("Sì")
            assertEquals(emptyList<Question>(), waiting)
        }
        tap("Lavoro")
        asks()
        assertTrue(sheetOpen())
        tap("Principale")
        afterwards("Aprire Principale?")
        // The way to the form, and out of it.
        tap("Lavoro")
        asks()
        tap("Apri un altro archivio…")
        form()[0].setText("Terzo")
        tap("Continua")
        afterwards("Aprire Terzo?")
        // Nothing chosen: then it is its turn at once.
        tap("Lavoro")
        asks()
        a.goBack()
        now()
        assertTrue("${seen()}", "Mi fido?" in seen())
    }

    /** With a screen reader nobody gets behind a sheet or a question, and its title is said. */
    @Test
    fun behindTheSheet() {
        add("Lavoro")
        screen()
        fun part(n: String) =
            MainActivity::class.java.getDeclaredField(n).run {
                isAccessible = true
                get(a) as View
            }
        fun behind() = views(part("below")).count { it.isShown && it.isClickable && it.isImportantForAccessibility }
        fun title() =
            views(part("above")).filterIsInstance<ScrollView>().firstOrNull()?.accessibilityPaneTitle?.toString()
        fun covered(t: String) = assertEquals(t to 0, title() to behind())
        fun free() = assertTrue("${title()} ${behind()}", title() == null && behind() > 3)
        free()
        tap("Lavoro")
        covered("Altri archivi")
        a.goBack()
        now()
        free()
        // One sheet after the other, and a question that is answered, taken back, or cut off by the lock.
        tap("Lavoro")
        tap("Apri un altro archivio…")
        covered("Apri un altro archivio")
        tap("Annulla")
        free()
        a.ask(Question("prima", ok = "x") {})
        now()
        covered("prima")
        tap("x")
        free()
        val q = Question("seconda", ok = "x") {}
        a.ask(q)
        now()
        covered("seconda")
        a.withdraw(q)
        now()
        free()
        a.ask(q)
        now()
        lock()
        assertTrue("${behind()}", title() == null && behind() > 1)
    }

    /** The same as `damaged_list`, `which_one_opens` and `names` in src-tauri/src/vaults.rs. */
    @Test
    fun theList() {
        val (x, y) = "0123456789ab" to "ba9876543210"
        fun write(vararg l: JSONObject, last: String = "") =
            list.writeText("${JSONObject().put("vaults", JSONArray(l.toList())).put("last", last).put("altro", 2)}")
        fun e(id: String, name: String) = JSONObject().put("id", id).put("name", name)
        fun vaults() = Vaults(app, Preferences(app))
        for (id in listOf(x, y)) File(files, "archivi/$id").run {
            mkdirs()
            resolve("archivio.plancia").writeText("x")
        }
        File(files, "archivi/altro").mkdirs()
        // Damaged: the folders say which ones there are. The next change writes it again.
        for (broken in listOf("", "{", "[]", "\u0000\u0000")) {
            list.writeText(broken)
            assertEquals(broken, listOf("", x, y), vaults().all.map { it.id })
        }
        assertEquals(listOf("Principale", "Archivio 2", "Archivio 3"), vaults().all.map { it.name })
        vaults().run { opened(all[1]) }
        assertEquals(x, vaults().chosen(null).id)
        // Ids made by hand don't become paths.
        write(e("../../x", "a"), e("..", "b"), e(x.uppercase(), "c"), e(x, "d").put("nuovo", 1), e(x, "e"), last = x)
        assertEquals(listOf("", x), vaults().all.map { it.id })
        assertNull(vaults().again("{\"id\":\"../../x\",\"name\":\"a\"}"))
        // Whatever is asked for, it opens one that is there; what a later version wrote stays.
        for (id in listOf(null, "../..", "0123456789AB", y)) assertEquals("$id", x, vaults().chosen(id).id)
        assertEquals("", vaults().chosen("").id)
        vaults().run { opened(all[0]) }
        JSONObject(list.readText()).let {
            assertEquals(2, it.getInt("altro"))
            assertEquals(1, it.getJSONArray("vaults").getJSONObject(1).getInt("nuovo"))
        }
        write(e("", "Casa"), e(x, "Lavoro"), last = x)
        File(files, "archivi/$x/archivio.plancia").delete()
        assertEquals("", vaults().chosen(null).id)
        // Names.
        val v = vaults()
        for (bad in listOf("", "  ", "x".repeat(41), "a\u0007b", "LAVORO")) {
            assertThrows(bad, Exception::class.java) { v.add(bad, "") }
        }
        assertEquals("Casa mia", v.add("  Casa   mia ", "").name)
        assertEquals("🗂".repeat(40), v.add("🗂".repeat(40), "").name)
        v.edit(v.all[1], "LAVORO", "blu")
        assertEquals(listOf("LAVORO", "blu"), vaults().all[1].run { listOf(name, color) })
        // Without a file there is nothing to keep.
        v.remove(v.all[1], v.all[0])
        assertFalse(File(files, "archivi/$x").exists())
        assertEquals(listOf(""), vaults().all.map { it.id })
        assertTrue(File(files, "archivio.plancia").exists())
    }

    // ---------- the fingerprint ----------
    @Test
    @Suppress("DEPRECATION")
    fun fingerprints() {
        val bio = app.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bio).run {
            setAuthenticatorType(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
            setCanAuthenticate(true)
        }
        add("Lavoro")
        val id = a.vault.id
        val (one, two) = File(files, "impronta.json") to File(files, "archivi/$id/impronta.json")
        fun on(f: File, of: File) =
            f.writeText(
                "${JSONObject().put("kdf", Motore.kdf(of.readText()).kdfId).put("at", System.currentTimeMillis())}"
            )
        on(one, File(files, "archivio.plancia"))
        a.archive.checkFingerprint()
        assertEquals("spento", a.archive.fingerprint)
        on(two, File(files, "archivi/$id/archivio.plancia"))
        a.archive.checkFingerprint()
        assertEquals("acceso", a.archive.fingerprint)
        // Each its key in the chip. Without Android's window the switch fails, after making the key.
        for (x in a.vaults.all) {
            val f = Finger(a, File(app.cacheDir, "x.json"), x.alias) { null }
            f.on(ByteArray(32), "x") { _, _ -> }
            TestKeys.keys.putIfAbsent(x.alias, SecretKeySpec(ByteArray(32), "AES"))
        }
        assertEquals(setOf("impronta", "impronta-$id"), TestKeys.keys.keys.toSet())
        a.archive.disableFingerprint()
        assertFalse(two.exists())
        assertTrue(one.exists())
        assertEquals(setOf("impronta"), TestKeys.keys.keys.toSet())
        // The other one still has its own.
        lock()
        a.goTo(a.vaults.all[0])
        now()
        assertEquals("" to "acceso", a.vault.id to a.archive.fingerprint)
        a.archive.disableFingerprint()
        assertFalse(one.exists())
        assertTrue(TestKeys.keys.isEmpty())
    }

    /** From one vault to the other with a finger: two touches and that one. The window says which one it opens. */
    @Test
    @Config(shadows = [TestPrompt::class])
    @Suppress("DEPRECATION")
    fun fromOneToTheOther() {
        TestPrompt.shown.clear()
        val bio = app.getSystemService(BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bio).run {
            setAuthenticatorType(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            setCanAuthenticate(true)
        }
        /** The one window there is, and nothing else. */
        fun asked(vault: String?, title: String = "Sblocca Plancia"): TestPrompt.Shown {
            until("impronta di $vault") {
                a = controller.get()
                TestPrompt.shown.isNotEmpty()
            }
            assertEquals(listOf(title to vault), TestPrompt.shown.map { it.title to it.subtitle })
            return TestPrompt.shown.removeAt(0)
        }
        fun opened() = until("aperto") { a.archive.state == Archive.State.UNLOCKED && found("Impostazioni") != null }
        fun on(pw: String, says: String) {
            a.onArchive({ a.archive.enableFingerprint(pw.toByteArray()) }, { throw AssertionError(it) }) {}
            asked(says, "Conferma con l'impronta").touch()
            until("acceso") { a.archive.fingerprint == "acceso" }
            now()
        }
        on("prova", "Da adesso Plancia si sblocca così.")
        add("Lavoro")
        on("altra", "Lavoro: Da adesso Plancia si sblocca così.")
        for ((from, to, id) in
            listOf(Triple("Lavoro", "Principale", "casa"), Triple("Principale", "Lavoro", "lavoro"))) {
            screen()
            tap(from)
            // Who wants another one isn't asked for the finger of this one.
            assertEquals(0, TestPrompt.shown.size)
            press(to)
            asked(to).touch()
            opened()
            assertEquals(setOf(id), names())
        }
        // Touched by mistake: back, and no finger is needed.
        screen()
        tap("Lavoro")
        a.goBack()
        now()
        assertEquals(Archive.State.UNLOCKED to 0, a.archive.state to TestPrompt.shown.size)
        // Locked on purpose it doesn't ask, and the one opened last asks at the start. Cancelled, it doesn't insist.
        lock()
        assertEquals(0, TestPrompt.shown.size)
        restart { asked("Lavoro").cancel() }
        now()
        controller.windowFocusChanged(false).windowFocusChanged(true)
        now()
        assertEquals(0, TestPrompt.shown.size)
        assertEquals("Lavoro" to Archive.State.LOCKED, a.vault.name to a.archive.state)
    }

    /** Android shows a window before it is in front: the fingerprint is asked for as soon as it is. */
    @Test
    @Config(shadows = [TestPrompt::class])
    @Suppress("DEPRECATION")
    fun askedForInFront() {
        TestPrompt.shown.clear()
        val bio = app.getSystemService(BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bio).run {
            setAuthenticatorType(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            setCanAuthenticate(true)
        }
        a.onArchive({ a.archive.enableFingerprint("prova".toByteArray()) }, { throw AssertionError(it) }) {}
        until("impronta") { TestPrompt.shown.isNotEmpty() }
        TestPrompt.shown.removeAt(0).touch()
        until("acceso") { a.archive.fingerprint == "acceso" }
        now()
        a.finish()
        idle()
        controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        a = controller.get()
        now()
        assertEquals(false to 0, a.hasWindowFocus() to TestPrompt.shown.size)
        controller.visible().windowFocusChanged(true)
        until("impronta") { TestPrompt.shown.isNotEmpty() }
        // With one vault its name isn't there.
        assertEquals(listOf(null), TestPrompt.shown.map { it.subtitle })
        TestPrompt.shown.removeAt(0).touch()
        until("aperto") { a.archive.state == Archive.State.UNLOCKED && found("Impostazioni") != null }
        now()
        // Straight from the open vault to another one. Android takes a moment to make the other window: until then
        // this one is locked, but it isn't for it to ask.
        MainActivity::class.java.getDeclaredField("next").run {
            isAccessible = true
            set(a, a.vault)
        }
        a.archive.close()
        repeat(50) {
            idle()
            Thread.sleep(5)
        }
        assertEquals(Archive.State.LOCKED to 0, a.archive.state to TestPrompt.shown.size)
    }

    // ---------- what is connected ----------
    /** Accepts, and never answers: whoever connects here stays in the middle of the handshake. */
    private inner class Silent : Closeable {
        val door = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val open: MutableSet<Socket> = Collections.synchronizedSet(HashSet())
        @Volatile var came = 0

        init {
            Thread {
                while (!door.isClosed) {
                    val s = runCatching { door.accept() }.getOrNull() ?: break
                    open += s
                    came++
                    Thread {
                        runCatching { while (s.inputStream.read() >= 0) {} }
                        open -= s
                    }
                        .start()
                }
            }
                .start()
        }

        override fun close() {
            door.close()
            open.toList().forEach { it.close() }
        }
    }

    /** A VPN engine that reads its lines, and then does this. The folder it was given ends up in `seen`. */
    private fun engine(seen: File, then: String = "echo 'porta 9'; exec sleep 60") =
        File(app.cacheDir, "motore-${seen.name}").apply {
            val read = "while read -r l && [ -n \"\$l\" ]; do case \"\$l\" in dir=*) echo \"\$l\" >> $seen;; esac; done"
            writeText("#!/bin/sh\n$read\necho \$\$ >> $seen.pid\n$then\n")
            setExecutable(true)
        }

    private fun alive(f: File) =
        File("$f.pid").let { if (it.exists()) it.readLines() else emptyList() }.filter { File("/proc/$it").exists() }

    private fun vpn(id: String) =
        JSONObject()
            .put("id", id)
            .put("type", "vpn")
            .put("name", "Ufficio")
            .put("kind", "headscale")
            .put("server", "vpn.example.com")
            .put("config", "ab".repeat(32))
            .put("updatedAt", 1)

    private fun keepsAlive(): List<String> {
        val s = Shadows.shadowOf(app)
        return generateSequence { s.nextStartedService }.map { "${it.getIntExtra("n", -1)}" }.toList()
    }

    @Test
    fun whatIsConnectedEnds() {
        assumeTrue("serve sshd", all.has("ssh"))
        add("Lavoro")
        goTo("Principale")
        enter("prova")
        val silent = Silent()
        val seen = File(app.cacheDir, "vpn")
        silent.use {
            put(
                session("muto", "ssh", "port" to silent.door.localPort),
                session("dietro", "ssh", "port" to silent.door.localPort, "jumpId" to "casa"),
                session("file", "sftp", "port" to silent.door.localPort),
                session("ftp", "ftp", "port" to silent.door.localPort, "password" to "x"),
                session("telnet", "telnet", "port" to silent.door.localPort),
                session("desktop", "rdp", "port" to silent.door.localPort, "password" to "x"),
                session("vnc", "vnc", "port" to silent.door.localPort),
                session("chiede", "ssh", "user" to "", "port" to silent.door.localPort),
                session("vpn", "ssh", "vpnId" to "w"),
                vpn("w"),
            )
            Vpn.mesh = engine(seen).path
            // A real terminal, and one of each in the middle of connecting.
            fun open(id: String) = a.open(a.archive.item(id)!!).also { screen() }
            open("casa")
            until("fiducia") { waiting.isNotEmpty() }
            screen()
            tap("Mi fido")
            until("collegato") { a.openSessions.single().state == LinkState.OPEN }
            for (x in listOf("muto", "dietro", "file", "ftp", "telnet", "desktop", "vnc")) {
                a.goBack()
                idle()
                val n = silent.came
                open(x)
                until("$x in mezzo") { silent.came > n }
            }
            val brief = CompletableFuture<String>()
            val x = a.archive.item("muto")!!
            val old = a
            Thread { brief.complete(runCatching { old.connections.runRemote(x, "true", 5).out }.toString()) }.start()
            until("comando in mezzo") { silent.came == 8 }
            val t = Ssh(Prompts(a.connections, a.archive.item("vpn")!!, path("vpn")), path("vpn").vpn)
            val overVpn = CompletableFuture.supplyAsync { runCatching { t.join(path("vpn").hops) }.toString() }
            until("VPN accesa") { alive(seen).isNotEmpty() }
            assertEquals(listOf("dir=${app.noBackupFilesDir}/headscale-w"), seen.readLines())
            open("chiede")
            until("domanda") { waiting.size == 1 }
            assertEquals(8, silent.open.size)
            keepsAlive()
            // Asks first. "No" changes nothing.
            lock()
            assertTrue("${seen()}", "Principale è bloccato" in seen())
            capture("archivi-sessioni-bloccato")
            tap("Altri archivi")
            tap("Lavoro")
            val question = "Aprire Lavoro?"
            assertTrue("${seen()}", question in seen())
            capture("archivi-chiudere")
            // It stays there while the screen below is drawn again.
            a.refresh()
            idle()
            assertTrue("${seen()}", question in seen())
            tap("Annulla")
            assertSame(old, controller.get())
            assertEquals(8 to 9, silent.open.size to a.openSessions.size)
            assertEquals(LinkState.OPEN, a.openSessions.first().state)
            assertTrue(alive(seen).isNotEmpty())
            val accepted = (a.openSessions.first() as TermTab).ssh!!
            tap("Altri archivi")
            tap("Lavoro")
            tap("Chiudi e apri")
            assertNotSame(old, a)
            assertTrue(old.isDestroyed)
            until("tutto chiuso") { silent.open.isEmpty() && !accepted.alive() && alive(seen).isEmpty() }
            assertEquals("Lavoro" to 0, a.vault.name to a.openSessions.size)
            assertTrue(brief.get(10, TimeUnit.SECONDS), "Failure" in brief.get())
            assertTrue(overVpn.get(10, TimeUnit.SECONDS), "Failure" in overVpn.get())
            assertEquals("0", Shadows.shadowOf(app).nextStoppedService?.getIntExtra("n", -1).toString())
            // Nobody connects again by himself.
            val n = silent.came
            enter("altra")
            Thread.sleep(500)
            now()
            assertEquals(n to emptyList<Question>(), silent.came to waiting)
            assertEquals(setOf("lavoro"), names())
            assertTrue("${seen()}", "Aperte" !in seen() && "Lavoro" in seen())
        }
    }

    private fun path(id: String) = ServerPath.to(a.archive, a.archive.item(id)!!)

    /** Each vault its own identity at Headscale; a VPN that was still starting doesn't stay on. */
    @Test
    fun vpnOfEachVault() {
        add("Lavoro")
        val id = a.vault.id
        put(session("vpn", "ssh", "vpnId" to "w"), vpn("w"))
        val seen = File(app.cacheDir, "vpn")
        Vpn.mesh = engine(seen, "sleep 1; echo 'porta 9'; exec sleep 60").path
        val p = path("vpn").vpn!!
        val starting = CompletableFuture.supplyAsync { runCatching { Vpn.acquire(p, null) }.toString() }
        until("parte") { seen.exists() }
        assertEquals(listOf("dir=${app.noBackupFilesDir}/archivi/$id/headscale-w"), seen.readLines())
        assertTrue(a.connections.busy)
        lock()
        a.goTo(a.vaults.all[0])
        now()
        until("finita") { starting.isDone }
        assertTrue(starting.get(), "Failure" in starting.get())
        Thread.sleep(1200)
        assertEquals(emptyList<String>(), alive(seen))
        assertFalse(Vpn.up(p))
        assertFalse(a.connections.busy)
        // And one that only now gets its turn doesn't start any more, neither here nor in the folder of this vault.
        val late = runCatching { Vpn.acquire(p, null) }.exceptionOrNull()
        assertEquals("Annullato", late?.message)
        assertEquals(1, seen.readLines().size)
        Vpn.mesh = engine(seen).path
        enter("prova")
        put(session("vpn", "ssh", "vpnId" to "w"), vpn("w"))
        Vpn.acquire(path("vpn").vpn!!, null).release()
        assertEquals("dir=${app.noBackupFilesDir}/headscale-w", seen.readLines().last())
    }

    /** It was about to start its engine when the vault changed: nobody would ever turn it off. */
    @Test
    fun vpnStartedTooLate() {
        put(session("vpn", "ssh", "vpnId" to "w"), vpn("w"))
        add("Lavoro")
        goTo("Principale")
        enter("prova")
        val seen = File(app.cacheDir, "vpn")
        // One that waits to be approved, and says nothing meanwhile.
        Vpn.mesh = engine(seen, "exec sleep 60").path
        val (asked, go) = CountDownLatch(1) to CountDownLatch(1)
        Vpn.network = Callable {
            asked.countDown()
            go.await()
            ""
        }
        val p = path("vpn").vpn!!
        val starting = CompletableFuture.supplyAsync { runCatching { Vpn.acquire(p, null) }.toString() }
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        lock()
        a.goTo(a.vaults.all[1])
        now()
        Vpn.mesh = File(app.cacheDir, "motore-vpn").path
        go.countDown()
        until("annullata", 10) { starting.isDone }
        assertTrue(starting.get(), "Annullato" in starting.get())
        until("spenta") { alive(seen).isEmpty() }
    }

    // ---------- what is still under way ----------
    @Test
    fun whatComesLate() {
        add("Lavoro")
        goTo("Principale")
        enter("prova")
        put(
            JSONObject()
                .put("id", "ca")
                .put("type", "key")
                .put("name", "fisso")
                .put("stepCa", JSONObject().put("url", "https://ca.example.com"))
        )
        val old = a
        val s = old.archive.item("casa")!!
        // A key of the step-ca opened in this vault, a page open, a question, a job waiting for the drive.
        val ca = old.archive.item("ca")!!
        val got =
            StepCa::class.java.getDeclaredField("got").run {
                isAccessible = true
                get(old.connections.stepCa) as Map<*, *>
            }
        old.connections.stepCa.ready(ca, "x")
        assertEquals(1, got.size)
        a.go(SettingsPage(a))
        now()
        val answer = CompletableFuture.supplyAsync { old.connections.confirmIdentity(s, null, "SHA256:tardi") }
        until("domanda") { waiting.size == 1 }
        TestDrive.file("casa").writeText(Motore.seal(listOf(session("casa"), session("dal-pc"), key), secret(old)))
        TestDrive.writes.clear()
        TestDrive.gate = CountDownLatch(1)
        val outcomes = Collections.synchronizedList(ArrayList<String?>())
        old.syncNow(true)
        old.archive.put(session("non-salvata")) { outcomes += it ?: "salvata" }
        old.onArchive({ old.archive.unlock("prova".toByteArray()) }, { outcomes += it.message }) {
            outcomes += "aperto"
        }
        idle()
        old.archive.lock(true)
        idle()
        screen()
        found("Altri archivi")!!.performClick()
        idle()
        found("Lavoro")!!
            .let { x -> generateSequence(x) { it.parent as? View }.first { it.hasOnClickListeners() } }
            .performClick()
        idle()
        a = controller.get()
        assertNotSame(old, a)
        // The new one doesn't wait for the drive of the old one.
        until("pronto") { a.archive.state == Archive.State.LOCKED && "Lavoro è bloccato" in seen() }
        val (mine, theirs) = File(a.vault.dir, "archivio.plancia") to File(files, "archivio.plancia")
        val before = mine.readText() to theirs.readText()
        TestDrive.gate!!.countDown()
        quiet(old)
        assertFalse(answer.get(10, TimeUnit.SECONDS))
        // What was changed is saved, whatever the drive was doing.
        assertEquals(listOf("salvata"), outcomes.toList())
        assertEquals(Archive.State.LOCKED, old.archive.state)
        assertEquals(0, got.size)
        // What calls the old window now reaches neither vault and no screen.
        old.connections.remember(s, "SHA256:tardi")
        old.connections.passwordAllowed(s, "chiaro")
        old.archive.put(session("tardi")) { outcomes += it }
        old.runOnUiThread { old.tell("dal vecchio archivio") }
        assertNull(
            CompletableFuture.supplyAsync {
                    old.connections.waitForAnswer { Question("tardi", ok = "x", outcome = it) }
                }
                .get(5, TimeUnit.SECONDS)
        )
        assertThrows(Exception::class.java) { old.vaults.save(old.vault, "x") }
        assertThrows(Exception::class.java) { old.disk.picked(TestDrive.uri("ufficio", "tre")) }
        assertThrows(Exception::class.java) { old.connections.runRemote(s, "true", 5) }
        now()
        assertEquals(before, mine.readText() to theirs.readText())
        assertEquals(emptyList<String>(), TestDrive.writes.toList())
        assertEquals(emptyList<Question>(), waiting)
        assertFalse("${seen()}", "dal vecchio archivio" in seen() || "tardi" in seen())
        assertEquals(setOf(TestDrive.uri("casa"), TestDrive.uri("ufficio")).map { "$it" }.toSet(), held())
        enter("altra")
        assertEquals(setOf("lavoro"), names())
        assertEquals(0, a.archive.allOf("hostkey").size + a.archive.allOf("sicurezza").size)
        // Only the list: the settings that were open belonged to the other one.
        assertTrue(a.top is ServerList)
        a.goBack()
        assertTrue(a.top is ServerList)
        // A connection of the old window that ends now doesn't count for this one.
        keepsAlive()
        a.connections.markAlive("x")
        idle()
        assertEquals(listOf("1"), keepsAlive())
        while (Shadows.shadowOf(app).nextStoppedService != null) {}
        old.connections.markAlive("y")
        old.connections.markDead("y")
        idle()
        assertNull(Shadows.shadowOf(app).nextStoppedService)
        a.connections.markDead("x")
        goTo("Principale")
        enter("prova")
        assertEquals(setOf("casa", "dal-pc", "non-salvata"), names())
    }

    /** Changed on its page while the drive doesn't answer, then locked and on to the other vault. */
    @Test
    fun changedAndLocked() {
        add("Lavoro")
        goTo("Principale")
        enter("prova")
        fun rename(id: String, name: String) {
            a.go(EditPage(a, a.archive.item(id)!!))
            idle()
            val f = fields().first { "${it.text}" == a.archive.item(id)!!.name }
            f.setText(name)
            found("Salva")!!.performClick()
        }
        TestDrive.gate = CountDownLatch(1)
        a.syncNow(false)
        rename("casa", "Casa nuova")
        // The page doesn't wait for the drive.
        until("salvata", 10) { a.top is ServerList }
        assertEquals("Casa nuova", a.archive.item("casa")!!.name)
        rename("casa", "Casa bella")
        a.archive.lock(true)
        idle()
        val old = a
        a.goTo(a.vaults.all.last())
        idle()
        a = controller.get()
        assertNotSame(old, a)
        TestDrive.gate!!.countDown()
        quiet(old)
        enter("altra")
        assertEquals(setOf("lavoro"), names())
        goTo("Principale")
        enter("prova")
        assertEquals("Casa bella", a.archive.item("casa")!!.name)
        // The phone can't save. On its page, and when that has already gone.
        val stuck = File(files, "archivio.tmp").apply { mkdir() }
        rename("casa", "persa")
        until("sulla pagina") { a.top is EditPage && seen().any { "archivio.tmp" in it } }
        a.goBack()
        now()
        assertEquals("Casa bella", a.archive.item("casa")!!.name)
        assertFalse("${seen()}", seen().any { "archivio.tmp" in it })
        rename("casa", "persa")
        a.archive.lock(true)
        until("sul blocco") { "Principale è bloccato" in seen() && seen().any { "archivio.tmp" in it } }
        stuck.delete()
        enter("prova")
        assertEquals("Casa bella", a.archive.item("casa")!!.name)
    }

    /** The phone is full while a connection learns something about its server: that is said too. */
    @Test
    fun learnedAndNotSaved() {
        val s = a.archive.item("casa")!!
        remember("casa", "SHA256:prima")
        val stuck = File(files, "archivio.tmp").apply { mkdir() }
        val crashed = Collections.synchronizedList(ArrayList<Throwable>())
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashed += e }
        fun says() = seen().any { stuck.name in it }
        try {
            for ((what, learn) in
                listOf<Pair<String, () -> Unit>>(
                    "remember" to { a.connections.remember(s, "SHA256:dopo") },
                    "only" to { a.connections.only(s, "SHA256:dopo") },
                    "passwordAllowed" to { a.connections.passwordAllowed(s, "chiaro") },
                )) {
                val go = CountDownLatch(1)
                jobs(a).forEach { it.execute { go.await() } }
                learn()
                // Android notices who touches a screen only if it has been drawn.
                idle()
                screen()
                go.countDown()
                jobs(a).forEach { it.submit {}.get() }
                assertFalse("$what: not by the one who saves", says())
                idle()
                assertTrue("$what: ${seen()} $crashed", says() && crashed.isEmpty())
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
                assertFalse(says())
            }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(usual)
        }
        assertEquals("SHA256:prima" to null, saved("casa") to level("casa"))
        stuck.delete()
        a.connections.remember(s, "SHA256:dopo")
        settle()
        assertEquals("SHA256:dopo", saved("casa"))
    }

    /** The language of the phone changes: the window is made again, and what was changed a moment before is there. */
    @Test
    fun changedAndMadeAgain() {
        TestDrive.gate = CountDownLatch(1)
        a.syncNow(false)
        val old = a
        a.archive.put(session("nuova")) {}
        controller.recreate()
        a = controller.get()
        assertEquals(Archive.State.LOCKED, old.archive.state)
        val was = File(files, "archivio.plancia").readText()
        TestDrive.gate!!.countDown()
        quiet(old)
        assertEquals(was, File(files, "archivio.plancia").readText())
        enter("prova")
        assertEquals(setOf("casa", "nuova"), names())
    }

    private fun secret(x: MainActivity) =
        Archive::class.java.getDeclaredField("key").run {
            isAccessible = true
            get(x.archive) as VaultKey
        }

    // ---------- how it looks ----------
    /** The way of somebody who gets a second vault, and then works with them. */
    private fun pictures(name: String) {
        var n = 0
        fun picture(what: String, whole: Boolean = true) {
            capture("$name-%02d-$what".format(++n))
            if (!whole) return
            fits()
            // And if the phone is turned now.
            turned()
            fits()
            screen()
        }
        put(
            session("dc-01", "rdp", "folder" to "Beispiel AG", "host" to "10.0.0.5", "user" to "admin"),
            session("web-01", "ssh", "folder" to "Beispiel AG", "host" to "10.0.0.6", "user" to "root"),
            session("db-01", "ssh", "folder" to "Muster GmbH", "host" to "10.0.1.7", "user" to "root"),
        )
        picture("einer-liste", false)
        lock()
        picture("einer-gesperrt")
        tap(T.r("Altri archivi"))
        picture("zweiter-leer", false)
        form()[0].setText("Privat")
        form()[1].setText("Arbeit")
        picture("zweiter")
        front().scrollTo(0, 100000)
        picture("zweiter-unten")
        tap(T.r("Continua"))
        until("pagina") {
            a = controller.get()
            a.vault.name == "Privat" && a.archive.state == Archive.State.NEW && fields().isNotEmpty()
        }
        now()
        picture("zweiter-datei")
        adopt(TestDrive.uri("casa"), "prova")
        picture("zweiter-falsche-datei")
        adopt(TestDrive.uri("ufficio"), "altra")
        until("aperto") { a.archive.state == Archive.State.UNLOCKED && found(T.r("Impostazioni")) != null }
        picture("privat-liste", false)
        a.editVault(a.vault) {}
        now()
        front().scrollTo(0, 100000)
        picture("bearbeiten-offener")
        a.goBack()
        now()
        tap("Privat")
        picture("auswahl-zu-zweit")
        tap("Arbeit")
        picture("arbeit-gesperrt")
        fields().last().setText("prova")
        tap(T.r("Sblocca"))
        until("aperto") { a.archive.state == Archive.State.UNLOCKED && found(T.r("Impostazioni")) != null }
        picture("arbeit-liste", false)
        // Many of them, one with a long name and no colour.
        for (x in listOf("Verein" to "viola", "Ein ziemlich langer Name für einen Tresor" to "")) {
            val id = "%012x".format(x.first.hashCode() and 0xffffff)
            File(files, "archivi/$id").mkdirs()
            File(files, "archivi/$id/archivio.plancia").writeText("x")
            val b = JSONObject(list.readText())
            b.getJSONArray("vaults").put(JSONObject().put("id", id).put("name", x.first).put("color", x.second))
            list.writeText("$b")
        }
        a.vaults.edit(a.vaults.all[0], "Arbeit", "blu")
        a.go(SettingsPage(a))
        now()
        picture("einstellungen")
        views().filterIsInstance<ScrollView>().last().run {
            val title = views(this).first { (it as? TextView)?.text == T.r("Archivi") && it.isShown }
            scrollTo(0, title.top - 40)
        }
        picture("einstellungen-tresore")
        a.editVault(a.vaults.all[0]) {}
        now()
        picture("bearbeiten")
        a.goBack()
        a.editVault(a.vaults.all[2]) {}
        now()
        picture("bearbeiten-anderer")
        tap(T.r("Togli dall'elenco"))
        picture("entfernen", false)
        a.goBack()
        a.goBack()
        now()
        // Something is connected.
        a.connections.markAlive("x")
        idle()
        screen()
        tap("Arbeit")
        picture("auswahl")
        tap("Privat")
        picture("rueckfrage", false)
        tap(T.r("Chiudi e apri"))
        tap(T.r("Altri archivi"))
        tap(T.r("Apri un altro archivio") + "…")
        picture("dritter")
        a.vaults.remove(a.vaults.all[2], a.vault)
        // With the key of the keyboard, and the form as it was: what is refused has to be seen.
        for ((typed, says) in listOf("arbeit" to T.r("C'è già un archivio che si chiama così"), "Verein" to T.r(OFF))) {
            front().scrollTo(0, 0)
            form()[0].setText(typed)
            form()[0].onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
            until("detto") { says in seen() }
            now()
            val x = found(says)!!
            val r = android.graphics.Rect()
            assertTrue(
                says,
                x.getGlobalVisibleRect(r) && r.height() == x.height && r.bottom <= a.window.decorView.height,
            )
        }
        front().scrollTo(0, 100000)
        picture("zurueckholen")
        a.goBack()
        a.goTo(a.vaults.all.last())
        now()
        picture("langer-name")
    }

    /** As when the phone is turned: the same window, and nothing is made again. */
    private fun turned() {
        val m = a.resources.displayMetrics
        val e = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        a.window.decorView.measure(e(m.heightPixels), e(m.widthPixels))
        a.window.decorView.layout(0, 0, m.heightPixels, m.widthPixels)
    }

    /** On the sheet or page in front no button loses letters, and no touchable thing lies on another or sticks out. */
    private fun fits() {
        val front = views().filterIsInstance<ScrollView>().last()
        val inside = views(front).filter { it.isShown && it.hasOnClickListeners() && it !is FrameLayout }.toList()
        assertTrue(inside.size > 1)
        for (x in inside) if (x is TextView && x !is EditText)
            for (n in 0 until x.layout.lineCount) assertEquals("${x.text}", 0, x.layout.getEllipsisCount(n))
        for (x in inside) {
            val left = IntArray(2).also(x::getLocationInWindow)[0]
            assertTrue("$x", left >= 0 && left + x.width <= a.window.decorView.width && x.width >= x.minimumWidth)
            if (x is ImageView) assertEquals("$x", x.layoutParams.width, x.width)
        }
        // Scrolled out of sight it has no place on the screen.
        fun box(x: View) = android.graphics.Rect().also { if (!x.getGlobalVisibleRect(it)) it.setEmpty() }
        for (x in inside) for (y in inside) if (x !== y)
            assertFalse("$x $y", !box(x).isEmpty && !box(y).isEmpty && android.graphics.Rect.intersects(box(x), box(y)))
    }

    @Test @Config(qualifiers = "de-w393dp-h851dp-xhdpi") fun inGerman() = pictures("de")

    /** A small screen with large letters. */
    @Test @Config(qualifiers = "de-w320dp-h568dp-xhdpi", fontScale = 1.5f) fun withLargeLetters() = pictures("gross")

    @Test @Config(qualifiers = "de-w851dp-h393dp-land-xhdpi") fun onItsSide() = pictures("quer")

    private companion object {
        const val STAYS =
            "Il primo archivio resta sempre nell'elenco: lo usano anche le versioni precedenti di Plancia."
        const val LATER = "Per toglierlo dall'elenco apri prima un altro archivio."
        const val OFF =
            "Un archivio con questo nome è stato tolto dall'elenco. Puoi riprenderlo con la password che aveva, poi ricolleghi il suo file. Per un altro archivio scegli un altro nome."
    }
}
