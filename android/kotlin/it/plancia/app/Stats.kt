package it.plancia.app

import android.os.*
import java.io.Closeable
import java.util.Base64
import kotlin.math.*
import org.json.*

/** A server's status: same script and same rules as src-tauri/src/mon.rs and src/shared/status.ts. */
class Stats(
    val host: String,
    val os: String,
    val kernel: String,
    val model: String,
    val virt: String,
    val uptime: Double,
    val load: List<Double>?,
    val cpu: Double,
    val cores: List<Double>,
    val mem: Usage,
    val swap: Usage,
    val network: NetworkCard,
    val networks: List<NetworkCard>,
    val readRate: Double,
    val writeRate: Double,
    val degrees: Double?,
    val heat: List<HeatSensor>,
    val disks: List<Disk>,
    val gpu: List<Gpu>,
    val top: List<Proc>,
    val biggest: List<Proc>,
) {
    class NetworkCard(val name: String, val down: Double, val up: Double)

    class HeatSensor(val name: String, val label: String, val c: Double, val model: String)

    class Disk(val where: String, val kind: String, val usage: Usage)

    class Gpu(val name: String, val usage: Double, val mem: Usage, val c: Double)

    class Proc(val pid: Long, val name: String, val cpu: Double, val mem: Double)
}

class Detail(
    val top: List<Stats.Proc>,
    val biggest: List<Stats.Proc>,
    val processCount: Int,
    val failedUnits: List<String>,
    val rebootNeeded: Boolean,
)

/** A point of the charts. */
class Sample(s: Stats) {
    val cpu = s.cpu
    val load = s.load?.getOrNull(0) ?: 0.0
    val mem = s.mem.share
    val degrees = s.degrees ?: 0.0
    val down = s.network.down
    val up = s.network.up
    val readRate = s.readRate
    val writeRate = s.writeRate
}

/** The script's output, line by line. Percentages and speeds come from the comparison with the previous read. */
class StatsReader(private val detail: Boolean) {
    private var section = ""
    private var started = false
    private val info = HashMap<String, String>()
    private val rows = HashMap<String, ArrayList<String>>()
    private var disks: List<Stats.Disk> = emptyList()
    private var gpu: List<Stats.Gpu> = emptyList()
    private var failedUnits: List<String> = emptyList()
    private var rebootNeeded = false
    private var lastUptime = 0.0
    private var lastCpu: List<Pair<Double, Double>> = emptyList()
    private var lastNetwork: Map<String, Pair<Double, Double>> = emptyMap()
    private var lastIo = 0.0 to 0.0
    private var lastProcs: Map<Long, Double> = emptyMap()

    /** A `Stats` or a `Detail` when the read is complete. */
    fun addLine(l: String): Any? {
        if (l == "@@info") {
            started = true
            section = "info"
            return null
        }
        if (!started) return null
        if (l == "@@tick") {
            rows.clear()
            section = ""
            return null
        }
        if (l == "@@end") return if (detail) detail() else base()
        if (section == "info") {
            val i = l.indexOf('=')
            if (i > 0) info[l.substring(0, i)] = l.substring(i + 1).trim()
            return null
        }
        if (l.startsWith("@")) {
            section = l.substring(1).substringBefore(' ')
            val v = l.substringAfter(' ', "")
            rows.getOrPut(section) { ArrayList() }.let { if (v.isNotEmpty()) it.add(v) }
        } else rows[section]?.add(l)
        return null
    }

    private fun of(k: String): List<String> = rows[k] ?: emptyList()

    private fun words(l: String?) = (l ?: "").trim().split(Regex("\\s+"))

    private fun step(): Pair<Double, Double> {
        val uptime = n(words(of("up").firstOrNull())[0])
        val d = if (lastUptime > 0) max(0.0, uptime - lastUptime) else 0.0
        lastUptime = uptime
        return uptime to d
    }

