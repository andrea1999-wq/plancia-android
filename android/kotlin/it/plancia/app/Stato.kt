package it.plancia.app

import android.os.*
import java.io.Closeable
import java.util.Base64
import kotlin.math.*
import org.json.*

/** Lo stato di un server: stesso script e stesse regole di src-tauri/src/mon.rs e src/shared/status.ts. */
class Statistica(val host: String, val os: String, val kernel: String, val modello: String, val virt: String, val su: Double, val carico: List<Double>?, val cpu: Double, val core: List<Double>, val mem: Uso, val swap: Uso, val rete: Rete, val reti: List<Rete>, val legge: Double, val scrive: Double, val gradi: Double?, val calore: List<Calore>, val dischi: List<Disco>, val gpu: List<Gpu>, val top: List<Processo>, val grossi: List<Processo>) {
    class Rete(val nome: String, val giu: Double, val su: Double)
    class Calore(val nome: String, val etichetta: String, val c: Double, val modello: String)
    class Disco(val dove: String, val tipo: String, val uso: Uso)
    class Gpu(val nome: String, val uso: Double, val mem: Uso, val c: Double)
    class Processo(val pid: Long, val nome: String, val cpu: Double, val mem: Double)
}
class Dettaglio(val top: List<Statistica.Processo>, val grossi: List<Statistica.Processo>, val quanti: Int, val rotti: List<String>, val riavvio: Boolean)
/** Un punto dei grafici. */
class Punto(s: Statistica) { val cpu = s.cpu; val carico = s.carico?.getOrNull(0) ?: 0.0; val mem = s.mem.parte; val gradi = s.gradi ?: 0.0; val giu = s.rete.giu; val su = s.rete.su; val legge = s.legge; val scrive = s.scrive }

/** Uscita dello script, riga per riga. Percentuali e velocità nascono dal confronto con la lettura prima. */
class Lettore(private val dettaglio: Boolean) {
    private var parte = ""; private var acceso = false; private val info = HashMap<String, String>(); private val righe = HashMap<String, ArrayList<String>>()
    private var dischi: List<Statistica.Disco> = emptyList(); private var gpu: List<Statistica.Gpu> = emptyList(); private var rotti: List<String> = emptyList(); private var riavvio = false
    private var eraSu = 0.0; private var eraCpu: List<Pair<Double, Double>> = emptyList(); private var eraRete: Map<String, Pair<Double, Double>> = emptyMap(); private var eraIo = 0.0 to 0.0; private var eraProc: Map<Long, Double> = emptyMap()

