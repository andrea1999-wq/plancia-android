package it.plancia.app

import android.content.*
import android.net.Uri
import android.os.*
import java.io.*
import java.net.*
import java.util.concurrent.*
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Short-lived certificates from a step-ca: with a provisioner's password (JWK) or in the browser (OIDC). Same rules as
 * src-tauri/src/stepca.rs. Here are the network, the questions and the memory; what comes from outside is read and
 * judged by the engine.
 */
class StepCa(private val r: Connections) {
    // ---------- in memory only, until Plancia locks ----------
    private class Got(val from: String) {
        /**
         * The encryptedKey it came from, and the opened key: if the password changes on the CA, the first one does too.
         */
        var jwk: Pair<String, Secret>? = null
        /** User → certificate. */
        val certs = HashMap<String, Motore.UserCert>()
    }

    private val got = HashMap<String, Got>()

    /** What is known for a key. If the entry is no longer the same, perhaps changed on the PC, it starts again. */
    @Synchronized
    private fun <R> known(k: JSONObject, perform: (Got) -> R): R {
        val from = Ssh.fingerprint("${k.opt("stepCa")}\n${k.s("privateKey")}".toByteArray())
        var g = got[k.id]
        if (g?.from != from) {
            g?.jwk?.second?.wipe()
            g = Got(from).also { got[k.id] = it }
        }
        return perform(g!!)
    }

    /** What arrives after Plancia has locked isn't kept. */
    @Synchronized
    private fun keep(k: JSONObject, perform: (Got) -> Unit) {
        if (r.m.archive.state == Archive.State.UNLOCKED) known(k, perform)
    }

    @Synchronized
    fun forgetAll() {
        for (g in got.values) g.jwk?.second?.wipe()
        got.clear()
    }

    /** The certificate for this user, if it still lasts long enough to sign in. */
    fun ready(k: JSONObject, user: String) =
        known(k) { g -> g.certs[user]?.takeIf { it.until > System.currentTimeMillis() / 1000 + 30 } }

    /** The server doesn't want it: the next connection asks for another one. */
    fun forget(k: JSONObject, user: String) = known(k) { it.certs.remove(user) }.let {}

    // ---------- one request at a time for each key ----------
    private class Slot {
        val busy = ReentrantLock()
        /** User and VPN → how many times it failed, and how the last time: elsewhere it may well work. */
        val failed = ConcurrentHashMap<String, Pair<Int, Exception>>()
    }

    private val slots = ConcurrentHashMap<String, Slot>()

    /**
     * Whoever was already waiting for the same thing gets the same answer, "Annullato" included: five tabs opened
     * together ask only once.
     */
    private fun <R : Any> once(slot: Slot, what: String, closed: () -> Boolean, ready: () -> R?, make: () -> R): R {
        val before = slot.failed[what]?.first
        while (!slot.busy.tryLock(200, TimeUnit.MILLISECONDS)) if (closed()) throw cancelled()
        try {
            if (closed()) throw cancelled()
            ready()?.let {
                return it
            }
            val last = slot.failed[what]
            if (last != null && last.first != before) throw last.second
            try {
                return make()
            } catch (e: Exception) {
                // Closed halfway: the next one takes over.
                if (!closed()) slot.failed[what] = (last?.first ?: 0) + 1 to e
                throw e
            }
        } finally {
            slot.busy.unlock()
        }
    }

    private fun cancelled() = Way.Trouble(T.r("Annullato"))

    /**
     * A certificate for this key and this user; `key` = its public part, as SSH sends it. `vpn` is that of the
     * connection, `who` says in the questions which session wants it.
     */
    fun certificate(
        ui: Ssh.Ui,
        vpn: Vpn.Profile?,
        k: JSONObject,
        user: String,
        who: String,
        key: ByteArray,
        closed: () -> Boolean,
    ): Motore.UserCert {
        val slot = slots.computeIfAbsent(k.id) { Slot() }
        try {
            return once(slot, "$user\n${vpn?.id}", closed, { ready(k, user) }) {
                issue(ui, vpn, k, user, who, key, closed)
            }
        } catch (e: Exception) {
            // What the engine says is already meant for the user.
            throw e as? Way.Trouble ?: Way.Trouble(e.message)
        }
    }

