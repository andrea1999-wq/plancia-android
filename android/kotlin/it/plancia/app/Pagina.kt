package it.plancia.app

import android.view.*
import android.widget.*

/** Una schermata. Le schermate stanno una sopra l'altra: "indietro" toglie quella in cima. */
abstract class Pagina(val m: MainActivity) {
    val v = m.v
    abstract val vista: View
    /** Qualcosa è cambiato: archivio, collegamenti, lingua. */
    open fun aggiorna() {}
    open fun entra() {}
    open fun esce() {}
    /** Vero = ci ha già pensato la schermata. */
    open fun indietro() = false
}

/** I tipi di sessione, come src/ui/kinds.ts. `come`: term, file, desk o ext. */
class Tipo(val icona: String, val porta: Int, val come: String, val nome: String, val chiaro: Boolean = false) {
    companion object {
        /** Quelli che si aprono dal telefono. Gli altri hanno bisogno del PC. */
        val QUI = listOf("ssh", "rdp", "vnc", "telnet", "sftp", "ftp", "s3", "browser")
        fun di(k: String) = when (k) {
            "mosh" -> Tipo("terminal", 22, "term", "Mosh"); "telnet" -> Tipo("terminal", 23, "term", "Telnet", true); "rsh" -> Tipo("terminal", 513, "term", "RSH", true)
            "seriale" -> Tipo("plug", 1, "term", T.r("Seriale")); "wsl" -> Tipo("terminal", 1, "term", "WSL"); "rdp" -> Tipo("monitor", 3389, "desk", "RDP"); "vnc" -> Tipo("monitor", 5900, "desk", "VNC", true); "xdmcp" -> Tipo("monitor", 177, "ext", "XDMCP", true)
            "sftp" -> Tipo("folder", 22, "file", "SFTP"); "ftp" -> Tipo("folder", 21, "file", "FTP"); "s3" -> Tipo("cloud", 443, "file", "S3"); "browser" -> Tipo("globe", 443, "ext", T.r("Pagina web")); else -> Tipo("terminal", 22, "term", "SSH")
        }
        /** Dove porta la sessione, in breve. */
        fun meta(s: org.json.JSONObject) = s.o("url") ?: ((if (s.s("user").isEmpty()) "" else s.s("user") + "@") + s.host)
    }
}

/** Una cosa aperta: terminale, file o desktop remoto. */
interface Aperta { val nome: String; val sotto: String; val stato: Collegamento; fun pagina(m: MainActivity): Pagina; fun chiudi() }
enum class Collegamento(val colore: Int) { APRE(Colori.ATTENTO), APERTA(Colori.OK), CHIUSA(Colori.MALE) }

/** Domanda che sale dal basso. */
class Domanda(val titolo: String, val testo: String = "", val campi: List<Campo> = emptyList(), val ok: String, val pericolo: Boolean = false, val esito: (List<String>?) -> Unit) { class Campo(val nome: String, val segreto: Boolean, val valore: String = "") }

fun MainActivity.apriFile(s: org.json.JSONObject) = Cartella.chiedi(this, s) { u, p -> apri(Cartella(this, s, u, p)) }
fun MainActivity.apriDesk(s: org.json.JSONObject) = Desk.chiedi(this, s) { u, p -> apri(Desk(this, s, u, p)) }
