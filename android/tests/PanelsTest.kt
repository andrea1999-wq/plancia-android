package it.plancia.app

import java.io.File
import org.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The same commands and the same readings as the PC: android/tests/cases.mjs prepares the cases from
 * src/shared/panels.ts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PanelsTest {
    private val cases = JSONObject(File(System.getenv("PLANCIA_CASI")!!).readText())

    private fun out(k: String) =
        Ssh.Out().apply {
            val o = cases.getJSONObject("uscite").getJSONObject(k)
            code = o.getInt("code")
            out = o.getString("out")
            err = o.getString("err")
        }

    private fun level(l: Level) =
        when (l) {
            Level.BAD -> "bad"
            Level.WARN -> "warn"
            else -> ""
        }

    private fun same(k: String, v: Any) =
        assertEquals(k, cases.getJSONObject("letture").get(k).toString(), v.toString())

    @Test
    fun commands() {
        val s = cases.getJSONObject("script")
        val p = Panels.machines(out("macchine")).machines
        val g = p.first { it.lxc }
        val b = Panels.containers(out("scatole")).first()
        val f = Panels.snapshots(out("foto")).first()
        val ours =
            mapOf(
                "cerca" to Panels.FIND,
                "macchine" to Panels.MACHINES,
                "foto" to Panels.readSnapshots(g),
                "start" to Panels.power(g, "start").script,
                "stop" to Panels.power(g, "stop").script,
                "scatta" to Panels.takeSnapshot(g, "prova-1", "l'ultima").script,
                "torna" to Panels.rollBack(g, f).script,
                "togli" to Panels.deleteSnapshot(g, f).script,
                "entraCt" to Panels.enter(g),
                "scatole" to Panels.CONTAINERS,
                "uso" to Panels.USAGE,
                "restart" to Panels.onContainer(b, "restart").script,
                "registro" to Panels.logs(b),
                "entraBox" to Panels.enter(b),
                "dischi" to Panels.DISKS,
                "accendi" to Panels.turnOn("aa:bb:cc:dd:ee:ff"),
            )
        assertEquals(s.length(), ours.size)
        for ((k, v) in ours) assertEquals(k, s.getString(k), v)
    }

    @Test
    fun readings() {
        val p = Panels.machines(out("macchine"))
        same(
            "macchine",
            JSONArray(
                p.machines.map {
                    "${it.title}|${it.state}|${Math.round(it.cpu)}|${it.uptime}|${it.tags}|${it.model}|${it.lockedBy}"
                }
            ),
        )
        same("host", p.host)
        same("sottili", JSONArray(p.thinPools.map { "${it.name}|${level(it.level)}" }))
        same("foto", JSONArray(Panels.snapshots(out("foto")).map { "${it.name}|${it.text}|${it.time}|${it.ram}" }))
        same(
            "scatole",
            JSONArray(
                Panels.containers(out("scatole")).map {
                    "${it.name}|${it.image}|${it.state}|${it.ports}|${it.project}|${level(it.level)}"
                }
            ),
        )
        val h = Panels.disks(out("dischi"))
        same(
            "dischi",
            JSONArray(
                h.disks.map { d ->
                    "${d.dev}|${d.model}|${d.kind}|${d.degrees?.toInt()}|${d.hours}|${d.wear?.toInt()}|${d.good}|${d.asleep}|" +
                        d.notes.joinToString("/") { level(it.level) + it.text }
                }
            ),
        )
        same("raid", JSONArray(h.raid.map { "${it.name}|${it.kind}|${it.state}|${it.bad}|${it.work}" }))
        same(
            "vasche",
            JSONArray(
                h.pools.map { v ->
                    "${v.name}|${v.health}|${v.round}|" + v.notes.joinToString("/") { level(it.level) + it.text }
                }
            ),
        )
        same("peggio", level(h.worst))
        same("guai", JSONArray(listOf("sudo", "falso", "riuscito").map { Panels.failure(out(it)) }))
        assertNull(Connections.mac("00:00:00:00:00:00"))
        assertEquals("aa:bb:cc:dd:ee:ff", Connections.mac(" AA-BB-CC-DD-EE-FF "))
    }
}
