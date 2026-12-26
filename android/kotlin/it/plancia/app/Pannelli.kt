package it.plancia.app

import java.util.*
import org.json.*

enum class Livello(val colore: Int) { BENE(Colori.TENUE), ATTENTO(Colori.ATTENTO), MALE(Colori.MALE) }
/** Un'azione che cambia qualcosa. `cmd` è la parte che conta, da mostrare; `script` è quello che parte davvero e la contiene. */
class Azione(val cmd: String, val script: String, val titolo: String? = null, val testo: String = "", val ok: String = "", val pericolo: Boolean = false, val secondi: Int = 30)
class Uso(val usato: Double, val totale: Double) { val parte get() = if (totale > 0) 100 * usato / totale else 0.0 }

/** Macchine Proxmox, container e dischi: gli stessi comandi e le stesse regole di src/shared/pannelli.ts. Girano nella connessione SSH già aperta: sul server non si installa niente. */
object Pannelli {
    /** Un testo qualunque come parola sola per `sh`. */
    fun parola(s: String) = "'" + s.replace("'", "'\\''") + "'"
    private const val TESTA = $$"""export LC_ALL=C; PATH=$PATH:/usr/local/sbin:/usr/local/bin:/usr/sbin:/sbin; R=; [ "$(id -u)" = 0 ] || R='sudo -n'; T=; command -v timeout >/dev/null 2>&1 && T='timeout 20'
"""
    /** Docker o Podman; sudo solo se da soli non bastano i permessi. */
    private const val DOCKER = $$"""D=; for x in docker podman; do command -v $x >/dev/null 2>&1 && { D=$x; break; }; done; [ -n "$D" ] || { echo 'docker non trovato' >&2; exit 127; }; $D ps >/dev/null 2>&1 || D="$R $D"; docker() { command $D "$@"; }
"""
    /** Lo script arriva a `sh` dallo standard input: in una funzione, così nessun comando se lo mangia. */
    fun script(corpo: String, testa: String = "") = "fai() {\n$TESTA$testa$corpo\n}\nfai < /dev/null\n"

