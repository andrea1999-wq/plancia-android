package it.plancia.app

import java.io.File
import org.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Gli stessi comandi e le stesse letture del PC: i casi li prepara android/prove/casi.mjs da src/shared/pannelli.ts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PannelliTest {
    private val casi = JSONObject(File(System.getenv("PLANCIA_CASI")!!).readText())
    private fun out(k: String) = Ssh.Out().apply { val o = casi.getJSONObject("uscite").getJSONObject(k); code = o.getInt("code"); out = o.getString("out"); err = o.getString("err") }
    private fun livello(l: Livello) = when (l) { Livello.MALE -> "bad"; Livello.ATTENTO -> "warn"; else -> "" }
    private fun uguale(k: String, v: Any) = assertEquals(k, casi.getJSONObject("letture").get(k).toString(), v.toString())

    @Test fun comandi() {
        val s = casi.getJSONObject("script"); val p = Pannelli.macchine(out("macchine")).macchine; val g = p.first { it.lxc }; val b = Pannelli.scatole(out("scatole")).first(); val f = Pannelli.foto(out("foto")).first()
        val miei = mapOf("cerca" to Pannelli.CERCA, "macchine" to Pannelli.MACCHINE, "foto" to Pannelli.leggiFoto(g), "start" to Pannelli.corrente(g, "start").script, "stop" to Pannelli.corrente(g, "stop").script, "scatta" to Pannelli.scatta(g, "prova-1", "l'ultima").script, "torna" to Pannelli.torna(g, f).script, "togli" to Pannelli.togliFoto(g, f).script, "entraCt" to Pannelli.entra(g),
            "scatole" to Pannelli.SCATOLE, "uso" to Pannelli.USO, "restart" to Pannelli.suScatola(b, "restart").script, "registro" to Pannelli.registro(b), "entraBox" to Pannelli.entra(b), "dischi" to Pannelli.DISCHI, "accendi" to Pannelli.accendi("aa:bb:cc:dd:ee:ff"))
        assertEquals(s.length(), miei.size); for ((k, v) in miei) assertEquals(k, s.getString(k), v)
    }
    @Test fun letture() {
        val p = Pannelli.macchine(out("macchine")); uguale("macchine", JSONArray(p.macchine.map { "${it.titolo}|${it.stato}|${Math.round(it.cpu)}|${it.su}|${it.segni}|${it.modello}|${it.chiusa}" })); uguale("host", p.host); uguale("sottili", JSONArray(p.sottili.map { "${it.nome}|${livello(it.livello)}" }))
        uguale("foto", JSONArray(Pannelli.foto(out("foto")).map { "${it.nome}|${it.testo}|${it.quando}|${it.ram}" })); uguale("scatole", JSONArray(Pannelli.scatole(out("scatole")).map { "${it.nome}|${it.immagine}|${it.stato}|${it.porte}|${it.progetto}|${livello(it.livello)}" }))
        val h = Pannelli.dischi(out("dischi")); uguale("dischi", JSONArray(h.dischi.map { d -> "${d.dev}|${d.modello}|${d.tipo}|${d.gradi?.toInt()}|${d.ore}|${d.usura?.toInt()}|${d.bene}|${d.dorme}|" + d.note.joinToString("/") { livello(it.livello) + it.testo } })); uguale("raid", JSONArray(h.raid.map { "${it.nome}|${it.tipo}|${it.stato}|${it.male}|${it.lavora}" })); uguale("vasche", JSONArray(h.vasche.map { v -> "${v.nome}|${v.salute}|${v.giro}|" + v.note.joinToString("/") { livello(it.livello) + it.testo } })); uguale("peggio", livello(h.peggio))
        uguale("guai", JSONArray(listOf("sudo", "falso", "riuscito").map { Pannelli.fallito(out(it)) })); assertNull(Rete.mac("00:00:00:00:00:00")); assertEquals("aa:bb:cc:dd:ee:ff", Rete.mac(" AA-BB-CC-DD-EE-FF "))
    }
}
