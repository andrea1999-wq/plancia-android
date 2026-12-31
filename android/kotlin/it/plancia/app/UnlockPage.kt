package it.plancia.app

import android.view.*
import android.widget.*

/** First start and unlock. */
class UnlockPage(m: MainActivity) : Page(m) {
    private val a = m.archive
    private val create = a.state == Archive.State.NEW
    private var doing = false
    private var picked = false
    private val pw: EditText =
        v.field(
                kind = Widgets.InputKind.PASSWORD,
                placeholder = T.r("Password principale"),
                touch = { refreshButtons() },
            )
            .apply {
                gravity = Gravity.CENTER
                contentDescription = T.r("Password principale")
                v.onImeAction(this) { go() }
            }
    private val error =
        v.label("", 16, Colors.BAD).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
    private val enterButton = v.button("", Widgets.Kind.FILLED) { go() }
    private val fingerprintButton = v.button(T.r("Usa l'impronta"), icon = "finger") { useFingerprint() }
    private val note = v.label("", 16, Colors.MUTED).apply { gravity = Gravity.CENTER }
    /** The language can be chosen before opening the vault too: the rest of the settings stays closed. */
    private val languageButton = run {
        val languages = m.languages
        val now = languages.indexOfFirst { it.first == m.prefs.language }.coerceAtLeast(0)
        v.label(languages[now].second, 14, Colors.MUTED).apply {
            minHeight = v.dp(48)
            gravity = Gravity.CENTER
            setPadding(v.dp(14), 0, v.dp(14), 0)
            background = v.ripple(null, 13)
            contentDescription = T.r("Lingua") + ": " + languages[now].second
            setCompoundDrawablesWithIntrinsicBounds(v.icon("globe", 16, Colors.MUTED), null, null, null)
            compoundDrawablePadding = v.dp(8)
            setOnClickListener {
                if (!doing)
                    m.choose(T.r("Lingua"), languages.map { it.second }, now) { m.changeLanguage(languages[it].first) }
            }
        }
    }
    override val view: View =
        ScrollView(m).apply {
            isFillViewport = true
            setBackgroundColor(Colors.BACKGROUND)
            val says =
                if (create)
                    T.r(
                        "Scrivi la password principale del PC, poi scegli il tuo drive (Google Drive, OneDrive, Dropbox, kDrive…) e il file archivio.plancia."
                    )
                else if (m.openSessions.isNotEmpty()) T.r("Le sessioni aperte sono ancora collegate.")
                else T.r("Scrivi la password principale.")
            val d =
                v.column(
                    v.label(
                            if (create) T.r("I tuoi server, anche qui") else T.r("Plancia è bloccata"),
                            25,
                            strong = true,
                        )
                        .apply { gravity = Gravity.CENTER },
                    v.label(says, 16, Colors.MUTED).apply { gravity = Gravity.CENTER },
                    pw,
                    error,
                    enterButton,
                    fingerprintButton,
                    note,
                    spacing = 14,
                )
            d.addView(
                languageButton,
                LinearLayout.LayoutParams(-2, -2).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = v.dp(14)
                },
            )
            d.addView(
                v.figure(Logo(v.dp(64)), 64),
                0,
                LinearLayout.LayoutParams(v.dp(64), v.dp(64)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = v.dp(8)
                },
            )
            // The icons next to a centred text: the fingerprint button stays as wide as the others.
            addView(
                FrameLayout(m).apply {
                    setPadding(v.dp(24), v.dp(24), v.dp(24), v.dp(24))
                    addView(
                        d,
                        FrameLayout.LayoutParams(
                            minOf(v.dp(360), resources.displayMetrics.widthPixels - v.dp(48)),
                            -2,
                            Gravity.CENTER,
                        ),
                    )
                }
            )
        }

    private fun refreshButtons() {
        v.setEnabled(enterButton, !doing && pw.text.isNotEmpty())
        v.setEnabled(fingerprintButton, !doing)
        enterButton.text = if (doing) T.r("Un momento…") else if (create) T.r("Scegli il file") else T.r("Sblocca")
    }

    private fun showError(e: Exception) {
        doing = false
        error.text = e.message ?: e.javaClass.simpleName
        error.visibility = View.VISIBLE
        refreshButtons()
    }

    private fun begin() {
        doing = true
        error.visibility = View.GONE
        refreshButtons()
    }

    private fun go() {
        if (doing || pw.text.isEmpty()) return
        // If it is wrong it is typed again: the field is emptied at once, the bytes as soon as the key is derived.
        fun attempt(how: (ByteArray) -> Unit, no: (Exception) -> Unit) {
            val p = v.take(pw)
            begin()
            m.onArchive(
                {
                    try {
                        how(p)
                    } finally {
                        p.fill(0)
                    }
                },
                no,
            ) {
                doing = false
            }
        }
        if (!create) return attempt(a::unlock, ::showError)
        fun adopt() {
            if (pw.text.isNotEmpty())
                attempt(a::adopt) {
                    picked = false
                    showError(it)
                }
        }
        if (picked && m.prefs.uri.isNotEmpty()) adopt()
        else
            m.chooseFile {
                picked = true
                adopt()
            }
    }

    private fun useFingerprint() {
        if (doing) return
        begin()
        m.onArchive({ a.unlockWithFingerprint() }, ::showError) {
            doing = false
            refreshButtons()
        }
    }

    override fun refresh() {
        val f = a.fingerprint
        fingerprintButton.visibility = if (f == "acceso") View.VISIBLE else View.GONE
        note.visibility = if (f == "scaduto" || f == "vecchio") View.VISIBLE else View.GONE
        note.text =
            if (f == "scaduto")
                T.r("Questa volta serve la password: te la chiedo ogni 30 giorni, così non la dimentichi")
            else T.r("La password principale è cambiata: scrivi quella nuova, poi torna l'impronta.")
        refreshButtons()
        if (f == "acceso" && a.mayOffer && m.hasWindowFocus()) {
            a.mayOffer = false
            useFingerprint()
        }
    }

    init {
        refreshButtons()
    }
}