    private fun issue(
        ui: Ssh.Ui,
        vpn: Vpn.Profile?,
        k: JSONObject,
        user: String,
        who: String,
        key: ByteArray,
        closed: () -> Boolean,
    ): Motore.UserCert {
        val conf = k.getJSONObject("stepCa")
        val provisioner = conf.s("provisioner")
        val ca = reach(conf.s("url"), conf.s("fingerprint"), vpn, ui)
        try {
            val p =
                ca.list.find { it.name == provisioner }
                    ?: throw Way.Trouble(
                        T.r("Il provisioner {0} non esiste più sulla CA: modificalo nella sessione", provisioner)
                    )
            // Whoever types a password or signs in must see which session wants it, and for which CA.
            val about = who + "\n" + T.r("CA: {0}", ca.site)
            val ott =
                if (p.s("type") == "OIDC") browserToken(p, about, closed)
                else {
                    val jwk = opened(k, p, about, closed)
                    try {
                        Motore.stepCa(
                            "gettone",
                            "ca" to conf,
                            "provisioner" to p,
                            "nome" to k.name,
                            "utente" to user,
                            key = jwk,
                        ) as String
                    } finally {
                        jwk.wipe()
                    }
                }
            val blob = Motore.encoded(key)
            val q =
                Motore.stepCa("richiesta", "gettone" to ott, "chiave" to blob, "nome" to k.name, "utente" to user)
                    as String
            val a =
                try {
                    ca.ask("${ca.url}/ssh/sign", q)
                } catch (e: IOException) {
                    throw silent(ca.site)
                }
            val c =
                checked(
                    ca.site,
                    Motore.stepCa(
                        "certificato",
                        "stato" to a.status,
                        "corpo" to a.body,
                        "chiave" to blob,
                        "nome" to k.name,
                        "ca" to conf,
                    ),
                )
            return Motore.UserCert(c).also { x -> keep(k) { it.certs[user] = x } }
        } finally {
            ca.close()
        }
    }

    /** What others write goes to the user as theirs, not into the error. */
    private fun checked(from: String, answer: Any): JSONObject {
        val o = answer as JSONObject
        val why = o.o("rifiuto") ?: return o
        val said = o.s("detto")
        if (said.isNotEmpty()) r.m.runOnUiThread { r.m.tell(T.r("Risposta di {0}: {1}", from, said), true) }
        throw Way.Trouble(why)
    }

    // ---------- the CA ----------
    private class Ca(val url: String, private val vpn: Vpn?) {
        val site: String = (Motore.stepCa("indirizzo", "url" to url) as JSONObject).s("sito")
        var trust: SSLContext? = null
        val list = ArrayList<JSONObject>()

        /** A VPN that has just started may need a while before it lets anything through. */
        fun ask(url: String, body: String? = null, trust: SSLContext? = this.trust, named: Boolean = true) =
            if (vpn == null) request(url, body, "application/json", { h, p -> Way.tcp(h, p, 5000) }, trust, named)
            else request(url, body, "application/json", vpn::dial, trust, named, 45)

        fun close() = vpn?.release()
    }

    private fun silent(site: String) = Way.Trouble(T.r("La CA {0} non risponde: controlla rete o VPN", site))

    /** The provisioners to choose from: name and kind. */
    fun choices(url: String, fingerprint: String, vpn: Vpn.Profile?, ui: Ssh.Ui): List<Pair<String, String>> {
        val o = Motore.stepCa("ca", "url" to url.trim(), "impronta" to fingerprint) as JSONObject
        val ca = reach(o.s("url"), o.s("fingerprint"), vpn, ui)
        ca.close()
        if (ca.list.isEmpty())
            throw Way.Trouble(T.r("Questa CA non ha provisioner per certificati SSH con password o browser"))
        return ca.list.map { it.name to it.s("type") }
    }

    /**
     * Finds the CA: directly, otherwise inside the VPN. In another network a stranger may answer at that address: a way
     * counts only if the CA that answers is the right one. A VPN that is always wanted is always used.
     */
    private fun reach(url: String, fp: String, vpn: Vpn.Profile?, ui: Ssh.Ui): Ca {
        if (vpn == null || !vpn.always)
            try {
                return find(Ca(url, null), fp)
            } catch (e: Exception) {
                if (vpn == null) throw e
            }
        val ca = Ca(url, Vpn.acquire(vpn, ui))
        try {
            return find(ca, fp)
        } catch (e: Exception) {
            ca.close()
            throw e
        }
    }

