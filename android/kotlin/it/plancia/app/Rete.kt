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
            if (nota != null) T.r("Potrebbe rispondere qualcun altro al posto del server: se accetti, riceve la tua password.\n\nAccetta solo se sai perché è cambiata (server reinstallato o certificato rifatto da te o da chi lo gestisce). Se non lo sai, annulla e chiedi.\n\nPrima: {0}\nAdesso: {1}", nota, ora) else T.r("{0}:\n{1}\n\nSe puoi, confrontala con quella del server.", cosa, ora)
        val si = aspetta { Domanda(if (nota != null) T.r("ATTENZIONE: l'identità di {0} è cambiata", et) else T.r("Prima connessione a {0}", et), testo, ok = if (nota != null) T.r("Accetta la nuova identità") else T.r("Mi fido"), pericolo = nota != null || altro != null, esito = it) } != null
        if (si) ricorda(s, ora); return si
    }
    private fun scrivi(o: JSONObject) = m.runOnUiThread { if (m.archivio.stato == Archivio.Stato.APERTO) m.archivio.metti(o.put("updatedAt", 0)) { e -> if (e != null) m.avvisa(e) } }
    fun ricorda(s: JSONObject, ora: String) = scrivi(JSONObject().put("id", Identita.suo(s)).put("type", "hostkey").put("fingerprint", ora))
    fun protetto(s: JSONObject, come: String) { if (Identita.protezione(m.archivio, s) != come) scrivi(JSONObject().put("id", "sicurezza:" + Identita.suo(s)).put("type", "sicurezza").put("level", come)) }
    private fun insiste(titolo: String, testo: String) { aspetta { Domanda(titolo, testo, ok = T.r("Continua lo stesso"), pericolo = true, esito = it) } ?: throw Way.Trouble(T.r("Annullato")) }
    /** Prima di mandare qualunque cosa a un server VNC: `tipo` è l'accesso che si sta per usare. */
    fun vnc(s: JSONObject, nota: String?, tipo: Int) {
        if (tipo != 6 && nota != null) throw Way.Trouble(T.r("{0} prima cifrava la connessione e si faceva riconoscere, adesso no: qualcuno potrebbe essersi messo in mezzo. La password non è stata inviata. Se il cambio è voluto, crea di nuovo la sessione.", s.nome))
        if (tipo in Vnc.SENZA_IDENTITA && Identita.protezione(m.archivio, s) !in setOf("chiaro", "anonimo")) {
            insiste(T.r("Mandare la password a {0} senza sapere chi risponde?", s.nome), T.r("Questo server VNC cifra utente e password, ma non dimostra chi è: chi si mette in mezzo può riceverli. Continua solo dentro una VPN, attraverso un server ponte o in una rete di cui ti fidi.")); return protetto(s, "anonimo")
        }
        if (tipo !in Vnc.IN_CHIARO || Identita.protezione(m.archivio, s) == "chiaro") return
        insiste(T.r("Mandare la password a {0} senza cifratura?", s.nome), T.r("Questo server VNC può ricevere utente e password solo in chiaro: chi sta sulla stessa rete può leggerli, e non si può sapere se risponde davvero lui. Continua solo dentro una VPN, attraverso un server ponte o in una rete di cui ti fidi.")); protetto(s, "chiaro")
    }
    /** Senza NLA la password arriva leggibile a chi risponde: chi si mette in mezzo potrebbe togliere NLA dalla scelta proprio per questo. */
    fun nla(s: JSONObject, usa: Boolean) {
        if (usa) return protetto(s, "nla")
        when (Identita.protezione(m.archivio, s)) {
            "tls" -> return
            "nla" -> throw Way.Trouble(T.r("{0} prima proteggeva la password con NLA e adesso dice di non saperlo fare: qualcuno potrebbe essersi messo in mezzo. La password non è stata inviata. Se il cambio è voluto, crea di nuovo la sessione.", s.nome))
        }
        insiste(T.r("Collegarsi a {0} senza NLA?", s.nome), T.r("Questo server non usa NLA (autenticazione a livello di rete): la tua password arriva leggibile a chi risponde. È normale con xrdp su Linux. Con un server Windows no: annulla e controlla.")); protetto(s, "tls")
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
    override fun renewed(label: String, now: String) = r.ricorda(Strada.chi(r.m.archivio, s, label), now)
    override fun open(label: String) = Identita.protezione(r.m.archivio, Strada.chi(r.m.archivio, s, label)) == "pubblico"
    override fun settled(label: String, open: Boolean) = r.protetto(Strada.chi(r.m.archivio, s, label), if (open) "pubblico" else "a mano")
    override fun ask(title: String, text: String?, labels: Array<String>, secret: BooleanArray) =
        r.aspetta { Domanda(title, text ?: "", labels.mapIndexed { i, l -> Domanda.Campo(l, secret[i]) }, if (labels.isEmpty()) T.r("Continua") else T.r("Accedi"), esito = it) }?.toTypedArray()
    override fun data(text: String) {}
    override fun closed(why: String) {}
    override fun via(vpn: String) = passa(vpn)
}
