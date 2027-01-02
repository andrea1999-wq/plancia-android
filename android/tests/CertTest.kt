package it.plancia.app

import android.graphics.*
import android.os.Looper
import android.view.*
import java.io.File
import java.net.*
import java.util.concurrent.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/** Certificates of users and servers: the real way to a server, with the real engine, against the sshd of certs.mjs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-w393dp-h851dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CertTest {
    private val c = JSONObject(File(System.getenv("PLANCIA_SERVER")!!).readText()).optJSONObject("certs")
    private val me
        get() = c!!.getString("me")

    private lateinit var a: MainActivity
    private lateinit var controller: org.robolectric.android.controller.ActivityController<MainActivity>

    private fun port(name: String) = c!!.getJSONObject("ports").getInt(name)

    private fun text(group: String, name: String) = c!!.getJSONObject(group).getString(name)

    private fun log(server: String) = File(c!!.getString("dir"), "$server.log").readText()

    private fun print(key: String) =
        Ssh.fingerprint(java.util.Base64.getDecoder().decode(text("pub", "$key.pub").split(' ')[1]))

    // ---------- the vault ----------
    private fun put(vararg l: JSONObject) {
        for (x in l) a.archive.put(x) { e -> if (e != null) throw AssertionError(e) }
        settle()
    }

    private fun drop(id: String) {
        a.archive.remove(id) { e -> if (e != null) throw AssertionError(e) }
        settle()
    }

    private fun s(id: String, server: String, vararg more: Pair<String, Any>) =
        JSONObject(
                mapOf(
                    "id" to id,
                    "type" to "session",
                    "name" to id,
                    "kind" to "ssh",
                    "host" to "127.0.0.1",
                    "port" to port(server),
                    "folder" to "Casa",
                    "user" to me,
                    "auth" to "key",
                    "keyId" to "k",
                )
            )
            .apply { more.forEach { (k, v) -> put(k, v) } }

    private fun key(name: String = "ed", certificate: String? = null, vararg more: Pair<String, Any>) =
        JSONObject()
            .put("id", "k")
            .put("type", "key")
            .put("name", "Chiave")
            .put("privateKey", text("keys", name))
            .putOpt("certificate", certificate?.let { text("certs", "u-$it-cert.pub") })
            .apply { more.forEach { (k, v) -> put(k, v) } }

    private fun ca(hosts: String = "127.0.0.*", folder: String = "", id: String = "ca") =
        JSONObject()
            .put("id", id)
            .put("type", "hostca")
            .put("name", "La mia CA")
            .put("publicKey", text("pub", "ca.pub"))
            .put("hosts", hosts)
            .put("folder", folder)

    private fun level(id: String) = Identity.protection(a.archive, a.archive.item(id)!!)

    private fun saved(id: String) = a.archive.item(Identity.keyOf(a.archive.item(id)!!))?.s("fingerprint")

    private fun remember(id: String, fingerprint: String) =
        put(
            JSONObject()
                .put("id", Identity.keyOf(a.archive.item(id)!!))
                .put("type", "hostkey")
                .put("fingerprint", fingerprint)
        )

    private fun settle() {
        repeat(3) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            CompletableFuture<Unit>()
                .also { f -> a.onArchive({}) { f.complete(Unit) } }
                .let { f -> while (!f.isDone) Shadows.shadowOf(Looper.getMainLooper()).idle() }
        }
    }

    @Before
    fun open() {
        assumeTrue("serve sshd", c != null)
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

    private fun unlock() {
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
    private val waiting
        get() =
            MainActivity::class.java.getDeclaredField("questions").run {
                isAccessible = true
                @Suppress("UNCHECKED_CAST") (get(a) as List<Question>).toList()
            }

    private class Result(val out: String, val asked: List<Question>) {
        val titles
            get() = asked.map { it.title }

        override fun toString() = "$out ${asked.map { "${it.title} [${it.danger}] ${it.text}" }}"
    }

    /** Signs in and runs a command. `answer`: null = cancel. Afterwards the answers are in the vault. */
    private fun connect(id: String, answer: (Question) -> List<String>? = { listOf() }): Result {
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

    private fun fails(id: String, vararg words: String, answer: (Question) -> List<String>? = { listOf() }): Result {
        val r = connect(id, answer)
        for (w in words) assertTrue("\"$w\" in $r", w in r.out)
        return r
    }

    private fun quiet(id: String) = connect(id).let { assertEquals("$it", "x42" to 0, it.out to it.asked.size) }

    /** Exactly one question, red or not, with these words. */
    private fun asks(id: String, danger: Boolean, vararg words: String): Result {
        val r = connect(id)
        assertEquals("$r", listOf("x42", "1", "$danger"), listOf(r.out, "${r.asked.size}", "${r.asked[0].danger}"))
        for (w in words) assertTrue("\"$w\" in $r", w in r.asked[0].title + "\n" + r.asked[0].text)
        return r
    }

    private fun lines(server: String, words: String) = log(server).lines().count { Regex(words) in it }

    // ---------- the user's certificate ----------
    @Test
    fun userCertificates() {
        put(s("s", "soloCert"), ca())
        for (k in listOf("ed", "ec", "rsa")) {
            put(key(k, k))
            val before = lines("soloCert", "Accepted publickey .* ID u-$k ")
            quiet("s")
            assertEquals(k, before + 1, lines("soloCert", "Accepted publickey .* ID u-$k "))
        }
        // With a passphrase: saved, typed, wrong.
        put(key("frase", "frase", "passphrase" to "segreta"))
        quiet("s")
        put(key("frase", "frase"))
        val r = connect("s") { listOf("segreta") }
        assertEquals("$r", "x42" to listOf("Passphrase della chiave per s"), r.out to r.titles)
        val before = lines("soloCert", "Connection from")
        fails("s", "Incorrect passphrase") { listOf("sbagliata") }
        assertEquals(before, lines("soloCert", "Connection from"))
        // Without the certificate this server is closed.
        put(key("ed"))
        fails("s", "Accesso rifiutato da", "controlla utente, password o chiave")
        // Refused, expired, of another key: the plain key is tried, and if nothing helps it says why.
        put(key("ed", "nome"))
        fails("s", "Il server non accetta il certificato \"Chiave\", che vale per: qualcun-altro")
        put(key("ed", "scaduto"))
        fails("s", "Il certificato \"Chiave\" è scaduto il 2020-01-02")
        put(key("ed", "ec"))
        fails("s", "Il certificato è di un'altra chiave")
        put(s("p", "buono"))
        for (x in listOf("nome", "scaduto", "ec")) {
            put(key("ed", x))
            quiet("p")
        }
    }

    /** The date counts when signing in, not when connecting: a VPN or a question can take minutes. */
    @Test
    fun expiredMeanwhile() {
        val d = c!!.getString("dir")
        File(d, "ed.pub").copyTo(File(d, "breve.pub"))
        val p = ProcessBuilder("ssh-keygen", "-q", "-s", "$d/clienti", "-I", "x", "-n", me, "-V", "+4s", "$d/breve.pub")
        assertEquals(0, p.start().waitFor())
        put(s("s", "soloCert"), key().put("certificate", File(d, "breve-cert.pub").readText()))
        fails("s", "Il certificato \"Chiave\" è scaduto il") {
            Thread.sleep(5000)
            listOf()
        }
    }

    /** Every refusal brings the server's limit closer: an RSA certificate must cost only one. */
    @Test
    fun fewAttempts() {
        put(s("s", "pochi"), s("t", "pochiSolo"), key("rsa", "rsa-nome"))
        asks("s", false, "Prima connessione")
        fails("t", "Il server non accetta il certificato", "qualcun-altro")
    }

    /** With PLANCIA_UTENTE: the server wants more after the certificate, or a password instead of it. */
    @Test
    fun afterTheCertificate() {
        val account = c!!.getString("account")
        assumeTrue("serve PLANCIA_UTENTE", account.isNotEmpty())
        val (user, password) = account.split(':')
        put(s("s", "due", "user" to user), s("p", "password", "user" to user), key("ed", "utente"))
        val r = connect("s") { if (it.fields.isEmpty()) listOf() else listOf(password) }
        assertEquals("$r", listOf("x42", "2"), listOf(r.out, "${r.asked.size}"))
        assertFalse("$r", "non accetta" in r.asked[1].text)
        put(key("ed", "ed"))
        // The certificate is for another name: the question says why the password is needed.
        val p = connect("p") { if (it.fields.isEmpty()) listOf() else listOf(password) }
        assertEquals("$p", "x42", p.out)
        assertTrue(
            "$p",
            p.asked[1].text.startsWith("Il server non accetta il certificato \"Chiave\", che vale per: $me\n\n"),
        )
        // A saved password is used without asking, as before.
        put(s("p", "password", "user" to user, "password" to password))
        quiet("p")
    }

    // ---------- the servers' certificates ----------
    @Test
    fun serverCertificates() {
        put(key(), ca())
        for (x in listOf("buono", "buonoEc", "buonoRsa", "gex")) {
            put(s(x, x))
            quiet(x)
            assertEquals(x, "ca" to null, level(x) to saved(x))
        }
        // Not valid: red, with the reason and the server's usual key. One question only, and none the second time.
        for ((x, why) in
            listOf(
                "scaduto" to "è scaduto il 2020-01-02",
                "nome" to "non è per questo indirizzo",
                "altra" to "lo ha firmato un'altra CA",
            )) {
            put(s(x, x))
            asks(
                x,
                true,
                "ATTENZIONE: 127.0.0.1:${port(x)} dovrebbe presentarsi con un certificato della CA \"La mia CA\", ma quello che ha mandato non vale:",
                why,
                print("h-ed"),
            )
            assertEquals(null to print("h-ed"), level(x) to saved(x))
            quiet(x)
        }
        put(s("senza", "senza"))
        connect("senza") {
            capture("senza-certificato")
            null
        }
        asks("senza", true, "ma non ne ha mandato nessuno")
        put(s("no", "scaduto"))
        // "no" is the same server as "scaduto", saved twice in the same group: its fingerprint counts.
        quiet("no")
        drop("scaduto")
        drop("no")
        put(s("no2", "scaduto", "folder" to "Altrove"))
        fails("no2", "Identità di 127.0.0.1 non accettata") { null }
        assertEquals(null to null, level("no2") to saved("no2"))
    }

    /** Someone in the middle can always show a plain key: after a certificate it has to be alarming. */
    @Test
    fun withoutTheCertificateOfTheOtherTimes() {
        put(key(), ca(), s("s", "buono"))
        quiet("s")
        // The same session, but another server answers.
        val id = "sicurezza:hk:127.0.0.1:${port("senza")}#s"
        put(s("s", "senza"), JSONObject().put("id", id).put("type", "sicurezza").put("level", "ca"))
        asks("s", true, "ma non ne ha mandato nessuno", "Le altre volte ne aveva uno valido.")
        // Confirmed by hand: from now on a CA has to ask again.
        assertEquals("a mano" to print("h-ed"), level("s") to saved("s"))
        quiet("s")
    }

    /** Without a CA nothing changes: the key is that of always, in one connection. */
    @Test
    fun withoutCas() {
        put(key(), s("s", "misto"))
        val before = lines("misto", "Connection from")
        asks("s", false, "Prima connessione", print("h-ed"))
        assertEquals(before + 1, lines("misto", "Connection from"))
        put(s("b", "buono"))
        asks("b", false, "Prima connessione", print("h-ed"))
        // A CA for other servers changes nothing either.
        put(ca("*.example.com"), s("c", "misto", "folder" to "Altrove"))
        val r = asks("c", true, "sta rispondendo il server già salvato come \"Casa / s\"")
        assertFalse("$r", "certificato della CA" in r.asked[0].text)
    }

    @Test
    fun aKeyConfirmedByHand() {
        put(key(), ca(), s("s", "buono"))
        remember("s", print("h-ec"))
        asks(
            "s",
            true,
            "La CA \"La mia CA\" garantisce per 127.0.0.1:${port("buono")}, ma la chiave è cambiata",
            print("h-ec"),
            print("h-ed"),
        )
        assertEquals("ca" to null, level("s") to saved("s"))
        quiet("s")
        // Refused: nothing changes.
        put(s("t", "buonoEc"))
        remember("t", print("h-ed"))
        fails("t", "non accettata") { null }
        assertEquals(null to print("h-ed"), level("t") to saved("t"))
    }

    /** One address where now one server answers and now another. */
    private fun relay(to: () -> Int) =
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { door ->
            fun start(perform: () -> Unit) = Thread { runCatching(perform) }.start()
            start {
                while (true) {
                    val x = door.accept()
                    val y = Socket("127.0.0.1", to())
                    for ((from, into) in listOf(x to y, y to x)) start {
                        try {
                            from.inputStream.copyTo(into.outputStream)
                        } finally {
                            x.close()
                            y.close()
                        }
                    }
                }
            }
        }

    /**
     * The key may have been changed because someone had stolen it: after a yes to the CA it has to be alarming again.
     */
    @Test
    fun theKeyBeforeTheCa() {
        var now = "nuova"
        relay { port(now) }
            .use { door ->
                val at = "port" to door.localPort
                put(key(), s("s", now, at), s("f", now, at, "kind" to "sftp"), s("g", now, at, "folder" to "Altrove"))
                asks("s", false, "Prima connessione", print("h-ec"))
                val old = "hk:127.0.0.1:${door.localPort}"
                put(JSONObject().put("id", old).put("type", "hostkey").put("fingerprint", print("h-ec")))
                for (x in listOf("f", "g")) remember(x, print("h-ec"))
                put(ca(folder = "Casa"))
                quiet("s")
                now = "buono"
                asks(
                    "s",
                    true,
                    "La CA \"La mia CA\" garantisce per 127.0.0.1:${door.localPort}, ma la chiave è cambiata",
                )
                // The session that shares it forgets it too, the server saved elsewhere doesn't.
                assertEquals(
                    listOf("ca", null, null, null, print("h-ec")),
                    listOf(level("s"), saved("s"), saved("f"), a.archive.item(old), saved("g")),
                )
                quiet("s")
                now = "nuova"
                asks("s", true, "ma non ne ha mandato nessuno", "Le altre volte ne aveva uno valido.", print("h-ec"))
            }
    }

    @Test
    fun groupsAndTwins() {
        put(key(), ca(), s("s", "buono"), s("t", "buono", "folder" to "Clienti"))
        // The same address in two groups: a CA for all says nothing, and it says so.
        asks("s", false, "La CA \"La mia CA\" qui non conta: lo stesso indirizzo è salvato anche in \"Clienti / t\"")
        // For one group: it counts there, but the server is the one saved elsewhere.
        put(ca(folder = "Clienti"))
        asks("t", true, "sta rispondendo il server già salvato come \"Casa / s\"")
        assertEquals("ca" to print("h-ed"), level("t") to saved("t"))
        quiet("t")
        put(s("u", "buonoEc"))
        val r = asks("u", false, "Prima connessione")
        assertFalse("$r", "CA" in r.asked[0].text)
    }

    /** The names as OpenSSH 10.7 sends them. */
    @Test
    fun namesOfCertificates() {
        val (new, old) = "ssh-mldsa44-ed25519-cert" to "ssh-ed25519-cert-v01@openssh.com"
        for (l in listOf(old, new, "ssh-mldsa87-p384-cert", "$old,$new")) assertTrue(l, Ssh.onlyCertificates(l))
        for (x in listOf("ssh-ed25519", "ssh-mldsa44-ed25519", "ssh-rsa")) for (l in listOf(x, "$new,$x")) assertFalse(
            l,
            Ssh.onlyCertificates(l),
        )
    }

    @Test
    fun onlyWithACertificate() {
        put(key(), s("s", "presentaSolo"), s("v", "presentaScaduto"))
        // Without a CA the key inside counts, as if the server had shown it by itself.
        for (x in listOf("s", "v")) {
            asks(x, false, "Prima connessione", print("h-ed"))
            assertEquals(null to print("h-ed"), level(x) to saved(x))
            quiet(x)
        }
        // Another one than the last time.
        remember("v", print("h-ec"))
        asks("v", true, "è cambiata", print("h-ec"), print("h-ed"))
        drop(Identity.keyOf(a.archive.item("v")!!))
        put(ca())
        quiet("s")
        assertEquals("ca", level("s"))
        // With a CA a certificate that isn't valid is no way in, whatever key is inside.
        fails("v", "Il certificato di 127.0.0.1:${port("presentaScaduto")} non è valido", "è scaduto il 2020-01-02")
        // Saved in two places the CA doesn't count: the same as without, and it is said why.
        put(s("w", "presentaSolo", "folder" to "Altrove"))
        asks(
            "w",
            true,
            "qui non conta: lo stesso indirizzo è salvato anche in",
            "sta rispondendo il server già salvato",
        )
    }

    /** Once the CA counts, a new key needs no question. The earlier one goes all the same. */
    @Test
    fun aNewKeyFromTheCa() {
        var now = "nuova"
        relay { port(now) }
            .use { door ->
                val at = "port" to door.localPort
                put(key(), s("s", now, at), s("f", now, at, "kind" to "sftp"))
                asks("s", false, "Prima connessione", print("h-ec"))
                remember("f", print("h-ec"))
                put(ca())
                // The same key, now with a certificate.
                now = "buonoEc"
                quiet("s")
                assertEquals("ca" to print("h-ec"), level("s") to saved("s"))
                now = "buono"
                quiet("s")
                assertEquals(listOf("ca", null, null), listOf(level("s"), saved("s"), saved("f")))
                // Whoever has the old key doesn't get in any more.
                now = "nuova"
                asks("s", true, "ma non ne ha mandato nessuno", "Le altre volte ne aveva uno valido.", print("h-ec"))
            }
    }

    /** Bridge and server have certificates; SFTP goes the same way. */
    @Test
    fun throughABridge() {
        put(key("ed", "ed"), ca(), s("j", "buono"), s("s", "soloCert", "jumpId" to "j"))
        quiet("s")
        assertEquals("ca" to "ca", level("j") to level("s"))
        val g = ServerPath.to(a.archive, a.archive.item("s")!!)
        val f = Files.Sftp(Prompts(a.connections, a.archive.item("s")!!, g), g.hops, g.vpn)
        val l = CompletableFuture.supplyAsync { f.list("/").size }
        while (!l.isDone) Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(l.get() > 2)
        f.close()
        // Without a valid one the second attempt goes through the bridge too.
        put(s("v", "scaduto", "jumpId" to "j"))
        asks("v", true, "è scaduto il 2020-01-02", print("h-ed"))
    }

    /** The vault locks halfway: the rules stay those of the start, and nothing is accepted in silence. */
    @Test
    fun lockedHalfway() {
        put(key(), ca(folder = "Clienti"), s("j", "senza"), s("x", "buono"))
        put(s("s", "buono", "folder" to "Clienti", "jumpId" to "j"))
        remember("x", print("h-ed"))
        val r =
            connect("s") {
                a.archive.lock()
                listOf()
            }
        assertEquals("$r", listOf("x42", "2"), listOf(r.out, "${r.asked.size}"))
        assertTrue("$r", "sta rispondendo il server già salvato come \"Casa / x\"" in r.asked[1].text)
        unlock()
        assertEquals(listOf(null, null, null), listOf(saved("j"), saved("s"), level("s")))
    }

    /** Without the VPN only if it is surely that server: here there is no VPN engine, so starting it is an error. */
    @Test
    fun withoutTheVpn() {
        val b64 = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
        put(
            JSONObject()
                .put("id", "w")
                .put("type", "vpn")
                .put("name", "Ufficio")
                .put("kind", "wireguard")
                .put(
                    "config",
                    "[Interface]\nPrivateKey = $b64\nAddress = 10.9.0.2/32\n[Peer]\nPublicKey = $b64\nAllowedIPs = 10.9.0.0/24\nEndpoint = 127.0.0.1:9\n",
                ),
            key(),
            ca(),
        )
        fun viaVpn(id: String) = connect(id).let { assertTrue("$it", it.out != "x42" && it.asked.isEmpty()) }
        put(s("s", "buono", "vpnId" to "w"), s("n", "senza", "vpnId" to "w"), s("o", "scaduto", "vpnId" to "w"))
        // Never seen: a valid certificate isn't enough.
        viaVpn("s")
        for (x in listOf("s", "n", "o")) put(
            JSONObject()
                .put("id", "sicurezza:" + Identity.keyOf(a.archive.item(x)!!))
                .put("type", "sicurezza")
                .put("level", "ca")
        )
        quiet("s")
        viaVpn("n")
        viaVpn("o")
        // The certificate of a server saved elsewhere.
        put(ca(folder = "Casa"), s("t", "buono", "folder" to "Altrove"))
        remember("t", print("h-ed"))
        viaVpn("s")
        drop("t")
        // With a fingerprint only that counts.
        remember("s", print("h-ec"))
        viaVpn("s")
        remember("s", print("h-ed"))
        quiet("s")
    }

    // ---------- the screens ----------
    private fun views(v: View = a.window.decorView): Sequence<View> =
        sequenceOf(v) +
            if (v is ViewGroup) (0 until v.childCount).asSequence().flatMap { views(v.getChildAt(it)) }
            else emptySequence()

    private fun shown() = views().filterIsInstance<android.widget.TextView>().map { it.text.toString() }.toList()

    private fun touch(t: String) {
        val v = views().last { (it as? android.widget.TextView)?.text?.toString() == t }
        generateSequence(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick()
        settle()
    }

    private fun type(i: Int, t: String) = views().filterIsInstance<android.widget.EditText>().toList()[i].setText(t)

    private fun capture(name: String) {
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

    @Test
    fun pageOfTheCas() {
        a.go(SettingsPage(a))
        settle()
        assertTrue(HostCaPage.NONE in shown())
        touch("Gestisci")
        touch("Aggiungi CA")
        type(1, text("certs", "h-buono-cert.pub"))
        type(2, "*.example.com 10.0.0.*")
        touch("Salva")
        assertTrue("Questa non è la chiave pubblica di una CA SSH" in shown())
        type(1, text("pub", "ca.pub"))
        touch("Salva")
        assertFalse("Questa non è la chiave pubblica di una CA SSH" in visible())
        capture("ca-domanda")
        val q = waiting.single()
        assertTrue(q.text, print("ca") in q.text && "*.example.com, 10.0.0.*" in q.text && "Tutti i gruppi" in q.text)
        touch("Mi fido")
        val x = a.archive.allOf("hostca").single()
        assertEquals("*.example.com, 10.0.0.*" to false, x.name to x.has("folder"))
        assertEquals(text("pub", "ca.pub").trim(), x.s("publicKey"))
        // A group that no longer exists is said, and stays when saving.
        put(JSONObject(x.toString()).put("folder", "Sparito"))
        a.refresh()
        settle()
        assertTrue("Questo gruppo non esiste più: la CA non conta" in shown())
        capture("ca-elenco")
        touch("Sparito · *.example.com, 10.0.0.*")
        capture("ca-modifica")
        type(0, "Nome nuovo")
        touch("Salva")
        touch("Mi fido")
        val y = a.archive.allOf("hostca").single()
        assertEquals(listOf(x.id, "Nome nuovo", "Sparito"), listOf(y.id, y.name, y.s("folder")))
        // The lock closes the pages.
        a.archive.lock()
        settle()
        unlock()
        assertFalse("CA dei server" in shown())
        a.go(HostCaPage(a))
        settle()
        touch("Nome nuovo")
        touch("Elimina")
        assertTrue(a.archive.allOf("hostca").isEmpty())
    }

    private fun visible() =
        views().filter { it.isShown }.filterIsInstance<android.widget.TextView>().map { it.text.toString() }.toList()

    /** A small screen with large letters: the buttons of the certificate keep their whole words. */
    @Test
    @Config(qualifiers = "de-w309dp-h670dp-xhdpi", fontScale = 1.3f)
    fun onASmallScreen() {
        put(key("ed", "ed"), s("s", "soloCert"))
        a.go(EditPage(a, a.archive.item("s")))
        settle()
        capture("certificato-stretto")
        for (t in listOf("Auswählen…", "Entfernen")) {
            val b = views().filterIsInstance<android.widget.TextView>().first { it.text.toString() == t }
            assertEquals(t, 0, b.layout.getEllipsisCount(0))
            assertTrue("$t: ${b.right}", b.right <= (b.parent as View).width)
        }
    }

    @Test
    fun certificateOfAKey() {
        put(key("ed"), s("s", "soloCert"))
        a.go(EditPage(a, a.archive.item("s")))
        settle()
        assertTrue("Certificato (facoltativo)" in shown() && "Copia nell'archivio" !in shown())
        fun choose(name: String): List<String> {
            touch("Scegli…")
            val f = File(c!!.getString("dir"), name)
            Shadows.shadowOf(a)
                .receiveResult(
                    Shadows.shadowOf(a).nextStartedActivityForResult.intent,
                    android.app.Activity.RESULT_OK,
                    android.content.Intent().setData(android.net.Uri.fromFile(f)),
                )
            Thread.sleep(500)
            settle()
            return shown()
        }
        assertTrue("Il certificato è di un'altra chiave" in choose("u-rsa-cert.pub"))
        assertTrue("Questo è il certificato di un server, non di un utente" in choose("h-buono-cert.pub"))
        assertTrue(choose("ca").any { it.startsWith("Il file non è un certificato SSH") })
        assertNull(a.archive.item("k")!!.o("certificate"))
        val now = choose("u-ed-cert.pub")
        assertTrue("$now", "Vale per: $me" in now && "Copia nell'archivio" in now)
        assertEquals(text("certs", "u-ed-cert.pub").trim(), a.archive.item("k")!!.s("certificate"))
        assertEquals(text("keys", "ed"), a.archive.item("k")!!.s("privateKey"))
        capture("certificato")
        val r = connect("s")
        assertEquals("$r", "x42", r.out)
        assertTrue(choose("u-scaduto-cert.pub").any { it.startsWith("Il certificato \"Chiave\" è scaduto il") })
        touch("Togli")
        assertFalse(a.archive.item("k")!!.has("certificate"))
    }
}
