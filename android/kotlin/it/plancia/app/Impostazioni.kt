package it.plancia.app

import android.graphics.Typeface
import android.view.*
import android.widget.*

/** Quello che si regola su questo telefono. Il resto arriva dal PC con l'archivio. */
class Impostazioni(m: MainActivity) : Pagina(m) {
    private val a = m.archivio; private val corpo = v.colonna(spazio = 14); private val scorre = v.modulo(corpo); private val titolo = v.testo("", 20, forte = true)
    override val vista: View = v.colonna(v.testata(v.tasto("chevron", T.r("Elenco server")) { m.chiudi(this) }.apply { scaleX = -1f }, titolo)).apply { setBackgroundColor(Colori.FONDO); addView(scorre, v.resto(false)) }
    private fun riga(vararg x: View) = v.fila(*x, spazio = 12).apply { minimumHeight = v.dp(44) }

    override fun aggiorna() {
        titolo.text = T.r("Impostazioni"); corpo.removeAllViews(); fun su(x: View) = corpo.addView(x, v.larga())
        fun capo(s: String, primo: Boolean = false) { if (!primo) su(v.linea()); su(v.titolo(s)) }
        capo(T.r("Sicurezza"), true); val f = a.impronta; val manca = if (f == "no") m.dita.manca() else ""
        val dice = when { f != "no" -> T.r("Sul telefono resta la chiave dell'archivio, protetta dal chip di sicurezza. La password serve ancora ogni 30 giorni."); manca == "nessuna" -> T.r("Su questo telefono non c'è ancora un'impronta registrata. Il viso non basta: Android non lo considera abbastanza sicuro."); manca == "manca" -> T.r("Questo telefono non ha un lettore di impronte adatto."); manca == "vecchio" -> T.r("Serve Android 11 o più recente."); else -> T.r("Android dice che il lettore di impronte adesso non è disponibile. Riavvia il telefono e riprova.") }
        su(v.spunta(T.r("Sblocca con l'impronta"), dice, f == "acceso", f != "no") { impronta(it) }); if (manca == "nessuna") su(v.bottone(T.r("Registra un'impronta")) { m.dita.aggiungi() })
        val minuti = listOf(2, 5, 15, 30, 60); su(scelta(T.r("Blocco automatico"), minuti.map { T.r("Dopo {0} minuti", it) }, minuti.indexOf(m.pref.blocco), T.r("Dopo {0} minuti", m.pref.blocco), T.r("Conta da quando esci da Plancia. Le sessioni aperte restano collegate.")) { m.pref.blocco = minuti[it]; aggiorna() })
        su(v.spunta(T.r("Permetti le schermate"), T.r("Se è spento, server e password non finiscono in schermate, registrazioni e app recenti."), m.pref.schermate) { m.pref.schermate = it; m.scherma() })
        capo(T.r("Sincronizzazione")); val s = a.sync; val bene = s == Archivio.Sync.OK || s == Archivio.Sync.LAVORO
        su(riga(v.figura(v.icona(if (bene) "cloud" else "cloudOff"), 20), v.colonna(v.testo(if (s == Archivio.Sync.OK) T.r("Archivio sincronizzato") else if (bene) T.r("Sincronizzo…") else a.messaggio, 16)).apply { layoutParams = v.resto(); if (m.pref.nomeFile.isNotEmpty()) addView(v.testo(m.pref.nomeFile, 13, Colori.TENUE, righe = 1)) }))
        su(v.fila(v.bottone(T.r("Scegli di nuovo il file")) { m.scegliFile { m.sincronizza(true) } }.apply { layoutParams = v.resto() }, v.bottone(T.r("Sincronizza")) { m.sincronizza(true) }, spazio = 10))
        capo(T.r("Aspetto")); val lingue = listOf("auto" to T.r("Come il telefono"), "it" to "Italiano", "en" to "English", "de" to "Deutsch"); val l = lingue.indexOfFirst { it.first == m.pref.lingua }
        su(scelta(T.r("Lingua"), lingue.map { it.second }, l, lingue[maxOf(l, 0)].second, null) { m.pref.lingua = lingue[it].first; m.parla(); m.lingua(); aggiorna() })
        val n = m.pref.corpo; su(riga(v.colonna(v.testo(T.r("Testo del terminale"), 16), v.testo("root@server:~#", n).apply { typeface = Typeface.MONOSPACE }).apply { layoutParams = v.resto() }, v.bottone("A−") { corpoA(n - 1) }.apply { contentDescription = T.r("Testo più piccolo"); v.acceso(this, n > 8) }, v.bottone("A+") { corpoA(n + 1) }.apply { contentDescription = T.r("Testo più grande"); v.acceso(this, n < 24) }))
        capo(T.r("Informazioni")); su(riga(v.testo(T.r("Versione"), 16).apply { layoutParams = v.resto() }, v.testo(m.versione, 16, forte = true))); if (Canale.BASE.isNotEmpty()) su(v.bottone(T.r("Cerca aggiornamenti")) { Novita.cerca(m, false) })
        su(v.bottone(T.r("Informazioni e licenze")) { m.lavora({ m.assets.open("licenze.txt").use { String(it.readBytes()) } }) { m.vai(Licenze(m, it.replace("@@", T.r("Si usa e si modifica gratis, ma non per scopi commerciali (PolyForm Noncommercial 1.0.0). È fornita così com'è, senza garanzia.")))) } })
    }
    private fun scelta(nome: String, voci: List<String>, i: Int, ora: String, nota: String?, fai: (Int) -> Unit) = v.etichetta(nome, v.testo(ora, 16).apply { minHeight = v.dp(48); gravity = Gravity.CENTER_VERTICAL; setPadding(v.dp(14), 0, v.dp(14), 0); background = v.tocco(v.tondo(Colori.CARTA, 13, Colori.LINEA), 13); setCompoundDrawablesWithIntrinsicBounds(null, null, v.icona("apre", 16), null); setOnClickListener { m.scegli(nome, voci, i, fai) } }, nota)
    private fun corpoA(n: Int) { m.pref.corpo = n; aggiorna() }
    /** Per accendere lo sblocco con l'impronta si scrive di nuovo la password: così lo può fare solo chi la conosce, non chi trova il telefono aperto. */
    private fun impronta(si: Boolean) {
        if (!si) return m.archivia({ a.spegniImpronta() }) { m.avvisa(T.r("Sblocco con l'impronta spento")) }
        aggiorna(); m.foglio { chiudi ->
            val pw = v.campo(tipo = Vista.Scrive.PASSWORD, fondo = Colori.FONDO)
            fun vai() { if (pw.text.isEmpty()) return; val p = v.prendi(pw); chiudi(); m.archivia({ try { a.accendiImpronta(p) } finally { p.fill(0) } }, { m.avvisa(it.message ?: ""); aggiorna() }) { if (a.impronta == "acceso") m.avvisa(T.r("Fatto: da adesso Plancia si sblocca con l'impronta")); aggiorna() } }
            v.alla(pw, ::vai); v.colonna(v.testo(T.r("Sblocca con l'impronta"), 19, forte = true), v.etichetta(T.r("Password principale"), pw), v.fila(v.bottone(T.r("Annulla")) { chiudi() }, v.bottone(T.r("Continua"), Vista.Tipo.PIENO, fai = ::vai), spazio = 10).apply { gravity = Gravity.END }, spazio = 16)
        }
    }
}

