package it.plancia.app

import java.util.concurrent.*
import org.json.JSONObject

/** Collegamenti in corso e le domande che fanno. I collegamenti veri sono nelle classi Java (Ssh, Way, Vpn…). */
class Rete(val m: MainActivity) {
    private val vive = HashSet<Any>()
    /** Finché ce n'è una viva, un servizio tiene accesa l'app anche in secondo piano. */
    fun viva(x: Any) { synchronized(vive) { vive.add(x) }; conta() }
    fun morta(x: Any) { if (synchronized(vive) { vive.remove(x) }) conta() }
    private fun conta() { m.runOnUiThread { KeepAlive.set(m.applicationContext, synchronized(vive) { vive.size }) } }

    /** Mostra una domanda e aspetta la risposta fuori dal filo principale. null = annullato, o nessuno ha risposto in tre minuti. */
    fun aspetta(fai: ((List<String>?) -> Unit) -> Domanda): List<String>? {
        val r = CompletableFuture<List<String>?>(); val d = fai { r.complete(it) }; m.runOnUiThread { m.chiedi(d) }
        return try { r.get(3, TimeUnit.MINUTES) } catch (e: Exception) { m.runOnUiThread { m.ritira(d) }; null }
    }
    /** Conferma dell'identità di un server. Se la risposta è sì viene ricordata nell'archivio. */
    fun fidati(s: JSONObject, nota: String?, ora: String): Boolean {
        val et = "${s.host}:${s.porta}"; val altro = Identita.gemello(m.archivio, s, ora)
        val cosa = when (s.tipo) { "rdp" -> T.r("Il certificato RDP"); "ftp" -> T.r("Il certificato FTPS"); "vnc" -> T.r("La chiave del server VNC"); else -> T.r("La chiave SSH") }
        val testo = (if (altro == null) "" else T.r("ATTENZIONE: sta rispondendo il server già salvato come \"{0}\". Se \"{1}\" è un altro server, annulla: sei nella rete sbagliata.", altro, s.nome) + "\n\n") +
            if (nota != null) T.r("Prima: {0}\nAdesso: {1}\n\nÈ normale se il server è stato reinstallato. Altrimenti annulla e controlla.", nota, ora) else T.r("{0}:\n{1}\n\nSe puoi, confrontala con quella del server.", cosa, ora)
        val si = aspetta { Domanda(if (nota != null) T.r("ATTENZIONE: l'identità di {0} è cambiata", et) else T.r("Prima connessione a {0}", et), testo, ok = if (nota != null) T.r("Accetta la nuova") else T.r("Mi fido"), pericolo = nota != null || altro != null, esito = it) } != null
        if (si) m.runOnUiThread { if (m.archivio.stato == Archivio.Stato.APERTO) m.archivio.metti(JSONObject().put("id", Identita.suo(s)).put("type", "hostkey").put("updatedAt", 0).put("fingerprint", ora)) { e -> if (e != null) m.avvisa(e) } }
        return si
    }

    /** Un comando su un server a cui ci si collega solo per questo. */
    fun lontano(s: JSONObject, script: String, secondi: Int): Ssh.Out { val g = Strada.per(m.archivio, s); val x = Ssh(Voce(this, s, g), g.vpn); try { x.join(g.ponti); return x.exec(script, secondi) } finally { x.close() } }

    /** Accende una macchina spenta. Il segnale non esce dalla sua rete: con un server ponte lo manda lui. */
    fun accendi(s: JSONObject) = m.lavora({
        val mac = mac(s.s("mac")) ?: throw Exception(T.r("Scrivi l'indirizzo MAC nella sessione"))
        if (s.s("jumpId").isEmpty()) Wake.send(mac, s.host, 9) else {
            val j = m.archivio.voce(s.s("jumpId")) ?: throw Exception(T.r("Il server ponte non esiste più")); val con = JSONObject(j.toString()); if (con.s("vpnId").isEmpty()) con.put("vpnId", s.s("vpnId"))
            val e = Pannelli.fallito(lontano(con, Pannelli.accendi(mac), 30)); if (e.isNotEmpty()) throw Exception(T.r("{0} non è riuscito a mandare il segnale: {1}", j.nome, e))
        }
    }) { m.avvisa(T.r("Segnale di accensione mandato a {0}: può metterci qualche minuto", s.nome) + if (s.s("jumpId").isEmpty()) ". " + T.r("Funziona solo se il telefono è nella sua rete.") else "") }

    companion object {
        /** Indirizzo MAC in forma aa:bb:cc:dd:ee:ff, o null. */
fun mac(t: String): String? = t.trim().lowercase().replace(Regex("[:.\\-\\s]"), "").let { if (Regex("[0-9a-f]{12}").matches(it) && !Regex("0{12}|f{12}").matches(it)) it.chunked(2).joinToString(":") else null }
    }
}
/** Chi risponde alle domande di un collegamento verso `s`. */
open class Voce(private val r: Rete, private val s: JSONObject, private val strada: Strada, private val passa: (String) -> Unit = {}) : Ssh.Ui {
    override fun known(label: String) = strada.note[label]
    override fun trust(label: String, known: String?, now: String) = r.fidati(Strada.chi(r.m.archivio, s, label), known, now)
    override fun ask(title: String, text: String?, labels: Array<String>, secret: BooleanArray) =
        r.aspetta { Domanda(title, text ?: "", labels.mapIndexed { i, l -> Domanda.Campo(l, secret[i]) }, if (labels.isEmpty()) T.r("Continua") else T.r("Accedi"), esito = it) }?.toTypedArray()
    override fun data(text: String) {}
    override fun closed(why: String) {}
    override fun via(vpn: String) = passa(vpn)
}