    private fun base(): Stats? {
        val (uptime, dt) = step()
        fun rate(a: Double, b: Double) = if (dt > 0) max(0.0, (a - b) / dt).roundToLong().toDouble() else 0.0
        val c =
            of("cpu").map { l ->
                val v = words(l).drop(1).take(8).map { n(it) }
                v.sum() to v.getOrElse(3) { 0.0 } + v.getOrElse(4) { 0.0 }
            }
        if (c.isEmpty()) return null
        val sameCount = lastCpu.size == c.size
        val busyShares = c.mapIndexed { i, x ->
            val o = if (sameCount) lastCpu[i] else 0.0 to 0.0
            val t = x.first - o.first
            if (t > 0) oneDecimal(min(100.0, max(0.0, 100 * (1 - (x.second - o.second) / t)))) else 0.0
        }
        lastCpu = c
        val m =
            of("mem")
                .filter { ':' in it }
                .associate { it.substringBefore(':') to n(words(it.substringAfter(':'))[0]) * 1024 }
        fun g(k: String) = m[k] ?: 0.0
        val total = g("MemTotal")
        val available = m["MemAvailable"] ?: (g("MemFree") + g("Buffers") + g("Cached"))
        val cards =
            of("net")
                .filter { ':' in it }
                .map { l ->
                    val f = words(l.substringAfter(':'))
                    Triple(l.substringBefore(':').trim(), n(f.getOrNull(0)), n(f.getOrNull(8)))
                }
        val mainName = words(of("gw").firstOrNull())[0]
        val networks =
            cards
                .filter { !isVirtual(it.first) || it.first == mainName }
                .map { (k, a, b) ->
                    val o = lastNetwork[k] ?: (a to b)
                    Stats.NetworkCard(k, rate(a, o.first), rate(b, o.second))
                }
        lastNetwork = cards.associate { it.first to (it.second to it.third) }
        val io =
            of("io")
                .map { words(it) }
                .fold(0.0 to 0.0) { s, f -> s.first + n(f.getOrNull(5)) * 512 to s.second + n(f.getOrNull(9)) * 512 }
        val before = lastIo
        lastIo = io
        val heat =
            of("temp")
                .map { l -> l.split("|").map { it.trim() } }
                .map { f ->
                    Stats.HeatSensor(
                        f[0],
                        f.getOrElse(1) { "" },
                        oneDecimal(n(f.getOrNull(2)) / 1000),
                        f.getOrElse(3) { "" },
                    )
                }
                .filter { it.c > 0 && it.c < 150 }
        if ("df" in rows) {
            val seen = HashSet<String>()
            disks =
                of("df")
                    .map { words(it) }
                    .filter { it.size >= 7 && n(it[2]) > 0 }
                    .mapNotNull { f ->
                        val where = f.drop(6).joinToString(" ")
                        if (where != "/" && (f[1] !in REAL || f[1] == "zfs" && '/' in f[0] || f[0] in seen))
                            return@mapNotNull null
                        seen.add(f[0])
                        val u = n(f[3]) * 1024
                        Stats.Disk(where, f[1], Usage(u, u + n(f[4]) * 1024))
                    }
        }
        if ("gpu" in rows)
            gpu =
                of("gpu")
                    .map { l -> l.split(",").map { it.trim() } }
                    .filter { it.size == 5 }
                    .map { Stats.Gpu(it[0], n(it[1]), Usage(n(it[2]) * 1048576, n(it[3]) * 1048576), n(it[4])) }
        fun i(k: String) = info[k] ?: ""
        return Stats(
            i("host"),
            i("os"),
            i("kernel"),
            i("cpu"),
            i("virt"),
            uptime,
            words(of("load").firstOrNull()).take(3).map { n(it) },
            busyShares[0],
            busyShares.drop(1),
            Usage(max(0.0, total - available), total),
            Usage(g("SwapTotal") - g("SwapFree"), g("SwapTotal")),
            mainCard(networks, mainName),
            networks,
            rate(io.first, before.first),
            rate(io.second, before.second),
            processorHeat(heat),
            heat,
            disks,
            gpu,
            emptyList(),
            emptyList(),
        )
    }

