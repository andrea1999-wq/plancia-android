package it.plancia.app

import android.graphics.Typeface
import android.view.*
import android.widget.*

/** What is set on this phone. The rest comes from the PC with the vault. */
class SettingsPage(m: MainActivity) : Page(m) {
    private val a = m.archive
    private val body = v.column(spacing = 14)
    private val scroller = v.form(body)
    private val title = v.label("", 20, strong = true)
    override val view: View =
        v.column(
                v.header(v.iconButton("chevron", T.r("Elenco server")) { m.close(this) }.apply { scaleX = -1f }, title)
            )
            .apply {
                setBackgroundColor(Colors.BACKGROUND)
                addView(scroller, v.fillRest(false))
            }

    private fun settingRow(vararg x: View) = v.row(*x, spacing = 12).apply { minimumHeight = v.dp(44) }

    override fun refresh() {
        title.text = T.r("Impostazioni")
        body.removeAllViews()
        fun up(x: View) = body.addView(x, v.wide())
        fun head(s: String, first: Boolean = false) {
            if (!first) up(v.divider())
            up(v.title(s))
        }
        head(T.r("Sicurezza"), true)
        val f = a.fingerprint
        val missing = if (f == "no") m.fingerprints.missing() else ""
        val says =
            when {
                f != "no" ->
                    T.r(
                        "Sul telefono resta la chiave dell'archivio, protetta dal chip di sicurezza. La password serve ancora ogni 30 giorni."
                    )
                missing == "nessuna" ->
                    T.r(
                        "Su questo telefono non c'è ancora un'impronta registrata. Il viso non basta: Android non lo considera abbastanza sicuro."
                    )
                missing == "manca" -> T.r("Questo telefono non ha un lettore di impronte adatto.")
                missing == "vecchio" -> T.r("Serve Android 11 o più recente.")
                else ->
                    T.r(
                        "Android dice che il lettore di impronte adesso non è disponibile. Riavvia il telefono e riprova."
                    )
            }
        up(v.checkbox(T.r("Sblocca con l'impronta"), says, f == "acceso", f != "no") { fingerprint(it) })
        if (missing == "nessuna") up(v.button(T.r("Registra un'impronta")) { m.fingerprints.add() })
        val minutes = listOf(2, 5, 15, 30, 60)
        up(
            choice(
                T.r("Blocco automatico"),
                minutes.map { T.r("Dopo {0} minuti", it) },
                minutes.indexOf(m.prefs.lockPage),
                T.r("Dopo {0} minuti", m.prefs.lockPage),
                T.r("Conta da quando esci da Plancia. Le sessioni aperte restano collegate."),
            ) {
                m.prefs.lockPage = minutes[it]
                refresh()
            }
        )
        up(
            v.checkbox(
                T.r("Permetti le schermate"),
                T.r("Se è spento, server e password non finiscono in schermate, registrazioni e app recenti."),
                m.prefs.screenshots,
            ) {
                m.prefs.screenshots = it
                m.guardScreen()
            }
        )
        up(
            settingRow(
                v.column(
                        v.label(T.r("CA dei server"), 16),
                        v.label(
                            a.allOf("hostca").joinToString { it.name }.ifEmpty { T.r(HostCaPage.NONE) },
                            13,
                            Colors.MUTED,
                        ),
                    )
                    .apply { layoutParams = v.fillRest() },
                v.button(T.r("Gestisci")) { m.go(HostCaPage(m)) },
            )
        )
        head(T.r("Sincronizzazione"))
        val s = a.sync
        val good = s == Archive.Sync.OK || s == Archive.Sync.WORKING
        up(
            settingRow(
                v.figure(v.icon(if (good) "cloud" else "cloudOff"), 20),
                v.column(
                        v.label(
                            if (s == Archive.Sync.OK) T.r("Archivio sincronizzato")
                            else if (good) T.r("Sincronizzo…") else a.message,
                            16,
                        )
                    )
                    .apply {
                        layoutParams = v.fillRest()
                        if (m.vault.fileName.isNotEmpty())
                            addView(v.label(m.vault.fileName, 13, Colors.MUTED, rows = 1))
                    },
            )
        )
        up(
            v.row(
                v.button(T.r("Scegli di nuovo il file")) { m.chooseFile { m.syncNow(true) } }
                    .apply { layoutParams = v.fillRest() },
                v.button(T.r("Sincronizza")) { m.syncNow(true) },
                spacing = 10,
            )
        )
        if (m.vaults.several) {
            head(T.r("Archivi"))
            for (x in m.vaults.all) up(vaultRow(x))
            up(v.label(T.r("Per cambiare archivio blocca Plancia e tocca la cartella in basso."), 13, Colors.MUTED))
        }
        head(T.r("Aspetto"))
        val languages = m.languages
        val l = languages.indexOfFirst { it.first == m.prefs.language }
        up(
            choice(T.r("Lingua"), languages.map { it.second }, l, languages[maxOf(l, 0)].second, null) {
                m.changeLanguage(languages[it].first)
                refresh()
            }
        )
        val n = m.prefs.fontSize
        up(
            settingRow(
                v.column(
                        v.label(T.r("Testo del terminale"), 16),
                        v.label("root@server:~#", n).apply { typeface = Typeface.MONOSPACE },
                    )
                    .apply { layoutParams = v.fillRest() },
                v.button("A−") { setFontSize(n - 1) }
                    .apply {
                        contentDescription = T.r("Testo più piccolo")
                        v.setEnabled(this, n > 8)
                    },
                v.button("A+") { setFontSize(n + 1) }
                    .apply {
                        contentDescription = T.r("Testo più grande")
                        v.setEnabled(this, n < 24)
                    },
            )
        )
        head(T.r("Avanzate"))
        up(
            v.checkbox(
                T.r("Metodi post-quantistici sperimentali"),
                T.r(
                    "Plancia usa già da sola quelli consolidati, se il server li conosce. Qui si aggiungono i più nuovi: ML-KEM per i desktop remoti e altre combinazioni per SSH. Spegnilo se un server non si collega più."
                ),
                m.prefs.pqc,
            ) {
                m.prefs.pqc = it
            }
        )
        head(T.r("Informazioni"))
        up(
            settingRow(
                v.label(T.r("Versione"), 16).apply { layoutParams = v.fillRest() },
                v.label(m.version, 16, strong = true),
            )
        )
        if (Canale.BASE.isNotEmpty()) up(v.button(T.r("Cerca aggiornamenti")) { Updates.search(m, false) })
        up(
            v.button(T.r("Informazioni e licenze")) {
                m.work({ m.assets.open("licenze.txt").use { String(it.readBytes()) } }) {
                    m.go(
                        LicensesPage(
                            m,
                            it.replace(
                                "@@",
                                T.r(
                                    "Si usa e si modifica gratis, ma non per scopi commerciali (PolyForm Noncommercial 1.0.0). È fornita così com'è, senza garanzia."
                                ),
                            ),
                        )
                    )
                }
            }
        )
    }

