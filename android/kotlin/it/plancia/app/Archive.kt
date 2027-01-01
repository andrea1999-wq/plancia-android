package it.plancia.app

import java.util.concurrent.Executor
import org.json.JSONObject

/** Where the files are: the phone and the drive. All these functions may take a while. */
interface Storage {
    fun read(): String?

    fun save(t: String)

    fun readDrive(): String

    /** Refuses what was read from the drive if it is another vault's. */
    fun check(t: String) {}

    fun writeDrive(t: String)
}

/** Unlocking with the fingerprint, without Android's window. */
interface Fingerprints {
    fun state(kdf: String): String

    fun turnOn(key: ByteArray, kdf: String)

    fun open(kdf: String): ByteArray?

    fun passwordTyped(kdf: String)

    fun turnOff()
}

/**
 * A copy on the phone that can always be used, merged with the file on the drive entry by entry: same logic as the PC.
 * `queue` does one job at a time. The entries are JSON just as they arrive: what this version doesn't know stays as it
 * is, and they are never changed in place.
 */
class Archive(
    private val storage: Storage,
    private val fingerprints: Fingerprints,
    private val background: Executor,
    private val onChange: () -> Unit,
) : Items {
    enum class State {
        LOADING,
        NEW,
        LOCKED,
        UNLOCKED,
    }

    enum class Sync {
        OK,
        ERROR,
        PASSWORD,
        WORKING,
    }

    @Volatile
    var state = State.LOADING
        private set

    @Volatile
    var sync = Sync.WORKING
        private set

    @Volatile
    var message = ""
        private set

    @Volatile
    var fingerprint = "no"
        private set

    /** The fingerprint is asked for by itself once per lock, and never after a lock the user wanted. */
    @Volatile var mayOffer = true
    /** What else has to be forgotten with the lock. */
    @Volatile var onLock: () -> Unit = {}
    /** It opened: off the main thread. */
    @Volatile var onOpen: () -> Unit = {}
    @Volatile private var items: List<JSONObject> = emptyList()
    @Volatile private var key: VaultKey? = null
    @Volatile private var text: String? = null
    /** Changes at every lock and unlock: a job started earlier must not touch the present vault. */
    @Volatile private var epoch = 0
    private var over = false
    private val mutex = Any()

    fun checkFingerprint() {
        fingerprint = text?.let { runCatching { fingerprints.state(Motore.kdf(it).kdfId) }.getOrDefault("no") } ?: "no"
    }

    fun start() {
        text = storage.read()
        checkFingerprint()
        state = if (text == null) State.NEW else State.LOCKED
        onChange()
    }

    override fun allOf(kind: String) = items.filter { it.optString("type") == kind && !it.optBoolean("deleted") }

    override fun item(id: String?) =
        if (id.isNullOrEmpty()) null else items.find { it.optString("id") == id && !it.optBoolean("deleted") }

    // ---------- unlocking: to be called on `queue` ----------
    // The password only serves to derive the key: it is never kept here, and whoever read it erases it.
    private fun enter(v: List<JSONObject>, u: VaultKey) {
        synchronized(mutex) {
            if (over) throw Exception(T.r("Annullato"))
            epoch++
            items = v
            keep(u)
            state = State.UNLOCKED
        }
        onOpen()
        onChange()
    }

    private fun keep(u: VaultKey?) {
        if (key !== u) key?.wipe()
        key = u
    }

    /** A new key, which disappears if it isn't needed after all. */
    private inline fun <R> using(u: VaultKey, perform: (VaultKey) -> R): R =
        try {
            perform(u)
        } finally {
            if (key !== u) u.wipe()
        }

    /**
     * The password has just been passwordTyped: the 30 days start again, and if it had changed the fingerprint moves to
     * the new one.
     */
    private fun passwordTyped(u: VaultKey) {
        checkFingerprint()
        val k = u.kdf.kdfId
        when (fingerprint) {
            "vecchio" -> runCatching { u.use { fingerprints.turnOn(it, k) } }
            "acceso",
            "scaduto" -> fingerprints.passwordTyped(k)
        }
        checkFingerprint()
        onChange()
    }

    fun unlock(pw: ByteArray) {
        val f = text!!
        using(Motore.derive(pw, Motore.kdf(f))) { u ->
            enter(Motore.open(f, u), u)
            passwordTyped(u)
            syncNow()
        }
    }

    /** False = the user cancelled. */
    fun unlockWithFingerprint(): Boolean =
        try {
            val f = text!!
            val kdf = Motore.kdf(f)
            val k = fingerprints.open(kdf.kdfId)
            if (k == null) false
            else
                using(VaultKey(k, kdf)) { u ->
                    enter(Motore.open(f, u), u)
                    syncNow()
                    true
                }
        } finally {
            checkFingerprint()
            onChange()
        }

    fun enableFingerprint(pw: ByteArray) {
        val f = text!!
        using(Motore.derive(pw, Motore.kdf(f))) { u ->
            Motore.open(f, u)
            try {
                u.use { fingerprints.turnOn(it, u.kdf.kdfId) }
            } finally {
                checkFingerprint()
                onChange()
            }
        }
    }

    fun disableFingerprint() {
        fingerprints.turnOff()
        checkFingerprint()
        onChange()
    }

    /** First start: the file chosen on the drive becomes the phone's one too. */
    fun adopt(pw: ByteArray) {
        val f = storage.readDrive()
        storage.check(f)
        using(Motore.derive(pw, Motore.kdf(f))) { u ->
            val v = Motore.open(f, u)
            save(v, u)
            enter(v, u)
            sync = Sync.OK
            checkFingerprint()
            onChange()
        }
    }

    /** After the password was changed on the PC. */
    fun relink(pw: ByteArray) {
        val e = epoch
        val f = storage.readDrive()
        storage.check(f)
        using(Motore.derive(pw, Motore.kdf(f))) { u ->
            val there = Motore.open(f, u)
            if (e != epoch || state != State.UNLOCKED) return
            val before = items
            val m = Motore.merge(before, there).items
            save(m, u)
            if (!put(e, before, m, u)) return
            passwordTyped(u)
            syncNow()
        }
    }

    /** `onPurpose` = the user asked for it. It takes effect at once, from any thread. */
    fun lock(onPurpose: Boolean = false) {
        synchronized(mutex) {
            if (state != State.UNLOCKED) return
            mayOffer = !onPurpose
            epoch++
            keep(null)
            items = emptyList()
            state = State.LOCKED
        }
        onLock()
        checkFingerprint()
        onChange()
    }

    /** Another vault takes its place: a job still under way must not open this one again. */
    fun close() {
        synchronized(mutex) { over = true }
        lock()
    }

    // ---------- changes ----------
    private fun save(v: List<JSONObject>, u: VaultKey) {
        val t = Motore.seal(v, u)
        storage.save(t)
        text = t
    }

    /**
     * Puts in place the result of a merge. If something was changed by hand in the meantime it merges it; if the vault
     * was locked it touches nothing.
     */
    private fun put(e: Int, before: List<JSONObject>, m: List<JSONObject>, u: VaultKey): Boolean =
        synchronized(mutex) {
            if (e != epoch) return false
            items = if (items === before) m else Motore.merge(items, m).items
            keep(u)
            true
        }

    private fun after(old: JSONObject?) = maxOf(System.currentTimeMillis(), (old?.optLong("updatedAt") ?: 0) + 1)

    fun put(item: JSONObject, outcome: (String?) -> Unit) {
        val v = items.find { it.optString("id") == item.getString("id") }
        change(JSONObject(item.toString()).put("updatedAt", after(v)), v, outcome)
    }

    fun remove(id: String, outcome: (String?) -> Unit) {
        val v = item(id) ?: return outcome(null)
        change(
            JSONObject().put("id", id).put("type", v.getString("type")).put("updatedAt", after(v)).put("deleted", true),
            v,
            outcome,
        )
    }

    /** It shows at once; if the phone can't save it goes back as it was, and whoever asked is told. */
    private fun change(now: JSONObject, before: JSONObject?, outcome: (String?) -> Unit) {
        val e = epoch
        val id = now.getString("id")
        synchronized(mutex) {
            if (state != State.UNLOCKED) return outcome(T.r("Plancia è bloccata"))
            items = items.filter { it.optString("id") != id } + now
        }
        onChange()
        background.execute {
            try {
                val (v, u) =
                    synchronized(mutex) {
                        if (e != epoch) throw Exception(T.r("Plancia è bloccata"))
                        items to key!!
                    }
                save(v, u)
                outcome(null)
                syncNow()
            } catch (x: Exception) {
                synchronized(mutex) {
                    if (e == epoch && items.any { it === now })
                        items = items.filter { it !== now } + listOfNotNull(before)
                }
                onChange()
                outcome(x.message ?: x.javaClass.simpleName)
            }
        }
    }

    // ---------- drive ----------
    /** To be called on `queue`. */
    fun syncNow() {
        val (e, u) = synchronized(mutex) { epoch to (key ?: return) }
        fun isStale() = e != epoch
        sync = Sync.WORKING
        onChange()
        try {
            val f = storage.readDrive()
            val kdf = Motore.kdf(f)
            if (isStale()) return
            // The password isn't kept here: if it changed on the PC it must be passwordTyped.
            if (kdf.kdfId != u.kdf.kdfId) throw WrongPassword("")
            val there = Motore.open(f, u)
            if (isStale()) return
            val before = items
            val m = Motore.merge(before, there)
            if (!m.sameAsA) {
                save(m.items, u)
                if (!put(e, before, m.items, u)) return
            }
            if (!m.sameAsB) {
                val t = Motore.seal(m.items, u)
                if (isStale()) return
                storage.writeDrive(t)
            }
            if (isStale()) return
            message = ""
            sync = Sync.OK
        } catch (x: WrongPassword) {
            if (isStale()) return
            message = T.r("La password principale è cambiata sul PC.")
            sync = Sync.PASSWORD
        } catch (x: Exception) {
            if (isStale()) return
            message = x.message ?: x.javaClass.simpleName
            sync = Sync.ERROR
        }
        onChange()
    }
}