    private fun detail(): Detail {
        val (_, dt) = step()
        fun i(k: String, no: Double) = n(info[k]).let { if (it == 0.0) no else it }
        val hz = i("hz", 100.0)
        val page = i("page", 4096.0)
        val cores = i("cores", 1.0)
        val l =
            of("proc")
                .mapNotNull { Regex("^(\\d+) (\\d+) (\\d+) (.*)$").find(it)?.groupValues }
                .map { listOf<Any>(it[1].toLong(), n(it[2]), n(it[3]) * page, it[4]) }
        val p = l.map { (pid, t, mem, name) ->
            val o = lastProcs[pid as Long]
            Stats.Proc(
                pid,
                name as String,
                if (o != null && dt > 0) oneDecimal(max(0.0, (t as Double - o) / hz / dt * 100 / cores)) else 0.0,
                mem as Double,
            )
        }
        lastProcs = l.associate { it[0] as Long to it[1] as Double }
        val biggest = p.sortedByDescending { it.mem }
        if ("fail" in rows) {
            failedUnits = of("fail")
            rebootNeeded = "reboot" in rows
        }
        return Detail(
            biggest.sortedByDescending { it.cpu }.take(10),
            biggest.take(10),
            l.size,
            failedUnits,
            rebootNeeded,
        )
    }

    companion object {
        /** Reads kept for the charts, one every STEP seconds. */
        const val KEPT = 120
        const val STEP = 3
        private val REAL =
            setOf(
                "ext2",
                "ext3",
                "ext4",
                "xfs",
                "btrfs",
                "zfs",
                "ntfs",
                "ntfs3",
                "fuseblk",
                "f2fs",
                "exfat",
                "bcachefs",
                "jfs",
                "reiserfs",
            )

        private fun n(t: String?) = t?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0

        private fun oneDecimal(x: Double) = floor(x * 10 + .5) / 10

        private fun isVirtual(i: String) =
            i == "lo" ||
                Regex("^(veth|docker|br-|virbr|tap|fwbr|fwpr|fwln|cali|flannel|cni|ifb|dummy)").containsMatchIn(i)

        /** The network card towards the Internet; if it isn't known which, the one that works the most. */
        private fun mainCard(l: List<Stats.NetworkCard>, mainName: String) =
            l.find { it.name == mainName } ?: l.maxByOrNull { it.down + it.up } ?: Stats.NetworkCard("", 0.0, 0.0)

        /** The processor's temperature; if missing, the highest one. */
        private fun processorHeat(l: List<Stats.HeatSensor>): Double? {
            val c = l.filter {
                Regex("^(coretemp|k10temp|zenpower|x86_pkg_temp)$|cpu|soc", RegexOption.IGNORE_CASE)
                    .containsMatchIn(it.name)
            }
            return c.ifEmpty { l }.maxOfOrNull { it.c }
        }

        /**
         * PowerShell already sends percentages and speeds; numbers that are missing or written as text become numbers,
         * and a list with a single entry arrives without brackets.
         */
        fun windows(t: String): Stats {
            val o = JSONObject(t)
            fun num(x: JSONObject?, k: String) =
                if (x == null || x.isNull(k)) 0.0 else x.opt(k).let { (it as? Number)?.toDouble() ?: n(it?.toString()) }
            fun list(k: String): List<JSONObject> =
                when (val x = o.opt(k)) {
                    is JSONArray -> (0 until x.length()).mapNotNull { x.optJSONObject(it) }
                    is JSONObject -> listOf(x)
                    else -> emptyList()
                }
            fun usage(x: JSONObject?) = Usage(num(x, "used"), num(x, "total"))
            fun proc(k: String) =
                list(k).map { Stats.Proc(num(it, "pid").toLong(), it.s("name"), num(it, "cpu"), num(it, "rss")) }
            val networks = list("nets").map { Stats.NetworkCard(it.s("name"), num(it, "rx"), num(it, "tx")) }
            val sensors =
                list("temps").map { Stats.HeatSensor(it.s("name"), it.s("label"), num(it, "c"), it.s("model")) }
            val io = o.optJSONObject("io")
            val core =
                when (val x = o.opt("per")) {
                    is JSONArray -> (0 until x.length()).map { n(x.opt(it)?.toString()) }
                    null,
                    JSONObject.NULL -> emptyList()
                    else -> listOf(n(x.toString()))
                }
            return Stats(
                o.s("host"),
                o.s("os"),
                o.s("kernel"),
                o.s("model"),
                o.s("virt"),
                num(o, "up"),
                null,
                num(o, "cpu"),
                core,
                usage(o.optJSONObject("mem")),
                usage(o.optJSONObject("swap")),
                mainCard(networks, ""),
                networks,
                num(io, "r"),
                num(io, "w"),
                processorHeat(sensors),
                sensors,
                list("disks").map { Stats.Disk(it.s("mount"), it.s("type"), usage(it)) },
                list("gpu").map { Stats.Gpu(it.s("name"), num(it, "use"), usage(it), num(it, "c")) },
                proc("top"),
                proc("big"),
            )
        }

        /** Same command as mon.rs: PowerShell wants the text in UTF-16. */
        fun powershell(s: String) =
            "powershell -NoProfile -NonInteractive -EncodedCommand " +
                Base64.getEncoder()
                    .encodeToString(s.replace("\r\n", "\n").removeSuffix("\n").toByteArray(Charsets.UTF_16LE))
    }
}

