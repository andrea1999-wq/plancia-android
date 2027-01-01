package it.plancia.app

import android.content.Intent
import android.os.Looper
import java.io.File
import java.net.*
import java.util.concurrent.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.robolectric.*

/** Certificates from a real step-ca, with a password and in the browser, for the sshd of stepca.mjs. */
class StepCaTest : TestConnections("stepCa") {
    private val password
        get() = c!!.getString("password")

    private val url
        get() = c!!.getString("url")

    private val print
        get() = c!!.getString("fingerprint")

    private fun server(name: String) = "https://127.0.0.1:" + c!!.getJSONObject("servers").getInt(name)

    private fun key(provisioner: String, id: String = "k", url: String = this.url, print: String = this.print) =
        (Motore.stepCa(
                "voce",
                "voce" to
                    JSONObject(mapOf("name" to "", "url" to url, "fingerprint" to print, "provisioner" to provisioner)),
                "nuova" to true,
            ) as JSONObject)
            .put("id", id)
            .put("type", "key")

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

    /** The usual answers: servers are accepted, the provisioner gets its password. */
    private fun usual(q: Question) = if (q.title.startsWith("Password del provisioner")) listOf(password) else listOf()

    private fun works(id: String, vararg titles: String, answer: (Question) -> List<String>? = ::usual): Result {
        val r = connect(id, answer)
        assertEquals("$r", "x42" to titles.toList(), r.out to r.titles)
        return r
    }

    private fun signs() = lines("ca", "path=/ssh/sign")

    private fun relock() {
        a.archive.lock()
        unlock()
    }

    private fun first(server: String) = "Prima connessione a 127.0.0.1:${port(server)}"

    private val asksFor = "Password del provisioner fisso"

    // ---------- with the password ----------
    /** The user's own way: a CA whose certificates are always for the same name, and a password asked once. */
    @Test
    fun once() {
        put(key("fisso"), s("s", "fisso"))
        val before = lines("fisso", "Connection from")
        val accepted = lines("fisso", "Accepted publickey for $me .*ED25519-CERT .* ID fisso ")
        val r =
            works("s", first("fisso"), asksFor) {
                // This server waits three seconds for a sign-in: the question comes with the connection closed.
                if (it.title == asksFor) {
                    capture("stepca-password")
                    Thread.sleep(5000)
                }
                usual(it)
            }
        for (x in
            listOf(
                "Sessione: Casa / s\n127.0.0.1:${port("fisso")}\nCA: ${url.removePrefix("https://")}\n\n",
                "Resta sul telefono e Plancia la dimentica quando si blocca.",
            )) assertTrue("$r", x in r.asked[1].text)
        assertEquals(before + 2, lines("fisso", "Connection from"))
        assertEquals(accepted + 1, lines("fisso", "Accepted publickey for $me .*ED25519-CERT .* ID fisso "))
        // From now on in silence, in one connection, with the same certificate.
        val n = signs()
        quiet("s")
        assertEquals(listOf(before + 3, n), listOf(lines("fisso", "Connection from"), signs()))
        // Until the lock.
        relock()
        works("s", asksFor)
        assertEquals(n + 1, signs())
        // Neither the password nor the opened key get into the vault.
        assertEquals(
            setOf("name", "stepCa", "privateKey", "id", "type", "updatedAt"),
            a.archive.item("k")!!.keys().asSequence().toSet(),
        )
    }

    @Test
    fun otherKindsOfKeyAndUser() {
        put(key("eddsa"), s("s", "fisso"))
        works("s", first("fisso"), "Password del provisioner eddsa")
        // Without a template the certificate is for whoever signs in, also if the name is typed.
        put(key("libero", "l"), s("u", "utente", "keyId" to "l"), s("v", "utente", "keyId" to "l", "user" to ""))
        works("u", first("utente"), "Password del provisioner libero")
        works("v", "Utente per v") { listOf(me) }
        // Another user needs another certificate, but not the password again.
        put(s("w", "utente", "keyId" to "l", "user" to "nessuno"))
        fails("w", "Il server non accetta il certificato \"libero\"").let { assertTrue("$it", it.asked.isEmpty()) }
    }

