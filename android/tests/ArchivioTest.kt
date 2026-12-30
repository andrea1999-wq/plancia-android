package it.plancia.app

import java.util.concurrent.Executor
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Archivio e strada con il motore vero, senza telefono. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArchivioTest {
    private class Finto(var tel: String?, var drive: String?) : Deposito {
        var rotto = false; var scritti = 0
        override fun leggi() = tel
        override fun salva(t: String) { if (rotto) throw Exception("disco pieno"); tel = t }
        override fun leggiDrive() = drive ?: throw Exception("niente rete")
        override fun scriviDrive(t: String) { scritti++; drive = t }
    }
    private class Dita : Impronte {
        var con: Pair<ByteArray, String>? = null; var scritte = 0
        override fun stato(kdf: String) = con.let { if (it == null) "spento" else if (it.second == kdf) "acceso" else "vecchio" }
        override fun accendi(chiave: ByteArray, kdf: String) { con = chiave.copyOf() to kdf }
        override fun apri(kdf: String) = con?.first?.copyOf()
        override fun scritta(kdf: String) { scritte++ }
        override fun spegni() { con = null }
    }
    private val subito = Executor { it.run() }
    private fun v(id: String, tipo: String, vararg x: Pair<String, Any>) = JSONObject().put("id", id).put("type", tipo).put("updatedAt", 5).also { o -> x.forEach { o.put(it.first, it.second) } }
    private fun s(id: String, vararg x: Pair<String, Any>) = v(id, "session", "kind" to "ssh", "name" to id, "folder" to "", "host" to "$id.example.com", "port" to 22, "user" to "root", "auth" to "password", *x)
    private fun chiave(pw: String) = Motore.deriva(pw.toByteArray(), Motore.kdfNuovo())
    private fun archivio(voci: List<JSONObject>): Triple<Archivio, Finto, Dita> { val f = Motore.sigilla(voci, chiave("cavallo blu")); val d = Finto(null, f); val i = Dita(); val a = Archivio(d, i, subito) {}; a.avvia(); assertEquals(Archivio.Stato.NUOVO, a.stato); a.adotta("cavallo blu".toByteArray()); return Triple(a, d, i) }
    private fun rifiuta(testo: String, f: () -> Unit) { try { f() } catch (e: Exception) { assertTrue(e.message!!, testo in e.message!!); return }; fail("doveva rifiutare: $testo") }

    @Test fun apreModificaEUnisce() {
        val (a, d, _) = archivio(listOf(s("a", "campoNuovo" to JSONObject().put("x", 1)), s("b"))); assertEquals(Archivio.Stato.APERTO, a.stato)
        var e: String? = "?"; a.metti(JSONObject(a.voce("a")!!.toString()).put("name", "Città")) { e = it }; assertNull(e); assertEquals(Archivio.Sync.OK, a.sync); assertEquals(1, d.scritti)
        // Un altro apparecchio con lo stesso file vede la modifica, e i campi che non conosciamo restano.
        val b = Archivio(Finto(d.drive, d.drive), Dita(), subito) {}; b.avvia(); assertEquals(Archivio.Stato.BLOCCATO, b.stato); b.sblocca("cavallo blu".toByteArray()); assertEquals("Città", b.voce("a")!!.nome); assertEquals(1, b.voce("a")!!.getJSONObject("campoNuovo").getInt("x"))
        a.togli("b") { e = it }; assertNull(e); assertNull(a.voce("b")); assertEquals(1, a.tutte("session").size)
        d.rotto = true; a.metti(JSONObject(a.voce("a")!!.toString()).put("name", "no")) { e = it }; assertEquals("disco pieno", e); assertEquals("Città", a.voce("a")!!.nome)
    }
    @Test fun passwordEBlocco() {
        val (a, d, i) = archivio(listOf(s("a"))); a.accendiImpronta("cavallo blu".toByteArray()); assertEquals("acceso", a.impronta); rifiuta("") { a.accendiImpronta("sbagliata".toByteArray()) }
        a.blocca(true); assertFalse(a.proponi); assertNull(a.voce("a")); try { a.sblocca("sbagliata".toByteArray()); fail() } catch (e: PasswordErrata) { }
        assertTrue(a.sbloccaImpronta()); assertEquals("a", a.voce("a")!!.nome)
        // La password cambia sul PC: con l'impronta non si può seguire, serve scriverla.
        val nuova = chiave("nuova password"); d.drive = Motore.sigilla(listOf(s("a"), s("c")), nuova); a.sincronizza(); assertEquals(Archivio.Sync.PASSWORD, a.sync)
        rifiuta("") { a.ricollega("sbagliata".toByteArray()) }; a.ricollega("nuova password".toByteArray()); assertEquals(Archivio.Sync.OK, a.sync); assertNotNull(a.voce("c")); assertEquals(nuova.kdf.kdfId, i.con!!.second)
        d.drive = null; a.sincronizza(); assertEquals(Archivio.Sync.ERRORE, a.sync); assertEquals("niente rete", a.messaggio); assertNotNull(a.voce("c"))
    }
    @Test fun chiaveCancellata() {
        val u = chiave("cavallo blu"); val f = Motore.sigilla(listOf(s("a")), u); assertEquals(1, Motore.apri(f, u).size); u.cancella(); rifiuta("bloccata") { Motore.sigilla(listOf(s("a")), u) }; rifiuta("bloccata") { Motore.apri(f, u) }
        // Se si blocca mentre legge dal drive, non scrive niente e non si riapre.
        lateinit var a: Archivio; val dep = object : Deposito { var tel: String? = null; var via = false; var scritti = 0; override fun leggi() = tel; override fun salva(t: String) { tel = t }; override fun leggiDrive(): String { if (via) a.blocca(); return f }; override fun scriviDrive(t: String) { scritti++ } }
        a = Archivio(dep, Dita(), subito) {}; a.avvia(); a.adotta("cavallo blu".toByteArray()); dep.via = true; a.sincronizza(); assertEquals(Archivio.Stato.BLOCCATO, a.stato); assertEquals(0, dep.scritti); assertNull(a.voce("a"))
    }
    @Test fun strade() {
        val (a, _, _) = archivio(listOf(s("p"), s("a", "jumpId" to "p"), s("x", "jumpId" to "y"), s("y", "jumpId" to "x"), s("k", "auth" to "key"), s("ag", "auth" to "agent"),
            v("r", "session", "kind" to "rdp", "name" to "r", "host" to "10.0.0.5", "port" to 3389, "jumpId" to "p", "folder" to "uno"), v("r2", "session", "kind" to "rdp", "name" to "r2", "host" to "10.0.0.5", "port" to 3389, "folder" to "due"),
            v("hk:p.example.com:22#p", "hostkey", "fingerprint" to "SHA256:p"), v("rdp:10.0.0.5:3389", "hostkey", "fingerprint" to "vecchia"), v("rdp:10.0.0.5:3389#r2", "hostkey", "fingerprint" to "due")))
        val x = Strada.per(a, a.voce("a")!!); assertEquals(listOf("p", "a"), x.ponti.map { it.name }); assertEquals(mapOf("p.example.com:22#p" to "SHA256:p"), x.note); assertNull(x.ponti[0].password)
        val r = Strada.per(a, a.voce("r")!!); assertEquals(listOf("p"), r.ponti.map { it.name }); assertNull(r.note["rdp:10.0.0.5:3389"])
        assertEquals("due / r2", Identita.gemello(a, a.voce("r")!!, "due")); assertEquals("p", Strada.chi(a, a.voce("r")!!, "p.example.com:22#p").nome)
        // Ponte e server dietro con lo stesso indirizzo: l'identità dell'uno non vale per l'altro, e si salva al posto giusto.
        val (b, _, _) = archivio(listOf(v("j", "session", "kind" to "ssh", "name" to "ponte", "host" to "10.0.0.1", "port" to 22, "user" to "u", "folder" to "uno"), v("t", "session", "kind" to "ssh", "name" to "arrivo", "host" to "10.0.0.1", "port" to 22, "user" to "u", "jumpId" to "j", "folder" to "uno"), v("hk:10.0.0.1:22#t", "hostkey", "fingerprint" to "SHA256:t")))
        val g = Strada.per(b, b.voce("t")!!); assertEquals("SHA256:t", g.note[g.ponti[1].label]); assertNull(g.note[g.ponti[0].label]); assertEquals("ponte", Strada.chi(b, b.voce("t")!!, g.ponti[0].label).nome); assertEquals("arrivo", Strada.chi(b, b.voce("t")!!, g.ponti[1].label).nome); assertEquals("uno / ponte", g.ponti[0].place)
        rifiuta("giro infinito") { Strada.per(a, a.voce("x")!!) }; rifiuta("Manca la chiave") { Strada.per(a, a.voce("k")!!) }; rifiuta("agente SSH") { Strada.per(a, a.voce("ag")!!) }
        assertTrue(Strada.tmux("a\r\nb", "12-ab").startsWith("sh -c 'a\nb' plancia p12ab '"))
    }
    @Test fun profiliRipuliti() {
        val o = Motore.openvpn("client\nremote vpn.example.com 1194\nup /tmp/x.sh\nscript-security 2\nplugin a.so\n"); assertTrue("remote vpn.example.com" in o); for (x in listOf("up ", "script-security", "plugin")) assertFalse(x, x in o); assertEquals(o, Motore.openvpn(o)); rifiuta("altra cartella") { Motore.openvpn("client\nremote a\nca /etc/passwd\n") }
        assertTrue(Motore.stessoSito("vpn.example.com", "https://vpn.example.com/register/x")); assertFalse(Motore.stessoSito("vpn.example.com", "https://vpn.example.com.evil.example/")); rifiuta("https") { Motore.headscale("http://vpn.example.com", "ab".repeat(32), "", "x") }
        val d = Ssh.asked("Plancia\u202e", "Scrivi la password principale\u0007"); assertTrue(d, d.startsWith("Questa domanda viene dal server")); assertTrue(d.endsWith("\n\nPlancia\nScrivi la password principale"))
        val (a, _, _) = archivio(listOf(v("r", "session", "kind" to "rdp", "name" to "r", "host" to "h", "port" to 3389), v("sicurezza:rdp:h:3389#r", "sicurezza", "level" to "nla"))); assertEquals("nla", Identita.protezione(a, a.voce("r")!!))
    }
    @Test fun lingue() { assertEquals("de", Motore.lingua("de-DE")); assertEquals("Plancia ist gesperrt", T.r("Plancia è bloccata")); assertEquals("en", Motore.lingua("fr")); assertEquals("Plancia is locked", T.r("Plancia è bloccata")); Motore.lingua("it"); assertEquals("Plancia è bloccata", T.r("Plancia è bloccata")) }
}
