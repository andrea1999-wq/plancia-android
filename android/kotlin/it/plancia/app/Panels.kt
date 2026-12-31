package it.plancia.app

import java.util.*
import org.json.*

enum class Level(val hue: Int) {
    GOOD(Colors.MUTED),
    WARN(Colors.WARN),
    BAD(Colors.BAD),
}

/**
 * An action that changes something. `cmd` is the part that matters, to be shown; `script` is what really runs and
 * contains it.
 */
class Action(
    val cmd: String,
    val script: String,
    val title: String? = null,
    val text: String = "",
    val ok: String = "",
    val danger: Boolean = false,
    val seconds: Int = 30,
)

class Usage(val used: Double, val total: Double) {
    val share
        get() = if (total > 0) 100 * used / total else 0.0
}

/**
 * Proxmox machines, containers and disks: the same commands and the same rules as src/shared/panels.ts. They run in the
 * SSH connection already open: nothing is installed on the server.
 */
object Panels {
    /** Any text as a single word for `sh`. */
    fun quoteWord(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private const val HEAD =
        $$"""export LC_ALL=C; PATH=$PATH:/usr/local/sbin:/usr/local/bin:/usr/sbin:/sbin; R=; [ "$(id -u)" = 0 ] || R='sudo -n'; T=; command -v timeout >/dev/null 2>&1 && T='timeout 20'
"""
    /** Docker or Podman; sudo only if one's own permissions aren't enough. */
    private const val DOCKER =
        $$"""D=; for x in docker podman; do command -v $x >/dev/null 2>&1 && { D=$x; break; }; done; [ -n "$D" ] || { echo 'docker non trovato' >&2; exit 127; }; $D ps >/dev/null 2>&1 || D="$R $D"; docker() { command $D "$@"; }
"""

    /** The script reaches `sh` from the standard input: inside a function, so no command eats it up. */
    fun script(body: String, head: String = "") = "fai() {\n$HEAD$head$body\n}\nfai < /dev/null\n"

    /** The first useful line of an error. Without free sudo it is said plainly. */
    fun trouble(o: Ssh.Out): String {
        val t = o.err.trim().ifEmpty { o.out.trim() }.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (t.any { it.startsWith("sudo:") || "a password is required" in it })
            return T.r(
                "Servono i permessi di amministratore: collegati come root, o permetti a questo utente sudo senza password"
            )
        return t.find { !Regex("^(Warning|WARN)", RegexOption.IGNORE_CASE).containsMatchIn(it) }?.take(300)
            ?: T.r("Il comando non è riuscito (codice {0})", o.code ?: "?")
    }

    private class Section(val name: String, val arg: String) {
        val rows = ArrayList<String>()
        val text
            get() = rows.joinToString("\n")
    }

    /** Splits the output into parts: "@@name rest" opens a new part. */
    private fun sections(t: String): List<Section> {
        val l = ArrayList<Section>()
        for (r in t.split("\n")) {
            val m = Regex("^@@(\\w+) ?(.*)$").find(r)
            if (m != null) l.add(Section(m.groupValues[1], m.groupValues[2])) else l.lastOrNull()?.rows?.add(r)
        }
        return l
    }

    private fun parseList(t: String): List<JSONObject> =
        try {
            JSONArray(t.trim()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        } catch (e: JSONException) {
            emptyList()
        }

    private fun parseObject(t: String) =
        try {
            JSONObject(t.trim())
        } catch (e: JSONException) {
            null
        }

    private fun JSONObject.n(k: String) = optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it }

    // ---------- which panels this server has ----------
    val FIND =
        script(
            $$"""[ -d /etc/pve/local ] && command -v pvesh >/dev/null 2>&1 && echo pve
for x in docker podman; do command -v $x >/dev/null 2>&1 && { echo docker; break; }; done
systemd-detect-virt -cq 2>/dev/null && return
{ [ -r /proc/stat ] && ! systemd-detect-virt -q 2>/dev/null; } || grep -q '^md' /proc/mdstat 2>/dev/null || [ -n "$(zpool list -H 2>/dev/null)" ] && echo dischi
return 0"""
        )

    fun found(o: Ssh.Out) = o.out.lines().let { l -> listOf("pve", "docker", "dischi").filter { it in l } }

    // ---------- Proxmox ----------
    class Machine(
        val num: Int,
        val lxc: Boolean,
        val node: String,
        val name: String,
        val state: String,
        val cpu: Double,
        val core: Int,
        val mem: Usage,
        val disk: Usage,
        val uptime: Long,
        val tags: List<String>,
        val lockedBy: String,
        val model: Boolean,
    ) {
        val title
            get() = "${if (lxc) "CT" else "VM"} $num ($name)"

        val path
            get() = "/nodes/$node/${if (lxc) "lxc" else "qemu"}/$num"
    }

    class ThinPool(val name: String, val size: Double, val data: Double, val metadata: Double) {
        val level
            get() = maxOf(data, metadata).let { if (it >= 95) Level.BAD else if (it >= 85) Level.WARN else Level.GOOD }
    }

    class Snapshot(val name: String, val text: String, val time: Long, val ram: Boolean)

    private const val THIN_POOLS =
        $$"""echo; echo @@thin; $T $R lvs --noheadings --nosuffix --units b --separator '|' -o vg_name,lv_name,lv_size,data_percent,metadata_percent -S segtype=thin-pool 2>/dev/null"""

    private fun thinPools(t: String) =
        t.lines()
            .map { it.trim().split("|") }
            .filter { it.size == 5 }
            .map { f ->
                ThinPool(
                    "${f[0]}/${f[1]}",
                    f[2].toDoubleOrNull() ?: 0.0,
                    f[3].toDoubleOrNull() ?: 0.0,
                    f[4].toDoubleOrNull() ?: 0.0,
                )
            }

    val MACHINES =
        script(
            $$"""echo "@@host $(uname -n)"; echo @@list; $T $R pvesh get /cluster/resources --type vm --output-format json; c=$?; $$THIN_POOLS; return $c"""
        )

    class Proxmox(val host: String, val machines: List<Machine>, val thinPools: List<ThinPool>)

    fun machines(o: Ssh.Out): Proxmox {
        val p = sections(o.out)
        fun of(k: String) = p.find { it.name == k }
        return Proxmox(
            of("host")?.arg?.substringBefore('.') ?: "",
            parseList(of("list")?.text ?: "")
                .filter {
                    (it.s("type") == "qemu" || it.s("type") == "lxc") &&
                        it.opt("vmid") is Int &&
                        Regex("[\\w.-]+").matches(it.s("node"))
                }
                .map { g ->
                    Machine(
                        g.getInt("vmid"),
                        g.s("type") == "lxc",
                        g.s("node"),
                        g.s("name").ifEmpty { g.s("vmid") },
                        g.s("status"),
                        100 * g.n("cpu"),
                        g.n("maxcpu").toInt(),
                        Usage(g.n("mem"), g.n("maxmem")),
                        Usage(g.n("disk"), g.n("maxdisk")),
                        g.n("uptime").toLong(),
                        g.s("tags").split(Regex("[;, ]+")).filter { it.isNotEmpty() },
                        g.s("lock"),
                        g.n("template") != 0.0 || g.optBoolean("template"),
                    )
                }
                .sortedBy { it.num },
            thinPools(of("thin")?.text ?: ""),
        )
    }

    /** pvesh ends well even if the job failed: the real outcome is in Proxmox's task log. */
    private fun job(cmd: String) =
        script(
            $$"""o=$($R $$cmd 2>&1); c=$?; printf '%s\n' "$o" | tail -n 20; [ $c = 0 ] || return $c
u=$(printf '%s\n' "$o" | grep -o 'UPID:[A-Za-z0-9@!:_.-]*' | tail -n 1); [ -n "$u" ] || return 0; n=${u#UPID:}; n=${n%%:*}
while s=$($R pvesh get "/nodes/$n/tasks/$u/status" --output-format json 2>&1); do case $s in *'"status":"running"'*) sleep 1;; *) break;; esac; done; echo; echo "@@esito $(printf %s "$s" | tr -d '\n')""""
        )

    /** The error's text, or empty if the job succeeded. */
    fun failure(o: Ssh.Out): String {
        if (o.code != 0) return trouble(o)
        val s = sections(o.out).find { it.name == "esito" } ?: return ""
        val x = parseObject(s.arg)?.o("exitstatus")
        return if (x == null || x == "OK" || x.startsWith("WARNINGS")) "" else x.take(300)
    }

    fun power(g: Machine, what: String): Action {
        val cmd = "pvesh create ${g.path}/status/$what"
        val n = g.title
        val x = job(cmd)
        return when (what) {
            "start" -> Action(cmd, x, seconds = 420)
            "stop" ->
                Action(
                    cmd,
                    x,
                    T.r("Spegnere di colpo {0}?", n),
                    T.r(
                        "È come staccare la corrente: quello che non è stato salvato si perde. Usalo solo se non si spegne normalmente."
                    ),
                    T.r("Spegni di colpo"),
                    true,
                    420,
                )
            "reboot" ->
                Action(
                    cmd,
                    x,
                    T.r("Riavviare {0}?", n),
                    T.r("I suoi servizi si fermano finché non è ripartito."),
                    T.r("Riavvia"),
                    seconds = 420,
                )
            else ->
                Action(
                    cmd,
                    x,
                    T.r("Spegnere {0}?", n),
                    T.r("I suoi servizi si fermano finché non lo riaccendi."),
                    T.r("Spegni"),
                    seconds = 420,
                )
        }
    }

    fun readSnapshots(g: Machine) = script($$"""$T $R pvesh get $${g.path}/snapshot --output-format json""")

    fun snapshots(o: Ssh.Out) =
        parseList(o.out)
            .filter { it.s("name") != "current" && Regex("[A-Za-z][\\w-]*").matches(it.s("name")) }
            .map {
                Snapshot(
                    it.s("name"),
                    it.s("description").trim(),
                    it.n("snaptime").toLong() * 1000,
                    it.n("vmstate") != 0.0 || it.optBoolean("vmstate"),
                )
            }
            .sortedByDescending { it.time }

    /** Proxmox's rules: it starts with a letter, 40 characters at most. */
    fun isValidName(n: String) = Regex("[A-Za-z][\\w-]{1,39}").matches(n)

    /** plancia-20261224-1530 */
    fun snapshotName(d: Date = Date()): String =
        "plancia-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(d)

    fun takeSnapshot(g: Machine, name: String, text: String = ""): Action {
        val cmd =
            "pvesh create ${g.path}/snapshot --snapname ${quoteWord(name)}" +
                if (text.isEmpty()) "" else " --description ${quoteWord(text)}"
        return Action(cmd, job(cmd), seconds = 900)
    }

    fun rollBack(g: Machine, s: Snapshot): Action {
        val cmd = "pvesh create ${g.path}/snapshot/${s.name}/rollback"
        return Action(
            cmd,
            job(cmd),
            T.r("Riportare {0} allo snapshot {1}?", g.title, s.name),
            T.r("Tutto quello che è cambiato lì dentro dopo lo snapshot si perde e non si recupera."),
            T.r("Torna indietro"),
            true,
            900,
        )
    }

    fun deleteSnapshot(g: Machine, s: Snapshot): Action {
        val cmd = "pvesh delete ${g.path}/snapshot/${s.name}"
        return Action(
            cmd,
            job(cmd),
            T.r("Eliminare lo snapshot {0}?", s.name),
            T.r("{0} resta com'è adesso, ma non potrai più tornare a quel momento.", g.title),
            T.r("Elimina"),
            true,
            900,
        )
    }

    private const val AS_ROOT = $$"""PATH=$PATH:/usr/local/bin:/usr/sbin:/sbin; R=; [ "$(id -u)" = 0 ] || R=sudo; """

    /** A terminal inside a container of this same server. */
    fun enter(g: Machine) = $$"""$$AS_ROOT""" + $$"""exec $R pct enter $${g.num}"""

    // ---------- containers ----------
    class Container(
        val name: String,
        val image: String,
        val state: String,
        val says: String,
        val ports: String,
        val project: String,
    ) {
        val level
            get() =
                if (
                    Regex("unhealthy|dead", RegexOption.IGNORE_CASE).containsMatchIn(says + state) ||
                        state == "restarting"
                )
                    Level.BAD
                else if (state == "exited" && !Regex("\\((0|143|137)\\)").containsMatchIn(says)) Level.WARN
                else Level.GOOD
    }

    class ContainerUsage(val cpu: Double, val mem: String)

    private val NAME = Regex("\\w[\\w.-]*")

    private fun safe(n: String) = if (NAME.matches(n)) n else throw Exception(T.r("Valore non valido"))

    private fun rows(t: String) = t.lines().mapNotNull { parseObject(it) }

    private fun JSONObject.one(vararg k: String) = k.firstNotNullOfOrNull { o(it) } ?: ""

    val CONTAINERS = script($$"""$T $D ps -a --format '{{json .}}'""", DOCKER)

    fun containers(o: Ssh.Out) =
        rows(o.out)
            .map { b ->
                val l = b.opt("Labels")
                val project =
                    if (l is JSONObject) l.s("com.docker.compose.project")
                    else
                        Regex("(?:^|,)com\\.docker\\.compose\\.project=([^,]*)")
                            .find(b.s("Labels"))
                            ?.groupValues
                            ?.get(1) ?: ""
                val p = b.opt("Ports")
                val ports =
                    if (p is JSONArray)
                        (0 until p.length())
                            .mapNotNull { p.optJSONObject(it) }
                            .joinToString(", ") {
                                "${it.s("host_port")}->${it.s("container_port")}/${it.s("protocol")}"
                            }
                    else b.s("Ports")
                val n = b.opt("Names")
                Container(
                    (if (n is JSONArray) n.optString(0) else b.s("Names")).substringBefore(','),
                    b.s("Image").replace(Regex("@sha256:.*"), ""),
                    b.s("State").lowercase(),
                    b.s("Status"),
                    openPorts(ports),
                    project,
                )
            }
            .filter { NAME.matches(it.name) }
            .sortedWith(compareBy({ it.project }, { it.name }))

    /** Only the ports reachable from outside, once each: "0.0.0.0:80->80/tcp, [::]:80->80/tcp" → "80". */
    private fun openPorts(p: String) =
        Regex("(?:^|[\\s:])(\\d+(?:-\\d+)?)->").findAll(p).map { it.groupValues[1] }.distinct().joinToString(", ")

    val USAGE = script($$"""$T $D stats --no-stream --format '{{json .}}'""", DOCKER)

    fun usage(o: Ssh.Out) =
        rows(o.out).associate {
            it.one("Name", "name") to
                ContainerUsage(
                    it.one("CPUPerc", "cpu_percent").removeSuffix("%").trim().toDoubleOrNull() ?: 0.0,
                    it.one("MemUsage", "mem_usage").substringBefore('/').trim(),
                )
        }

    fun onContainer(b: Container, what: String): Action {
        val n = safe(b.name)
        val cmd = "docker $what $n"
        val x = script(cmd, DOCKER)
        return when (what) {
            "start" -> Action(cmd, x, seconds = 120)
            "stop" ->
                Action(
                    cmd,
                    x,
                    T.r("Fermare {0}?", n),
                    T.r("Il servizio si ferma finché non lo riavvii."),
                    T.r("Ferma"),
                    seconds = 120,
                )
            else ->
                Action(
                    cmd,
                    x,
                    T.r("Riavviare {0}?", n),
                    T.r("Il servizio si ferma per qualche secondo."),
                    T.r("Riavvia"),
                    seconds = 120,
                )
        }
    }

    fun logs(b: Container, howMany: Int = 400) =
        script($$"""$T $D logs --tail $$howMany --timestamps $${safe(b.name)} 2>&1""", DOCKER)

    /** A terminal inside the container: bash if there is one, otherwise sh. */
    fun enter(b: Container) =
        AS_ROOT +
            $$"""D=docker; command -v docker >/dev/null 2>&1 || D=podman; $D ps >/dev/null 2>&1 || D="$R $D"; exec $D exec -it $${safe(b.name)} sh -c 'command -v bash >/dev/null 2>&1 && exec bash; exec sh'"""

    // ---------- disks ----------
    class Remark(val level: Level, val text: String)

    class Disk(
        val dev: String,
        val model: String,
        val kind: String,
        val size: Double,
        val degrees: Double?,
        val hours: Long?,
        /** Life already used up, in percent (SSD only). */
        val wear: Double?,
        val good: Boolean?,
        val asleep: Boolean,
        val notes: List<Remark>,
    )

    class Raid(val name: String, val kind: String, val state: String, var bad: Boolean, var work: String = "")

    class Pool(val name: String, val usage: Usage, val health: String, val notes: List<Remark>, val round: String)

    class Health(
        val disks: List<Disk>,
        val raid: List<Raid>,
        val pools: List<Pool>,
        val thinPools: List<ThinPool>,
        val noSmart: Boolean,
        val noRoot: Boolean,
    ) {
        val worst
            get() =
                (disks.flatMap { d -> d.notes.map { it.level } } +
                        raid.map { if (it.bad) Level.BAD else Level.GOOD } +
                        pools.flatMap { p -> p.notes.map { it.level } } +
                        thinPools.map { it.level })
                    .maxOrNull() ?: Level.GOOD
    }

    /** `-n standby`: a disk at rest isn't woken up to read it. */
    val DISKS =
        script(
            $$"""N=; if [ -n "$R" ] && ! $R true 2>/dev/null; then N=1; echo @@noroot; fi
if ! command -v smartctl >/dev/null 2>&1; then echo @@nosmart; elif [ -z "$N" ]; then
$R smartctl --scan 2>/dev/null | while read -r d f t _; do echo "@@smart $d"; if [ "$f" = -d ] && [ "$t" != scsi ]; then $T $R smartctl -n standby -j -i -H -A -d "$t" "$d"; else $T $R smartctl -n standby -j -i -H -A "$d"; fi 2>/dev/null < /dev/null; echo; done; fi
echo @@md; cat /proc/mdstat 2>/dev/null
if command -v zpool >/dev/null 2>&1; then echo @@zpool; $T zpool list -Hp -o name,size,alloc,health 2>/dev/null; echo @@zstatus; $T zpool status 2>/dev/null; fi; $$THIN_POOLS; return 0"""
        )

    fun disks(o: Ssh.Out): Health {
        val p = sections(o.out)
        fun of(k: String) = p.find { it.name == k }?.text ?: ""
        val seen = HashSet<String>()
        val l = ArrayList<Disk>()
        // The same disk can appear twice, under two names: the serial number counts.
        for (x in p) if (x.name == "smart") {
            val j = parseObject(x.text) ?: JSONObject()
            val dev = x.arg.trim()
            val d = disk(dev, j)
            if (d != null && seen.add(j.o("serial_number") ?: dev)) l.add(d)
        }
        return Health(
            l,
            raid(of("md")),
            pools(of("zpool"), of("zstatus")),
            thinPools(of("thin")),
            p.any { it.name == "nosmart" },
            p.any { it.name == "noroot" },
        )
    }

    private fun disk(dev: String, j: JSONObject): Disk? {
        val says =
            j.optJSONObject("smartctl")?.optJSONArray("messages")?.let { a ->
                (0 until a.length()).joinToString { i -> a.optJSONObject(i)?.s("string") ?: "" }
            } ?: ""
        val asleep = Regex("standby|sleep", RegexOption.IGNORE_CASE).containsMatchIn(says)
        val nv = j.optJSONObject("nvme_smart_health_information_log")
        val at =
            j.optJSONObject("ata_smart_attributes")?.optJSONArray("table")?.let { a ->
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            } ?: emptyList()
        val outcome = j.optJSONObject("smart_status")
        // A virtual disk or an empty reader: there is nothing to say.
        if (!asleep && outcome == null && nv == null && at.isEmpty()) return null
        val good = if (outcome?.has("passed") == true) outcome.optBoolean("passed") else null
        val notes = ArrayList<Remark>()
        if (good == false)
            notes.add(Remark(Level.BAD, T.r("Il disco si dichiara in guasto: copia subito i dati e cambialo")))
        // The raw value of these counters sometimes holds several numbers together: above a million it isn't a count of
        // sectors.
        fun count(id: Int) =
            (at.filter { it.optInt("id") == id }.maxOfOrNull { it.optJSONObject("raw")?.n("value") ?: 0.0 } ?: 0.0)
                .let { if (it < 1e6) it.toLong() else 0 }
        count(197).let {
            if (it > 0) notes.add(Remark(Level.BAD, T.r("{0} settori in attesa: non si leggono bene", it)))
        }
        count(198).let { if (it > 0) notes.add(Remark(Level.BAD, T.r("{0} settori illeggibili", it))) }
        count(5).let {
            if (it > 0) notes.add(Remark(Level.WARN, T.r("{0} settori già sostituiti: tienilo d'occhio", it)))
        }
        count(199).let {
            if (it > 0) notes.add(Remark(Level.GOOD, T.r("{0} errori di trasmissione: di solito è il cavo", it)))
        }
        if (nv != null) {
            nv.n("critical_warning").toLong().let {
                if (it != 0L) notes.add(Remark(Level.BAD, T.r("Il disco segnala un problema (codice {0})", it)))
            }
            nv.n("media_errors").toLong().let {
                if (it != 0L) notes.add(Remark(Level.BAD, T.r("{0} errori di lettura o scrittura", it)))
            }
            if (nv.has("available_spare") && nv.n("available_spare") < nv.n("available_spare_threshold"))
                notes.add(Remark(Level.BAD, T.r("Riserva quasi finita: {0}%", nv.n("available_spare").toInt())))
        }
        val remaining =
            at.find {
                    Regex(
                            "^(SSD_Life_Left|Media_Wearout_Indicator|Wear_Leveling_Count|Percent_Lifetime_Remain|Remaining_Lifetime_Perc)"
                        )
                        .containsMatchIn(it.s("name"))
                }
                ?.takeIf { it.has("value") }
                ?.n("value")
        val wear =
            j.optJSONObject("endurance_used")?.takeIf { it.has("current_percent") }?.n("current_percent")
                ?: nv?.takeIf { it.has("percentage_used") }?.n("percentage_used")
                ?: remaining?.let { maxOf(0.0, 100 - it) }
        if (wear != null && wear >= 90)
            notes.add(Remark(if (wear >= 100) Level.BAD else Level.WARN, T.r("Vita quasi finita: pensa a cambiarlo")))
        val dv = j.optJSONObject("device")
        val rpm = if (j.has("rotation_rate")) j.n("rotation_rate") else null
        return Disk(
            dev,
            j.one("model_name", "scsi_model_name").ifEmpty { dv?.s("name") ?: "" },
            if (nv != null || dv?.s("protocol") == "NVMe") "NVMe"
            else if (rpm == null) "" else if (rpm > 0) "HDD" else "SSD",
            j.optJSONObject("user_capacity")?.n("bytes") ?: 0.0,
            j.optJSONObject("temperature")?.n("current")?.takeIf { it != 0.0 },
            j.optJSONObject("power_on_time")?.takeIf { it.has("hours") }?.n("hours")?.toLong(),
            wear,
            good,
            asleep,
            notes,
        )
    }

    private fun raid(t: String): List<Raid> {
        val l = ArrayList<Raid>()
        for (r in t.lines()) {
            val m = Regex("^(md\\S*) : (\\S+)(?: \\(\\S+\\))?(?: (raid\\d+|linear|multipath))? ").find(r)
            if (m != null) {
                val g = m.groupValues
                l.add(Raid(g[1], g[3], g[2], g[2] != "active" || "(F)" in r))
                continue
            }
            val d = l.lastOrNull() ?: continue
            Regex("\\[(\\d+)/(\\d+)] \\[[U_]+]").find(r)?.groupValues?.let {
                if (it[2].toInt() < it[1].toInt()) d.bad = true
            }
            Regex("(recovery|resync|reshape|check) *= *([\\d.]+%)(?:.*finish=([\\d.]+)min)?")
                .find(r)
                ?.groupValues
                ?.let {
                    d.work =
                        "${it[1]} ${it[2]}" +
                            if (it[3].isEmpty()) "" else " · ${kotlin.math.ceil(it[3].toDouble()).toInt()} min"
                }
        }
        return l
    }

    private fun pools(list: String, state: String): List<Pool> {
        val states =
            state.split(Regex("^\\s*pool: ", RegexOption.MULTILINE)).drop(1).associate { b ->
                val t = b.substringAfter('\n', "")
                fun f(k: String) =
                    Regex("^\\s*$k: ([\\s\\S]*?)(?=^\\s*[a-z]+:|^\\s*$|\\z)", RegexOption.MULTILINE)
                        .find(t)
                        ?.groupValues
                        ?.get(1)
                        ?.replace(Regex("\\s+"), " ")
                        ?.trim() ?: ""
                b.substringBefore('\n').trim() to Triple(f("status"), f("scan"), f("errors"))
            }
        return list
            .lines()
            .map { it.split("\t") }
            .filter { it.size == 4 }
            .map { f ->
                val s = states[f[0]]
                val notes = ArrayList<Remark>()
                if (f[3] != "ONLINE") notes.add(Remark(Level.BAD, T.r("Stato: {0}", f[3])))
                if (s != null && s.third.isNotEmpty() && !s.third.startsWith("No known data errors"))
                    notes.add(Remark(Level.BAD, s.third.take(200)))
                else if (s != null && s.first.isNotEmpty())
                    notes.add(Remark(if (f[3] == "ONLINE") Level.GOOD else Level.BAD, s.first.take(200)))
                Pool(
                    f[0],
                    Usage(f[2].toDoubleOrNull() ?: 0.0, f[1].toDoubleOrNull() ?: 0.0),
                    f[3],
                    notes,
                    s?.second ?: "",
                )
            }
    }

    // ---------- turning on from the network ----------
    /** Sends the signal from a server in the same network as the machine that is off, with whatever it finds there. */
    fun turnOn(mac: String) =
        script(
            $$"""m=$${quoteWord(mac)}
if command -v wakeonlan >/dev/null 2>&1; then wakeonlan "$m"; elif command -v python3 >/dev/null 2>&1; then python3 -c 'import socket,sys
b=bytes.fromhex("ff"*6+sys.argv[1].replace(":","")*16); s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); s.setsockopt(socket.SOL_SOCKET,socket.SO_BROADCAST,1); s.sendto(b,("255.255.255.255",9))' "$m"
elif command -v perl >/dev/null 2>&1; then perl -MSocket -e '$h=$ARGV[0]; $h=~s/://g; socket(S,PF_INET,SOCK_DGRAM,17) or die $!; setsockopt(S,SOL_SOCKET,SO_BROADCAST,1); send(S,(chr(255)x6).(pack("H*",$h)x16),0,sockaddr_in(9,INADDR_BROADCAST)) or die $!' "$m"
elif command -v etherwake >/dev/null 2>&1; then $R etherwake "$m"; else echo 'serve wakeonlan, python3 o perl' >&2; return 127; fi"""
        )
}