    /** Una `Statistica` o un `Dettaglio` quando la lettura è completa. */
    fun riga(l: String): Any? {
        if (l == "@@info") { acceso = true; parte = "info"; return null }; if (!acceso) return null
        if (l == "@@tick") { righe.clear(); parte = ""; return null }; if (l == "@@end") return if (dettaglio) dettaglio() else base()
        if (parte == "info") { val i = l.indexOf('='); if (i > 0) info[l.substring(0, i)] = l.substring(i + 1).trim(); return null }
        if (l.startsWith("@")) { parte = l.substring(1).substringBefore(' '); val v = l.substringAfter(' ', ""); righe.getOrPut(parte) { ArrayList() }.let { if (v.isNotEmpty()) it.add(v) } } else righe[parte]?.add(l)
        return null
    }
    private fun di(k: String): List<String> = righe[k] ?: emptyList()
    private fun parole(l: String?) = (l ?: "").trim().split(Regex("\\s+"))
    private fun passo(): Pair<Double, Double> { val su = n(parole(di("up").firstOrNull())[0]); val d = if (eraSu > 0) max(0.0, su - eraSu) else 0.0; eraSu = su; return su to d }
    private fun base(): Statistica? {
        val (su, dt) = passo(); fun ritmo(a: Double, b: Double) = if (dt > 0) max(0.0, (a - b) / dt).roundToLong().toDouble() else 0.0
        val c = di("cpu").map { l -> val v = parole(l).drop(1).take(8).map { n(it) }; v.sum() to v.getOrElse(3) { 0.0 } + v.getOrElse(4) { 0.0 } }; if (c.isEmpty()) return null
        val uguali = eraCpu.size == c.size; val usati = c.mapIndexed { i, x -> val o = if (uguali) eraCpu[i] else 0.0 to 0.0; val t = x.first - o.first; if (t > 0) uno(min(100.0, max(0.0, 100 * (1 - (x.second - o.second) / t)))) else 0.0 }; eraCpu = c
        val m = di("mem").filter { ':' in it }.associate { it.substringBefore(':') to n(parole(it.substringAfter(':'))[0]) * 1024 }; fun g(k: String) = m[k] ?: 0.0
        val tot = g("MemTotal"); val libera = m["MemAvailable"] ?: (g("MemFree") + g("Buffers") + g("Cached"))
        val ora = di("net").filter { ':' in it }.map { l -> val f = parole(l.substringAfter(':')); Triple(l.substringBefore(':').trim(), n(f.getOrNull(0)), n(f.getOrNull(8))) }; val porta = parole(di("gw").firstOrNull())[0]
        val reti = ora.filter { !interna(it.first) || it.first == porta }.map { (k, a, b) -> val o = eraRete[k] ?: (a to b); Statistica.Rete(k, ritmo(a, o.first), ritmo(b, o.second)) }; eraRete = ora.associate { it.first to (it.second to it.third) }
        val io = di("io").map { parole(it) }.fold(0.0 to 0.0) { s, f -> s.first + n(f.getOrNull(5)) * 512 to s.second + n(f.getOrNull(9)) * 512 }; val prima = eraIo; eraIo = io
        val calore = di("temp").map { l -> l.split("|").map { it.trim() } }.map { f -> Statistica.Calore(f[0], f.getOrElse(1) { "" }, uno(n(f.getOrNull(2)) / 1000), f.getOrElse(3) { "" }) }.filter { it.c > 0 && it.c < 150 }
        if ("df" in righe) { val visti = HashSet<String>(); dischi = di("df").map { parole(it) }.filter { it.size >= 7 && n(it[2]) > 0 }.mapNotNull { f -> val dove = f.drop(6).joinToString(" "); if (dove != "/" && (f[1] !in VERI || f[1] == "zfs" && '/' in f[0] || f[0] in visti)) return@mapNotNull null; visti.add(f[0]); val u = n(f[3]) * 1024; Statistica.Disco(dove, f[1], Uso(u, u + n(f[4]) * 1024)) } }
        if ("gpu" in righe) gpu = di("gpu").map { l -> l.split(",").map { it.trim() } }.filter { it.size == 5 }.map { Statistica.Gpu(it[0], n(it[1]), Uso(n(it[2]) * 1048576, n(it[3]) * 1048576), n(it[4])) }
        fun i(k: String) = info[k] ?: ""
        return Statistica(i("host"), i("os"), i("kernel"), i("cpu"), i("virt"), su, parole(di("load").firstOrNull()).take(3).map { n(it) }, usati[0], usati.drop(1), Uso(max(0.0, tot - libera), tot), Uso(g("SwapTotal") - g("SwapFree"), g("SwapTotal")), principale(reti, porta), reti, ritmo(io.first, prima.first), ritmo(io.second, prima.second), caldo(calore), calore, dischi, gpu, emptyList(), emptyList())
    }
    private fun dettaglio(): Dettaglio {
        val (_, dt) = passo(); fun i(k: String, no: Double) = n(info[k]).let { if (it == 0.0) no else it }
        val hz = i("hz", 100.0); val pagina = i("page", 4096.0); val core = i("cores", 1.0)
        val l = di("proc").mapNotNull { Regex("^(\\d+) (\\d+) (\\d+) (.*)$").find(it)?.groupValues }.map { listOf<Any>(it[1].toLong(), n(it[2]), n(it[3]) * pagina, it[4]) }
        val p = l.map { (pid, t, mem, nome) -> val o = eraProc[pid as Long]; Statistica.Processo(pid, nome as String, if (o != null && dt > 0) uno(max(0.0, (t as Double - o) / hz / dt * 100 / core)) else 0.0, mem as Double) }; eraProc = l.associate { it[0] as Long to it[1] as Double }
        val grossi = p.sortedByDescending { it.mem }; if ("fail" in righe) { rotti = di("fail"); riavvio = "reboot" in righe }
        return Dettaglio(grossi.sortedByDescending { it.cpu }.take(10), grossi.take(10), l.size, rotti, riavvio)
    }

