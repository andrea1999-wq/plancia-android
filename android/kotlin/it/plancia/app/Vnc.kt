package it.plancia.app

import java.io.*
import java.math.BigInteger
import java.security.*
import java.util.zip.Inflater
import org.bouncycastle.crypto.*
import org.bouncycastle.crypto.encodings.PKCS1Encoding
import org.bouncycastle.crypto.engines.*
import org.bouncycastle.crypto.modes.EAXBlockCipher
import org.bouncycastle.crypto.params.*

/** Where a remote desktop's image ends up. Colours are ARGB. */
interface FrameTarget {
    fun resize(wide: Int, tall: Int)

    fun put(px: IntArray, x: Int, y: Int, w: Int, h: Int)

    fun copy(sx: Int, sy: Int, x: Int, y: Int, w: Int, h: Int)

    fun drawJpeg(jpeg: ByteArray, x: Int, y: Int, w: Int, h: Int)

    /** An update is finished: it can be shown. */
    fun show()
}

/**
 * VNC client (RFB 3.3, 3.7 and 3.8). It opens no connections: it reads with `receive` (empty = end) and writes with
 * `send`. The sign-ins are the same as the version with noVNC, and so is the fingerprint of the server's key.
 */
class Vnc(
    private val receive: () -> ByteArray,
    private val send: (ByteArray) -> Unit,
    private val frame: FrameTarget,
    private var user: String,
    private var password: String?,
    /** True = it asks for the user name too. null = cancelled. */
    private val signIn: (Boolean) -> Pair<String, String>?,
    /** Says which sign-in is about to be used, before sending anything: to stop, it throws an error. */
    private val caution: (Int) -> Unit = {},
    private val confirmIdentity: (String) -> Boolean,
) {
    class Failure(m: String, origin: Throwable? = null) : Exception(m, origin)

    /** The connection is over. */
    private class Ended : IOException()

    // ---------- bytes ----------
    private var b = ByteArray(0)
    private var p = 0

    private fun refill() {
        while (p >= b.size) {
            b = receive()
            p = 0
            if (b.isEmpty()) throw Ended()
        }
    }

    private fun u8(): Int {
        refill()
        return b[p++].toInt() and 255
    }

    private fun u16() = u8() shl 8 or u8()

    private fun s32() = u16() shl 16 or u16()

    private fun bytes(n: Int): ByteArray {
        if (n < 0 || n > TOO_MUCH) throw Failure(broken())
        val o = ByteArray(n)
        var i = 0
        while (i < n) {
            refill()
            val k = minOf(n - i, b.size - p)
            System.arraycopy(b, p, o, i, k)
            p += k
            i += k
        }
        return o
    }

    private fun skip(n: Long) {
        if (n < 0 || n > TOO_MUCH) throw Failure(broken())
        var r = n
        while (r > 0) {
            refill()
            val k = minOf(r, (b.size - p).toLong())
            p += k.toInt()
            r -= k
        }
    }

    private fun broken() = T.r("Risposta VNC non valida")

    private class Packet {
        val o = ByteArrayOutputStream()
        private val d = DataOutputStream(o)

        fun u8(n: Int) = apply { d.writeByte(n) }

        fun u16(n: Int) = apply { d.writeShort(n) }

        fun u32(n: Int) = apply { d.writeInt(n) }

        fun b(x: ByteArray) = apply { d.write(x) }

        fun finish() = o.toByteArray()!!
    }

    // ---------- sign-in ----------
    private var version = 38
    private var asked = false
    private var tight = false
    private val random = SecureRandom()
    var wide = 0
        private set

    var tall = 0
        private set

    @Volatile
    var isOpen = false
        private set

    /**
     * What is asked of the server, in order of preference: copy, Tight, ZRLE, Hextile, raw; then quality 6 and
     * compression 2.
     */
    internal var encodings = listOf(1, 7, 16, 5, 0, -26, -254)
    /** Reduced colours: only Intel AMT wants them. */
    private var fewColors = false

    /** Goes as far as the prime request for the image. */
    fun connect() {
        try {
            greeting()
        } catch (e: Ended) {
            throw Failure(if (asked) T.r("Connessione interrotta") else unknown())
        }
        isOpen = true
    }

    private fun unknown() =
        T.r("Il server VNC ha chiuso la connessione: può usare un tipo di sicurezza che Plancia non conosce")

    private fun greeting() {
        val v = String(bytes(12), Charsets.ISO_8859_1)
        if (!v.startsWith("RFB ")) throw Failure(T.r("Su questa porta non risponde un server VNC"))
        version =
            when (v.substring(4, 11)) {
                "003.003",
                "003.006" -> 33
                "003.007" -> 37
                "003.008",
                "003.889",
                "004.000",
                "004.001",
                "005.000" -> 38
                else -> throw Failure(broken())
            }
        send("RFB 003.00${version - 30}\n".toByteArray())
        val kind =
            if (version >= 37) {
                val n = u8()
                if (n == 0) refuse()
                val t = best(bytes(n).map { it.toInt() and 255 }) ?: throw Failure(unknown())
                send(byteArrayOf(t.toByte()))
                t
            } else s32().also { if (it == 0) refuse() }
        if (enter(kind) && readOutcome() != 0) {
            if (version >= 38) refuse() else throw Failure(T.r("Password VNC errata"))
        }
        send(byteArrayOf(1))
        startUp()
    }

    private fun readOutcome() = s32()

    /** The server says why it doesn't let one in. */
    private fun refuse(): Nothing {
        val reason =
            try {
                val n = s32()
                if (n in 1..4096) String(bytes(n)).trim() else ""
            } catch (e: Ended) {
                ""
            }
        throw Failure(
            if (reason.isNotEmpty() && !Regex("(?i)authentication fail.*").matches(reason))
                T.r("Il server VNC rifiuta: {0}", reason)
            else T.r("Password VNC errata")
        )
    }

    /**
     * Plancia decides the order: someone in the middle can't choose the sign-in that makes the password leave. With a
     * saved user name those that use it come prime.
     */
    private fun best(offered: List<Int>) =
        (if (user.isEmpty()) KNOWN else listOf(6, 30, 113) + KNOWN).firstOrNull { it in offered }

    /** Asks only for what is missing. */
    private fun credentials(withUser: Boolean) {
        if (password != null && (!withUser || user.isNotEmpty())) return
        asked = true
        val r = signIn(withUser) ?: throw Failure(T.r("Annullato"))
        user = user.ifEmpty { r.first }
        password = r.second
    }

    /** True = the server then sends the outcome. */
    private fun enter(kind: Int): Boolean {
        if (kind != 16 && kind != 19) caution(kind)
        when (kind) {
            1 -> return version >= 38
            2 -> {
                val challenge = bytes(16)
                credentials(false)
                send(des(password!!.toByteArray(Charsets.ISO_8859_1), challenge, null))
            }
            6 -> ra2()
            16 -> return tight()
            19 -> {
                if (u8() != 0 || u8() != 2) throw Failure(unknown())
                send(byteArrayOf(0, 2))
                if (u8() != 0) throw Failure(unknown())
                val l = List(u8()) { s32() }
                val t = best(l.filter { it != 19 && it != 16 }) ?: throw Failure(unknown())
                send(Packet().u32(t).finish())
                return enter(t)
            }
            30 -> {
                val g = bytes(2)
                val n = u16()
                if (n < 16) throw Failure(broken())
                val prime = bytes(n)
                val serverKey = bytes(n)
                credentials(true)
                val (mine, shared) = dh(g, prime, serverKey)
                val c = randomBytes(128)
                putText(c, 0, user, 63)
                putText(c, 64, password!!, 63)
                val a =
                    AESEngine.newInstance().apply {
                        init(true, KeyParameter(MessageDigest.getInstance("MD5").digest(shared)))
                    }
                for (i in 0 until 128 step 16) a.processBlock(c, i, c, i)
                send(c + mine)
            }
            113 -> {
                val g = bytes(8)
                val prime = bytes(8)
                val serverKey = bytes(8)
                credentials(true)
                val (mine, shared) = dh(g, prime, serverKey)
                val u = randomBytes(256)
                putText(u, 0, user, 255)
                val w = randomBytes(64)
                putText(w, 0, password!!, 63)
                send(mine + des(shared, u, shared) + des(shared, w, shared))
            }
            256,
            129 -> {
                credentials(true)
                val u = user.toByteArray()
                val w = password!!.toByteArray()
                send(Packet().u32(u.size).u32(w.size).b(u).b(w).finish())
            }
            else -> throw Failure(unknown())
        }
        return true
    }

    private fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    private fun putText(where: ByteArray, from: Int, s: String, max: Int) {
        val x = s.toByteArray().take(max).toByteArray()
        x.copyInto(where, from)
        where[from + x.size] = 0
    }

    private fun padded(n: BigInteger, size: Int): ByteArray {
        val x = n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(size - x.size) + x
    }

    /** Our public key and the shared secret. */
    private fun dh(g: ByteArray, prime: ByteArray, serverKey: ByteArray): Pair<ByteArray, ByteArray> {
        val m = BigInteger(1, prime)
        if (m.signum() == 0) throw Failure(broken())
        val x = BigInteger(1, randomBytes(prime.size))
        return padded(BigInteger(1, g).modPow(x, m), prime.size) to
            padded(BigInteger(1, serverKey).modPow(x, m), prime.size)
    }

    /** VNC's DES reads the bits of each byte of the key backwards. With `iv` it chains the blocks. */
    private fun des(key: ByteArray, data: ByteArray, iv: ByteArray?): ByteArray {
        val k = ByteArray(8) { i -> if (i < key.size) (Integer.reverse(key[i].toInt()) ushr 24).toByte() else 0 }
        val e = DESEngine().apply { init(true, KeyParameter(k)) }
        val o = data.copyOf()
        var y = iv
        for (i in o.indices step 8) {
            if (y != null) for (j in 0..7) o[i + j] = (o[i + j].toInt() xor y[j].toInt()).toByte()
            e.processBlock(o, i, o, i)
            if (y != null) y = o.copyOfRange(i, i + 8)
        }
        return o
    }

    private fun tight(): Boolean {
        tight = true
        val n = s32()
        if (n !in 0..64) throw Failure(broken())
        if (n > 0) {
            val l = List(n) { s32() to String(bytes(12), Charsets.ISO_8859_1) }
            if (l.none { it.first == 0 && it.second == "TGHTNOTUNNEL" || it.first == 1 && it.second == "SICRSCHANNEL" })
                throw Failure(unknown())
            send(Packet().u32(0).finish())
        }
        val k = s32()
        if (k !in 0..64) throw Failure(broken())
        if (k == 0) return true
        val modes =
            List(k) {
                s32()
                String(bytes(12), Charsets.ISO_8859_1)
            }
        val (_, t) =
            listOf("STDVVNCAUTH_" to 2, "STDVNOAUTH__" to 1, "TGHTULGNAUTH" to 129).firstOrNull {
                it.first in modes
            } ?: throw Failure(unknown())
        send(Packet().u32(t).finish())
        if (t != 1) enter(t) else caution(1)
        return true
    }

    /** RA2's encrypted and signed messages (AES-EAX), with a counter in place of the random number. */
    private class Envelope(private val key: ByteArray) {
        private val count = ByteArray(16)

        fun perform(encrypt: Boolean, d: ByteArray, length: Int): ByteArray {
            val e = EAXBlockCipher(AESEngine.newInstance())
            e.init(
                encrypt,
                AEADParameters(
                    KeyParameter(key),
                    128,
                    count.copyOf(),
                    byteArrayOf((length shr 8).toByte(), length.toByte()),
                ),
            )
            val o = ByteArray(e.getOutputSize(d.size))
            val n = e.processBytes(d, 0, d.size, o, 0)
            e.doFinal(o, n)
            var i = 0
            while (i < 16 && ++count[i] == 0.toByte()) i++
            return o
        }
    }

    private fun ra2() {
        val bits = s32()
        if (bits !in 1024..8192) throw Failure(broken())
        val n = (bits + 7) / 8
        val sn = bytes(n)
        val se = bytes(n)
        val theirKey = Packet().u32(bits).b(sn).b(se).finish()
        val fingerprint =
            "SHA256:" +
                base64(
                    MessageDigest.getInstance("SHA-256")
                        .digest(theirKey.joinToString("") { "%02x".format(it) }.toByteArray())
                )
        if (!confirmIdentity(fingerprint)) throw Failure(T.r("Identità del server non accettata"))
        val mine = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, random) }.generateKeyPair()
        val pub = mine.public as java.security.interfaces.RSAPublicKey
        val priv = mine.private as java.security.interfaces.RSAPrivateKey
        val ourKey = Packet().u32(2048).b(padded(pub.modulus, 256)).b(padded(pub.publicExponent, 256)).finish()
        send(ourKey)
        val ourRandom = randomBytes(16)
        fun rsa(encrypt: Boolean, k: RSAKeyParameters, d: ByteArray): ByteArray =
            PKCS1Encoding(RSAEngine()).run {
                init(encrypt, if (encrypt) ParametersWithRandom(k, random) else k)
                processBlock(d, 0, d.size)
            }
        try {
            send(
                Packet()
                    .u16(n)
                    .b(rsa(true, RSAKeyParameters(false, BigInteger(1, sn), BigInteger(1, se)), ourRandom))
                    .finish()
            )
            if (u16() != 256) throw Failure(broken())
            val theirRandom = rsa(false, RSAKeyParameters(true, priv.modulus, priv.privateExponent), bytes(256))
            if (theirRandom.size != 16) throw Failure(broken())
            fun sha(vararg x: ByteArray) =
                MessageDigest.getInstance("SHA-1").run {
                    x.forEach { update(it) }
                    digest()!!
                }
            val outgoing = Envelope(sha(theirRandom, ourRandom).copyOf(16))
            val incoming = Envelope(sha(ourRandom, theirRandom).copyOf(16))
            fun write(d: ByteArray) = send(Packet().u16(d.size).b(outgoing.perform(true, d, d.size)).finish())
            fun read(k: Int): ByteArray {
                if (u16() != k) throw Failure(broken())
                return incoming.perform(false, bytes(k + 16), k)
            }
            write(sha(ourKey, theirKey))
            if (!MessageDigest.isEqual(read(20), sha(theirKey, ourKey))) throw Failure(broken())
            val kind = read(1)[0].toInt()
            if (kind != 1 && kind != 2) throw Failure(broken())
            credentials(kind == 1)
            val u = if (kind == 1) user.toByteArray().take(255).toByteArray() else ByteArray(0)
            val w = password!!.toByteArray().take(255).toByteArray()
            write(Packet().u8(u.size).b(u).u8(w.size).b(w).finish())
        } catch (e: CryptoException) {
            throw Failure(broken(), e)
        } catch (e: RuntimeException) {
            throw Failure(broken(), e)
        }
    }

    // ---------- image ----------
    private fun resize(w: Int, h: Int) {
        if (w < 1 || h < 1) throw Failure(broken())
        if (w.toLong() * h > SCREEN_MAX) throw Failure(T.r("Lo schermo del server è troppo grande per il telefono"))
        wide = w
        tall = h
        frame.resize(w, h)
    }

    private fun startUp() {
        val w = u16()
        val h = u16()
        bytes(16)
        val n = s32()
        if (n !in 0..65536) throw Failure(broken())
        fewColors = String(bytes(n)) == "Intel(r) AMT KVM"
        if (tight) {
            val total = u16() + u16() + u16()
            u16()
            skip(total * 16L)
        }
        resize(w, h)
        // Bytes in the order red, green, blue: it applies to all the encodings.
        send(
            if (fewColors)
                Packet().u32(0).u8(8).u8(8).u8(0).u8(1).u16(3).u16(3).u16(3).u8(0).u8(2).u8(4).b(ByteArray(3)).finish()
            else
                Packet()
                    .u32(0)
                    .u8(32)
                    .u8(24)
                    .u8(0)
                    .u8(1)
                    .u16(255)
                    .u16(255)
                    .u16(255)
                    .u8(0)
                    .u8(8)
                    .u8(16)
                    .b(ByteArray(3))
                    .finish()
        )
        // Always: change of size, last piece, separate pointer (on the phone it isn't drawn).
        val codes = if (fewColors) listOf(1, 0, -223, -224, -308) else encodings + listOf(-223, -224, -308, -239)
        send(Packet().u8(2).u8(0).u16(codes.size).apply { codes.forEach { u32(it) } }.finish())
        requestFrame(false)
    }

    private fun requestFrame(onlyChanges: Boolean) =
        send(Packet().u8(3).u8(if (onlyChanges) 1 else 0).u16(0).u16(0).u16(wide).u16(tall).finish())

    /** Receives as long as the server stays connected. On return the session is over. */
    fun receiveUpdates() {
        try {
            while (true) when (u8()) {
                0 -> readUpdate()
                1 -> {
                    bytes(3)
                    skip(u16() * 6L)
                }
                2 -> {}
                3 -> {
                    bytes(3)
                    val n = s32().toLong()
                    skip(if (n < 0) -n else n)
                }
                else -> throw Failure(broken())
            }
        } catch (e: Ended) {
            /* closed by the server or by us */
        }
    }

    private fun readUpdate() {
        u8()
        val n = u16()
        var i = 0
        var resized = false
        while (i < n || n == 65535) {
            i++
            val x = u16()
            val y = u16()
            val w = u16()
            val h = u16()
            val c = s32()
            when (c) {
                -224 -> break
                -223 -> {
                    resize(w, h)
                    resized = true
                    continue
                }
                -308 -> {
                    val k = u8()
                    bytes(3)
                    skip(k * 16L)
                    if (!(x == 1 && y != 0) && (w != wide || h != tall)) {
                        resize(w, h)
                        resized = true
                    }
                    continue
                }
                -239 -> {
                    skip(w.toLong() * h * (if (fewColors) 1 else 4) + (w + 7) / 8 * h.toLong())
                    continue
                }
            }
            if (x + w > wide || y + h > tall) throw Failure(broken())
            if (w == 0 || h == 0) {
                if (c == 16) skip(s32().toLong())
                continue
            }
            when (c) {
                0 -> raw(x, y, w, h)
                1 -> {
                    val sx = u16()
                    val sy = u16()
                    if (sx + w > wide || sy + h > tall) throw Failure(broken())
                    frame.copy(sx, sy, x, y, w, h)
                }
                5 -> hextile(x, y, w, h)
                7 -> tightRect(x, y, w, h)
                16 -> zrle(x, y, w, h)
                else -> throw Failure(broken())
            }
        }
        frame.show()
        requestFrame(!resized)
    }

    private fun rgb(d: ByteArray, i: Int) =
        BLACK or (d[i].toInt() and 255 shl 16) or (d[i + 1].toInt() and 255 shl 8) or (d[i + 2].toInt() and 255)

    private fun scaled(n: Int) =
        BLACK or ((n and 3) * 85 shl 16) or ((n shr 2 and 3) * 85 shl 8) or (n shr 4 and 3) * 85

    /** One strip at a time, so a whole screen doesn't take up memory twice. */
    private fun raw(x: Int, y: Int, w: Int, h: Int) {
        var r = 0
        while (r < h) {
            val k = minOf(64, h - r)
            val px =
                if (fewColors) bytes(w * k).let { d -> IntArray(w * k) { scaled(d[it].toInt()) } }
                else bytes(w * k * 4).let { d -> IntArray(w * k) { rgb(d, it * 4) } }
            frame.put(px, x, y + r, w, k)
            r += k
        }
    }

    private fun hextile(x: Int, y: Int, w: Int, h: Int) {
        var fill = BLACK
        var above = BLACK
        fun hue() = rgb(bytes(4), 0)
        val px = IntArray(256)
        for (ty in 0 until h step 16) for (tx in 0 until w step 16) {
            val tw = minOf(16, w - tx)
            val th = minOf(16, h - ty)
            val s = u8()
            if (s and 1 != 0) {
                raw(x + tx, y + ty, tw, th)
                continue
            }
            if (s and 2 != 0) fill = hue()
            if (s and 4 != 0) above = hue()
            px.fill(fill, 0, tw * th)
            if (s and 8 != 0)
                repeat(u8()) {
                    val c = if (s and 16 != 0) hue() else above
                    val a = u8()
                    val m = u8()
                    val ax = a shr 4
                    val ay = a and 15
                    val aw = (m shr 4) + 1
                    val ah = (m and 15) + 1
                    if (ax + aw > tw || ay + ah > th) throw Failure(broken())
                    for (r in ay until ay + ah) px.fill(c, r * tw + ax, r * tw + ax + aw)
                }
            frame.put(px, x + tx, y + ty, tw, th)
        }
    }

    /**
     * A zlib stream that continues from one piece to the next. It reads in blocks: one byte at a time would be very
     * slow.
     */
    private inner class Zlib {
        private val z = Inflater()
        private val inflated = ByteArray(16384)
        private var from = 0
        private var a = 0
        private var last = ByteArray(0)

        /** What the previous block left behind is still part of the stream. */
        fun data(d: ByteArray) {
            val r = z.remaining
            last = if (r == 0) d else last.copyOfRange(last.size - r, last.size) + d
            z.setInput(last)
        }

        private fun fill() {
            if (from < a) return
            from = 0
            a =
                try {
                    z.inflate(inflated)
                } catch (e: java.util.zip.DataFormatException) {
                    throw Failure(broken())
                }
            if (a == 0) throw Failure(broken())
        }

        fun u8(): Int {
            fill()
            return inflated[from++].toInt() and 255
        }

        fun read(n: Int): ByteArray {
            if (n < 0 || n > TOO_MUCH) throw Failure(broken())
            val o = ByteArray(n)
            var i = 0
            while (i < n) {
                fill()
                val k = minOf(n - i, a - from)
                System.arraycopy(inflated, from, o, i, k)
                from += k
                i += k
            }
            return o
        }

        fun hue() = BLACK or (u8() shl 16) or (u8() shl 8) or u8()

        fun restart() {
            z.reset()
            from = 0
            a = 0
            last = ByteArray(0)
        }

        fun finish() = z.end()
    }

    private val zr = Zlib()
    private val zt = Array(4) { Zlib() }

    /** Frees the memory of the decompression. Only from the thread of `receiveUpdates`, when it has finished. */
    fun free() {
        zr.finish()
        zt.forEach { it.finish() }
    }

    private fun zrle(x: Int, y: Int, w: Int, h: Int) {
        zr.data(bytes(s32()))
        val px = IntArray(4096)
        fun hue() = zr.hue()
        for (ty in 0 until h step 64) for (tx in 0 until w step 64) {
            val tw = minOf(64, w - tx)
            val th = minOf(64, h - ty)
            val n = tw * th
            val s = zr.u8()
            fun runLength(): Int {
                var k = 1
                while (true) {
                    val v = zr.u8()
                    k += v
                    if (k > n) throw Failure(broken())
                    if (v != 255) return k
                }
            }
            when {
                s == 0 -> {
                    val d = zr.read(n * 3)
                    for (i in 0 until n) px[i] = rgb(d, i * 3)
                }
                s == 1 -> px.fill(hue(), 0, n)
                s <= 16 -> {
                    val pal = IntArray(s) { hue() }
                    val bit = if (s == 2) 1 else if (s <= 4) 2 else 4
                    val rowBytes = (tw * bit + 7) / 8
                    val d = zr.read(rowBytes * th)
                    for (r in 0 until th) for (c in 0 until tw) {
                        val i =
                            d[r * rowBytes + c * bit / 8].toInt() and 255 shr 8 - bit - c * bit % 8 and (1 shl bit) - 1
                        if (i >= s) throw Failure(broken())
                        px[r * tw + c] = pal[i]
                    }
                }
                s == 128 -> {
                    var i = 0
                    while (i < n) {
                        val c = hue()
                        val k = runLength()
                        if (i + k > n) throw Failure(broken())
                        px.fill(c, i, i + k)
                        i += k
                    }
                }
                s >= 130 -> {
                    val pal = IntArray(s - 128) { hue() }
                    var i = 0
                    while (i < n) {
                        val v = zr.u8()
                        val k = if (v and 128 != 0) runLength() else 1
                        if (v and 127 >= pal.size || i + k > n) throw Failure(broken())
                        px.fill(pal[v and 127], i, i + k)
                        i += k
                    }
                }
                else -> throw Failure(broken())
            }
            frame.put(px, x + tx, y + ty, tw, th)
        }
    }

    private fun length(): Int {
        var n = 0
        for (i in 0..2) {
            val v = u8()
            n = n or ((if (i == 2) v else v and 127) shl 7 * i)
            if (v and 128 == 0) break
        }
        return n
    }

    private fun tightBytes(stream: Int, n: Int): ByteArray =
        if (n < 12) bytes(n)
        else {
            zt[stream].data(bytes(length()))
            zt[stream].read(n)
        }

    private fun tightRect(x: Int, y: Int, w: Int, h: Int) {
        val c = u8()
        for (i in 0..3) if (c shr i and 1 != 0) zt[i].restart()
        val kind = c shr 4
        val n = w * h
        if (kind == 8) {
            val col = rgb(bytes(3), 0)
            var r = 0
            val band = IntArray(w * minOf(64, h)) { col }
            while (r < h) {
                val k = minOf(64, h - r)
                frame.put(band, x, y + r, w, k)
                r += k
            }
            return
        }
        if (kind == 9) return frame.drawJpeg(bytes(length()), x, y, w, h)
        if (kind > 9) throw Failure(broken())
        val stream = kind and 3
        val filter = if (kind and 4 != 0) u8() else 0
        val px = IntArray(n)
        when (filter) {
            0 -> {
                val d = tightBytes(stream, n * 3)
                for (i in 0 until n) px[i] = rgb(d, i * 3)
            }
            1 -> {
                val k = u8() + 1
                val t = bytes(k * 3)
                val pal = IntArray(k) { rgb(t, it * 3) }
                if (k <= 2) {
                    val rowBytes = (w + 7) / 8
                    val d = tightBytes(stream, rowBytes * h)
                    for (r in 0 until h) for (i in 0 until w) px[r * w + i] =
                        pal[minOf(k - 1, d[r * rowBytes + i / 8].toInt() shr 7 - i % 8 and 1)]
                } else {
                    val d = tightBytes(stream, n)
                    for (i in 0 until n) px[i] = pal.getOrElse(d[i].toInt() and 255) { throw Failure(broken()) }
                }
            }
            2 -> {
                val d = tightBytes(stream, n * 3)
                val g = w * 3
                for (r in 0 until h) for (i in 0 until g) {
                    val q = r * g + i
                    val sin = if (i >= 3) d[q - 3].toInt() and 255 else 0
                    val up = if (r > 0) d[q - g].toInt() and 255 else 0
                    val an = if (i >= 3 && r > 0) d[q - g - 3].toInt() and 255 else 0
                    d[q] = (d[q] + (sin + up - an).coerceIn(0, 255)).toByte()
                }
                for (i in 0 until n) px[i] = rgb(d, i * 3)
            }
            else -> throw Failure(broken())
        }
        frame.put(px, x, y, w, h)
    }

    // ---------- hands ----------
    fun pointer(x: Int, y: Int, buttons: Int) {
        if (isOpen) send(Packet().u8(5).u8(buttons).u16(x).u16(y).finish())
    }

    fun sendKey(symbol: Int, down: Boolean) {
        if (isOpen && symbol != 0) send(Packet().u8(4).u8(if (down) 1 else 0).u16(0).u32(symbol).finish())
    }

    companion object {
        private const val BLACK = 0xFF000000.toInt()
        private const val TOO_MUCH = 64 shl 20
        private const val SCREEN_MAX = 24_000_000L
        /**
         * Known sign-ins: none, VNC password, RA2 without encryption, Tight, VeNCrypt, Apple, MS-Logon II, user name
         * and password.
         */
        private val KNOWN = listOf(6, 2, 30, 113, 1, 16, 19, 256)
        /** Those that send the password readable by someone in the middle. */
        val IN_CLEAR = setOf(129, 256)
        /** They encrypt user name and password without proving who answers: Apple and Windows. */
        val NO_IDENTITY = setOf(30, 113)

        /** Base64 without Android, so it can be tested anywhere; without the final "=" signs. */
        private fun base64(d: ByteArray) = java.util.Base64.getEncoder().withoutPadding().encodeToString(d)
    }
}
