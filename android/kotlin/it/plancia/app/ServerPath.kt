package it.plancia.app

import org.json.JSONObject

/** A text field: missing and null count as "". */
fun JSONObject.s(k: String): String = if (isNull(k)) "" else optString(k)

/** Like `s`, but null if the field isn't there: an empty password is different from one that isn't saved. */
fun JSONObject.o(k: String): String? = if (isNull(k)) null else optString(k)

val JSONObject.id
    get() = s("id")
val JSONObject.kind
    get() = s("kind")
val JSONObject.name
    get() = s("name")
val JSONObject.host
    get() = s("host")
val JSONObject.port
    get() = optInt("port")
/** What speaks SSH: here Mosh opens like normal SSH, with the same data. */
val JSONObject.ssh
    get() = kind == "ssh" || kind == "sftp" || kind == "mosh"

/** Entries of the vault. */
interface Items {
    fun allOf(kind: String): List<JSONObject>

    fun item(id: String?): JSONObject?
}

/**
 * What the rules on identities look at, as it was when a connection started: a lock halfway empties the vault, but it
 * must not change who is recognised. Without passwords and keys.
 */
private class Then(a: Items) : Items {
    private val items =
        a.allOf("session").map {
            JSONObject(it, arrayOf("id", "type", "name", "kind", "host", "port", "folder", "vpnId", "jumpId"))
        } + listOf("hostkey", "sicurezza", "hostca").flatMap(a::allOf)

    override fun allOf(kind: String) = items.filter { it.s("type") == kind }

    override fun item(id: String?) = items.find { it.id == id }
}

/**
 * Which server an identity already accepted belongs to: same rules as src-tauri/src/ident.rs. Each session has its own,
 * because two customers can have a server at the same address.
 */
object Identity {
    /** Up to 0.5.8 only the address counted. */
    private fun oldKey(x: JSONObject) = "${if (x.ssh) "hk" else x.kind}:${x.host}:${x.port}"

    fun keyOf(x: JSONObject) = "${oldKey(x)}#${x.id}"

    /** Same group and same way: it is the same server saved twice, for example SSH and SFTP. */
    private fun sameWay(a: JSONObject, b: JSONObject) = listOf("folder", "vpnId", "jumpId").all { a.s(it) == b.s(it) }

    private fun sameAddress(a: Items, x: JSONObject) =
        a.allOf("session").filter { it.id != x.id && oldKey(it) == oldKey(x) }

    /**
     * Which protection this server has already used: "nla" = the password never arrives in the clear, "tls" or "chiaro"
     * = the user agreed to do without, "ca" = SSH, it had a valid certificate. The same entries as the PC.
     */
    fun protection(a: Items, x: JSONObject) = a.item("sicurezza:" + keyOf(x))?.o("level")

    private fun savedFingerprint(a: Items, id: String) = a.item(id)?.o("fingerprint")

    /**
     * Fingerprint already accepted. The old one, tied to the address alone, is valid if no other saved server has the
     * same one.
     */
    fun known(a: Items, x: JSONObject): String? {
        val l = sameAddress(a, x)
        val neighbours = l.filter { sameWay(x, it) }
        return savedFingerprint(a, keyOf(x))
            ?: neighbours.firstNotNullOfOrNull { savedFingerprint(a, keyOf(it))?.ifEmpty { null } }
            ?: if (neighbours.size == l.size) savedFingerprint(a, oldKey(x)) else null
    }

    /** The entries that would still let another key in: its own, those that share it, and the old one. */
    fun others(a: Items, x: JSONObject, fingerprint: String) =
        (sameAddress(a, x).filter { sameWay(x, it) }.map(::keyOf) + keyOf(x) + oldKey(x)).filter {
            savedFingerprint(a, it).let { k -> k != null && k != fingerprint }
        }

    /** Another saved server, at the same address but elsewhere, that has exactly this identity. */
    fun twin(a: Items, x: JSONObject, now: String) =
        sameAddress(a, x)
            .find { !sameWay(x, it) && savedFingerprint(a, keyOf(it)) == now }
            ?.let { if (it.s("folder").isEmpty()) it.name else "${it.s("folder").replace("/", " / ")} / ${it.name}" }
}

/**
 * Everything needed to reach a server: SSH bridges from the first to be reached, known identities and VPN. For SSH the
 * last of the bridges is the server itself. `stepCa` = the keys that take their certificates from a step-ca.
 */
