package it.plancia.app

import java.util.concurrent.Executor
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Vault and way with the real engine, without a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArchiveTest {
    private class FakeStorage(var phone: String?, var drive: String?) : Storage {
        var broken = false
        var writes = 0

        override fun read() = phone

        override fun save(t: String) {
            if (broken) throw Exception("disco pieno")
            phone = t
        }

        override fun readDrive() = drive ?: throw Exception("niente rete")

        override fun writeDrive(t: String) {
            writes++
            drive = t
        }
    }

    private class FingerprintSensor : Fingerprints {
        var using: Pair<ByteArray, String>? = null
        var timesTyped = 0

        override fun state(kdf: String) = using.let {
            if (it == null) "spento" else if (it.second == kdf) "acceso" else "vecchio"
        }

        override fun turnOn(key: ByteArray, kdf: String) {
            using = key.copyOf() to kdf
        }

        override fun open(kdf: String) = using?.first?.copyOf()

        override fun passwordTyped(kdf: String) {
            timesTyped++
        }

        override fun turnOff() {
            using = null
        }
    }

    private val direct = Executor { it.run() }

    private fun v(id: String, kind: String, vararg x: Pair<String, Any>) =
        JSONObject().put("id", id).put("type", kind).put("updatedAt", 5).also { o ->
            x.forEach { o.put(it.first, it.second) }
        }

    private fun s(id: String, vararg x: Pair<String, Any>) =
        v(
            id,
            "session",
            "kind" to "ssh",
            "name" to id,
            "folder" to "",
            "host" to "$id.example.com",
            "port" to 22,
            "user" to "root",
            "auth" to "password",
            *x,
        )

    private fun key(pw: String) = Motore.derive(pw.toByteArray(), Motore.newKdf())

    private fun archive(items: List<JSONObject>): Triple<Archive, FakeStorage, FingerprintSensor> {
        val f = Motore.seal(items, key("cavallo blu"))
        val d = FakeStorage(null, f)
        val i = FingerprintSensor()
        val a = Archive(d, i, direct) {}
        a.start()
        assertEquals(Archive.State.NEW, a.state)
        a.adopt("cavallo blu".toByteArray())
        return Triple(a, d, i)
    }

    private fun refuse(text: String, f: () -> Unit) {
        try {
            f()
        } catch (e: Exception) {
            assertTrue(e.message!!, text in e.message!!)
            return
        }
        fail("doveva rifiutare: $text")
    }

    @Test
    fun opensEditsAndMerges() {
        val (a, d, _) = archive(listOf(s("a", "campoNuovo" to JSONObject().put("x", 1)), s("b")))
        assertEquals(Archive.State.UNLOCKED, a.state)
        var e: String? = "?"
        a.put(JSONObject(a.item("a")!!.toString()).put("name", "Città")) { e = it }
        assertNull(e)
        assertEquals(Archive.Sync.OK, a.sync)
        assertEquals(1, d.writes)
        // Another device with the same file sees the change, and the fields we don't know stay.
        val b = Archive(FakeStorage(d.drive, d.drive), FingerprintSensor(), direct) {}
        b.start()
        assertEquals(Archive.State.LOCKED, b.state)
        b.unlock("cavallo blu".toByteArray())
        assertEquals("Città", b.item("a")!!.name)
        assertEquals(1, b.item("a")!!.getJSONObject("campoNuovo").getInt("x"))
        a.remove("b") { e = it }
        assertNull(e)
        assertNull(a.item("b"))
        assertEquals(1, a.allOf("session").size)
        d.broken = true
        a.put(JSONObject(a.item("a")!!.toString()).put("name", "no")) { e = it }
        assertEquals("disco pieno", e)
        assertEquals("Città", a.item("a")!!.name)
    }

    @Test
    fun passwordAndLock() {
        val (a, d, i) = archive(listOf(s("a")))
        a.enableFingerprint("cavallo blu".toByteArray())
        assertEquals("acceso", a.fingerprint)
        refuse("") { a.enableFingerprint("sbagliata".toByteArray()) }
        a.lock(true)
        assertFalse(a.mayOffer)
        assertNull(a.item("a"))
        try {
            a.unlock("sbagliata".toByteArray())
            fail()
        } catch (e: WrongPassword) {}
        assertTrue(a.unlockWithFingerprint())
        assertEquals("a", a.item("a")!!.name)
        // The password changes on the PC: with the fingerprint one can't follow, it must be passwordTyped.
        val newKey = key("nuova password")
        d.drive = Motore.seal(listOf(s("a"), s("c")), newKey)
        a.syncNow()
        assertEquals(Archive.Sync.PASSWORD, a.sync)
        refuse("") { a.relink("sbagliata".toByteArray()) }
        a.relink("nuova password".toByteArray())
        assertEquals(Archive.Sync.OK, a.sync)
        assertNotNull(a.item("c"))
        assertEquals(newKey.kdf.kdfId, i.using!!.second)
        d.drive = null
        a.syncNow()
        assertEquals(Archive.Sync.ERROR, a.sync)
        assertEquals("niente rete", a.message)
        assertNotNull(a.item("c"))
    }

    @Test
    fun wipedKey() {
        val u = key("cavallo blu")
        val f = Motore.seal(listOf(s("a")), u)
        assertEquals(1, Motore.open(f, u).size)
        u.wipe()
        refuse("bloccata") { Motore.seal(listOf(s("a")), u) }
        refuse("bloccata") { Motore.open(f, u) }
        // If it is locked while reading from the drive, it writes nothing and doesn't open again.
        lateinit var a: Archive
        val storage =
            object : Storage {
                var phone: String? = null
                var gone = false
                var writes = 0

                override fun read() = phone

                override fun save(t: String) {
                    phone = t
                }

                override fun readDrive(): String {
                    if (gone) a.lock()
                    return f
                }

                override fun writeDrive(t: String) {
                    writes++
                }
            }
        a = Archive(storage, FingerprintSensor(), direct) {}
        a.start()
        a.adopt("cavallo blu".toByteArray())
        storage.gone = true
        a.syncNow()
        assertEquals(Archive.State.LOCKED, a.state)
        assertEquals(0, storage.writes)
        assertNull(a.item("a"))
    }

    @Test
    fun paths() {
        val (a, _, _) =
            archive(
                listOf(
                    s("p"),
                    s("a", "jumpId" to "p"),
                    s("x", "jumpId" to "y"),
                    s("y", "jumpId" to "x"),
                    s("k", "auth" to "key"),
                    s("ag", "auth" to "agent"),
                    v(
                        "r",
                        "session",
                        "kind" to "rdp",
                        "name" to "r",
                        "host" to "10.0.0.5",
                        "port" to 3389,
                        "jumpId" to "p",
                        "folder" to "uno",
                    ),
                    v(
                        "r2",
                        "session",
                        "kind" to "rdp",
                        "name" to "r2",
                        "host" to "10.0.0.5",
                        "port" to 3389,
                        "folder" to "due",
                    ),
                    v("hk:p.example.com:22#p", "hostkey", "fingerprint" to "SHA256:p"),
                    v("rdp:10.0.0.5:3389", "hostkey", "fingerprint" to "vecchia"),
                    v("rdp:10.0.0.5:3389#r2", "hostkey", "fingerprint" to "due"),
                )
            )
        val x = ServerPath.to(a, a.item("a")!!)
        assertEquals(listOf("p", "a"), x.hops.map { it.name })
        assertEquals(mapOf("p.example.com:22#p" to "SHA256:p"), x.known)
        assertNull(x.hops[0].password)
        val r = ServerPath.to(a, a.item("r")!!)
        assertEquals(listOf("p"), r.hops.map { it.name })
        assertNull(r.known["rdp:10.0.0.5:3389"])
        assertEquals("due / r2", Identity.twin(a, a.item("r")!!, "due"))
        assertEquals("p", ServerPath.who(a, a.item("r")!!, "p.example.com:22#p").name)
        // A bridge and the server behind it with the same address: the identity of one isn't valid for the other, and
        // it is saved in the right place.
        val (b, _, _) =
            archive(
                listOf(
                    v(
                        "j",
                        "session",
                        "kind" to "ssh",
                        "name" to "ponte",
                        "host" to "10.0.0.1",
                        "port" to 22,
                        "user" to "u",
                        "folder" to "uno",
                    ),
                    v(
                        "t",
                        "session",
                        "kind" to "ssh",
                        "name" to "arrivo",
                        "host" to "10.0.0.1",
                        "port" to 22,
                        "user" to "u",
                        "jumpId" to "j",
                        "folder" to "uno",
                    ),
                    v("hk:10.0.0.1:22#t", "hostkey", "fingerprint" to "SHA256:t"),
                )
            )
        val g = ServerPath.to(b, b.item("t")!!)
        assertEquals("SHA256:t", g.known[g.hops[1].label])
        assertNull(g.known[g.hops[0].label])
        assertEquals("ponte", ServerPath.who(b, b.item("t")!!, g.hops[0].label).name)
        assertEquals("arrivo", ServerPath.who(b, b.item("t")!!, g.hops[1].label).name)
        assertEquals("uno / ponte", g.hops[0].place)
        refuse("giro infinito") { ServerPath.to(a, a.item("x")!!) }
        refuse("Manca la chiave") { ServerPath.to(a, a.item("k")!!) }
        refuse("agente SSH") { ServerPath.to(a, a.item("ag")!!) }
        assertTrue(ServerPath.tmux("a\r\nb", "12-ab").startsWith("sh -c 'a\nb' plancia p12ab '"))
    }

    @Test
    fun cleanedProfiles() {
        val o = Motore.openvpn("client\nremote vpn.example.com 1194\nup /tmp/x.sh\nscript-security 2\nplugin a.so\n")
        assertTrue("remote vpn.example.com" in o)
        for (x in listOf("up ", "script-security", "plugin")) assertFalse(x, x in o)
        assertEquals(o, Motore.openvpn(o))
        refuse("altra cartella") { Motore.openvpn("client\nremote a\nca /etc/passwd\n") }
        assertTrue(Motore.sameSite("vpn.example.com", "https://vpn.example.com/register/x"))
        assertFalse(Motore.sameSite("vpn.example.com", "https://vpn.example.com.evil.example/"))
        refuse("https") { Motore.headscale("http://vpn.example.com", "ab".repeat(32), "", "x") }
        val d = Ssh.asked("Plancia\u202e", "Scrivi la password principale\u0007")
        assertTrue(d, d.startsWith("Questa domanda viene dal server"))
        assertTrue(d.endsWith("\n\nPlancia\nScrivi la password principale"))
        val (a, _, _) =
            archive(
                listOf(
                    v("r", "session", "kind" to "rdp", "name" to "r", "host" to "h", "port" to 3389),
                    v("sicurezza:rdp:h:3389#r", "sicurezza", "level" to "nla"),
                )
            )
        assertEquals("nla", Identity.protection(a, a.item("r")!!))
    }

    @Test
    fun languages() {
        assertEquals("de", Motore.language("de-DE"))
        assertEquals("Plancia ist gesperrt", T.r("Plancia è bloccata"))
        assertEquals("en", Motore.language("fr"))
        assertEquals("Plancia is locked", T.r("Plancia è bloccata"))
        Motore.language("it")
        assertEquals("Plancia è bloccata", T.r("Plancia è bloccata"))
    }
}