    private fun find(ca: Ca, fp: String): Ca {
        // The only request to someone still unknown: nothing secret goes out, and what comes back must match the
        // fingerprint.
        if (fp.isNotEmpty())
            try {
                val a = ca.ask("${ca.url}/root/$fp", trust = Tls.any("TLS"), named = false)
                val der = Motore.stepCa("radice", "url" to ca.url, "impronta" to fp, "corpo" to a.body) as String
                ca.trust = Tls.only(Motore.decoded(der))
            } catch (e: IOException) {
                throw silent(ca.site)
            }
        var next = "${ca.url}/provisioners?limit=100"
        for (n in 1..50) {
            val a =
                try {
                    ca.ask(next)
                } catch (e: Web.Stranger) {
                    throw Way.Trouble(
                        if (fp.isEmpty())
                            T.r(
                                "Il telefono non conosce il certificato di {0}: scrivi l'impronta della CA radice",
                                ca.site,
                            )
                        else
                            T.r(
                                "L'impronta è giusta, ma il certificato di {0} viene da un'altra radice, non vale per questo indirizzo o è scaduto. Usa l'indirizzo della configurazione della CA e controlla l'ora. Se la CA ha una radice nuova, chiedi la nuova impronta. Se davanti c'è un proxy con un certificato valido per i browser, lascia vuota l'impronta.",
                                ca.site,
                            )
                    )
                } catch (e: IOException) {
                    throw silent(ca.site)
                }
            val o =
                Motore.stepCa("pagina", "url" to ca.url, "stato" to a.status, "data" to a.date, "corpo" to a.body)
                    as JSONObject
            val l = o.get("voci") as JSONArray
            for (i in 0 until l.length()) ca.list += l.getJSONObject(i)
            next = o.s("altra")
            if (next.isEmpty()) break
        }
        return ca
    }

    // ---------- with the password ----------
    /**
     * The provisioner's key; whoever calls erases it. The password comes from the vault, if the user saved it there, or
     * is asked once until Plancia locks. It is checked here: the CA never gets it.
     */
    private fun opened(k: JSONObject, p: JSONObject, about: String, closed: () -> Boolean): Secret {
        val jwe = p.s("encryptedKey")
        known(k) { g -> g.jwk?.takeIf { it.first == jwe }?.second?.copy() }
            ?.let {
                return it
            }
        /** Null = wrong password. */
        fun open(typed: String): Secret? {
            val password = typed.toByteArray()
            try {
                val key = Motore.openProvisioner(password, jwe)
                keep(k) { g ->
                    g.jwk?.second?.wipe()
                    g.jwk = jwe to key.copy()
                }
                return key
            } catch (e: WrongPassword) {
                return null
            } catch (e: Exception) {
                throw Way.Trouble(T.r("Plancia non sa usare la chiave del provisioner {0}", p.name))
            } finally {
                password.fill(0)
            }
        }
        var wrong = ""
        val saved = k.s("password")
        if (saved.isNotEmpty()) {
            open(saved)?.let {
                return it
            }
            wrong = T.r("La password salvata non va più bene: cambiala nella sessione, in \"Altre opzioni\".") + "\n\n"
        }
        repeat(3) {
            val note = T.r("Serve per il certificato SSH. Resta sul telefono e Plancia la dimentica quando si blocca.")
            // Ten minutes: it may be in a password manager.
            val a =
                r.waitForAnswer(10, closed) {
                    Question(
                        T.r("Password del provisioner {0}", p.name),
                        "$wrong$about\n\n$note",
                        listOf(Question.Field(T.r("Password"), true)),
                        T.r("Continua"),
                        outcome = it,
                    )
                } ?: throw cancelled()
            open(a[0])?.let { key ->
                return key
            }
            wrong = T.r("Password sbagliata: riprova.") + "\n\n"
        }
        throw Way.Trouble(T.r("La password del provisioner {0} è sbagliata", p.name))
    }

    // ---------- in the browser ----------
    /** The time for a whole sign-in, in milliseconds. */
    @Volatile var patience = 600_000L

    /** Authorization code with PKCE, as the step program does. */
    private fun browserToken(p: JSONObject, about: String, closed: () -> Boolean): String {
        fun get(url: String, form: String? = null): Pair<String, String> {
            val site = (Motore.stepCa("indirizzo", "url" to url) as JSONObject).s("sito")
            try {
                val road = Web.Road { h, port -> Way.tcp(h, port, 5000) }
                return request(url, form, "application/x-www-form-urlencoded", road, null, true).body to site
            } catch (e: IOException) {
                throw Way.Trouble(T.r("{0} non risponde: controlla rete o VPN", site))
            }
        }
        val end = System.nanoTime() + patience * 1_000_000
        fun over() = closed() || r.m.isDestroyed || System.nanoTime() > end
        val at = Motore.stepCa("fornitore", "provisioner" to p) as JSONObject
        val described = get(at.s("indirizzo")).first
        val sign = Any()
        var out = false
        val l = Listener(at.getInt("porta"), at.getBoolean("locale"))
        try {
            at.put("porta", l.port)
            val a = Motore.stepCa("accesso", "provisioner" to p, "fornitore" to at, "corpo" to described) as JSONObject
            l.listen(a)
            while (!l.back.isDone) {
                val yes =
                    r.waitForAnswer(10, { l.back.isDone || over() }) {
                        Question(
                            T.r("Accedi nel browser"),
                            a.s("testo") + "\n\n" + about,
                            ok = T.r("Apri la pagina"),
                            danger = !a.getBoolean("buono"),
                            outcome = it,
                        )
                    }
                if (l.back.isDone) break
                // The lock cancels what is on the screen. But whoever is signing in is in the browser, away from here.
                if (yes == null && out && !over() && r.m.archive.state != Archive.State.UNLOCKED) continue
                if (yes == null) throw cancelled()
                openPage(a.s("pagina"))
                // Behind the browser Android could freeze the app, and nobody would hear the answer.
                r.markAlive(sign)
                out = true
            }
            val back = l.back.get()
            back.o("errore")?.let { throw Way.Trouble(it) }
            val form = Motore.stepCa("modulo", "provisioner" to p, "accesso" to a, "codice" to back.s("codice"))
            val (body, site) = get(a.s("gettone"), form as String)
            return checked(site, Motore.stepCa("identita", "accesso" to a, "corpo" to body)).s("gettone")
        } finally {
            l.close()
            // The sign-in to the server still has to follow, and the browser may still be in front.
            if (out) Handler(Looper.getMainLooper()).postDelayed({ if (!r.m.isDestroyed) r.markDead(sign) }, 30_000)
        }
    }

