package it.plancia.app

import android.view.*
import android.widget.*

/** First start and unlock. */
class UnlockPage(m: MainActivity) : Page(m) {
    private val a = m.archive
    private val create = a.state == Archive.State.NEW
    private val several = m.vaults.several || m.vault.isNew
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
    /** Another vault can only be opened from here: this one is locked, and so it stays. */
    private val folderButton =
        v.iconButton("folder", T.r("Altri archivi"), side = 18) { if (!doing) m.chooseVault() }
            .apply { if (m.vault.isNew || create && !several) visibility = View.GONE }
    override val view: View =
        ScrollView(m).apply {
            isFillViewport = true
            setBackgroundColor(Colors.BACKGROUND)
            val says =
                if (m.vault.isNew)
                    T.r(
                        "Scrivi la password principale di questo archivio, poi scegli il suo file archivio.plancia nel tuo drive."
                    )
                else if (create)
                    T.r(
                        "Scrivi la password principale del PC, poi scegli il tuo drive (Google Drive, OneDrive, Dropbox, kDrive…) e il file archivio.plancia."
                    )
                else if (m.openSessions.isNotEmpty()) T.r("Le sessioni aperte sono ancora collegate.")
                else T.r("Scrivi la password principale.")
            val d =
                v.column(
                    heading(),
                    v.label(says, 16, Colors.MUTED).apply { gravity = Gravity.CENTER },
                    pw,
                    error,
                    enterButton,
                    fingerprintButton,
                    note,
                    spacing = 14,
                )
            if (m.vault.isNew) d.addView(v.button(T.r("Annulla")) { m.dropVault() }, v.wide())
            d.addView(
                languageButton,
                LinearLayout.LayoutParams(-2, -2).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = v.dp(14)
                },
            )
            d.addView(
                v.figure(Logo(v.dp(64), m.vaultHue), 64),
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
                    clipToPadding = false
                    addView(
                        d,
                        FrameLayout.LayoutParams(
                                // Whichever way the phone is turned afterwards.
                                resources.displayMetrics.run {
                                    minOf(v.dp(360), widthPixels - v.dp(48), heightPixels - v.dp(48))
                                },
                                -2,
                                Gravity.CENTER,
                            )
                            // With large letters the folder comes after the rest, not on top of it.
                            .apply { if (folderButton.visibility == View.VISIBLE) bottomMargin = v.dp(36) },
                    )
                    addView(
                        folderButton,
                        FrameLayout.LayoutParams(v.dp(44), v.dp(44), Gravity.BOTTOM or Gravity.END).apply {
                            setMargins(0, 0, -v.dp(12), -v.dp(12))
                        },
                    )
                }
            )
        }

    /** With several vaults, which one it is. */
    private fun heading(): View {
        val x = m.vault
        val t =
            v.label(
                when {
                    !several && create -> T.r("I tuoi server, anche qui")
                    !several -> T.r("Plancia è bloccata")
                    create -> T.r("Nuovo archivio: {0}", x.name)
                    else -> T.r("{0} è bloccato", x.name)
                },
                25,
                strong = true,
            )
        t.gravity = Gravity.CENTER
        return v.column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            // Touching the name leads to the others, as above the list of the servers.
            addView(
                if (several && !x.isNew) v.vaultName(x, t) { if (!doing) m.chooseVault() } else t,
                LinearLayout.LayoutParams(-2, -2),
            )
        }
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
            doing = false
            if (pw.text.isNotEmpty())
                attempt(a::adopt) {
                    picked = false
                    showError(it)
                }
            else refreshButtons()
        }
        if (picked && m.vault.uri.isNotEmpty()) adopt()
        else
            m.chooseFile(::begin, ::showError) {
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
        if (!m.hasWindowFocus()) return
        if (f == "acceso" && a.mayOffer) {
            a.mayOffer = false
            useFingerprint()
        } else if (m.arrived && f != "acceso") m.keyboard(true, pw)
        m.arrived = false
    }

    init {
        refreshButtons()
    }
}