class ServerPath(
    val known: Map<String, String>,
    val vpn: Vpn.Profile?,
    val hops: List<Ssh.Hop>,
    val items: Items,
    val stepCa: Map<String, JSONObject> = emptyMap(),
) {
    companion object {
        /**
         * What the Java part calls a server when it asks about its identity. For SSH there is the session too: a bridge
         * and the server behind it can have the same address, and the identity of one must not be valid for the other.
         */
        fun labelOf(h: JSONObject) = if (h.ssh) "${h.host}:${h.port}#${h.id}" else "${h.kind}:${h.host}:${h.port}"

        /** The server of this way (the last one or a bridge) that the Java part is talking about. */
        fun who(a: Items, s: JSONObject, label: String): JSONObject {
            var h: JSONObject? = s
            var n = 0
            while (h != null && n++ < 7) {
                if (labelOf(h) == label) return h
                h = a.item(h.o("jumpId"))
            }
            return s
        }

        private fun chain(a: Archive, s: JSONObject): ArrayDeque<JSONObject> {
            val l = ArrayDeque(listOf(s))
            while (l.first().s("jumpId").isNotEmpty()) {
                val j = a.item(l.first().s("jumpId"))
                if (j == null || j.kind != "ssh") throw Exception(T.r("Il server ponte non esiste più"))
                if (l.any { it.id == j.id } || l.size > 5)
                    throw Exception(T.r("I server ponte formano un giro infinito"))
                l.addFirst(j)
            }
            return l
        }

        fun to(a: Archive, s: JSONObject): ServerPath {
            val l = chain(a, s)
            val known = HashMap<String, String>()
            for (h in l) Identity.known(a, h)?.let { known[labelOf(h)] = it }
            val vpn = vpn(a, l.first(), s)
            if (!s.ssh) l.removeLast()
            val hops = l.map { hop(a, it) }
            val stepCa = l.filterIndexed { i, _ -> hops[i].stepCa }.associate { labelOf(it) to a.item(it.o("keyId"))!! }
            return ServerPath(known, vpn, hops, Then(a), stepCa)
        }

        /** The VPN of a connection: that of the first bridge or, if it has none, its own. */
        fun vpn(a: Archive, s: JSONObject) = vpn(a, chain(a, s).first(), s)

        private fun vpn(a: Archive, first: JSONObject, s: JSONObject): Vpn.Profile? {
            val vpnId = first.s("vpnId").ifEmpty { s.s("vpnId") }
            if (vpnId.isEmpty()) return null
            val v = a.item(vpnId) ?: throw Exception(T.r("La VPN scelta non esiste più: modificala nella sessione"))
            return Vpn.Profile().apply {
                id = v.id
                name = v.name
                always = v.optBoolean("always")
                user = v.s("user")
                password = v.s("password")
                wireguard = v.kind == "wireguard"
                headscale = v.kind == "headscale"
                if (headscale)
                    conf = Motore.headscale(v.s("server"), v.s("config"), v.s("password"), android.os.Build.MODEL ?: "")
                else if (wireguard) {
                    val (c, d) = Motore.wireguard(v.s("config"))
                    conf = c
                    dns = d
                }
                // Cleaned at every start, not only when it is added: it can come from a shared vault.
                else conf = Motore.openvpn(v.s("config"))
                if (headscale) own = java.util.function.Predicate { Motore.sameSite(v.s("server"), it) }
            }
        }

        private fun hop(a: Archive, h: JSONObject): Ssh.Hop {
            val auth = h.s("auth")
            if (auth == "agent")
                throw Exception(
                    T.r("\"{0}\" usa l'agente SSH del PC: sul telefono serve una password o una chiave", h.name)
                )
            val k =
                if (auth != "key") null
                else a.item(h.o("keyId")) ?: throw Exception(T.r("Manca la chiave di \"{0}\"", h.name))
            val keyItem = k?.s("privateKey")
            if (keyItem != null && !keyItem.startsWith("PuTTY-User-Key") && !keyItem.contains("PRIVATE KEY"))
                throw Exception(T.r("Formato della chiave non riconosciuto"))
            return Ssh.Hop().apply {
                label = labelOf(h)
                place = if (h.s("folder").isEmpty()) h.name else "${h.s("folder").replace("/", " / ")} / ${h.name}"
                host = h.host
                port = h.port
                user = h.s("user")
                name = h.name
                legacy = h.optBoolean("legacy")
                password = h.o("password")
                key = keyItem
                passphrase = k?.o("passphrase")
                stepCa = k?.optJSONObject("stepCa") != null
                certificate = if (stepCa) null else k?.o("certificate")
                keyName = k?.name
            }
        }

        /** The command that reopens this tab's tmux session: the same as src-tauri/src/term.rs. */
        fun tmux(script: String, id: String) =
            "sh -c '${script.replace("\r", "")}' plancia p${id.replace(Regex("[^A-Za-z0-9]"), "").take(12)} '${T.r("tmux non è installato su questo server: se cade la linea il lavoro non si può riprendere").replace("'", "'\\''")}'"
    }
}
