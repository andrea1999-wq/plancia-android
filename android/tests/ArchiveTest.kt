package it.plancia.app

import java.util.Collections
import java.util.concurrent.*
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
        @Volatile var broken = false
        var writes = 0
        /** What was on the phone when the file chosen became the vault's. */
        val kept = ArrayList<String?>()
        /** What happens in the middle of a save, and while the drive is being read. */
        @Volatile var onSave = {}
        @Volatile var onRead = {}

        override fun read() = phone

        override fun save(t: String, first: () -> Unit) {
            onSave()
            if (broken) throw Exception("disco pieno")
            first()
            phone = t
        }

        override fun keep() {
            kept += phone
        }

        override fun readDrive(): String {
            onRead()
            return drive ?: throw Exception("niente rete")
        }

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

    // ---------- the phone doesn't wait for the drive ----------
    /** As in the app: one thread for the drive, one for the phone. */
    private inner class Busy(vararg items: JSONObject) {
        val d = FakeStorage(null, Motore.seal(items.toList(), key("cavallo blu")))
        private val drive = Executors.newSingleThreadExecutor()
        private val phone = Executors.newSingleThreadExecutor()
        val a = Archive(d, FingerprintSensor(), drive, phone) {}
        val outcomes: MutableList<String?> = Collections.synchronizedList(ArrayList())

        init {
            a.start()
            a.adopt("cavallo blu".toByteArray())
        }

        fun later(perform: () -> Unit) = drive.execute(perform)

        fun put(x: JSONObject) = a.put(x) { outcomes += it }

        /** Whoever asked is told a moment after the save. */
        fun told(vararg what: String?) {
            val end = System.currentTimeMillis() + 20000
            while (outcomes.size < what.size && System.currentTimeMillis() < end) Thread.sleep(5)
            assertEquals(what.toList(), outcomes.toList())
        }

        /** Everything that was still under way is over. */
        fun end() =
            listOf(drive, phone).forEach {
                it.shutdown()
                assertTrue(it.awaitTermination(20, TimeUnit.SECONDS))
            }

        fun onPhone(pw: String = "cavallo blu") = inside(d.phone!!, pw)
    }

    private fun inside(f: String, pw: String) =
        Motore.open(f, Motore.derive(pw.toByteArray(), Motore.kdf(f)))
            .filter { !it.optBoolean("deleted") }
            .map { it.name }
            .toSet()

    /** Stops the first who passes, and says so. */
    private class Gate : () -> Unit {
        private val came = CountDownLatch(1)
        private val open = CountDownLatch(1)

        override fun invoke() {
            came.countDown()
            assertTrue(open.await(20, TimeUnit.SECONDS))
        }

        fun waits() = assertTrue(came.await(20, TimeUnit.SECONDS))

        fun open() = open.countDown()

        fun openSoon() = Thread {
            Thread.sleep(300)
            open()
        }
            .start()
    }

    @Test
    fun savedWhileTheDriveIsSlow() {
        val x = Busy(s("a"))
        val gate = Gate()
        x.d.onRead = gate
        x.later { x.a.syncNow() }
        gate.waits()
        val first = CompletableFuture<String?>()
        x.a.put(s("nuova")) { first.complete(it) }
        assertNull(first.get(10, TimeUnit.SECONDS))
        assertEquals(setOf("a", "nuova"), x.onPhone())
        // Changed and locked at once.
        x.put(s("dopo"))
        x.a.lock(true)
        assertEquals(setOf("a", "nuova", "dopo"), x.onPhone())
        x.told(null)
        assertEquals(Archive.State.LOCKED, x.a.state)
        // The one that was waiting writes nowhere any more, neither here nor on the drive.
        val phone = x.d.phone
        gate.open()
        x.end()
        assertEquals(phone to 0, x.d.phone to x.d.writes)
        // And the next time the drive has it too.
        val b = Archive(x.d, FingerprintSensor(), direct) {}
        b.start()
        b.unlock("cavallo blu".toByteArray())
        assertEquals(setOf("a", "nuova", "dopo"), inside(x.d.drive!!, "cavallo blu"))
    }

    /** Locked so soon that nobody has had the time to write anything: the lock does it. */
    @Test
    fun lockedBeforeItsTurn() {
        val d = FakeStorage(null, Motore.seal(listOf(s("a"), s("b")), key("cavallo blu")))
        val jobs = ArrayList<Runnable>()
        val a = Archive(d, FingerprintSensor(), { jobs += it }, { jobs += it }) {}
        a.start()
        a.adopt("cavallo blu".toByteArray())
        val outcomes = ArrayList<String?>()
        a.put(s("nuova")) { outcomes += it }
        a.remove("b") { outcomes += it }
        a.lock()
        assertEquals(setOf("a", "nuova"), inside(d.phone!!, "cavallo blu"))
        assertEquals(listOf<String?>(null, null), outcomes)
        val phone = d.phone
        jobs.forEach { it.run() }
        assertEquals(phone to 0, d.phone to d.writes)
        assertEquals(2, outcomes.size)
    }

    /** What comes from the drive is being written, and meanwhile something is changed: nothing of either is lost. */
    @Test
    fun savedWhileMerging() {
        for (locks in listOf(false, true)) {
            val x = Busy(s("a"), s("b"))
            val kdf = Motore.kdf(x.d.drive!!)
            x.d.drive =
                Motore.seal(listOf(s("a"), s("b"), s("dal-pc")), Motore.derive("cavallo blu".toByteArray(), kdf))
            val gate = Gate()
            x.d.onSave = gate
            x.later { x.a.syncNow() }
            gate.waits()
            x.put(s("nuova"))
            x.a.remove("b") { x.outcomes += it }
            gate.openSoon()
            val all = setOf("a", "dal-pc", "nuova")
            if (locks) {
                x.a.lock()
                assertEquals(all, x.onPhone())
            }
            x.end()
            assertEquals(all, x.onPhone())
            x.told(null, null)
            if (!locks) assertEquals(all, x.a.allOf("session").map { it.name }.toSet())
        }
    }

    /** The same while the vault moves to the new password: nothing goes back to the old one. */
    @Test
    fun savedWhileThePasswordChanges() {
        val x = Busy(s("a"))
        x.d.drive = Motore.seal(listOf(s("a"), s("dal-pc")), key("nuova password"))
        val gate = Gate()
        x.d.onSave = gate
        x.later { x.a.relink("nuova password".toByteArray()) }
        gate.waits()
        x.put(s("nuova"))
        gate.openSoon()
        x.a.lock()
        assertEquals(setOf("a", "dal-pc", "nuova"), x.onPhone("nuova password"))
        x.end()
        assertEquals(setOf("a", "dal-pc", "nuova"), x.onPhone("nuova password"))
        x.told(null)
    }

    /** The phone can't save: whoever asked is told, locked or not, and nothing is left halfway. */
    @Test
    fun notSaved() {
        val x = Busy(s("a"))
        val before = x.d.phone
        x.d.broken = true
        val gate = Gate()
        x.d.onSave = gate
        x.put(s("a").put("name", "uno"))
        gate.waits()
        x.put(s("a").put("name", "due"))
        x.put(s("b"))
        gate.openSoon()
        x.a.lock()
        x.told(*Array(3) { "disco pieno" })
        x.d.onSave = {}
        x.a.unlock("cavallo blu".toByteArray())
        assertEquals(listOf("a"), x.a.allOf("session").map { it.name })
        x.put(s("a").put("name", "uno"))
        x.put(s("a").put("name", "due"))
        x.end()
        x.told(*Array(5) { "disco pieno" })
        assertEquals(listOf("a"), x.a.allOf("session").map { it.name })
        assertEquals(before to 0, x.d.phone to x.d.writes)
    }

    /** Changed again before the first change has failed: what wasn't saved doesn't come back, not even on the drive. */
    @Test
    fun notSavedTwice() {
        for (id in listOf("a", "nuova")) for (removes in listOf(false, true)) for (freed in listOf(false, true)) {
            val x = Busy(s("a"))
            val before = x.d.phone
            x.d.broken = true
            val (first, second) = Gate() to Gate()
            x.d.onSave = first
            x.put(s(id, "name" to "uno"))
            first.waits()
            x.put(s(id, "name" to "due"))
            if (removes) x.a.remove(id) { x.outcomes += it }
            val n = if (removes) 2 else 1
            x.d.onSave = second
            first.open()
            x.told("disco pieno")
            second.waits()
            x.d.broken = !freed
            second.open()
            x.told("disco pieno", *Array(n) { if (freed) null else "disco pieno" })
            x.d.broken = false
            x.later { x.a.syncNow() }
            x.end()
            val names = if (!freed) setOf("a") else setOf("a", "due") - (if (removes) "due" else "") - id
            assertEquals("$id $removes", names, x.a.allOf("session").map { it.name }.toSet())
            assertEquals(names, x.onPhone())
            assertEquals(names, inside(x.d.drive!!, "cavallo blu"))
            if (!freed) assertEquals(before to 0, x.d.phone to x.d.writes)
        }
    }

    // ---------- another vault's file ----------
    private fun deleted(id: String) = v(id, "session", "deleted" to true)

    private fun seal(of: String) = v("sigillo:$of", "sigillo", "key" to "00")

    private val folder = v("gruppo:Clienti", "gruppo", "path" to "Clienti")

    /** What two vaults can have with the same name. */
    private val common = listOf(folder, v("hk:10.0.0.1:22", "hostkey", "fingerprint" to "SHA256:x"))

    /** The same as `who_is_a_stranger` in engine/src/store.rs: PC and phone have to agree. */
    @Test
    fun whoIsAStranger() {
        val (a, b) = listOf(s("1"), folder) to listOf(s("2"), folder)
        assertTrue(strangers(a, b) && strangers(b, a) && !strangers(a, a))
        // An empty one would become the other; two empty ones have nothing to keep apart.
        val empty = listOf(emptyList(), listOf(seal("x")), listOf(deleted("2")))
        for (e in empty) {
            assertTrue("$e", strangers(a, e) && strangers(e, a))
            assertTrue("$e", empty.none { strangers(e, it) })
        }
        // A seal in common is enough, a folder isn't.
        assertFalse(strangers(listOf(seal("x"), s("9")), listOf(seal("x"))))
        assertTrue(strangers(a, listOf(folder)) && strangers(listOf(folder), listOf(folder, s("2"))))
        // A name isn't content, and both having one says nothing: the id is the same everywhere.
        val name = JSONObject().put("id", LABEL).put("type", LABEL)
        assertTrue(strangers(a + name, b + name) && strangers(a + name, listOf(name)))
        assertFalse(strangers(listOf(name), listOf(seal("x"))))
        // What was deleted there still says that it is the same one.
        assertFalse(strangers(a, b + deleted("1")))
    }

    /** `here` and `there` with another password. Was it asked whether to merge them, and what came of it? */
    private fun meets(
        here: List<JSONObject>,
        there: List<JSONObject>,
        answer: Boolean,
    ): Triple<Boolean, Archive, FakeStorage> {
        val (a, d, _) = archive(here)
        d.drive = Motore.seal(there, key("altra password"))
        var asked = false
        val before = listOf(d.phone, d.drive, "${d.writes}")
        a.syncNow()
        // Without the password nothing gets here or there.
        assertEquals(Archive.Sync.PASSWORD, a.sync)
        assertEquals(before, listOf(d.phone, d.drive, "${d.writes}"))
        val merged =
            a.relink("altra password".toByteArray()) {
                asked = true
                answer
            }
        assertEquals(!asked || answer, merged)
        if (!merged) assertEquals(before, listOf(d.phone, d.drive, "${d.writes}"))
        return Triple(asked, a, d)
    }

    @Test
    fun nothingInCommon() {
        for ((here, there) in
            listOf(
                listOf(s("a")) to listOf(s("b")),
                listOf(s("a"), seal("qui")) + common to listOf(s("b"), seal("altrove")) + common,
                listOf(s("a"), deleted("z")) to listOf(s("b")),
                // One of the two is empty: it would become the other one.
                emptyList<JSONObject>() to listOf(s("b")),
                listOf(s("a")) to emptyList(),
                listOf(s("a")) to listOf(seal("altrove")),
                listOf(seal("qui")) to listOf(s("b"), seal("altrove")),
                listOf(deleted("x")) to listOf(s("b")),
                // Only folders: they could be anybody's.
                common to listOf(s("b")) + common,
                listOf(s("a")) + common to common,
            )) {
            val (asked, a, _) = meets(here, there, false)
            assertTrue("$here $there", asked)
            assertEquals(here.filter { it.kind == "ssh" }.map { it.id }, a.allOf("session").map { it.name })
            assertEquals(Archive.Sync.PASSWORD, a.sync)
        }
        val (asked, a, d) = meets(listOf(s("a")) + common, listOf(s("b")) + common, true)
        assertTrue(asked)
        assertEquals(setOf("a", "b"), a.allOf("session").map { it.name }.toSet())
        assertEquals(setOf("a", "b"), inside(d.drive!!, "altra password").filter { it.length == 1 }.toSet())
        // The file is the vault's only when it is certain that the phone can save, and before it does.
        val (c, f, _) = archive(listOf(s("a")))
        val there = Motore.seal(listOf(s("b")), key("altra password"))
        f.drive = there
        val before = f.phone
        f.broken = true
        refuse("disco pieno") { c.relink("altra password".toByteArray()) { true } }
        assertEquals(listOf(emptyList<String>(), before, there), listOf(f.kept, f.phone, f.drive))
        assertEquals(listOf("a"), c.allOf("session").map { it.name })
        f.broken = false
        // Locked while the answer was on its way: then not at all.
        assertFalse(
            c.relink("altra password".toByteArray()) {
                c.lock()
                true
            }
        )
        c.unlock("cavallo blu".toByteArray())
        assertEquals(listOf(emptyList<String>(), before, there), listOf(f.kept, f.phone, f.drive))
        assertTrue(c.relink("altra password".toByteArray()) { true })
        assertEquals(listOf(before), f.kept)
        // Without an answer it isn't merged.
        val (b, e, _) = archive(listOf(s("a")))
        e.drive = Motore.seal(listOf(s("b")), key("altra password"))
        assertFalse(b.relink("altra password".toByteArray()))
        assertNull(b.item("b"))
    }

    /** The same vault after the password was changed, and vaults with nothing to mix. */
    @Test
    fun somethingInCommon() {
        for ((here, there) in
            listOf(
                listOf(s("a")) to listOf(s("a"), s("b")),
                // Only what was deleted is still in both.
                listOf(s("a"), s("x")) to listOf(s("b"), deleted("a")),
                listOf(s("a"), deleted("x")) to listOf(s("b"), deleted("x")),
                // Only the seal: a vault that had nothing but folders when it came to the phone, and everything since.
                listOf(seal("pc"), folder) to listOf(seal("pc"), folder, s("b")),
                listOf(seal("pc"), deleted("x")) to listOf(seal("pc"), s("b")),
                listOf(seal("pc"), s("a")) to listOf(seal("pc")),
                // Nothing in either.
                emptyList<JSONObject>() to emptyList(),
                listOf(seal("qui")) to emptyList(),
                listOf(seal("qui"), deleted("x")) to listOf(seal("altrove"), deleted("y")),
            )) {
            val (asked, a, _) = meets(here, there, false)
            assertFalse("$here $there", asked)
            assertEquals(Archive.Sync.OK, a.sync)
        }
    }

    /** A sync doesn't ask, so it must not find anything to ask: what isn't this very vault stays where it is. */
    @Test
    fun aSyncNeverMixes() {
        // Another vault with the same password: made elsewhere, it has a salt of its own.
        for ((here, there) in
            listOf(
                listOf(s("a")) to listOf(s("b")),
                listOf(s("a")) to emptyList(),
                emptyList<JSONObject>() to listOf(s("b")),
                common to listOf(s("b")) + common,
            )) {
            val (a, d, _) = archive(here)
            d.drive = Motore.seal(there, key("cavallo blu"))
            val before = listOf(d.phone, d.drive, "${d.writes}")
            a.syncNow()
            a.lock()
            // Nor after unlocking, with the password just typed.
            a.unlock("cavallo blu".toByteArray())
            assertEquals(Archive.Sync.PASSWORD, a.sync)
            assertEquals(before, listOf(d.phone, d.drive, "${d.writes}"))
            assertFalse(a.relink("cavallo blu".toByteArray()))
            assertEquals(before, listOf(d.phone, d.drive, "${d.writes}"))
            assertEquals(here.filter { it.kind == "ssh" }.map { it.id }, a.allOf("session").map { it.id })
            // The same salt is the same vault, whatever is in it. Also if it comes back while the password is typed.
            d.drive = Motore.seal(listOf(s("c")), Motore.derive("cavallo blu".toByteArray(), Motore.kdf(d.phone!!)))
            assertTrue(a.relink("cavallo blu".toByteArray()) { throw AssertionError("chiesto") })
            assertEquals(Archive.Sync.OK, a.sync)
            assertNotNull(a.item("c"))
        }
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

                override fun save(t: String, first: () -> Unit) {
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