    private fun vaultRow(x: Vault) =
        settingRow(
            v.dot(Colors.named(x.color) ?: 0),
            v.column(
                    v.label(x.name, 16, rows = 1),
                    v.label(
                        if (x.id == m.vault.id) T.r("Aperto adesso") else T.r("Chiuso"),
                        13,
                        Colors.MUTED,
                        rows = 1,
                    ),
                )
                .apply { layoutParams = v.fillRest() },
            v.iconButton("edit", T.r("Modifica {0}", x.name), side = 17) { m.editVault(x) { refresh() } },
        )

    private fun setFontSize(n: Int) {
        m.prefs.fontSize = n
        refresh()
    }

    /**
     * To turn on unlocking with the fingerprint the password is typed again: this way only someone who knows it can,
     * not whoever finds the phone open.
     */
    private fun fingerprint(on: Boolean) {
        if (!on) return m.onArchive({ a.disableFingerprint() }) { m.tell(T.r("Sblocco con l'impronta spento")) }
        refresh()
        m.sheet { close ->
            val pw = v.field(kind = Widgets.InputKind.PASSWORD, fill = Colors.BACKGROUND)
            fun go() {
                if (pw.text.isEmpty()) return
                val p = v.take(pw)
                close()
                m.onArchive(
                    {
                        try {
                            a.enableFingerprint(p)
                        } finally {
                            p.fill(0)
                        }
                    },
                    {
                        m.tell(it.message ?: "")
                        refresh()
                    },
                ) {
                    if (a.fingerprint == "acceso") m.tell(T.r("Fatto: da adesso Plancia si sblocca con l'impronta"))
                    refresh()
                }
            }
            v.onImeAction(pw, ::go)
            v.column(
                v.label(T.r("Sblocca con l'impronta"), 19, strong = true),
                v.labelled(T.r("Password principale"), pw),
                v.row(
                        v.button(T.r("Annulla")) { close() },
                        v.button(T.r("Continua"), Widgets.Kind.FILLED, perform = ::go),
                        spacing = 10,
                    )
                    .apply { gravity = Gravity.END },
                spacing = 16,
            )
        }
    }
}

