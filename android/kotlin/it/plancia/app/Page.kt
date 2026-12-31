package it.plancia.app

import android.view.*
import android.widget.*

/** A screen. The screens sit one on top of the other: "back" removes the top one. */
abstract class Page(val m: MainActivity) {
    val v = m.v
    abstract val view: View

    /** Something changed: vault, connections, language. */
    open fun refresh() {}

    open fun enter() {}

    open fun onLeave() {}

    /** True = the screen has already taken care of it. */
    open fun goBack() = false

    /** A field with a list to choose from. `now` = what is shown, that of number `i`. */
    protected fun choice(
        name: String,
        items: List<String>,
        i: Int,
        now: String,
        note: String?,
        perform: (Int) -> Unit,
    ) =
        v.labelled(
            name,
            v.label(now, 16).apply {
                minHeight = v.dp(48)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(v.dp(14), 0, v.dp(14), 0)
                background = v.ripple(v.rounded(Colors.CARD, 13, Colors.LINE), 13)
                setCompoundDrawablesWithIntrinsicBounds(null, null, v.icon("apre", 16), null)
                setOnClickListener { m.choose(name, items, i, perform) }
            },
            note,
        )
}

/** The kinds of session, like src/ui/kinds.ts. `how`: term, file, desk or ext. */
class Kind(val icon: String, val port: Int, val how: String, val name: String, val isPlain: Boolean = false) {
    companion object {
        /** Those that open from the phone. The others need the PC. */
        val HERE = listOf("ssh", "rdp", "vnc", "telnet", "sftp", "ftp", "s3", "browser")

        fun of(k: String) =
            when (k) {
                "mosh" -> Kind("terminal", 22, "term", "Mosh")
                "telnet" -> Kind("terminal", 23, "term", "Telnet", true)
                "rsh" -> Kind("terminal", 513, "term", "RSH", true)
                "seriale" -> Kind("plug", 1, "term", T.r("Seriale"))
                "wsl" -> Kind("terminal", 1, "term", "WSL")
                "rdp" -> Kind("monitor", 3389, "desk", "RDP")
                "vnc" -> Kind("monitor", 5900, "desk", "VNC", true)
                "xdmcp" -> Kind("monitor", 177, "ext", "XDMCP", true)
                "sftp" -> Kind("folder", 22, "file", "SFTP")
                "ftp" -> Kind("folder", 21, "file", "FTP")
                "s3" -> Kind("cloud", 443, "file", "S3")
                "browser" -> Kind("globe", 443, "ext", T.r("Pagina web"))
                else -> Kind("terminal", 22, "term", "SSH")
            }

        /** Where the session leads, in short. */
        fun destination(s: org.json.JSONObject) =
            s.o("url") ?: ((if (s.s("user").isEmpty()) "" else s.s("user") + "@") + s.host)
    }
}

/** An open thing: terminal, files or remote desktop. */
interface OpenSession {
    val name: String
    val below: String
    val state: LinkState

    fun page(m: MainActivity): Page

    fun close()
}

enum class LinkState(val hue: Int) {
    OPENING(Colors.WARN),
    OPEN(Colors.OK),
    CLOSED(Colors.BAD),
}

/** A question that rises from the bottom. */
class Question(
    val title: String,
    val text: String = "",
    val fields: List<Field> = emptyList(),
    val ok: String,
    val danger: Boolean = false,
    val outcome: (List<String>?) -> Unit,
) {
    class Field(val name: String, val secret: Boolean, val value: String = "")
}

fun MainActivity.openFiles(s: org.json.JSONObject) =
    RemoteFolder.askFor(this, s) { u, p -> open(RemoteFolder(this, s, u, p)) }

fun MainActivity.openDesk(s: org.json.JSONObject) = Desk.askFor(this, s) { u, p -> open(Desk(this, s, u, p)) }