class Licenze(m: MainActivity, testo: String) : Pagina(m) {
    // Il testo è lungo: a pezzi, così si apre subito.
    private val pezzi = testo.split("\n\n")
    override val vista: View = v.colonna(v.testata(v.tasto("chevron", T.r("Indietro")) { m.chiudi(this) }.apply { scaleX = -1f }, v.testo(T.r("Informazioni"), 20, forte = true))).apply {
        setBackgroundColor(Colori.FONDO); addView(ListView(m).apply { divider = null; setPadding(v.dp(16), 0, v.dp(16), v.dp(32)); clipToPadding = false; setSelector(android.R.color.transparent); adapter = object : BaseAdapter() { override fun getCount() = pezzi.size; override fun getItem(i: Int) = pezzi[i]; override fun getItemId(i: Int) = i.toLong(); override fun getView(i: Int, x: View?, g: ViewGroup?) = (x as? TextView ?: v.testo("", 14, Colori.TENUE).apply { setPadding(0, 0, 0, v.dp(12)) }).apply { text = pezzi[i] } } }, v.resto(false))
    }
}

/** Versioni nuove. Vale solo ciò che è firmato con la chiave di Plancia. */
object Novita {
    private fun giorno(d: String) = try { java.time.LocalDate.parse(d).format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)) } catch (e: java.time.DateTimeException) { null }
    /** `zitto`: da sola, al massimo ogni 6 ore; la stessa versione non si propone due volte e gli errori non si mostrano. */
    fun cerca(m: MainActivity, zitto: Boolean) {
        if (zitto && System.currentTimeMillis() - m.pref.cercato < 6 * 3_600_000L) return; if (!zitto) m.avvisa(T.r("Cerco…"))
        m.lavora({ Update.look() }, { if (!zitto) m.avvisa(it.message ?: "") }) { u ->
            m.pref.cercato = System.currentTimeMillis(); if (!u.newer(m.versione)) { if (!zitto) m.avvisa(giorno(u.day)?.let { T.r("Hai l'ultima versione, uscita il {0}.", it) } ?: T.r("Hai l'ultima versione.")); return@lavora }; if (zitto && m.pref.proposta == u.version) return@lavora
            m.pref.proposta = u.version; m.conferma(T.r("È pronta la {0}.", u.version), u.notes, T.r("Aggiorna")) { m.avvisa(T.r("Scarico la {0}…", u.version)); m.lavora({ u.install(m) }) {} }
        }
    }
}
