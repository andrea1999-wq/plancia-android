package it.plancia.app

import java.util.concurrent.Executor
import org.json.JSONObject

/** Where the files are: the phone and the drive. All these functions may take a while. */
interface Storage {
    fun read(): String?

    /** `first` is done when it is certain that there is room for `t`, and if it fails nothing is saved. */
    fun save(t: String, first: () -> Unit = {})

    fun readDrive(): String

    /** Refuses what was read from the drive if it is another vault's. */
    fun check(t: String) {}

    /** A file was chosen, and nobody knows yet whether this vault is in it: so far only `readDrive` uses it. */
    val undecided
        get() = false

    /** It is: from now on that is the vault's file. */
    fun keep() {}

    /** It isn't: the one of before stays. */
    fun back() {}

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

/** Name and colour of the vault itself, so that it is called the same everywhere. One entry, with a fixed id. */
const val LABEL = "archivio"
/**
 * Named after a folder or an address, or the same in every vault: two can have it without having anything in common.
 */
private val BY_CHANCE = setOf("gruppo", "hostkey", "sicurezza", LABEL)

/**
 * Nothing says that these are two states of the same vault: not one entry in common. That holds also after a change of
 * password, because what was deleted stays as a mark forever. An empty vault isn't harmless: it would take over the
 * other one, and from then on what is added to either ends up in both. Only if there is nothing in either there is
 * nothing to keep apart. The same rule as `strangers` in engine/src/vault.rs, with the same cases in ArchiveTest.
 */
internal fun strangers(a: List<JSONObject>, b: List<JSONObject>): Boolean {
    // The seal of the AI log is no content, but its id is random too: who shares it is the same vault.
    fun content(l: List<JSONObject>) = l.any {
        !it.optBoolean("deleted") && it.optString("type") != "sigillo" && it.optString("type") != LABEL
    }
    fun random(l: List<JSONObject>) = l.filter { it.optString("type") !in BY_CHANCE }.map { it.optString("id") }.toSet()
    return (content(a) || content(b)) && (random(a) intersect random(b)).isEmpty()
}

/**
 * A copy on the phone that can always be used, merged with the file on the drive entry by entry: same logic as the PC.
 * `background` does one job at a time and may have to wait for the drive, `local` only writes on the phone. The entries
 * are JSON just as they arrive: what this version doesn't know stays as it is, and they are never changed in place.
 */
class Archive(
    private val storage: Storage,
    private val fingerprints: Fingerprints,
    private val background: Executor,
    private val local: Executor = background,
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
    /** Those on the phone: what can't be saved goes back to them. Together with `items`, under `mutex`. */
    private var onPhone: List<JSONObject> = emptyList()
    @Volatile private var key: VaultKey? = null
    @Volatile private var text: String? = null
    /** Changes at every lock and unlock: a job started earlier must not touch the present vault. */
    @Volatile private var epoch = 0
    private var over = false
    private val mutex = Any()
    /** Held by whoever writes on the phone, before `mutex`. Nobody waits for the drive or for the user with it. */
    private val paper = Any()

    /** Changed by hand, and not on the phone yet. */
    private class Change(val now: JSONObject, val outcome: (String?) -> Unit)

    private var unsaved: List<Change> = emptyList()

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
            onPhone = v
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

    /**
     * After the password was changed on the PC. `mix` = the file seems to be another vault's: asks whether to merge
     * them all the same. False = it wasn't to be, and nothing has changed.
     */
    fun relink(pw: ByteArray, mix: () -> Boolean = { false }): Boolean {
        val e = epoch
        val f = storage.readDrive()
        try {
            storage.check(f)
        } catch (x: Exception) {
            goBack()
            throw x
        }
        using(Motore.derive(pw, Motore.kdf(f))) { u ->
            val there = Motore.open(f, u)
            val (mine, salt) =
                synchronized(mutex) {
                    if (e != epoch || state != State.UNLOCKED) return false
                    items to key!!.kdf.kdfId
                }
            // With the same salt one was made from the other.
            if (salt != u.kdf.kdfId && strangers(mine, there) && !mix()) {
                goBack()
                return false
            }
            // Should the app end between the two, only the password is asked for again.
            telling { write(e, it, there, u, storage::keep) } ?: return false
            passwordTyped(u)
            syncNow()
            return true
        }
    }

    private fun goBack() {
        storage.back()
        syncNow()
    }

    /**
     * `onPurpose` = the user asked for it. From any thread, and at once: what was changed by hand is written first, but
     * that waits for the phone only and never for the drive.
     */
    fun lock(onPurpose: Boolean = false) {
        var open: Boolean? = null
        telling { told ->
            synchronized(paper) {
                while (open == null) {
                    runCatching { write(epoch, told) }
                    open = shut(onPurpose)
                }
            }
        }
        if (open == false) return
        onLock()
        checkFingerprint()
        onChange()
    }

    /** Was it open? Null = something was changed a moment ago: that comes first. */
    private fun shut(onPurpose: Boolean): Boolean? =
        synchronized(mutex) {
            if (unsaved.isNotEmpty()) return null
            if (state != State.UNLOCKED) return false
            mayOffer = !onPurpose
            epoch++
            keep(null)
            items = emptyList()
            onPhone = emptyList()
            state = State.LOCKED
            true
        }

    /** Another vault takes its place: nothing is written here any more, and a job under way must not open it again. */
    fun close() {
        synchronized(mutex) { over = true }
        lock()
    }

    // ---------- changes ----------
    private fun save(v: List<JSONObject>, u: VaultKey, first: () -> Unit = {}) =
        synchronized(paper) {
            val t = Motore.seal(v, u)
            storage.save(t, first)
            text = t
        }

    /** Whoever asked is told when nothing is held any more. */
    private inline fun <R> telling(perform: (MutableList<() -> Unit>) -> R): R {
        val told = ArrayList<() -> Unit>()
        try {
            return perform(told)
        } finally {
            told.forEach { it() }
        }
    }

    /**
     * Everything that changes is written on the phone from here: what was changed by hand, merged with what is `there`
     * on the drive if it was read, under a new key if there is one. One at a time and always the newest there is: an
     * older copy never ends up over a newer one. If the phone can't save, everything stays as it was: `first`, which
     * belongs to it, isn't done either. Null = locked in the meantime: nothing was touched.
     */
    private fun write(
        e: Int,
        told: MutableList<() -> Unit>,
        there: List<JSONObject>? = null,
        new: VaultKey? = null,
        first: () -> Unit = {},
    ): Motore.Merge? =
        synchronized(paper) {
            fun end(l: List<Change>, why: String?) = l.forEach { told += { it.outcome(why) } }
            val (now, l, u) =
                synchronized(mutex) {
                    if (e != epoch || state != State.UNLOCKED) return null
                    Triple(items, unsaved, new ?: key!!)
                }
            val m = there?.let { Motore.merge(now, it) }
            val v = if (m == null || m.sameAsA) now else m.items
            try {
                if (l.isNotEmpty() || v !== now || new != null) save(v, u, first)
            } catch (x: Throwable) {
                synchronized(mutex) {
                    unsaved = unsaved.drop(l.size)
                    l.forEach(::undo)
                }
                if (l.isNotEmpty()) told += onChange
                end(l, x.message ?: x.javaClass.simpleName)
                throw x
            }
            synchronized(mutex) {
                // What was changed while this was being written has its turn afterwards.
                unsaved = unsaved.drop(l.size)
                onPhone = v
                if (v !== now) items = if (items === now) v else Motore.merge(items, v).items
                keep(u)
            }
            end(l, null)
            m
        }

    /**
     * As it is on the phone, and not as it was before this change: that may not have been saved either. Whoever changed
     * the same entry again in the meantime wins.
     */
    private fun undo(c: Change) {
        val id = c.now.optString("id")
        fun isIt(x: JSONObject) = x.optString("id") == id && x.optLong("updatedAt") == c.now.optLong("updatedAt")
        if (items.any(::isIt))
            items = items.filterNot(::isIt) + listOfNotNull(onPhone.find { it.optString("id") == id })
    }

    private fun after(old: JSONObject?) = maxOf(System.currentTimeMillis(), (old?.optLong("updatedAt") ?: 0) + 1)

    fun put(item: JSONObject, outcome: (String?) -> Unit) =
        change(item.getString("id"), outcome) { JSONObject(item.toString()).put("updatedAt", after(it)) }

    fun remove(id: String, outcome: (String?) -> Unit) =
        change(id, outcome) { v ->
            if (v == null || v.optBoolean("deleted")) null
            else
                JSONObject()
                    .put("id", id)
                    .put("type", v.getString("type"))
                    .put("updatedAt", after(v))
                    .put("deleted", true)
        }

    /**
     * It shows at once, and is written at once too, whatever the drive is doing. If the phone can't save it goes back
     * as it was, and whoever asked is told. `next` = what becomes of the entry there is, null = nothing to change.
     */
    private fun change(id: String, outcome: (String?) -> Unit, next: (JSONObject?) -> JSONObject?) {
        var why: String? = null
        val e =
            synchronized(mutex) {
                if (state != State.UNLOCKED) {
                    why = T.r("Plancia è bloccata")
                    return@synchronized null
                }
                val now = next(items.find { it.optString("id") == id }) ?: return@synchronized null
                items = items.filter { it.optString("id") != id } + now
                unsaved = unsaved + Change(now, outcome)
                epoch
            } ?: return outcome(why)
        onChange()
        local.execute { telling { runCatching { write(e, it) } } }
        background.execute(::syncNow)
    }

    // ---------- drive ----------
    /** To be called on `queue`. */
    fun syncNow() {
        val (e, u) = synchronized(mutex) { epoch to (key ?: return) }
        telling { runCatching { write(e, it) } }
        fun isStale() = e != epoch
        sync = Sync.WORKING
        onChange()
        try {
            val f = storage.readDrive()
            val kdf = Motore.kdf(f)
            if (isStale()) return
            // The password isn't kept here: if it changed on the PC it must be passwordTyped. So nothing but this very
            // vault gets any further: one made elsewhere has another salt, even with the same password.
            if (kdf.kdfId != u.kdf.kdfId) throw WrongPassword("")
            val there = Motore.open(f, u)
            if (isStale()) return
            if (storage.undecided)
                try {
                    storage.check(f)
                    storage.keep()
                } catch (x: Exception) {
                    storage.back()
                    throw x
                }
            val m = telling { write(e, it, there) } ?: return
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