    companion object {
        /** Letture tenute per i grafici, una ogni PASSO secondi. */
        const val TENUTE = 120; const val PASSO = 3
        private val VERI = setOf("ext2", "ext3", "ext4", "xfs", "btrfs", "zfs", "ntfs", "ntfs3", "fuseblk", "f2fs", "exfat", "bcachefs", "jfs", "reiserfs")
        private fun n(t: String?) = t?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
        private fun uno(x: Double) = floor(x * 10 + .5) / 10
        private fun interna(i: String) = i == "lo" || Regex("^(veth|docker|br-|virbr|tap|fwbr|fwpr|fwln|cali|flannel|cni|ifb|dummy)").containsMatchIn(i)
        /** La scheda verso Internet; se non si sa qual è, quella che lavora di più. */
        private fun principale(l: List<Statistica.Rete>, porta: String) = l.find { it.nome == porta } ?: l.maxByOrNull { it.giu + it.su } ?: Statistica.Rete("", 0.0, 0.0)
        /** La temperatura del processore; se manca, la più alta. */
        private fun caldo(l: List<Statistica.Calore>): Double? { val c = l.filter { Regex("^(coretemp|k10temp|zenpower|x86_pkg_temp)$|cpu|soc", RegexOption.IGNORE_CASE).containsMatchIn(it.nome) }; return c.ifEmpty { l }.maxOfOrNull { it.c } }

        /** PowerShell manda già percentuali e velocità; numeri mancanti o scritti come testo diventano numeri, e un elenco di una voce sola arriva senza parentesi. */
        fun windows(t: String): Statistica {
            val o = JSONObject(t); fun num(x: JSONObject?, k: String) = if (x == null || x.isNull(k)) 0.0 else x.opt(k).let { (it as? Number)?.toDouble() ?: n(it?.toString()) }
            fun lista(k: String): List<JSONObject> = when (val x = o.opt(k)) { is JSONArray -> (0 until x.length()).mapNotNull { x.optJSONObject(it) }; is JSONObject -> listOf(x); else -> emptyList() }
            fun uso(x: JSONObject?) = Uso(num(x, "used"), num(x, "total"))
            fun proc(k: String) = lista(k).map { Statistica.Processo(num(it, "pid").toLong(), it.s("name"), num(it, "cpu"), num(it, "rss")) }
            val reti = lista("nets").map { Statistica.Rete(it.s("name"), num(it, "rx"), num(it, "tx")) }; val cal = lista("temps").map { Statistica.Calore(it.s("name"), it.s("label"), num(it, "c"), it.s("model")) }; val io = o.optJSONObject("io")
            val core = when (val x = o.opt("per")) { is JSONArray -> (0 until x.length()).map { n(x.opt(it)?.toString()) }; null, JSONObject.NULL -> emptyList(); else -> listOf(n(x.toString())) }
            return Statistica(o.s("host"), o.s("os"), o.s("kernel"), o.s("model"), o.s("virt"), num(o, "up"), null, num(o, "cpu"), core, uso(o.optJSONObject("mem")), uso(o.optJSONObject("swap")), principale(reti, ""), reti, num(io, "r"), num(io, "w"), caldo(cal), cal, lista("disks").map { Statistica.Disco(it.s("mount"), it.s("type"), uso(it)) }, lista("gpu").map { Statistica.Gpu(it.s("name"), num(it, "use"), uso(it), num(it, "c")) }, proc("top"), proc("big"))
        }
        /** Stesso comando di mon.rs: PowerShell vuole il testo in UTF-16. */
        fun powershell(s: String) = "powershell -NoProfile -NonInteractive -EncodedCommand " + Base64.getEncoder().encodeToString(s.replace("\r\n", "\n").removeSuffix("\n").toByteArray(Charsets.UTF_16LE))
    }
}

/** Legge lo stato finché non la si chiude. `mostra(null)` = questo server non dà dati. */
class Segue(private val m: MainActivity, private val t: Scheda, private val dettaglio: Boolean, private val mostra: (Any?) -> Unit) : Closeable {
    private val filo = Handler(Looper.getMainLooper()); private var chiuso = false; private var windows = false; private var visto = false; private var giro = 0; private var ora: Closeable? = null; private var lettore = Lettore(dettaglio); private val tardi = Runnable { finito() }
    init { vai() }
    private fun file(n: String) = m.assets.open(n).use { String(it.readBytes()) }
    private fun aspetta() { filo.removeCallbacks(tardi); filo.postDelayed(tardi, 40_000) }
    private fun ferma() { giro++; filo.removeCallbacks(tardi); val c = ora; ora = null; if (c != null) Thread { runCatching { c.close() } }.start() }
    private fun vai() {
        ferma(); if (chiuso) return; val g = giro; lettore = Lettore(dettaglio); aspetta(); val win = windows; val ssh = t.ssh
        m.lavora({
            val cmd = if (win) Lettore.powershell(file("windows.ps1")) else "sh"; val dentro = if (win) null else file("linux.sh").replace("\r", "") + "\n${if (dettaglio) "detail" else "base"} < /dev/null\n"
            val c = (ssh ?: throw Exception(T.r("Connessione interrotta"))).follow(cmd, dentro, object : Ssh.Lines { override fun text(s: String) { filo.post { if (g == giro) { aspetta(); for (l in s.removeSuffix("\n").split("\n")) if (g == giro) riga(l.removeSuffix("\r")) } } }; override fun end() { filo.post { if (g == giro) finito() } } })
            filo.post { if (g == giro) ora = c else Thread { runCatching { c.close() } }.start() }
        }, { if (g == giro) finito() }) {}
    }
    private fun niente() { ferma(); if (!dettaglio) mostra(null) }
    private fun provaWindows() { if (dettaglio || windows) niente() else { windows = true; vai() } }
    private fun finito() { if (chiuso) return; if (visto) niente() else provaWindows() }
    private fun riga(l: String) {
        when { l == "@@win" -> provaWindows(); l == "@@no" -> niente(); l == "@@again" -> vai(); l.startsWith("@@w") -> runCatching { Lettore.windows(l.substring(3)) }.getOrNull()?.let { visto = true; mostra(it) }; else -> lettore.riga(l)?.let { visto = true; mostra(it) } }
    }
    override fun close() { chiuso = true; ferma() }
}
