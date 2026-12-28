package it.plancia.app

import android.view.*
import android.widget.*
import java.text.Collator
import org.json.JSONObject

/** Ordine come lo legge una persona: "server 2" prima di "server 10", accenti al loro posto. */
object Ordine : Comparator<String> {
    private val c = Collator.getInstance(); private val pezzi = Regex("\\d+|\\D+")
    override fun compare(a: String, b: String): Int {
        val x = pezzi.findAll(a).map { it.value }.toList(); val y = pezzi.findAll(b).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) { val r = if (x[i][0].isDigit() && y[i][0].isDigit()) x[i].toBigInteger().compareTo(y[i].toBigInteger()) else c.compare(x[i], y[i]); if (r != 0) return r }; return x.size - y.size
    }
}

/** L'elenco dei server: cose aperte, gruppi, ricerca. */
class Elenco(m: MainActivity) : Pagina(m) {
    private val a = m.archivio; private var cerca = ""; private var righe: List<Any> = emptyList()
    private val nuvola = v.tasto("cloud", T.r("Sincronizza")) { m.sincronizza(true) }
    private val avviso = FrameLayout(m); private var mostrato = ""
    private val cerco = v.campo(suggerimento = T.r("Cerca un server"), fondo = Colori.CARTA) { cerca = it; riempi() }.apply { background = v.tondo(Colori.CARTA, 14); setOnFocusChangeListener(null); setCompoundDrawablesWithIntrinsicBounds(v.icona("search", 18), null, null, null); compoundDrawablePadding = v.dp(10) }
    private class Titolo(val nome: String, val colore: Int?)
    private val dati = object : BaseAdapter() {
        override fun getCount() = righe.size; override fun getItem(i: Int) = righe[i]; override fun getItemId(i: Int) = i.toLong(); override fun isEnabled(i: Int) = false; override fun areAllItemsEnabled() = false
        override fun getView(i: Int, x: View?, g: ViewGroup?): View = when (val r = righe[i]) { is Titolo -> titolo(r); is Aperta -> aperta(r); is JSONObject -> server(r, righe.getOrNull(i - 1) !is Titolo); else -> v.testo(r as String, 16, Colori.TENUE).apply { gravity = Gravity.CENTER; setPadding(v.dp(24), v.dp(48), v.dp(24), v.dp(48)) } }
    }
    private val lista = ListView(m).apply { adapter = dati; divider = null; clipToPadding = false; setPadding(v.dp(16), 0, v.dp(16), v.dp(110)); isVerticalScrollBarEnabled = false; setSelector(android.R.color.transparent) }
    override val vista: View = FrameLayout(m).apply {
        setBackgroundColor(Colori.FONDO)
        val capo = v.testata(v.figura(Segno(v.dp(28)), 28), v.testo("Plancia", 20, forte = true).apply { layoutParams = v.resto() }, nuvola, v.tasto("gear", T.r("Impostazioni")) { m.vai(Impostazioni(m)) }, v.tasto("lock", T.r("Blocca")) { a.blocca(true) })
        addView(v.colonna(capo, avviso).apply { addView(cerco, v.larga(v.dp(46)).apply { setMargins(v.dp(16), 0, v.dp(16), v.dp(8)) }); addView(lista, v.resto(false)) })
        addView(ImageView(m).apply { setImageDrawable(v.icona("plus", 26, Colori.SU_ACCENTO)); scaleType = ImageView.ScaleType.CENTER; background = v.tocco(v.tondo(Colori.ACCENTO, 19), 19); elevation = v.dp(8).toFloat(); contentDescription = T.r("Nuova sessione"); setOnClickListener { m.vai(Modifica(m, null)) } }, FrameLayout.LayoutParams(v.dp(58), v.dp(58), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, v.dp(20), v.dp(24)) })
    }

    private fun titolo(t: Titolo) = v.fila(spazio = 9).apply { setPadding(v.dp(4), v.dp(14), v.dp(4), v.dp(6)); t.colore?.let { addView(v.punto(it)) }; addView(v.titolo(t.nome)) }
    private fun nomi(nome: String, sotto: String) = v.colonna(v.testo(nome, 16, forte = true, righe = 1), v.testo(sotto, 13, Colori.TENUE, righe = 1)).apply { layoutParams = v.resto() }
    private fun aperta(x: Aperta) = v.fila(v.punto(x.stato.colore).apply { (layoutParams as LinearLayout.LayoutParams).setMargins(v.dp(5), 0, v.dp(5), 0) }, nomi(x.nome, x.sotto), spazio = 14).apply { minimumHeight = v.dp(60); setPadding(v.dp(4), 0, v.dp(4), 0); background = v.tocco(null, 11); setOnClickListener { m.mostra(x) } }
    private fun server(s: JSONObject, linea: Boolean): View {
        val k = Tipo.di(s.tipo); val tocca = v.fila(v.figura(v.icona(k.icona), 20), nomi(s.nome, (if (s.tipo == "ssh") "" else k.nome + " · ") + Tipo.meta(s)), spazio = 14).apply { minimumHeight = v.dp(60); background = v.tocco(null, 11); setOnClickListener { m.apri(s) }; layoutParams = v.resto() }
        val f = v.fila(tocca).apply { setPadding(v.dp(4), 0, 0, 0) }; if (s.s("mac").isNotEmpty()) f.addView(v.tasto("power", T.r("Accendi {0}", s.nome), lato = 17) { m.rete.accendi(s) }); f.addView(v.tasto("edit", T.r("Modifica {0}", s.nome), lato = 17) { m.vai(Modifica(m, s)) })
        return if (linea) v.colonna().apply { addView(v.linea()); addView(f, v.larga()) } else f
    }
    private fun riempi() {
        val l = ArrayList<Any>(); val q = cerca.trim().lowercase()
        if (m.aperte.isNotEmpty() && q.isEmpty()) { l.add(Titolo(T.r("Aperte"), null)); l.addAll(m.aperte) }
        val gruppi = a.tutte("session").filter { s -> q.isEmpty() || q in listOf("name", "host", "folder", "user", "url").joinToString(" ") { s.s(it) }.lowercase() }.groupBy { it.s("folder") }.toSortedMap(Ordine)
        for ((g, s) in gruppi) { l.add(Titolo(if (g.isEmpty()) T.r("Senza gruppo") else g.replace("/", " / "), Colori.gruppo(a, g))); l.addAll(s.sortedWith(compareBy(Ordine) { it.nome })) }
        if (gruppi.isEmpty()) l.add(if (q.isNotEmpty()) T.r("Nessun server trovato") else T.r("Nessun server: aggiungine uno qui o sul PC.")); righe = l; dati.notifyDataSetChanged()
    }
    override fun aggiorna() {
        val s = a.sync; val bene = s == Archivio.Sync.OK || s == Archivio.Sync.LAVORO; nuvola.setImageDrawable(v.icona(if (bene) "cloud" else "cloudOff", 20, if (s == Archivio.Sync.OK) Colori.OK else if (bene) Colori.ACCENTO else Colori.MALE))
        // Mentre si riprova l'avviso resta: ricrearlo farebbe perdere la password a metà.
        val k = if (s == Archivio.Sync.LAVORO) mostrato else if (s == Archivio.Sync.OK) "" else s.name + a.messaggio; if (k != mostrato) { mostrato = k; avviso.removeAllViews(); if (k.isNotEmpty()) avviso.addView(guaio(s), FrameLayout.LayoutParams(-1, -2).apply { setMargins(v.dp(16), 0, v.dp(16), v.dp(10)) }) }
        riempi()
    }
    private fun guaio(s: Archivio.Sync): View {
        val d = if (s == Archivio.Sync.PASSWORD) { val pw = v.campo(tipo = Vista.Scrive.PASSWORD); fun vai() { if (pw.text.isEmpty()) return; val p = v.prendi(pw); m.archivia({ try { a.ricollega(p) } finally { p.fill(0) } }) { m.avvisa(T.r("Password aggiornata")) } }; v.alla(pw, ::vai); v.colonna(v.testo(a.messaggio + " " + T.r("Scrivi quella nuova:"), 14), v.fila(pw.apply { layoutParams = v.resto() }, v.bottone(T.r("Aggiorna"), Vista.Tipo.PIENO, fai = ::vai), spazio = 10), spazio = 10) }
        else v.colonna(v.testo(T.r("File condiviso non raggiungibile: uso la copia sul telefono.") + " " + a.messaggio, 14), v.bottone(T.r("Scegli di nuovo il file")) { m.scegliFile { m.sincronizza(false) } }, spazio = 10)
        return d.apply { background = v.tondo(Colori.CARTA, 14, Colori.ATTENTO); setPadding(v.dp(14), v.dp(14), v.dp(14), v.dp(14)) }
    }
}