    @Test
    fun wrongPassword() {
        put(key("fisso"), s("s", "fisso"))
        remember("s", hostPrint())
        val n = signs()
        val r = fails("s", "La password del provisioner fisso è sbagliata") { listOf("no") }
        assertEquals("$r", 3 to n, r.asked.size to signs())
        var t = 0
        val again = works("s", asksFor, asksFor) { listOf(if (t++ == 0) "no" else password) }
        assertTrue("$again", again.asked[1].text.startsWith("Password sbagliata: riprova.\n\nSessione: "))
        relock()
        assertEquals("Annullato", connect("s") { null }.out)
    }

    private val outdated = "La password salvata non va più bene: cambiala nella sessione, in \"Altre opzioni\".\n\n"

    private fun change(vararg more: Pair<String, Any>) =
        put(JSONObject(a.archive.item("k")!!.toString()).apply { more.forEach { (k, v) -> put(k, v) } })

    /** In the vault, if the user wants it there: no more questions, also after the lock. */
    @Test
    fun savedPassword() {
        put(key("fisso").put("password", password), s("s", "fisso"))
        remember("s", hostPrint())
        val n = signs()
        quiet("s")
        relock()
        quiet("s")
        assertEquals(n + 2, signs())
        // No longer good: it says so, asks, and doesn't touch the saved one.
        change("password" to "vecchia")
        relock()
        var t = 0
        val r = works("s", asksFor, asksFor) { listOf(if (t++ == 0) "no" else password) }
        assertTrue("$r", r.asked[0].text.startsWith(outdated + "Sessione: "))
        assertTrue("$r", r.asked[1].text.startsWith("Password sbagliata: riprova.\n\nSessione: "))
        assertEquals("vecchia", a.archive.item("k")!!.s("password"))
        quiet("s")
        // Forgotten, or empty: asked as always.
        for (x in listOf(JSONObject.NULL, "")) {
            change("password" to x)
            relock()
            assertTrue(works("s", asksFor).asked[0].text.startsWith("Sessione: "))
        }
    }

    private fun hostPrint() =
        Ssh.fingerprint(Motore.decoded(File(c!!.getString("dir"), "host.pub").readText().split(' ')[1]))

    private fun <R> background(perform: () -> R) =
        CompletableFuture<R>().also { f ->
            Thread { runCatching(perform).fold(f::complete, f::completeExceptionally) }.start()
        }

