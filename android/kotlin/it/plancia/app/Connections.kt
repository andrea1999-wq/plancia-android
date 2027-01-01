package it.plancia.app

import java.util.concurrent.*
import org.json.JSONObject

/**
 * Connections in progress and the questions they ask. The real connections are in the Java classes (Ssh, Way, Vpn…).
 */
class Connections(val m: MainActivity) {
    private val alive = HashSet<Any>()
    /** Connections without a screen, for a single command. */
    private val brief = HashSet<Ssh>()
    private var over = false
    val stepCa = StepCa(this)

    /** While one is alive, a service keeps the app running in the background too. */
    fun markAlive(x: Any) {
        synchronized(alive) { alive.add(x) }
        count()
    }

    fun markDead(x: Any) {
        if (synchronized(alive) { alive.remove(x) }) count()
    }

    /** Whoever is late after the window has gone must not count for the next one. */
    private fun count() {
        m.runOnUiThread {
            if (!m.isDestroyed) KeepAlive.set(m.applicationContext, synchronized(alive) { alive.size })
        }
    }

    /** Is anything connected or about to be? */
    val busy
        get() =
            m.openSessions.isNotEmpty() ||
                synchronized(alive) { alive.isNotEmpty() } ||
                synchronized(brief) { brief.isNotEmpty() } ||
                Vpn.busy()

    /** The window goes, perhaps for another vault: nothing stays connected, not even what is still signing in. */
    fun end() {
        synchronized(brief) {
                over = true
                brief.toList()
            }
            .forEach { Thread { it.close() }.start() }
        stepCa.forgetAll()
        Vpn.stopAll()
        KeepAlive.set(m.applicationContext, 0)
    }