class LicensesPage(m: MainActivity, content: String) : Page(m) {
    // The text is long: in pieces, so it opens at once.
    private val pieces = content.split("\n\n")
    override val view: View =
        v.column(
                v.header(
                    v.iconButton("chevron", T.r("Indietro")) { m.close(this) }.apply { scaleX = -1f },
                    v.label(T.r("Informazioni"), 20, strong = true),
                )
            )
            .apply {
                setBackgroundColor(Colors.BACKGROUND)
                addView(
                    ListView(m).apply {
                        divider = null
                        setPadding(v.dp(16), 0, v.dp(16), v.dp(32))
                        clipToPadding = false
                        setSelector(android.R.color.transparent)
                        adapter =
                            object : BaseAdapter() {
                                override fun getCount() = pieces.size

                                override fun getItem(i: Int) = pieces[i]

                                override fun getItemId(i: Int) = i.toLong()

                                override fun getView(i: Int, x: View?, g: ViewGroup?) =
                                    (x as? TextView
                                            ?: v.label("", 14, Colors.MUTED).apply { setPadding(0, 0, 0, v.dp(12)) })
                                        .apply { text = pieces[i] }
                            }
                    },
                    v.fillRest(false),
                )
            }
}

/** New versions. Only what is signed with Plancia's key counts. */
object Updates {
    private fun day(d: String) =
        try {
            java.time.LocalDate.parse(d)
                .format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
        } catch (e: java.time.DateTimeException) {
            null
        }

    /** `quiet`: by itself, every 6 hours at most; the same version isn't offered twice and errors aren't shown. */
    fun search(m: MainActivity, quiet: Boolean) {
        if (quiet && System.currentTimeMillis() - m.prefs.checkedAt < 6 * 3_600_000L) return
        if (!quiet) m.tell(T.r("Cerco…"))
        m.work({ Update.look() }, { if (!quiet) m.tell(it.message ?: "") }) { u ->
            m.prefs.checkedAt = System.currentTimeMillis()
            if (!u.newer(m.version)) {
                if (!quiet)
                    m.tell(
                        day(u.day)?.let { T.r("Hai l'ultima versione, uscita il {0}.", it) }
                            ?: T.r("Hai l'ultima versione.")
                    )
                return@work
            }
            if (quiet && m.prefs.proposed == u.version) return@work
            m.prefs.proposed = u.version
            m.confirm(T.r("È pronta la {0}.", u.version), u.notes, T.r("Aggiorna")) {
                m.tell(T.r("Scarico la {0}…", u.version))
                m.work({ u.install(m) }) {}
            }
        }
    }
}