    private fun until(what: String, secs: Int = 20, ready: () -> Boolean) {
        val end = System.currentTimeMillis() + secs * 1000
        while (!ready()) {
            assertTrue("troppo tempo: $what, ${waiting.map { it.title }}", System.currentTimeMillis() < end)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun answer(q: Question, l: List<String>?) {
        a.withdraw(q)
        q.outcome(l)
    }

    private fun tab(id: String) =
        ServerPath.to(a.archive, a.archive.item(id)!!).let { g ->
            val x = Ssh(Prompts(a.connections, a.archive.item(id)!!, g), g.vpn)
            x to
                background {
                    try {
                        x.join(g.hops)
                        "aperta"
                    } catch (e: Exception) {
                        e.message
                    }
                }
        }

    /** Five tabs opened together ask once, and get the same answer. */
    @Test
    fun fiveAtOnce() {
        put(key("fisso"), s("s", "ponte"))
        remember("s", hostPrint())
        for (said in listOf(null, listOf(password))) {
            val (n, k) = signs() to lines("ponte", "Connection from")
            val l = List(5) { tab("s") }
            until("cinque connessioni") { lines("ponte", "Connection from") - k == 5 && waiting.isNotEmpty() }
            Thread.sleep(500)
            answer(waiting.single(), said)
            until("cinque risposte") {
                assertTrue(waiting.isEmpty())
                l.all { it.second.isDone }
            }
            assertEquals(List(5) { if (said == null) "Annullato" else "aperta" }, l.map { it.second.get() })
            assertEquals(n + (if (said == null) 0 else 1), signs())
            l.forEach { it.first.close() }
        }
    }

    /** The first tab is closed while it asks: its question goes, and the next one asks for itself. */
    @Test
    fun closedWhileAsking() {
        put(key("fisso"), s("s", "ponte"))
        remember("s", hostPrint())
        val (x, r) = tab("s")
        until("domanda") { waiting.isNotEmpty() }
        val (y, t) = tab("s")
        Thread.sleep(1000)
        val q = waiting.single()
        x.close()
        until("chiusa") { r.isDone && waiting.isNotEmpty() && waiting.none { it === q } }
        assertEquals("Annullato", r.get())
        answer(waiting.single(), listOf(password))
        until("aperta") { t.isDone }
        assertEquals("aperta", t.get())
        y.close()
    }

    /** What arrives after a lock serves the connection that was opening, and isn't kept. */
    @Test
    fun locked() {
        put(key("fisso"), s("j", "ponte"), s("s", "fisso", "jumpId" to "j"))
        works("s", first("ponte"), asksFor, first("fisso"), asksFor) {
            a.archive.lock()
            usual(it)
        }
        unlock()
        assertEquals(null to null, saved("j") to saved("s"))
        // The lock cancels a question that is on the screen.
        put(s("t", "ponte", "folder" to "Casa"))
        remember("t", hostPrint())
        val r =
            connect("t") {
                relock()
                usual(it)
            }
        assertEquals("$r", "Annullato" to listOf(asksFor), r.out to r.titles)
        works("t", asksFor)
        quiet("t")
        // The entry changed, perhaps on the PC: what came from the one before no longer counts.
        put(JSONObject(a.archive.item("k")!!.toString()).put("stepCa", key("corto").get("stepCa")))
        works("t", "Password del provisioner corto")
    }

    /** Nearly expired: another one, without questions. */
    @Test
    fun renewed() {
        put(key("corto"), s("s", "fisso"))
        works("s", first("fisso"), "Password del provisioner corto")
        val n = signs()
        quiet("s")
        assertEquals(n, signs())
        Thread.sleep(8000)
        quiet("s")
        assertEquals(n + 1, signs())
    }

    /** Neither the plain key nor a password after a refusal: what is typed there could be the provisioner's. */
    @Test
    fun refusedByTheServer() {
        put(key("fisso"))
        for (x in listOf("altri", "soloPassword")) {
            put(s(x, x, "password" to "del-server"))
            val n = signs()
            val r = fails(x, "Accesso rifiutato da 127.0.0.1:${port(x)}. Il server non accetta il certificato", ::usual)
            assertTrue("$r", "\"fisso\", che vale per: svc-test" in r.out && r.titles - asksFor == listOf(first(x)))
            assertFalse(
                log(x),
                Regex("Failed (password|keyboard)|ssh2: ED25519 SHA256|key ED25519 ").containsMatchIn(log(x)),
            )
            // The certificate isn't used again, the opened key is.
            val m = signs()
            val t = connect(x)
            assertTrue("$t", t.asked.isEmpty() && "non accetta il certificato" in t.out)
            assertTrue("$n $m ${signs()}", m > n && signs() == m + 1)
        }
    }

    private fun fails(id: String, words: String, answer: (Question) -> List<String>?) =
        fails(id, *arrayOf(words), answer = answer)

    /** With PLANCIA_UTENTE: the server wants more after the certificate. */
    @Test
    fun afterTheCertificate() {
        val account = c!!.getString("account")
        assumeTrue("serve PLANCIA_UTENTE", account.isNotEmpty())
        val (user, own) = account.split(':')
        put(key("fisso"), s("s", "due", "user" to user), s("p", "duePassword", "user" to user))
        fun said(q: Question) = if (q.fields.isEmpty() || q.title == asksFor) usual(q) else listOf(own)
        val r = works("s", first("due"), asksFor, "Il server $user@127.0.0.1:${port("due")} chiede:", answer = ::said)
        val p = works("p", first("duePassword"), "Password per $user@127.0.0.1:${port("duePassword")}", answer = ::said)
        for (q in listOf(r.asked.last(), p.asked.last())) {
            assertTrue(
                q.text,
                "Il certificato non basta: il server chiede altro. Non scrivere qui la password" in q.text,
            )
            assertFalse(q.text, "non accetta" in q.text)
        }
        // A saved password is only for after the certificate.
        put(s("s", "due", "user" to user, "password" to own), s("p", "duePassword", "user" to user, "password" to own))
        quiet("s")
        quiet("p")
    }

    // ---------- the CA ----------
    @Test
    fun refusedByTheCa() {
        put(key("rifiuta"), s("s", "ponte"))
        remember("s", hostPrint())
        val r = fails("s", "La CA ha rifiutato la richiesta (", ::usual)
        // What the CA writes is shown as its own words, and doesn't get into the error.
        assertFalse(r.out, "SEGRETO" in r.out)
        assertTrue("${shown()}", shown().any { it.startsWith("Risposta di 127.0.0.1:") })
        // The token is for the address that was saved, and the CA goes by another one.
        put(key("fisso", url = server("alias").replace("127.0.0.1", "localhost")))
        fails("s", "La CA ha rifiutato la richiesta. Controlla l'indirizzo e che il provisioner fisso possa", ::usual)
        put(key("sparito"))
        fails("s", "Il provisioner sparito non esiste più sulla CA: modificalo nella sessione", ::usual)
        put(key("senza-ssh"))
        fails("s", "Il provisioner senza-ssh non esiste più sulla CA", ::usual)
    }

    private fun choices(url: String, print: String, vpn: Vpn.Profile? = null): String {
        val f = background {
            try {
                val ui = Prompts(a.connections, JSONObject(), ServerPath(emptyMap(), null, emptyList(), a.archive))
                a.connections.stepCa.choices(url, print, vpn, ui).joinToString { it.first + " " + it.second }
            } catch (e: Exception) {
                e.message!!
            }
        }
        until("la CA") { f.isDone }
        return f.get()
    }

    @Test
    fun whoAnswers() {
        val all =
            "primo JWK, fisso JWK, corto JWK, cambia JWK, seconda JWK, libero JWK, rifiuta JWK, eddsa JWK, browser OIDC, browser-fisso OIDC"
        assertEquals(all.split(", ").toSet(), choices(url, print).split(", ").toSet())
        assertEquals(all.split(", ").toSet(), choices(url.uppercase() + "/", "").split(", ").toSet())
        for ((at, words) in
            listOf(
                url to
                    "0".repeat(64) to
                    "Quella che risponde su ${url.removePrefix("https://")} non è la CA con questa impronta",
                server("dex") to print to "non è la CA con questa impronta",
                server("dex") to
                    "" to
                    "Su 127.0.0.1:${c!!.getJSONObject("servers").getInt("dex")} non risponde una CA step-ca",
                // The right CA behind a certificate of the same root for another name, and with another time.
                server("nome") to print to "L'impronta è giusta, ma il certificato di 127.0.0.1:",
                server("nome") to "" to "Il telefono non conosce il certificato di 127.0.0.1:",
                server("ora") to print to "L'ora del telefono e quella della CA non vanno d'accordo",
                server("chiaro") to print to "La CA 127.0.0.1:",
                "https://127.0.0.1:1" to print to "non risponde: controlla rete o VPN",
                "http://127.0.0.1" to print to "L'indirizzo della CA deve iniziare con https://",
                url to "abc" to "L'impronta deve avere 64 cifre esadecimali",
            )) {
            val said = choices(at.first, at.second)
            assertTrue("$at: $said", words in said)
        }
    }

    /** Somebody who accepts the connection and then says nothing. */
    @Test
    fun aCaThatIsSilent() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use {
            val t = System.nanoTime()
            assertTrue("non risponde" in choices("https://127.0.0.1:${it.localPort}", print))
            assertTrue("${(System.nanoTime() - t) / 1e9} s", System.nanoTime() - t in 10_000_000_000..18_000_000_000)
        }
    }

    @Test
    fun anotherPasswordOnTheCa() {
        put(key("cambia"), s("s", "ponte"), s("x", "altri"))
        for (x in listOf("s", "x")) remember(x, hostPrint())
        val asks = "Password del provisioner cambia"
        works("s", asks)
        assertEquals(0, ProcessBuilder("sh", File(c!!.getString("dir"), "cambia.sh").path).start().waitFor())
        Thread.sleep(2000)
        // Refused elsewhere, so a new certificate is needed; the key opened with the old password is no longer good.
        assertTrue(connect("x").out.contains("non accetta il certificato"))
        var t = 0
        works("s", asks, asks) { listOf(if (t++ == 0) password else "altra-pw-test") }
        // The same if the old one was saved.
        change("password" to password)
        relock()
        val r = works("s", asks) { listOf("altra-pw-test") }
        assertTrue("$r", r.asked[0].text.startsWith(outdated))
    }

    private fun vpn(config: String) =
        JSONObject(mapOf("id" to "w", "type" to "vpn", "name" to "Ufficio", "kind" to "wireguard", "config" to config))

    /** Without the engine of the VPN: starting it is an error, and doesn't happen if the CA can be reached. */
    @Test
    fun withoutTheVpn() {
        val b64 = Motore.encoded(ByteArray(32) { 7 })
        val conf =
            "[Interface]\nPrivateKey = $b64\nAddress = 10.9.0.2/32\n[Peer]\nPublicKey = $b64\nAllowedIPs = 10.9.0.0/24\nEndpoint = 127.0.0.1:9\n"
        put(vpn(conf), key("fisso"), s("s", "ponte", "vpnId" to "w"))
        remember("s", hostPrint())
        works("s", asksFor)
        put(key("fisso", url = "https://127.0.0.1:1"))
        val r = connect("s", ::usual)
        assertTrue("$r", r.asked.isEmpty() && r.out != "x42" && "La CA 127.0.0.1:1 non risponde" !in r.out)
        // "Always use the VPN": then it has to start, even if the CA would answer without it.
        fun profile() = ServerPath.vpn(a.archive, a.archive.item("s")!!)!!
        assertTrue("fisso JWK" in choices(this.url, print, profile()))
        put(vpn(conf).put("always", true))
        val said = choices(this.url, print, profile())
        assertFalse(said, "fisso JWK" in said)
    }

    /** With WIREPROXY: server and CA only answer inside the VPN. */
    @Test
    fun throughTheVpn() {
        val there = c!!.optJSONObject("vpn")
        assumeTrue("serve WIREPROXY", there != null)
        put(vpn(there!!.s("config")), key("fisso", url = there.s("ca")))
        put(s("s", "ponte", "vpnId" to "w", "host" to "10.77.0.1"))
        remember("s", hostPrint())
        val before = Vpn.program
        Vpn.program = there.s("program")
        try {
            val r = works("s", asksFor)
            assertTrue("$r", "CA: 10.77.0.1:" in r.asked[0].text)
            quiet("s")
            // Another fingerprint is wrong in there too.
            put(key("fisso", url = there.s("ca"), print = "0".repeat(64)))
            fails("s", "Quella che risponde su 10.77.0.1:", ::usual)
        } finally {
            Vpn.program = before
        }
    }

    // ---------- in the browser ----------
    private val signIn = "Accedi nel browser"

    private fun page(): String {
        val i = Shadows.shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, i.action)
        return i.dataString!!
    }