    /**
     * Shows a question and waits for the answer off the main thread. null = cancelled, or nobody answered in these
     * minutes, or it is no longer needed, or the app's window is gone.
     */
    fun waitForAnswer(
        minutes: Long = 3,
        over: () -> Boolean = { false },
        perform: ((List<String>?) -> Unit) -> Question,
    ): List<String>? {
        val r = CompletableFuture<List<String>?>()
        val d = perform { r.complete(it) }
        m.runOnUiThread { m.ask(d) }
        val end = System.nanoTime() + TimeUnit.MINUTES.toNanos(minutes)
        while (System.nanoTime() < end && !over() && !m.isDestroyed) try {
            return r.get(200, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            /* not yet */
        }
        m.runOnUiThread { m.withdraw(d) }
        return null
    }

    /**
     * Confirmation of a server's identity. If the answer is yes it is remembered in the vault. `doubt` = something to
     * say first; true = it is alarming.
     */
    fun confirmIdentity(
        s: JSONObject,
        known: String?,
        now: String,
        items: Items = m.archive,
        doubt: Pair<String, Boolean>? = null,
    ): Boolean {
        val label = "${s.host}:${s.port}"
        val other = Identity.twin(items, s, now)
        val what =
            when (s.kind) {
                "rdp" -> T.r("Il certificato RDP")
                "ftp" -> T.r("Il certificato FTPS")
                "vnc" -> T.r("La chiave del server VNC")
                else -> T.r("La chiave SSH")
            }
        val text =
            (if (doubt == null) "" else doubt.first + "\n\n") +
                (if (other == null) ""
                else
                    T.r(
                        "ATTENZIONE: sta rispondendo il server già salvato come \"{0}\". Se \"{1}\" è un altro server, annulla: sei nella rete sbagliata.",
                        other,
                        s.name,
                    ) + "\n\n") +
                if (known != null)
                    T.r(
                        "Potrebbe rispondere qualcun altro al posto del server: se accetti, riceve la tua password.\n\nAccetta solo se sai perché è cambiata (server reinstallato o certificato rifatto da te o da chi lo gestisce). Se non lo sai, annulla e chiedi.\n\nPrima: {0}\nAdesso: {1}",
                        known,
                        now,
                    )
                else T.r("{0}:\n{1}\n\nSe puoi, confrontala con quella del server.", what, now)
        val on =
            waitForAnswer {
                Question(
                    if (known != null) T.r("ATTENZIONE: l'identità di {0} è cambiata", label)
                    else T.r("Prima connessione a {0}", label),
                    text,
                    ok = if (known != null) T.r("Accetta la nuova identità") else T.r("Mi fido"),
                    danger = known != null || other != null || doubt?.second == true,
                    outcome = it,
                )
            } != null
        if (on) remember(s, now)
        return on
    }

    private fun write(o: JSONObject) = m.runOnUiThread {
        if (m.archive.state == Archive.State.UNLOCKED)
            m.archive.put(o.put("updatedAt", 0)) { e -> if (e != null) m.tell(e) }
    }

    fun remember(s: JSONObject, now: String) =
        write(JSONObject().put("id", Identity.keyOf(s)).put("type", "hostkey").put("fingerprint", now))

    /**
     * The user let a CA take the place of this fingerprint: from now on that key raises the alarm again, here and in
     * the sessions that share it.
     */
    fun forget(s: JSONObject, fingerprint: String) =
        m.runOnUiThread {
            if (m.archive.state == Archive.State.UNLOCKED)
                for (id in Identity.entries(m.archive, s, fingerprint)) m.archive.remove(id) { e ->
                    if (e != null) m.tell(e)
                }
        }

    fun passwordAllowed(s: JSONObject, how: String) {
        if (Identity.protection(m.archive, s) != how)
            write(JSONObject().put("id", "sicurezza:" + Identity.keyOf(s)).put("type", "sicurezza").put("level", how))
    }

    private fun confirmRisk(title: String, text: String) {
        waitForAnswer { Question(title, text, ok = T.r("Continua lo stesso"), danger = true, outcome = it) }
            ?: throw Way.Trouble(T.r("Annullato"))
    }

    /** Before sending anything to a VNC server: `kind` is the sign-in about to be used. */
    fun vnc(s: JSONObject, known: String?, kind: Int) {
        if (kind != 6 && known != null)
            throw Way.Trouble(
                T.r(
                    "{0} prima cifrava la connessione e si faceva riconoscere, adesso no: qualcuno potrebbe essersi messo in mezzo. La password non è stata inviata. Se il cambio è voluto, crea di nuovo la sessione.",
                    s.name,
                )
            )
        if (kind in Vnc.NO_IDENTITY && Identity.protection(m.archive, s) !in setOf("chiaro", "anonimo")) {
            confirmRisk(
                T.r("Mandare la password a {0} senza sapere chi risponde?", s.name),
                T.r(
                    "Questo server VNC cifra utente e password, ma non dimostra chi è: chi si mette in mezzo può riceverli. Continua solo dentro una VPN, attraverso un server ponte o in una rete di cui ti fidi."
                ),
            )
            return passwordAllowed(s, "anonimo")
        }
        if (kind !in Vnc.IN_CLEAR || Identity.protection(m.archive, s) == "chiaro") return
        confirmRisk(
            T.r("Mandare la password a {0} senza cifratura?", s.name),
            T.r(
                "Questo server VNC può ricevere utente e password solo in chiaro: chi sta sulla stessa rete può leggerli, e non si può sapere se risponde davvero lui. Continua solo dentro una VPN, attraverso un server ponte o in una rete di cui ti fidi."
            ),
        )
        passwordAllowed(s, "chiaro")
    }

    /**
     * Without NLA the password reaches whoever answers in readable form: someone in the middle could remove NLA from
     * the choice precisely for this.
     */
    fun nla(s: JSONObject, use: Boolean) {
        if (use) return passwordAllowed(s, "nla")
        when (Identity.protection(m.archive, s)) {
            "tls" -> return
            "nla" ->
                throw Way.Trouble(
                    T.r(
                        "{0} prima proteggeva la password con NLA e adesso dice di non saperlo fare: qualcuno potrebbe essersi messo in mezzo. La password non è stata inviata. Se il cambio è voluto, crea di nuovo la sessione.",
                        s.name,
                    )
                )
        }
        confirmRisk(
            T.r("Collegarsi a {0} senza NLA?", s.name),
            T.r(
                "Questo server non usa NLA (autenticazione a livello di rete): la tua password arriva leggibile a chi risponde. È normale con xrdp su Linux. Con un server Windows no: annulla e controlla."
            ),
        )
        passwordAllowed(s, "tls")
    }

    /** A command on a server connected to only for this. */
    fun runRemote(s: JSONObject, script: String, seconds: Int): Ssh.Out {
        val g = ServerPath.to(m.archive, s)
        val x = Ssh(Prompts(this, s, g), g.vpn)
        synchronized(brief) {
            if (over) throw Way.Trouble(T.r("Annullato"))
            brief.add(x)
        }
        try {
            x.join(g.hops)
            return x.exec(script, seconds)
        } finally {
            x.close()
            synchronized(brief) { brief.remove(x) }
        }
    }

    /**
     * Turns on a machine that is off. The signal doesn't leave its network: with a bridge server, that one sends it.
     */
    fun turnOn(s: JSONObject) =
        m.work({
            val mac = mac(s.s("mac")) ?: throw Exception(T.r("Scrivi l'indirizzo MAC nella sessione"))
            if (s.s("jumpId").isEmpty()) Wake.send(mac, s.host, 9)
            else {
                val j = m.archive.item(s.s("jumpId")) ?: throw Exception(T.r("Il server ponte non esiste più"))
                val bridge = JSONObject(j.toString())
                if (bridge.s("vpnId").isEmpty()) bridge.put("vpnId", s.s("vpnId"))
                val e = Panels.failure(runRemote(bridge, Panels.turnOn(mac), 30))
                if (e.isNotEmpty()) throw Exception(T.r("{0} non è riuscito a mandare il segnale: {1}", j.name, e))
            }
        }) {
            m.tell(
                T.r("Segnale di accensione mandato a {0}: può metterci qualche minuto", s.name) +
                    if (s.s("jumpId").isEmpty()) ". " + T.r("Funziona solo se il telefono è nella sua rete.") else ""
            )
        }

    companion object {
        /** Indirizzo MAC in forma aa:bb:cc:dd:ee:ff, o null. */
        fun mac(t: String): String? =
            t.trim().lowercase().replace(Regex("[:.\\-\\s]"), "").let {
                if (Regex("[0-9a-f]{12}").matches(it) && !Regex("0{12}|f{12}").matches(it))
                    it.chunked(2).joinToString(":")
                else null
            }
    }
}

/** Who answers the questions of a connection to `s`. */
open class Prompts(
    private val r: Connections,
    private val s: JSONObject,
    private val path: ServerPath,
    private val onStep: (String) -> Unit = {},
) : Ssh.Ui {
    override fun known(label: String) = path.known[label]

    private fun who(label: String) = ServerPath.who(path.items, s, label)

    override fun trust(label: String, known: String?, now: String) = trust(who(label), known, now, null)

    fun trust(x: JSONObject, known: String?, now: String, doubt: Pair<String, Boolean>?): Boolean {
        if (!r.confirmIdentity(x, known, now, path.items, doubt)) return false
        // Confirmed by hand: a CA has to ask again before another key takes its place.
        if (Identity.protection(r.m.archive, x) == "ca") r.passwordAllowed(x, "a mano")
        return true
    }

    override fun certs(h: Ssh.Hop) =
        if (h.certificate == null && !h.stepCa && path.items.allOf("hostca").isEmpty()) null
        else ServerCerts(r, this, path, who(h.label), h)

    override fun renewed(label: String, now: String) = r.remember(who(label), now)

    override fun open(label: String) = Identity.protection(r.m.archive, who(label)) == "pubblico"

    override fun settled(label: String, open: Boolean) =
        r.passwordAllowed(who(label), if (open) "pubblico" else "a mano")

    override fun ask(title: String, text: String?, labels: Array<String>, secret: BooleanArray) =
        r.waitForAnswer {
                Question(
                    title,
                    text ?: "",
                    labels.mapIndexed { i, l -> Question.Field(l, secret[i]) },
                    if (labels.isEmpty()) T.r("Continua") else T.r("Accedi"),
                    outcome = it,
                )
            }
            ?.toTypedArray()

    override fun data(text: String) {}

    override fun closed(why: String) {}

    override fun route(vpn: String) = onStep(vpn)
}