    /** Prima riga utile di un errore. Senza sudo libero lo si dice in chiaro. */
    fun guaio(o: Ssh.Out): String {
        val t = o.err.trim().ifEmpty { o.out.trim() }.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (t.any { it.startsWith("sudo:") || "a password is required" in it }) return T.r("Servono i permessi di amministratore: collegati come root, o permetti a questo utente sudo senza password")
        return t.find { !Regex("^(Warning|WARN)", RegexOption.IGNORE_CASE).containsMatchIn(it) }?.take(300) ?: T.r("Il comando non è riuscito (codice {0})", o.code ?: "?")
    }
    private class Parte(val nome: String, val arg: String) { val righe = ArrayList<String>(); val testo get() = righe.joinToString("\n") }
    /** Divide l'uscita in parti: "@@nome resto" apre una parte nuova. */
    private fun parti(t: String): List<Parte> { val l = ArrayList<Parte>(); for (r in t.split("\n")) { val m = Regex("^@@(\\w+) ?(.*)$").find(r); if (m != null) l.add(Parte(m.groupValues[1], m.groupValues[2])) else l.lastOrNull()?.righe?.add(r) }; return l }
    private fun elenco(t: String): List<JSONObject> = try { JSONArray(t.trim()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } } catch (e: JSONException) { emptyList() }
    private fun oggetto(t: String) = try { JSONObject(t.trim()) } catch (e: JSONException) { null }
    private fun JSONObject.n(k: String) = optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it }

    // ---------- quali pannelli ha questo server ----------
    val CERCA = script($$"""[ -d /etc/pve/local ] && command -v pvesh >/dev/null 2>&1 && echo pve
for x in docker podman; do command -v $x >/dev/null 2>&1 && { echo docker; break; }; done
systemd-detect-virt -cq 2>/dev/null && return
{ [ -r /proc/stat ] && ! systemd-detect-virt -q 2>/dev/null; } || grep -q '^md' /proc/mdstat 2>/dev/null || [ -n "$(zpool list -H 2>/dev/null)" ] && echo dischi
return 0""")
    fun trovati(o: Ssh.Out) = o.out.lines().let { l -> listOf("pve", "docker", "dischi").filter { it in l } }

    // ---------- Proxmox ----------
    class Macchina(val num: Int, val lxc: Boolean, val nodo: String, val nome: String, val stato: String, val cpu: Double, val core: Int, val mem: Uso, val disco: Uso, val su: Long, val segni: List<String>, val chiusa: String, val modello: Boolean) {
        val titolo get() = "${if (lxc) "CT" else "VM"} $num ($nome)"; val via get() = "/nodes/$nodo/${if (lxc) "lxc" else "qemu"}/$num"
    }
    class Sottile(val nome: String, val misura: Double, val dati: Double, val meta: Double) { val livello get() = maxOf(dati, meta).let { if (it >= 95) Livello.MALE else if (it >= 85) Livello.ATTENTO else Livello.BENE } }
    class Foto(val nome: String, val testo: String, val quando: Long, val ram: Boolean)
    private const val SOTTILI = $$"""echo; echo @@thin; $T $R lvs --noheadings --nosuffix --units b --separator '|' -o vg_name,lv_name,lv_size,data_percent,metadata_percent -S segtype=thin-pool 2>/dev/null"""
    private fun sottili(t: String) = t.lines().map { it.trim().split("|") }.filter { it.size == 5 }.map { f -> Sottile("${f[0]}/${f[1]}", f[2].toDoubleOrNull() ?: 0.0, f[3].toDoubleOrNull() ?: 0.0, f[4].toDoubleOrNull() ?: 0.0) }
    val MACCHINE = script($$"""echo "@@host $(uname -n)"; echo @@list; $T $R pvesh get /cluster/resources --type vm --output-format json; c=$?; $$SOTTILI; return $c""")
    class Proxmox(val host: String, val macchine: List<Macchina>, val sottili: List<Sottile>)
    fun macchine(o: Ssh.Out): Proxmox {
        val p = parti(o.out); fun di(k: String) = p.find { it.nome == k }
        return Proxmox(di("host")?.arg?.substringBefore('.') ?: "", elenco(di("list")?.testo ?: "").filter { (it.s("type") == "qemu" || it.s("type") == "lxc") && it.opt("vmid") is Int && Regex("[\\w.-]+").matches(it.s("node")) }.map { g ->
            Macchina(g.getInt("vmid"), g.s("type") == "lxc", g.s("node"), g.s("name").ifEmpty { g.s("vmid") }, g.s("status"), 100 * g.n("cpu"), g.n("maxcpu").toInt(), Uso(g.n("mem"), g.n("maxmem")), Uso(g.n("disk"), g.n("maxdisk")), g.n("uptime").toLong(), g.s("tags").split(Regex("[;, ]+")).filter { it.isNotEmpty() }, g.s("lock"), g.n("template") != 0.0 || g.optBoolean("template"))
        }.sortedBy { it.num }, sottili(di("thin")?.testo ?: ""))
    }
    /** pvesh finisce bene anche se il lavoro è fallito: l'esito vero sta nel registro delle attività di Proxmox. */
    private fun lavoro(cmd: String) = script($$"""o=$($R $$cmd 2>&1); c=$?; printf '%s\n' "$o" | tail -n 20; [ $c = 0 ] || return $c
u=$(printf '%s\n' "$o" | grep -o 'UPID:[A-Za-z0-9@!:_.-]*' | tail -n 1); [ -n "$u" ] || return 0; n=${u#UPID:}; n=${n%%:*}
while s=$($R pvesh get "/nodes/$n/tasks/$u/status" --output-format json 2>&1); do case $s in *'"status":"running"'*) sleep 1;; *) break;; esac; done; echo; echo "@@esito $(printf %s "$s" | tr -d '\n')"""")
    /** Testo dell'errore, o vuoto se il lavoro è riuscito. */
    fun fallito(o: Ssh.Out): String { if (o.code != 0) return guaio(o); val s = parti(o.out).find { it.nome == "esito" } ?: return ""; val x = oggetto(s.arg)?.o("exitstatus"); return if (x == null || x == "OK" || x.startsWith("WARNINGS")) "" else x.take(300) }
    fun corrente(g: Macchina, cosa: String): Azione {
        val cmd = "pvesh create ${g.via}/status/$cosa"; val n = g.titolo; val x = lavoro(cmd)
        return when (cosa) {
            "start" -> Azione(cmd, x, secondi = 420)
            "stop" -> Azione(cmd, x, T.r("Spegnere di colpo {0}?", n), T.r("È come staccare la corrente: quello che non è stato salvato si perde. Usalo solo se non si spegne normalmente."), T.r("Spegni di colpo"), true, 420)
            "reboot" -> Azione(cmd, x, T.r("Riavviare {0}?", n), T.r("I suoi servizi si fermano finché non è ripartito."), T.r("Riavvia"), secondi = 420)
            else -> Azione(cmd, x, T.r("Spegnere {0}?", n), T.r("I suoi servizi si fermano finché non lo riaccendi."), T.r("Spegni"), secondi = 420)
        }
    }
    fun leggiFoto(g: Macchina) = script($$"""$T $R pvesh get $${g.via}/snapshot --output-format json""")
    fun foto(o: Ssh.Out) = elenco(o.out).filter { it.s("name") != "current" && Regex("[A-Za-z][\\w-]*").matches(it.s("name")) }.map { Foto(it.s("name"), it.s("description").trim(), it.n("snaptime").toLong() * 1000, it.n("vmstate") != 0.0 || it.optBoolean("vmstate")) }.sortedByDescending { it.quando }
    /** Regole di Proxmox: comincia con una lettera, massimo 40 caratteri. */
    fun nomeBuono(n: String) = Regex("[A-Za-z][\\w-]{1,39}").matches(n)
    /** plancia-20261224-1530 */
    fun nomeFoto(d: Date = Date()): String = "plancia-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(d)
    fun scatta(g: Macchina, nome: String, testo: String = ""): Azione { val cmd = "pvesh create ${g.via}/snapshot --snapname ${parola(nome)}" + if (testo.isEmpty()) "" else " --description ${parola(testo)}"; return Azione(cmd, lavoro(cmd), secondi = 900) }
    fun torna(g: Macchina, s: Foto): Azione { val cmd = "pvesh create ${g.via}/snapshot/${s.nome}/rollback"; return Azione(cmd, lavoro(cmd), T.r("Riportare {0} allo snapshot {1}?", g.titolo, s.nome), T.r("Tutto quello che è cambiato lì dentro dopo lo snapshot si perde e non si recupera."), T.r("Torna indietro"), true, 900) }
    fun togliFoto(g: Macchina, s: Foto): Azione { val cmd = "pvesh delete ${g.via}/snapshot/${s.nome}"; return Azione(cmd, lavoro(cmd), T.r("Eliminare lo snapshot {0}?", s.nome), T.r("{0} resta com'è adesso, ma non potrai più tornare a quel momento.", g.titolo), T.r("Elimina"), true, 900) }
    private const val RADICE = $$"""PATH=$PATH:/usr/local/bin:/usr/sbin:/sbin; R=; [ "$(id -u)" = 0 ] || R=sudo; """
    /** Terminale dentro un container di questo stesso server. */
    fun entra(g: Macchina) = $$"""$$RADICE""" + $$"""exec $R pct enter $${g.num}"""

    // ---------- container ----------
    class Scatola(val nome: String, val immagine: String, val stato: String, val dice: String, val porte: String, val progetto: String) {
        val livello get() = if (Regex("unhealthy|dead", RegexOption.IGNORE_CASE).containsMatchIn(dice + stato) || stato == "restarting") Livello.MALE else if (stato == "exited" && !Regex("\\((0|143|137)\\)").containsMatchIn(dice)) Livello.ATTENTO else Livello.BENE
    }
    class UsoScatola(val cpu: Double, val mem: String)
    private val NOME = Regex("\\w[\\w.-]*")
    private fun sicuro(n: String) = if (NOME.matches(n)) n else throw Exception(T.r("Valore non valido"))
    private fun righe(t: String) = t.lines().mapNotNull { oggetto(it) }
    private fun JSONObject.uno(vararg k: String) = k.firstNotNullOfOrNull { o(it) } ?: ""
    val SCATOLE = script($$"""$T $D ps -a --format '{{json .}}'""", DOCKER)
    fun scatole(o: Ssh.Out) = righe(o.out).map { b ->
        val l = b.opt("Labels"); val progetto = if (l is JSONObject) l.s("com.docker.compose.project") else Regex("(?:^|,)com\\.docker\\.compose\\.project=([^,]*)").find(b.s("Labels"))?.groupValues?.get(1) ?: ""
        val p = b.opt("Ports"); val porte = if (p is JSONArray) (0 until p.length()).mapNotNull { p.optJSONObject(it) }.joinToString(", ") { "${it.s("host_port")}->${it.s("container_port")}/${it.s("protocol")}" } else b.s("Ports")
        val n = b.opt("Names"); Scatola((if (n is JSONArray) n.optString(0) else b.s("Names")).substringBefore(','), b.s("Image").replace(Regex("@sha256:.*"), ""), b.s("State").lowercase(), b.s("Status"), aperte(porte), progetto)
    }.filter { NOME.matches(it.nome) }.sortedWith(compareBy({ it.progetto }, { it.nome }))
    /** Solo le porte raggiungibili da fuori, una volta sola: "0.0.0.0:80->80/tcp, [::]:80->80/tcp" → "80". */
    private fun aperte(p: String) = Regex("(?:^|[\\s:])(\\d+(?:-\\d+)?)->").findAll(p).map { it.groupValues[1] }.distinct().joinToString(", ")
    val USO = script($$"""$T $D stats --no-stream --format '{{json .}}'""", DOCKER)
    fun uso(o: Ssh.Out) = righe(o.out).associate { it.uno("Name", "name") to UsoScatola(it.uno("CPUPerc", "cpu_percent").removeSuffix("%").trim().toDoubleOrNull() ?: 0.0, it.uno("MemUsage", "mem_usage").substringBefore('/').trim()) }
    fun suScatola(b: Scatola, cosa: String): Azione {
        val n = sicuro(b.nome); val cmd = "docker $cosa $n"; val x = script(cmd, DOCKER)
        return when (cosa) { "start" -> Azione(cmd, x, secondi = 120); "stop" -> Azione(cmd, x, T.r("Fermare {0}?", n), T.r("Il servizio si ferma finché non lo riavvii."), T.r("Ferma"), secondi = 120); else -> Azione(cmd, x, T.r("Riavviare {0}?", n), T.r("Il servizio si ferma per qualche secondo."), T.r("Riavvia"), secondi = 120) }
    }
    fun registro(b: Scatola, quante: Int = 400) = script($$"""$T $D logs --tail $$quante --timestamps $${sicuro(b.nome)} 2>&1""", DOCKER)
    /** Terminale dentro il container: bash se c'è, altrimenti sh. */
    fun entra(b: Scatola) = RADICE + $$"""D=docker; command -v docker >/dev/null 2>&1 || D=podman; $D ps >/dev/null 2>&1 || D="$R $D"; exec $D exec -it $${sicuro(b.nome)} sh -c 'command -v bash >/dev/null 2>&1 && exec bash; exec sh'"""

    // ---------- dischi ----------
    class Nota(val livello: Livello, val testo: String)
    class Disco(val dev: String, val modello: String, val tipo: String, val misura: Double, val gradi: Double?, val ore: Long?, /** Vita già consumata, in percento (solo SSD). */ val usura: Double?, val bene: Boolean?, val dorme: Boolean, val note: List<Nota>)
    class Raid(val nome: String, val tipo: String, val stato: String, var male: Boolean, var lavora: String = "")
    class Vasca(val nome: String, val uso: Uso, val salute: String, val note: List<Nota>, val giro: String)
    class Salute(val dischi: List<Disco>, val raid: List<Raid>, val vasche: List<Vasca>, val sottili: List<Sottile>, val senzaSmart: Boolean, val senzaRoot: Boolean) {
        val peggio get() = (dischi.flatMap { d -> d.note.map { it.livello } } + raid.map { if (it.male) Livello.MALE else Livello.BENE } + vasche.flatMap { p -> p.note.map { it.livello } } + sottili.map { it.livello }).maxOrNull() ?: Livello.BENE
    }
    /** `-n standby`: un disco fermo non si sveglia per leggerlo. */
    val DISCHI = script($$"""N=; if [ -n "$R" ] && ! $R true 2>/dev/null; then N=1; echo @@noroot; fi
if ! command -v smartctl >/dev/null 2>&1; then echo @@nosmart; elif [ -z "$N" ]; then
$R smartctl --scan 2>/dev/null | while read -r d f t _; do echo "@@smart $d"; if [ "$f" = -d ] && [ "$t" != scsi ]; then $T $R smartctl -n standby -j -i -H -A -d "$t" "$d"; else $T $R smartctl -n standby -j -i -H -A "$d"; fi 2>/dev/null < /dev/null; echo; done; fi
echo @@md; cat /proc/mdstat 2>/dev/null
if command -v zpool >/dev/null 2>&1; then echo @@zpool; $T zpool list -Hp -o name,size,alloc,health 2>/dev/null; echo @@zstatus; $T zpool status 2>/dev/null; fi; $$SOTTILI; return 0""")
    fun dischi(o: Ssh.Out): Salute {
        val p = parti(o.out); fun di(k: String) = p.find { it.nome == k }?.testo ?: ""
        val visti = HashSet<String>(); val l = ArrayList<Disco>()
        // Lo stesso disco può comparire due volte, con due nomi: conta il numero di serie.
        for (x in p) if (x.nome == "smart") { val j = oggetto(x.testo) ?: JSONObject(); val dev = x.arg.trim(); val d = disco(dev, j); if (d != null && visti.add(j.o("serial_number") ?: dev)) l.add(d) }
        return Salute(l, raid(di("md")), vasche(di("zpool"), di("zstatus")), sottili(di("thin")), p.any { it.nome == "nosmart" }, p.any { it.nome == "noroot" })
    }
    private fun disco(dev: String, j: JSONObject): Disco? {
        val dice = j.optJSONObject("smartctl")?.optJSONArray("messages")?.let { a -> (0 until a.length()).joinToString { i -> a.optJSONObject(i)?.s("string") ?: "" } } ?: ""; val dorme = Regex("standby|sleep", RegexOption.IGNORE_CASE).containsMatchIn(dice)
        val nv = j.optJSONObject("nvme_smart_health_information_log"); val at = j.optJSONObject("ata_smart_attributes")?.optJSONArray("table")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList(); val esito = j.optJSONObject("smart_status")
        // Un disco virtuale o un lettore vuoto: non c'è niente da dire.
        if (!dorme && esito == null && nv == null && at.isEmpty()) return null
        val bene = if (esito?.has("passed") == true) esito.optBoolean("passed") else null; val note = ArrayList<Nota>()
        if (bene == false) note.add(Nota(Livello.MALE, T.r("Il disco si dichiara in guasto: copia subito i dati e cambialo")))
        // Il valore grezzo di questi contatori a volte contiene più numeri insieme: oltre il milione non è un conteggio di settori.
        fun conta(id: Int) = (at.filter { it.optInt("id") == id }.maxOfOrNull { it.optJSONObject("raw")?.n("value") ?: 0.0 } ?: 0.0).let { if (it < 1e6) it.toLong() else 0 }
        conta(197).let { if (it > 0) note.add(Nota(Livello.MALE, T.r("{0} settori in attesa: non si leggono bene", it))) }; conta(198).let { if (it > 0) note.add(Nota(Livello.MALE, T.r("{0} settori illeggibili", it))) }
        conta(5).let { if (it > 0) note.add(Nota(Livello.ATTENTO, T.r("{0} settori già sostituiti: tienilo d'occhio", it))) }; conta(199).let { if (it > 0) note.add(Nota(Livello.BENE, T.r("{0} errori di trasmissione: di solito è il cavo", it))) }
        if (nv != null) {
            nv.n("critical_warning").toLong().let { if (it != 0L) note.add(Nota(Livello.MALE, T.r("Il disco segnala un problema (codice {0})", it))) }; nv.n("media_errors").toLong().let { if (it != 0L) note.add(Nota(Livello.MALE, T.r("{0} errori di lettura o scrittura", it))) }
            if (nv.has("available_spare") && nv.n("available_spare") < nv.n("available_spare_threshold")) note.add(Nota(Livello.MALE, T.r("Riserva quasi finita: {0}%", nv.n("available_spare").toInt())))
        }
        val resta = at.find { Regex("^(SSD_Life_Left|Media_Wearout_Indicator|Wear_Leveling_Count|Percent_Lifetime_Remain|Remaining_Lifetime_Perc)").containsMatchIn(it.s("name")) }?.takeIf { it.has("value") }?.n("value")
        val usura = j.optJSONObject("endurance_used")?.takeIf { it.has("current_percent") }?.n("current_percent") ?: nv?.takeIf { it.has("percentage_used") }?.n("percentage_used") ?: resta?.let { maxOf(0.0, 100 - it) }
        if (usura != null && usura >= 90) note.add(Nota(if (usura >= 100) Livello.MALE else Livello.ATTENTO, T.r("Vita quasi finita: pensa a cambiarlo")))
        val dv = j.optJSONObject("device"); val giri = if (j.has("rotation_rate")) j.n("rotation_rate") else null
        return Disco(dev, j.uno("model_name", "scsi_model_name").ifEmpty { dv?.s("name") ?: "" }, if (nv != null || dv?.s("protocol") == "NVMe") "NVMe" else if (giri == null) "" else if (giri > 0) "HDD" else "SSD", j.optJSONObject("user_capacity")?.n("bytes") ?: 0.0, j.optJSONObject("temperature")?.n("current")?.takeIf { it != 0.0 }, j.optJSONObject("power_on_time")?.takeIf { it.has("hours") }?.n("hours")?.toLong(), usura, bene, dorme, note)
    }
    private fun raid(t: String): List<Raid> {
        val l = ArrayList<Raid>(); for (r in t.lines()) {
            val m = Regex("^(md\\S*) : (\\S+)(?: \\(\\S+\\))?(?: (raid\\d+|linear|multipath))? ").find(r); if (m != null) { val g = m.groupValues; l.add(Raid(g[1], g[3], g[2], g[2] != "active" || "(F)" in r)); continue }
            val d = l.lastOrNull() ?: continue; Regex("\\[(\\d+)/(\\d+)] \\[[U_]+]").find(r)?.groupValues?.let { if (it[2].toInt() < it[1].toInt()) d.male = true }
            Regex("(recovery|resync|reshape|check) *= *([\\d.]+%)(?:.*finish=([\\d.]+)min)?").find(r)?.groupValues?.let { d.lavora = "${it[1]} ${it[2]}" + if (it[3].isEmpty()) "" else " · ${kotlin.math.ceil(it[3].toDouble()).toInt()} min" }
        }; return l
    }
    private fun vasche(elenco: String, stato: String): List<Vasca> {
        val per = stato.split(Regex("^\\s*pool: ", RegexOption.MULTILINE)).drop(1).associate { b -> val t = b.substringAfter('\n', ""); fun f(k: String) = Regex("^\\s*$k: ([\\s\\S]*?)(?=^\\s*[a-z]+:|^\\s*$|\\z)", RegexOption.MULTILINE).find(t)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim() ?: ""
        b.substringBefore('\n').trim() to Triple(f("status"), f("scan"), f("errors")) }
        return elenco.lines().map { it.split("\t") }.filter { it.size == 4 }.map { f ->
            val s = per[f[0]]; val note = ArrayList<Nota>(); if (f[3] != "ONLINE") note.add(Nota(Livello.MALE, T.r("Stato: {0}", f[3])))
            if (s != null && s.third.isNotEmpty() && !s.third.startsWith("No known data errors")) note.add(Nota(Livello.MALE, s.third.take(200))) else if (s != null && s.first.isNotEmpty()) note.add(Nota(if (f[3] == "ONLINE") Livello.BENE else Livello.MALE, s.first.take(200)))
            Vasca(f[0], Uso(f[2].toDoubleOrNull() ?: 0.0, f[1].toDoubleOrNull() ?: 0.0), f[3], note, s?.second ?: "")
        }
    }

    // ---------- accensione dalla rete ----------
    /** Manda il segnale da un server che sta nella rete della macchina spenta, con quello che trova. */
    fun accendi(mac: String) = script($$"""m=$${parola(mac)}
if command -v wakeonlan >/dev/null 2>&1; then wakeonlan "$m"; elif command -v python3 >/dev/null 2>&1; then python3 -c 'import socket,sys
b=bytes.fromhex("ff"*6+sys.argv[1].replace(":","")*16); s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); s.setsockopt(socket.SOL_SOCKET,socket.SO_BROADCAST,1); s.sendto(b,("255.255.255.255",9))' "$m"
elif command -v perl >/dev/null 2>&1; then perl -MSocket -e '$h=$ARGV[0]; $h=~s/://g; socket(S,PF_INET,SOCK_DGRAM,17) or die $!; setsockopt(S,SOL_SOCKET,SO_BROADCAST,1); send(S,(chr(255)x6).(pack("H*",$h)x16),0,sockaddr_in(9,INADDR_BROADCAST)) or die $!' "$m"
elif command -v etherwake >/dev/null 2>&1; then $R etherwake "$m"; else echo 'serve wakeonlan, python3 o perl' >&2; return 127; fi""")
}