    private fun curl(url: String): String {
        val jar = File(c!!.getString("dir"), "cookies").path
        val p = ProcessBuilder("curl", "-sSLk", "-m", "20", "-c", jar, "-b", jar, url).redirectErrorStream(true).start()
        return p.inputStream.readBytes().decodeToString()
    }

    /** What the user does: opens the page, signs in there, comes back. `then` gets the page and does it. */
    private fun browse(then: (String) -> Unit): (Question) -> List<String>? {
        var opened = false
        return { q ->
            if (q.title != signIn) usual(q)
            else if (!opened) {
                opened = true
                // The page opens once the answer is there.
                background {
                        while (Shadows.shadowOf(a).peekNextStartedActivity() == null) Thread.sleep(20)
                        then(page())
                    }
                    .whenComplete { _, e -> e?.printStackTrace() }
                listOf()
            } else {
                // Still there while the page is open: it goes away by itself.
                val end = System.currentTimeMillis() + 40000
                while (System.currentTimeMillis() < end && q in waiting) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(20)
                }
                assertFalse("la domanda è rimasta", q in waiting)
                null
            }
        }
    }

    @Test
    fun inTheBrowser() {
        put(key("browser"), s("s", "ponte"))
        remember("s", hostPrint())
        var seen = ""
        val r =
            connect(
                "s",
                browse {
                    val back = Regex("redirect_uri=http%3A%2F%2F127.0.0.1%3A(\\d+)").find(it)!!.groupValues[1].toInt()
                    // Others can call that address: idle, with nonsense, with a wrong state, and all at once.
                    val crowd = List(20) { Socket("127.0.0.1", back) }
                    crowd[0].outputStream.write(ByteArray(70000) { 'x'.code.toByte() })
                    background { curl("http://127.0.0.1:$back/?state=x&code=evil") }
                    seen = curl(it)
                    crowd.forEach { x -> x.close() }
                },
            )
        assertEquals("$r", "x42", r.out)
        assertTrue(seen, "Accesso completato: puoi tornare a Plancia." in seen)
        val q = r.asked[0]
        assertTrue("$r", q.title == signIn && "Il provisioner browser ti fa accedere su:\n127.0.0.1:" in q.text)
        assertTrue(
            "$r",
            "Sessione: Casa / s\n" in q.text && "CA: ${url.removePrefix("https://")}" in q.text && !q.danger,
        )
        // Behind the browser the app stays awake.
        assertEquals(
            KeepAlive::class.java.name,
            Shadows.shadowOf(a.application).nextStartedService.component!!.className,
        )
        quiet("s")
    }

    @Test
    fun atAFixedAddress() {
        put(key("browser-fisso"), s("s", "ponte"))
        remember("s", hostPrint())
        val at = c!!.getJSONObject("servers").getInt("fisso")
        val busy = "La porta $at, richiesta dal provisioner, è occupata sul telefono"
        // Also if only "localhost" with IPv6 is taken: a browser could go there first.
        for (host in listOf("127.0.0.1", "::1")) {
            val other =
                try {
                    ServerSocket(at, 5, InetAddress.getByName(host))
                } catch (e: BindException) {
                    println("senza IPv6: $e")
                    continue
                }
            other.use { fails("s", busy, ::usual) }
        }
        // Locked while the browser is in front: this connection still gets its certificate, but nothing is kept.
        val r =
            connect(
                "s",
                browse {
                    assertTrue(it, "redirect_uri=http%3A%2F%2Flocalhost%3A$at" in it)
                    // First the question has to be back on the screen: the lock cancels it.
                    Thread.sleep(1000)
                    a.archive.lock()
                    Thread.sleep(1000)
                    curl(it)
                },
            )
        assertEquals("$r", "x42", r.out)
        unlock()
        val t = connect("s") { null }
        assertEquals("$t", "Annullato" to listOf(signIn), t.out to t.titles)
        // The port is free again.
        ServerSocket(at, 5, InetAddress.getByName("127.0.0.1")).close()
    }

    /** Nobody comes back from the browser: one time limit for it all, also with Plancia locked. */
    @Test
    fun forgottenInTheBrowser() {
        put(key("browser-fisso"), s("s", "ponte"))
        remember("s", hostPrint())
        a.connections.stepCa.patience = 6000
        val at = c!!.getJSONObject("servers").getInt("fisso")
        fun free() = ServerSocket(at, 5, InetAddress.getByName("127.0.0.1")).close()
        fun open(then: () -> Unit): CompletableFuture<String?> {
            val (_, t) = tab("s")
            until("la domanda") { waiting.isNotEmpty() }
            answer(waiting.single(), listOf())
            until("il browser") { Shadows.shadowOf(a).nextStartedActivity != null }
            until("la domanda di nuovo") { waiting.isNotEmpty() }
            then()
            return t
        }
        val start = System.nanoTime()
        val t = open { a.archive.lock() }
        until("il limite") { t.isDone }
        assertEquals("Annullato", t.get())
        assertTrue("${(System.nanoTime() - start) / 1e9} s", System.nanoTime() - start > 5_500_000_000)
        free()
        unlock()
        // The window is gone: nobody can answer any more.
        a.connections.stepCa.patience = 600_000
        val u = open {
            a.archive.lock()
            a.finish()
            controller.pause().stop().destroy()
        }
        until("la fine") { u.isDone }
        assertEquals("Annullato", u.get())
        free()
    }

    @Test
    fun refusedInTheBrowser() {
        put(key("browser"), s("s", "ponte"))
        remember("s", hostPrint())
        fun back(more: String) = browse { u ->
            fun of(k: String) = URLDecoder.decode(Regex("[?&]$k=([^&]*)").find(u)!!.groupValues[1], "UTF-8")
            curl(of("redirect_uri") + "/?state=${of("state")}&$more")
        }
        val no = "L'accesso nel browser non è riuscito: "
        fails("s", no + "access_denied", back("error=access_denied"))
        fails("s", no + "iss", back("code=x&iss=https%3A%2F%2Fevil.example"))
        val r = fails("s", no, back("code=x"))
        assertTrue(r.out, r.out.startsWith(no + "invalid_"))
    }

    /** Old servers name only RSA: then JSch first goes through the keys without sending any. */
    @Test
    fun twoRounds() {
        put(key("fisso"), s("s", "fisso"))
        remember("s", hostPrint())
        works("s", asksFor)
        val g = ServerPath.to(a.archive, a.archive.item("s")!!)
        val ui = Prompts(a.connections, a.archive.item("s")!!, g)
        val h = g.hops.single()
        val j = com.jcraft.jsch.JSch()
        val k = com.jcraft.jsch.KeyPair.load(j, h.key.toByteArray(), null)
        Ssh(ui, null).Info(h, "", "").identify(j, ui.certs(h), k)
        val (certificate, plain) = j.identityRepository.identities
        assertEquals("ssh-ed25519-cert-v01@openssh.com" to "ssh-ed25519", certificate.algName to plain.algName)
        // The second round: offered, refused, and then nothing more.
        assertTrue("-cert-" in certificate.algName && certificate.publicKeyBlob != null)
        assertThrows(RuntimeException::class.java) { plain.algName }
    }

    // ---------- the screens ----------
    /** What the CA writes doesn't cover the error and its buttons. */
    @Test
    fun answerOfTheCa() {
        put(key("rifiuta"), s("s", "ponte"))
        remember("s", hostPrint())
        a.open(a.archive.item("s")!!)
        until("la password") { waiting.isNotEmpty() }
        answer(waiting.single(), listOf(password))
        until("il rifiuto") { shown().any { it.startsWith("La CA ha rifiutato") } }
        capture("stepca-rifiuto")
        fun at(t: String) =
            views()
                .filterIsInstance<android.widget.TextView>()
                .first { it.text.startsWith(t) }
                .let { x -> IntArray(2).also(x::getLocationOnScreen)[1].let { it..it + x.height } }
        val said = at("Risposta di 127.0.0.1:")
        assertTrue("$said ${at("La CA ha rifiutato")}", said.last > said.first && said.last < at("La CA ha").first)
    }

    /** "No" again changes nothing: the session keeps its ordinary key. */
    @Test
    fun noToAStepCa() {
        put(JSONObject(key("fisso").toString()).put("id", "n").put("name", "Mia").apply { remove("stepCa") })
        put(s("s", "fisso", "keyId" to "n"))
        a.go(EditPage(a, a.archive.item("s")))
        settle()
        touch("Altre opzioni")
        touch("No")
        touch("No")
        touch("Salva")
        val x = a.archive.item("s")!!
        assertEquals("key" to "n", x.s("auth") to x.s("keyId"))
    }

    @Test
    fun pages() {
        put(s("s", "fisso", "auth" to "password", "keyId" to ""))
        a.go(EditPage(a, a.archive.item("s")))
        settle()
        val label = "Certificato da step-ca"
        assertFalse(label in shown())
        touch("Altre opzioni")
        assertTrue(label in shown() && "Password" in shown())
        capture("stepca-opzioni")
        touch("Configura…")
        type(0, url.removePrefix("https://"))
        type(1, "x")
        touch("Continua")
        until("errore") { "L'impronta deve avere 64 cifre esadecimali" in shown() }
        type(1, print.uppercase().chunked(2).joinToString(":"))
        touch("Continua")
        until("i provisioner") { "Provisioner" in shown() }
        assertFalse("L'impronta deve avere 64 cifre esadecimali" in shown())
        touch("primo (password)")
        capture("stepca-provisioner")
        assertTrue("${shown()}", "browser (browser)" in shown() && shown().none { "acme" in it || "senza-ssh" in it })
        touch("fisso (password)")
        capture("stepca-ca")
        touch("Salva")
        val k = a.archive.allOf("key").single()
        val conf = k.getJSONObject("stepCa")
        assertEquals(
            listOf("fisso", url, print, "fisso"),
            listOf(k.name, conf.s("url"), conf.s("fingerprint"), conf.s("provisioner")),
        )
        assertTrue(k.s("privateKey").startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
        // Back to the session: a certificate is enough, there is nothing to type.
        settle()
        assertTrue("${shown()}", "fisso · ${url.removePrefix("https://")}" in shown())
        assertFalse("Password" in shown().filter { it == "Password" } || "Certificato (facoltativo)" in shown())
        capture("stepca-scelta")
        touch("Salva")
        assertEquals(k.id to "key", a.archive.item("s")!!.s("keyId") to a.archive.item("s")!!.s("auth"))
        works("s", first("fisso"), asksFor)

        // Changed: the key stays the same. Another address forgets the provisioners.
        a.go(EditPage(a, a.archive.item("s")))
        settle()
        touch("Modifica")
        touch("Continua")
        until("i provisioner") { "fisso (password)" in shown() }
        type(3, "La mia")
        type(0, "$url/")
        assertFalse("Provisioner" in shown())
        touch("Continua")
        until("i provisioner") { "fisso (password)" in shown() }
        touch("Salva")
        val y = a.archive.item(k.id)!!
        assertEquals(
            listOf("La mia", url, k.s("privateKey")),
            listOf(y.name, y.getJSONObject("stepCa").s("url"), y.s("privateKey")),
        )
        assertFalse(y.has("password"))
        settle()
        touch("Modifica")
        touch("Elimina")
        assertTrue("La chiave è usata da almeno una sessione" in shown())
        put(JSONObject(a.archive.item("s")!!.toString()).put("auth", "password"))
        touch("Elimina")
        assertTrue(a.archive.allOf("key").isEmpty())
        assertTrue(label in shown() && "Configura…" in shown())
        // The lock closes the page.
        touch("Configura…")
        relock()
        assertFalse("Indirizzo della CA" in shown())
    }

    /** Typed in the page, kept when something else changes, never shown, forgotten on request. */
    @Test
    fun passwordInThePage() {
        // As the PC writes it, also with something this version doesn't know.
        put(key("fisso").put("password", password).put("di-domani", 1), s("s", "fisso"))
        remember("s", hostPrint())
        val (label, saved) = "Password del provisioner (facoltativa)" to "Già salvata. Scrivi per cambiarla."
        val empty = "Se la scrivi, resta nell'archivio. Vuota = te la chiede una volta, finché Plancia non si blocca."
        fun edit(then: () -> Unit): JSONObject {
            a.go(EditPage(a, a.archive.item("s")))
            settle()
            touch("Modifica")
            assertFalse(label in shown())
            touch("Continua")
            until("i provisioner") { "Provisioner" in shown() }
            then()
            touch("Salva")
            touch("Salva")
            return a.archive.item("k")!!
        }
        /** Gone = not there, or not visible. */
        fun there(t: String) =
            views().filterIsInstance<android.widget.TextView>().any { it.text.toString() == t && it.isShown }
        fun field() = views().filterIsInstance<android.widget.EditText>().toList()[2]
        val x = edit {
            assertTrue(there(label) && there(saved) && there("Dimentica") && !there(empty))
            assertEquals("" to "••••••••", field().text.toString() to field().hint.toString())
            assertFalse(views().any { password in "${it.contentDescription}" } || password in shown())
            capture("stepca-password-salvata")
            type(3, "La mia")
        }
        assertEquals(listOf("La mia", password, 1), listOf(x.name, x.s("password"), x.getInt("di-domani")))
        quiet("s")
        // Another one, as it is typed.
        val y = edit {
            type(2, " nuova ")
            assertTrue(there(empty) && !there(saved) && !there("Dimentica"))
            assertNotNull(field().transformationMethod)
        }
        assertEquals(" nuova ", y.s("password"))
        relock()
        works("s", asksFor)
        // Too long: nothing is saved.
        edit {
            type(2, "x".repeat(501))
            touch("Salva")
            assertTrue(there("Valore non valido"))
            type(2, password)
        }
        assertEquals(password, a.archive.item("k")!!.s("password"))
        // In the browser there is none.
        val z = edit {
            touch("fisso (password)")
            touch("browser (browser)")
            assertFalse(there(label))
        }
        assertFalse(z.toString(), z.has("password"))
        change("stepCa" to key("fisso").get("stepCa"), "password" to password)
        val w = edit {
            touch("Dimentica")
            assertTrue(there(empty) && !there("Dimentica") && field().hint.isEmpty())
            capture("stepca-password-dimenticata")
        }
        assertFalse(w.has("password"))
        relock()
        works("s", asksFor)
    }
}