    private fun openPage(url: String) {
        val opened = CompletableFuture<Boolean>()
        r.m.runOnUiThread {
            opened.complete(
                try {
                    val page = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
                    r.m.startActivity(page)
                    true
                } catch (e: ActivityNotFoundException) {
                    false
                }
            )
        }
        if (!opened.get()) throw Way.Trouble(Motore.stepCa("fallito", "perche" to "no_browser") as String)
    }

    /**
     * Where the browser comes back with the code: only on this phone. Other apps can call it too: what counts is
     * decided by the engine. `local` = the address says "localhost", which can also mean ::1.
     */
    private class Listener(port: Int, local: Boolean) : Closeable {
        private val doors = ArrayList<ServerSocket>()
        /** Enough for a browser; a crowd has to wait. */
        private val turns = Semaphore(8)
        val back = CompletableFuture<JSONObject>()
        val port
            get() = doors[0].localPort

        init {
            try {
                doors += ServerSocket(port, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                if (local)
                    try {
                        doors +=
                            ServerSocket(this.port, 50, InetAddress.getByAddress(ByteArray(16).also { it[15] = 1 }))
                    } catch (e: IOException) {
                        // Without IPv6 nobody else can be there either.
                        if ("in use" in e.message.orEmpty()) throw e
                    }
            } catch (e: IOException) {
                close()
                throw Way.Trouble(T.r("La porta {0}, richiesta dal provisioner, è occupata sul telefono", port))
            }
        }

        fun listen(a: JSONObject) {
            for (d in doors) Thread({ receive(d, a) }, "accesso").start()
        }

        private fun receive(door: ServerSocket, a: JSONObject) {
            while (!door.isClosed) {
                turns.acquire()
                val c =
                    try {
                        door.accept()
                    } catch (e: IOException) {
                        turns.release()
                        Thread.sleep(100)
                        continue
                    }
                val serve = Runnable {
                    try {
                        c.use { answer(it, a) }
                    } catch (e: Exception) {
                        /* one that says nothing, or nonsense */
                    } finally {
                        turns.release()
                    }
                }
                try {
                    Thread(serve, "accesso").start()
                } catch (e: OutOfMemoryError) {
                    c.close()
                    turns.release()
                }
            }
        }

        private fun answer(c: Socket, a: JSONObject) {
            val end = System.nanoTime() + 5_000_000_000
            val b = ByteArrayOutputStream()
            val part = ByteArray(8192)
            val input = c.getInputStream()
            while ("\r\n\r\n" !in b.toString("ISO-8859-1")) {
                val left = (end - System.nanoTime()) / 1_000_000
                // The cookies of whatever else runs on 127.0.0.1 come along too.
                if (left <= 0 || b.size() > 65536) return
                c.soTimeout = left.toInt()
                val n = input.read(part)
                if (n < 0) return
                b.write(part, 0, n)
            }
            val o = Motore.stepCa("ritorno", "testa" to Motore.encoded(b.toByteArray()), "accesso" to a) as JSONObject
            try {
                c.getOutputStream().write(o.s("pagina").toByteArray())
                c.shutdownOutput()
            } finally {
                if (o.has("codice") || o.has("errore")) back.complete(o)
            }
        }

        override fun close() = doors.forEach { it.close() }
    }

    private companion object {
        fun request(
            url: String,
            body: String?,
            type: String,
            road: Web.Road,
            trust: SSLContext?,
            named: Boolean,
            secs: Int = 15,
        ): Web.Reply {
            val at = Motore.stepCa("indirizzo", "url" to url) as JSONObject
            return Web.ask(road, trust, named, at.s("host"), at.getInt("porta"), at.s("percorso"), type, body, secs)
        }
    }
}
