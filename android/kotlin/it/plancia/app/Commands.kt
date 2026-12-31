package it.plancia.app

import android.graphics.Typeface
import android.view.*
import org.json.JSONObject

/** The commands saved on the PC, with the {{to fill in}} fields and the caution for risky ones. */
class Commands(private val m: MainActivity, private val t: TermTab) {
    private val v = m.v
    private val field = Regex("\\{\\{\\s*([^{}\\n]{1,40}?)\\s*\\}\\}")

    private fun send(cmd: String, runNow: Boolean) {
        if (t.state == LinkState.OPEN) if (runNow) t.write(cmd.replace("\n", "\r") + "\r") else t.paste(cmd)
    }

    fun open() {
        m.sheet { close ->
            val all = m.archive.allOf("snippet").sortedWith(compareBy(NaturalOrder) { it.name })
            val d = v.column(v.label(T.r("Comandi salvati"), 19, strong = true).apply { setPadding(0, 0, 0, v.dp(8)) })
            for (c in all) d.addView(
                v.column(
                        v.label(c.name, 16, strong = true, rows = 1),
                        v.label(c.s("command").lineSequence().first(), 13, Colors.MUTED, rows = 1),
                    )
                    .apply {
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = v.dp(60)
                        background = v.ripple(null, 11)
                        setOnClickListener {
                            close()
                            one(c)
                        }
                    },
                v.wide(),
            )
            if (all.isEmpty())
                d.addView(
                    v.label(T.r("I comandi si salvano sul PC e arrivano qui da soli."), 16, Colors.MUTED).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, v.dp(32), 0, v.dp(32))
                    },
                    v.wide(),
                )
            d.addView(v.row(v.button(T.r("Chiudi")) { close() }).apply { gravity = Gravity.END }, v.wide())
            d
        }
    }

    private fun one(c: JSONObject) {
        m.sheet { close ->
            val text = c.s("command")
            val names = field.findAll(text).map { it.groupValues[1] }.distinct().toList()
            val values = HashMap<String, String>()
            var copy = false
            val d = v.column(v.label(c.name, 19, strong = true), spacing = 16)
            val view =
                v.label("", 14).apply {
                    typeface = Typeface.MONOSPACE
                    setTextIsSelectable(true)
                }
            val below = v.column(spacing = 10)
            var risk = ""
            fun cmd() = field.replace(text) { values[it.groupValues[1]] ?: "" }
            fun send(runNow: Boolean) {
                val x = cmd()
                close()
                send(x, runNow)
            }
            val write = v.button(T.r("Solo scrivi")) { send(false) }
            val runRow = v.row()
            fun refreshButtons() {
                val x = cmd()
                view.text = x
                val full = names.all { !values[it].isNullOrBlank() }
                val r = Motore.risk(x)
                val dangerous = r == "pericoloso"
                if (r != risk) {
                    risk = r
                    below.removeAllViews()
                    runRow.removeAllViews()
                    runRow.addView(
                        v.button(T.r("Esegui"), if (dangerous) Widgets.Kind.RED else Widgets.Kind.FILLED) { send(true) }
                    )
                    if (dangerous)
                        below.addView(
                            v.checkbox(T.r("Comando rischioso: ho un backup o uno snapshot"), null, copy) {
                                copy = it
                                refreshButtons()
                            },
                            v.wide(),
                        )
                    if (r != "lettura" && !copy)
                        below.addView(
                            SnapshotFirst(m, t) {
                                copy = true
                                risk = ""
                                refreshButtons()
                            },
                            v.wide(),
                        )
                }
                v.setEnabled(write, full)
                v.setEnabled(runRow.getChildAt(0), full && (!dangerous || copy))
            }
            for (n in names) d.addView(
                v.labelled(
                    n,
                    v.field(fill = Colors.BACKGROUND) {
                        values[n] = it
                        refreshButtons()
                    },
                ),
                v.wide(),
            )
            d.addView(view, v.wide())
            d.addView(below, v.wide())
            d.addView(
                v.row(
                        v.button(T.r("Indietro")) {
                            close()
                            open()
                        },
                        write,
                        runRow,
                        spacing = 10,
                    )
                    .apply { gravity = Gravity.END },
                v.wide(),
            )
            refreshButtons()
            d
        }
    }
}
