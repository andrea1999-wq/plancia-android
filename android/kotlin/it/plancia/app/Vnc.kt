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

/** Dove finisce l'immagine di un desktop remoto. I colori sono ARGB. */
interface Quadro {
    fun misura(larga: Int, alta: Int)
    fun metti(px: IntArray, x: Int, y: Int, w: Int, h: Int)
    fun copia(sx: Int, sy: Int, x: Int, y: Int, w: Int, h: Int)
    fun foto(jpeg: ByteArray, x: Int, y: Int, w: Int, h: Int)
    /** Un aggiornamento è finito: si può mostrare. */
    fun mostra()
}

/**
 * Client VNC (RFB 3.3, 3.7 e 3.8). Non apre connessioni: legge con `arriva` (vuoto = fine) e scrive con `manda`.
 * Gli accessi sono gli stessi della versione con noVNC, e così l'impronta della chiave del server.
 */
class Vnc(private val arriva: () -> ByteArray, private val manda: (ByteArray) -> Unit, private val quadro: Quadro, private var utente: String, private var password: String?,
          /** Vero = chiede anche l'utente. null = annullato. */ private val accesso: (Boolean) -> Pair<String, String>?,
          /** Dice con quale accesso si sta per entrare, prima di mandare qualunque cosa: per fermarsi lancia un errore. */ private val prudenza: (Int) -> Unit = {}, private val fidati: (String) -> Boolean) {
    class Errore(m: String, causa: Throwable? = null) : Exception(m, causa)
    /** Il collegamento è finito. */
    private class Finito : IOException()

    // ---------- byte ----------
    private var b = ByteArray(0); private var p = 0
    private fun pieno() { while (p >= b.size) { b = arriva(); p = 0; if (b.isEmpty()) throw Finito() } }
    private fun u8(): Int { pieno(); return b[p++].toInt() and 255 }
    private fun u16() = u8() shl 8 or u8()
    private fun s32() = u16() shl 16 or u16()
    private fun byte(n: Int): ByteArray { if (n < 0 || n > TROPPO) throw Errore(rotto()); val o = ByteArray(n); var i = 0; while (i < n) { pieno(); val k = minOf(n - i, b.size - p); System.arraycopy(b, p, o, i, k); p += k; i += k }; return o }
    private fun salta(n: Long) { if (n < 0 || n > TROPPO) throw Errore(rotto()); var r = n; while (r > 0) { pieno(); val k = minOf(r, (b.size - p).toLong()); p += k.toInt(); r -= k } }
    private fun rotto() = T.r("Risposta VNC non valida")
    private class Esce { val o = ByteArrayOutputStream(); private val d = DataOutputStream(o); fun u8(n: Int) = apply { d.writeByte(n) }; fun u16(n: Int) = apply { d.writeShort(n) }; fun u32(n: Int) = apply { d.writeInt(n) }; fun b(x: ByteArray) = apply { d.write(x) }; fun fine() = o.toByteArray()!! }

    // ---------- accesso ----------
    private var versione = 38; private var chiesto = false; private var tight = false; private val caso = SecureRandom()
    var larga = 0; private set
    var alta = 0; private set
    @Volatile var aperta = false; private set
    /** Quello che si chiede al server, in ordine di preferenza: copia, Tight, ZRLE, Hextile, grezzo; poi qualità 6 e compressione 2. */
    internal var codifiche = listOf(1, 7, 16, 5, 0, -26, -254)
    /** Colori ridotti: li vuole solo Intel AMT. */
    private var pochi = false

    /** Arriva fino alla prima richiesta dell'immagine. */
    fun collega() {
        try { saluto() } catch (e: Finito) { throw Errore(if (chiesto) T.r("Connessione interrotta") else sconosciuto()) }
        aperta = true
    }
    private fun sconosciuto() = T.r("Il server VNC ha chiuso la connessione: può usare un tipo di sicurezza che Plancia non conosce")
    private fun saluto() {
        val v = String(byte(12), Charsets.ISO_8859_1); if (!v.startsWith("RFB ")) throw Errore(T.r("Su questa porta non risponde un server VNC"))
        versione = when (v.substring(4, 11)) { "003.003", "003.006" -> 33; "003.007" -> 37; "003.008", "003.889", "004.000", "004.001", "005.000" -> 38; else -> throw Errore(rotto()) }
        manda("RFB 003.00${versione - 30}\n".toByteArray())
        val tipo = if (versione >= 37) { val n = u8(); if (n == 0) rifiuta(); val t = migliore(byte(n).map { it.toInt() and 255 }) ?: throw Errore(sconosciuto()); manda(byteArrayOf(t.toByte())); t } else s32().also { if (it == 0) rifiuta() }
        if (entra(tipo) && u32Esito() != 0) { if (versione >= 38) rifiuta() else throw Errore(T.r("Password VNC errata")) }
        manda(byteArrayOf(1)); avvio()
    }
    private fun u32Esito() = s32()
    /** Il server dice perché non fa entrare. */
    private fun rifiuta(): Nothing {
        val perche = try { val n = s32(); if (n in 1..4096) String(byte(n)).trim() else "" } catch (e: Finito) { "" }
        throw Errore(if (perche.isNotEmpty() && !Regex("(?i)authentication fail.*").matches(perche)) T.r("Il server VNC rifiuta: {0}", perche) else T.r("Password VNC errata"))
    }
    /** L'ordine lo decide Plancia: chi si mette in mezzo non può scegliere l'accesso che fa uscire la password. Con un utente salvato vengono prima quelli che lo usano. */
    private fun migliore(offerti: List<Int>) = (if (utente.isEmpty()) SO else listOf(6, 30, 113) + SO).firstOrNull { it in offerti }
    /** Chiede solo quello che manca. */
    private fun credenziali(conUtente: Boolean) { if (password != null && (!conUtente || utente.isNotEmpty())) return; chiesto = true; val r = accesso(conUtente) ?: throw Errore(T.r("Annullato")); utente = utente.ifEmpty { r.first }; password = r.second }
    /** Vero = il server manda poi l'esito. */
    private fun entra(tipo: Int): Boolean {
        if (tipo != 16 && tipo != 19) prudenza(tipo)
        when (tipo) {
            1 -> return versione >= 38
            2 -> { val sfida = byte(16); credenziali(false); manda(des(password!!.toByteArray(Charsets.ISO_8859_1), sfida, null)) }
            6 -> ra2()
            16 -> return tight()
            19 -> {
                if (u8() != 0 || u8() != 2) throw Errore(sconosciuto()); manda(byteArrayOf(0, 2)); if (u8() != 0) throw Errore(sconosciuto())
                val l = List(u8()) { s32() }; val t = migliore(l.filter { it != 19 && it != 16 }) ?: throw Errore(sconosciuto()); manda(Esce().u32(t).fine()); return entra(t)
            }
            30 -> {
                val g = byte(2); val n = u16(); if (n < 16) throw Errore(rotto()); val primo = byte(n); val suo = byte(n); credenziali(true); val (mia, comune) = dh(g, primo, suo)
                val c = casuali(128); testo(c, 0, utente, 63); testo(c, 64, password!!, 63); val a = AESEngine.newInstance().apply { init(true, KeyParameter(MessageDigest.getInstance("MD5").digest(comune))) }
                for (i in 0 until 128 step 16) a.processBlock(c, i, c, i); manda(c + mia)
            }
            113 -> {
                val g = byte(8); val primo = byte(8); val suo = byte(8); credenziali(true); val (mia, comune) = dh(g, primo, suo)
                val u = casuali(256); testo(u, 0, utente, 255); val w = casuali(64); testo(w, 0, password!!, 63); manda(mia + des(comune, u, comune) + des(comune, w, comune))
            }
            256, 129 -> { credenziali(true); val u = utente.toByteArray(); val w = password!!.toByteArray(); manda(Esce().u32(u.size).u32(w.size).b(u).b(w).fine()) }
            else -> throw Errore(sconosciuto())
        }
        return true
    }
    private fun casuali(n: Int) = ByteArray(n).also { caso.nextBytes(it) }
    private fun testo(dove: ByteArray, da: Int, s: String, max: Int) { val x = s.toByteArray().take(max).toByteArray(); x.copyInto(dove, da); dove[da + x.size] = 0 }
    private fun lungo(n: BigInteger, byte: Int): ByteArray { val x = n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray(); return ByteArray(byte - x.size) + x }
    /** La nostra chiave pubblica e il segreto comune. */
    private fun dh(g: ByteArray, primo: ByteArray, suo: ByteArray): Pair<ByteArray, ByteArray> {
        val m = BigInteger(1, primo); if (m.signum() == 0) throw Errore(rotto()); val x = BigInteger(1, casuali(primo.size)); return lungo(BigInteger(1, g).modPow(x, m), primo.size) to lungo(BigInteger(1, suo).modPow(x, m), primo.size)
    }
    /** Il DES di VNC legge i bit di ogni byte della chiave al contrario. Con `iv` concatena i blocchi. */
    private fun des(chiave: ByteArray, dati: ByteArray, iv: ByteArray?): ByteArray {
        val k = ByteArray(8) { i -> if (i < chiave.size) (Integer.reverse(chiave[i].toInt()) ushr 24).toByte() else 0 }; val e = DESEngine().apply { init(true, KeyParameter(k)) }; val o = dati.copyOf(); var y = iv
        for (i in o.indices step 8) { if (y != null) for (j in 0..7) o[i + j] = (o[i + j].toInt() xor y[j].toInt()).toByte(); e.processBlock(o, i, o, i); if (y != null) y = o.copyOfRange(i, i + 8) }; return o
    }
    private fun tight(): Boolean {
        tight = true; val n = s32(); if (n !in 0..64) throw Errore(rotto())
        if (n > 0) { val l = List(n) { s32() to String(byte(12), Charsets.ISO_8859_1) }; if (l.none { it.first == 0 && it.second == "TGHTNOTUNNEL" || it.first == 1 && it.second == "SICRSCHANNEL" }) throw Errore(sconosciuto()); manda(Esce().u32(0).fine()) }
        val k = s32(); if (k !in 0..64) throw Errore(rotto()); if (k == 0) return true; val modi = List(k) { s32(); String(byte(12), Charsets.ISO_8859_1) }
        val (_, t) = listOf("STDVVNCAUTH_" to 2, "STDVNOAUTH__" to 1, "TGHTULGNAUTH" to 129).firstOrNull { it.first in modi } ?: throw Errore(sconosciuto()); manda(Esce().u32(t).fine()); if (t != 1) entra(t) else prudenza(1); return true
    }
    /** Messaggi cifrati e firmati di RA2 (AES-EAX), con un contatore al posto del numero casuale. */
    private class Busta(private val chiave: ByteArray) {
        private val conta = ByteArray(16)
        fun fai(cifra: Boolean, d: ByteArray, lungo: Int): ByteArray {
            val e = EAXBlockCipher(AESEngine.newInstance()); e.init(cifra, AEADParameters(KeyParameter(chiave), 128, conta.copyOf(), byteArrayOf((lungo shr 8).toByte(), lungo.toByte()))); val o = ByteArray(e.getOutputSize(d.size)); val n = e.processBytes(d, 0, d.size, o, 0); e.doFinal(o, n)
            var i = 0; while (i < 16 && ++conta[i] == 0.toByte()) i++; return o
        }
    }
    private fun ra2() {
        val bit = s32(); if (bit !in 1024..8192) throw Errore(rotto()); val n = (bit + 7) / 8; val sn = byte(n); val se = byte(n); val sua = Esce().u32(bit).b(sn).b(se).fine()
        val impronta = "SHA256:" + base64(MessageDigest.getInstance("SHA-256").digest(sua.joinToString("") { "%02x".format(it) }.toByteArray())); if (!fidati(impronta)) throw Errore(T.r("Identità del server non accettata"))
        val mia = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, caso) }.generateKeyPair(); val pub = mia.public as java.security.interfaces.RSAPublicKey; val priv = mia.private as java.security.interfaces.RSAPrivateKey
        val nostra = Esce().u32(2048).b(lungo(pub.modulus, 256)).b(lungo(pub.publicExponent, 256)).fine(); manda(nostra)
        val nostro = casuali(16); fun rsa(cifra: Boolean, k: RSAKeyParameters, d: ByteArray): ByteArray = PKCS1Encoding(RSAEngine()).run { init(cifra, if (cifra) ParametersWithRandom(k, caso) else k); processBlock(d, 0, d.size) }
        try {
            manda(Esce().u16(n).b(rsa(true, RSAKeyParameters(false, BigInteger(1, sn), BigInteger(1, se)), nostro)).fine()); if (u16() != 256) throw Errore(rotto())
            val suo = rsa(false, RSAKeyParameters(true, priv.modulus, priv.privateExponent), byte(256)); if (suo.size != 16) throw Errore(rotto())
            fun sha(vararg x: ByteArray) = MessageDigest.getInstance("SHA-1").run { x.forEach { update(it) }; digest()!! }
            val va = Busta(sha(suo, nostro).copyOf(16)); val viene = Busta(sha(nostro, suo).copyOf(16)); fun scrivi(d: ByteArray) = manda(Esce().u16(d.size).b(va.fai(true, d, d.size)).fine())
            fun leggi(k: Int): ByteArray { if (u16() != k) throw Errore(rotto()); return viene.fai(false, byte(k + 16), k) }
            scrivi(sha(nostra, sua)); if (!MessageDigest.isEqual(leggi(20), sha(sua, nostra))) throw Errore(rotto())
            val tipo = leggi(1)[0].toInt(); if (tipo != 1 && tipo != 2) throw Errore(rotto()); credenziali(tipo == 1)
            val u = if (tipo == 1) utente.toByteArray().take(255).toByteArray() else ByteArray(0); val w = password!!.toByteArray().take(255).toByteArray(); scrivi(Esce().u8(u.size).b(u).u8(w.size).b(w).fine())
        } catch (e: CryptoException) { throw Errore(rotto(), e) } catch (e: RuntimeException) { throw Errore(rotto(), e) }
    }

    // ---------- immagine ----------
    private fun misura(w: Int, h: Int) { if (w < 1 || h < 1) throw Errore(rotto()); if (w.toLong() * h > SCHERMO) throw Errore(T.r("Lo schermo del server è troppo grande per il telefono")); larga = w; alta = h; quadro.misura(w, h) }
    private fun avvio() {
        val w = u16(); val h = u16(); byte(16); val n = s32(); if (n !in 0..65536) throw Errore(rotto()); pochi = String(byte(n)) == "Intel(r) AMT KVM"
        if (tight) { val tot = u16() + u16() + u16(); u16(); salta(tot * 16L) }
        misura(w, h)
        // Byte nell'ordine rosso, verde, blu: vale per tutte le codifiche.
        manda(if (pochi) Esce().u32(0).u8(8).u8(8).u8(0).u8(1).u16(3).u16(3).u16(3).u8(0).u8(2).u8(4).b(ByteArray(3)).fine() else Esce().u32(0).u8(32).u8(24).u8(0).u8(1).u16(255).u16(255).u16(255).u8(0).u8(8).u8(16).b(ByteArray(3)).fine())
        // Sempre: cambio di misura, ultimo pezzo, puntatore a parte (sul telefono non si disegna).
        val cod = if (pochi) listOf(1, 0, -223, -224, -308) else codifiche + listOf(-223, -224, -308, -239); manda(Esce().u8(2).u8(0).u16(cod.size).apply { cod.forEach { u32(it) } }.fine()); chiedi(false)
    }
    private fun chiedi(soloNovita: Boolean) = manda(Esce().u8(3).u8(if (soloNovita) 1 else 0).u16(0).u16(0).u16(larga).u16(alta).fine())

    /** Riceve finché il server resta collegato. Al ritorno la sessione è finita. */
    fun gira() {
        try { while (true) when (u8()) { 0 -> novita(); 1 -> { byte(3); salta(u16() * 6L) }; 2 -> {}; 3 -> { byte(3); val n = s32().toLong(); salta(if (n < 0) -n else n) }; else -> throw Errore(rotto()) } } catch (e: Finito) { /* chiuso dal server o da noi */ }
    }
    private fun novita() {
        u8(); val n = u16(); var i = 0; var nuova = false
        while (i < n || n == 65535) {
            i++; val x = u16(); val y = u16(); val w = u16(); val h = u16(); val c = s32()
            when (c) {
                -224 -> break
                -223 -> { misura(w, h); nuova = true; continue }
                -308 -> { val k = u8(); byte(3); salta(k * 16L); if (!(x == 1 && y != 0) && (w != larga || h != alta)) { misura(w, h); nuova = true }; continue }
                -239 -> { salta(w.toLong() * h * (if (pochi) 1 else 4) + (w + 7) / 8 * h.toLong()); continue }
            }
            if (x + w > larga || y + h > alta) throw Errore(rotto()); if (w == 0 || h == 0) { if (c == 16) salta(s32().toLong()); continue }
            when (c) {
                0 -> grezzo(x, y, w, h); 1 -> { val sx = u16(); val sy = u16(); if (sx + w > larga || sy + h > alta) throw Errore(rotto()); quadro.copia(sx, sy, x, y, w, h) }
                5 -> hextile(x, y, w, h); 7 -> strette(x, y, w, h); 16 -> zrle(x, y, w, h); else -> throw Errore(rotto())
            }
        }
        quadro.mostra(); chiedi(!nuova)
    }
    private fun rgb(d: ByteArray, i: Int) = NERO or (d[i].toInt() and 255 shl 16) or (d[i + 1].toInt() and 255 shl 8) or (d[i + 2].toInt() and 255)
    private fun poco(n: Int) = NERO or ((n and 3) * 85 shl 16) or ((n shr 2 and 3) * 85 shl 8) or (n shr 4 and 3) * 85
    /** Una fascia alla volta, così uno schermo intero non occupa memoria due volte. */
    private fun grezzo(x: Int, y: Int, w: Int, h: Int) {
        var r = 0; while (r < h) { val k = minOf(64, h - r); val px = if (pochi) byte(w * k).let { d -> IntArray(w * k) { poco(d[it].toInt()) } } else byte(w * k * 4).let { d -> IntArray(w * k) { rgb(d, it * 4) } }; quadro.metti(px, x, y + r, w, k); r += k }
    }
    private fun hextile(x: Int, y: Int, w: Int, h: Int) {
        var fondo = NERO; var sopra = NERO; fun colore() = rgb(byte(4), 0)
        val px = IntArray(256)
        for (ty in 0 until h step 16) for (tx in 0 until w step 16) {
            val tw = minOf(16, w - tx); val th = minOf(16, h - ty); val s = u8(); if (s and 1 != 0) { grezzo(x + tx, y + ty, tw, th); continue }
            if (s and 2 != 0) fondo = colore(); if (s and 4 != 0) sopra = colore(); px.fill(fondo, 0, tw * th)
            if (s and 8 != 0) repeat(u8()) { val c = if (s and 16 != 0) colore() else sopra; val a = u8(); val m = u8(); val ax = a shr 4; val ay = a and 15; val aw = (m shr 4) + 1; val ah = (m and 15) + 1; if (ax + aw > tw || ay + ah > th) throw Errore(rotto()); for (r in ay until ay + ah) px.fill(c, r * tw + ax, r * tw + ax + aw) }
            quadro.metti(px, x + tx, y + ty, tw, th)
        }
    }

    /** Un flusso zlib che continua da un pezzo all'altro. Legge a blocchi: un byte alla volta sarebbe lentissimo. */
    private inner class Zlib {
        private val z = Inflater(); private val pronti = ByteArray(16384); private var da = 0; private var a = 0; private var ultimo = ByteArray(0)
        /** Quello che il blocco di prima ha lasciato indietro fa ancora parte del flusso. */
        fun dati(d: ByteArray) { val r = z.remaining; ultimo = if (r == 0) d else ultimo.copyOfRange(ultimo.size - r, ultimo.size) + d; z.setInput(ultimo) }
        private fun riempi() { if (da < a) return; da = 0; a = try { z.inflate(pronti) } catch (e: java.util.zip.DataFormatException) { throw Errore(rotto()) }; if (a == 0) throw Errore(rotto()) }
        fun u8(): Int { riempi(); return pronti[da++].toInt() and 255 }
        fun leggi(n: Int): ByteArray { if (n < 0 || n > TROPPO) throw Errore(rotto()); val o = ByteArray(n); var i = 0; while (i < n) { riempi(); val k = minOf(n - i, a - da); System.arraycopy(pronti, da, o, i, k); da += k; i += k }; return o }
        fun colore() = NERO or (u8() shl 16) or (u8() shl 8) or u8()
        fun daCapo() { z.reset(); da = 0; a = 0; ultimo = ByteArray(0) }
        fun fine() = z.end()
    }
    private val zr = Zlib(); private val zt = Array(4) { Zlib() }
    /** Libera la memoria della decompressione. Solo dal filo di `gira`, quando ha finito. */
    fun libera() { zr.fine(); zt.forEach { it.fine() } }

    private fun zrle(x: Int, y: Int, w: Int, h: Int) {
        zr.dati(byte(s32())); val px = IntArray(4096); fun colore() = zr.colore()
        for (ty in 0 until h step 64) for (tx in 0 until w step 64) {
            val tw = minOf(64, w - tx); val th = minOf(64, h - ty); val n = tw * th; val s = zr.u8()
            fun corsa(): Int { var k = 1; while (true) { val v = zr.u8(); k += v; if (k > n) throw Errore(rotto()); if (v != 255) return k } }
            when {
                s == 0 -> { val d = zr.leggi(n * 3); for (i in 0 until n) px[i] = rgb(d, i * 3) }
                s == 1 -> px.fill(colore(), 0, n)
                s <= 16 -> { val pal = IntArray(s) { colore() }; val bit = if (s == 2) 1 else if (s <= 4) 2 else 4; val riga = (tw * bit + 7) / 8; val d = zr.leggi(riga * th); for (r in 0 until th) for (c in 0 until tw) { val i = d[r * riga + c * bit / 8].toInt() and 255 shr 8 - bit - c * bit % 8 and (1 shl bit) - 1; if (i >= s) throw Errore(rotto()); px[r * tw + c] = pal[i] } }
                s == 128 -> { var i = 0; while (i < n) { val c = colore(); val k = corsa(); if (i + k > n) throw Errore(rotto()); px.fill(c, i, i + k); i += k } }
                s >= 130 -> { val pal = IntArray(s - 128) { colore() }; var i = 0; while (i < n) { val v = zr.u8(); val k = if (v and 128 != 0) corsa() else 1; if (v and 127 >= pal.size || i + k > n) throw Errore(rotto()); px.fill(pal[v and 127], i, i + k); i += k } }
                else -> throw Errore(rotto())
            }
            quadro.metti(px, x + tx, y + ty, tw, th)
        }
    }

    private fun lunghezza(): Int { var n = 0; for (i in 0..2) { val v = u8(); n = n or ((if (i == 2) v else v and 127) shl 7 * i); if (v and 128 == 0) break }; return n }
    private fun stretti(flusso: Int, n: Int): ByteArray = if (n < 12) byte(n) else { zt[flusso].dati(byte(lunghezza())); zt[flusso].leggi(n) }
    private fun strette(x: Int, y: Int, w: Int, h: Int) {
        val c = u8(); for (i in 0..3) if (c shr i and 1 != 0) zt[i].daCapo(); val tipo = c shr 4; val n = w * h
        if (tipo == 8) { val col = rgb(byte(3), 0); var r = 0; val fascia = IntArray(w * minOf(64, h)) { col }; while (r < h) { val k = minOf(64, h - r); quadro.metti(fascia, x, y + r, w, k); r += k }; return }
        if (tipo == 9) return quadro.foto(byte(lunghezza()), x, y, w, h); if (tipo > 9) throw Errore(rotto())
        val flusso = tipo and 3; val filtro = if (tipo and 4 != 0) u8() else 0; val px = IntArray(n)
        when (filtro) {
            0 -> { val d = stretti(flusso, n * 3); for (i in 0 until n) px[i] = rgb(d, i * 3) }
            1 -> {
                val k = u8() + 1; val t = byte(k * 3); val pal = IntArray(k) { rgb(t, it * 3) }
                if (k <= 2) { val riga = (w + 7) / 8; val d = stretti(flusso, riga * h); for (r in 0 until h) for (i in 0 until w) px[r * w + i] = pal[minOf(k - 1, d[r * riga + i / 8].toInt() shr 7 - i % 8 and 1)] }
                else { val d = stretti(flusso, n); for (i in 0 until n) px[i] = pal.getOrElse(d[i].toInt() and 255) { throw Errore(rotto()) } }
            }
            2 -> { val d = stretti(flusso, n * 3); val g = w * 3; for (r in 0 until h) for (i in 0 until g) { val q = r * g + i; val sin = if (i >= 3) d[q - 3].toInt() and 255 else 0; val su = if (r > 0) d[q - g].toInt() and 255 else 0; val an = if (i >= 3 && r > 0) d[q - g - 3].toInt() and 255 else 0; d[q] = (d[q] + (sin + su - an).coerceIn(0, 255)).toByte() }; for (i in 0 until n) px[i] = rgb(d, i * 3) }
            else -> throw Errore(rotto())
        }
        quadro.metti(px, x, y, w, h)
    }

    // ---------- mani ----------
    fun punta(x: Int, y: Int, bottoni: Int) { if (aperta) manda(Esce().u8(5).u8(bottoni).u16(x).u16(y).fine()) }
    fun tasto(simbolo: Int, giu: Boolean) { if (aperta && simbolo != 0) manda(Esce().u8(4).u8(if (giu) 1 else 0).u16(0).u32(simbolo).fine()) }

    companion object {
        private const val NERO = 0xFF000000.toInt(); private const val TROPPO = 64 shl 20; private const val SCHERMO = 24_000_000L
        /** Accessi conosciuti: nessuno, password VNC, RA2 senza cifratura, Tight, VeNCrypt, Apple, MS-Logon II, utente e password. */
        private val SO = listOf(6, 2, 30, 113, 1, 16, 19, 256)
        /** Quelli che mandano la password leggibile da chi sta in mezzo. */
        val IN_CHIARO = setOf(129, 256)
        /** Cifrano utente e password senza provare chi risponde: Apple e Windows. */
        val SENZA_IDENTITA = setOf(30, 113)
        /** Base64 senza Android, per poterlo provare ovunque; senza gli "=" finali. */
        private fun base64(d: ByteArray) = java.util.Base64.getEncoder().withoutPadding().encodeToString(d)
    }
}