/** Reads the status until it is closed. `show(null)` = this server gives no data. */
class StatsFollower(
    private val m: MainActivity,
    private val t: TermTab,
    private val detail: Boolean,
    private val show: (Any?) -> Unit,
) : Closeable {
    private val handler = Handler(Looper.getMainLooper())
    private var isClosed = false
    private var windows = false
    private var answered = false
    private var round = 0
    private var current: Closeable? = null
    private var reader = StatsReader(detail)
    private val tooLate = Runnable { ended() }

    init {
        go()
    }

    private fun asset(n: String) = m.assets.open(n).use { String(it.readBytes()) }

    private fun startTimeout() {
        handler.removeCallbacks(tooLate)
        handler.postDelayed(tooLate, 40_000)
    }

    private fun halt() {
        round++
        handler.removeCallbacks(tooLate)
        val c = current
        current = null
        if (c != null) Thread { runCatching { c.close() } }.start()
    }

    private fun go() {
        halt()
        if (isClosed) return
        val g = round
        reader = StatsReader(detail)
        startTimeout()
        val win = windows
        val ssh = t.ssh
        m.work(
            {
                val cmd = if (win) StatsReader.powershell(asset("windows.ps1")) else "sh"
                val inside =
                    if (win) null
                    else asset("linux.sh").replace("\r", "") + "\n${if (detail) "detail" else "base"} < /dev/null\n"
                val c =
                    (ssh ?: throw Exception(T.r("Connessione interrotta"))).follow(
                        cmd,
                        inside,
                        object : Ssh.Lines {
                            override fun text(s: String) {
                                handler.post {
                                    if (g == round) {
                                        startTimeout()
                                        for (l in s.removeSuffix("\n").split("\n")) if (g == round)
                                            receiveLine(l.removeSuffix("\r"))
                                    }
                                }
                            }

                            override fun end() {
                                handler.post { if (g == round) ended() }
                            }
                        },
                    )
                handler.post { if (g == round) current = c else Thread { runCatching { c.close() } }.start() }
            },
            { if (g == round) ended() },
        ) {}
    }

    private fun nothing() {
        halt()
        if (!detail) show(null)
    }

    private fun tryWindows() {
        if (detail || windows) nothing()
        else {
            windows = true
            go()
        }
    }

    private fun ended() {
        if (isClosed) return
        if (answered) nothing() else tryWindows()
    }

    private fun receiveLine(l: String) {
        when {
            l == "@@win" -> tryWindows()
            l == "@@no" -> nothing()
            l == "@@again" -> go()
            l.startsWith("@@w") ->
                runCatching { StatsReader.windows(l.substring(3)) }
                    .getOrNull()
                    ?.let {
                        answered = true
                        show(it)
                    }
            else ->
                reader.addLine(l)?.let {
                    answered = true
                    show(it)
                }
        }
    }

    override fun close() {
        isClosed = true
        halt()
    }
}
