package it.plancia.app

import java.util.function.BooleanSupplier
import org.json.JSONObject

/**
 * The certificates for one server of a connection: its own, from a CA of the vault, and the user's next to the key.
 * Same rules as src-tauri/src/ssh.rs; the verdict on a certificate is the engine's.
 */
class ServerCerts(
    private val r: Connections,
    private val prompts: Prompts,
    private val path: ServerPath,
    private val x: JSONObject,
    private val h: Ssh.Hop,
) : Ssh.Certs {
    private val items = path.items
    private val cas = Motore.cas(items, x)
    private val label = "${x.host}:${x.port}"
    private val had = Identity.protection(items, x) == "ca"

    override fun asks() = cas.keys.length() > 0

    override fun unsure() = cas.unsure

    override fun odd(certificate: ByteArray, key: ByteArray) = Motore.odd(certificate, key, cas, x.host)

    /**
     * Once accepted through a CA, that is what counts for this server. The fingerprint isn't saved: versions without
     * CAs may see another key of the same server and would raise a false alarm.
     */
    override fun vouched(known: String?, now: String): Boolean {
        val on =
            when {
                known == now -> true
                // Two customers can have certificates from the same CA: if this is a server saved elsewhere, the
                // question is the usual one, and so is what is remembered.
                Identity.twin(items, x, now) != null -> r.confirmIdentity(x, known, now, items)
                known == null -> true
                // The old key raises the alarm again: perhaps it was changed because someone had stolen it.
                had -> true.also { r.only(x, now) }
                else ->
                    r.waitForAnswer {
                            Question(
                                T.r("La CA \"{0}\" garantisce per {1}, ma la chiave è cambiata", cas.names, label),
                                T.r(
                                    "Se accetti, per questo server conta da ora in poi la CA. Se non ti aspettavi un certificato, annulla: potresti essere nella rete sbagliata.\n\nPrima: {0}\nAdesso: {1}",
                                    known,
                                    now,
                                ),
                                ok = T.r("Mi fido"),
                                danger = true,
                                outcome = it,
                            )
                        }
                        ?.let { r.only(x, now) } != null
            }
        if (on) r.passwordAllowed(x, "ca")
        return on
    }

    override fun trust(known: String?, now: String, odd: String?) = prompts.trust(x, known, now, doubt(odd))

    /**
     * The server showed a plain key: whoever is in the middle can always do that. So where a CA covers it, it is said.
     */
    private fun doubt(odd: String?): Pair<String, Boolean>? {
        if (!asks()) return cas.unsure?.let { it to false }
        val why = if (odd != null) T.r("quello che ha mandato non vale: {0}", odd) else T.r("non ne ha mandato nessuno")
        return T.r(
            "ATTENZIONE: {0} dovrebbe presentarsi con un certificato della CA \"{1}\", ma {2}. Potrebbe rispondere qualcun altro al posto del server: se non sai perché, annulla.",
            label,
            cas.names,
            why,
        ) + (if (had) " " + T.r("Le altre volte ne aveva uno valido.") else "") to true
    }

    override fun before() = asks() && had

    override fun same(certificate: ByteArray, key: ByteArray) =
        odd(certificate, key) == null && Identity.twin(items, x, Ssh.fingerprint(key)) == null

    override fun own(key: ByteArray): Ssh.Cert? {
        if (h.stepCa) return (given ?: r.stepCa.ready(stepCaKey, h.user))?.let(::shown)
        val text = h.certificate ?: return null
        return try {
            shown(Motore.certificate(text, key, h.keyName))
        } catch (e: Exception) {
            Ssh.Cert().apply { why = e.message }
        }
    }

    private fun shown(c: Motore.UserCert) =
        Ssh.Cert().apply {
            type = c.type
            blob = c.bytes
            refused = c.refused
            why = c.why
        }

    private val stepCaKey
        get() = path.stepCa.getValue(h.label)

    /** From the step-ca, for this connection: after a lock it isn't kept anywhere else. */
    private var given: Motore.UserCert? = null

    override fun issue(who: String, key: ByteArray, closed: BooleanSupplier) {
        given = r.stepCa.certificate(prompts, path.vpn, stepCaKey, h.user, who, key) { closed.asBoolean }
    }

    override fun refused() = r.stepCa.forget(stepCaKey, h.user)
}
