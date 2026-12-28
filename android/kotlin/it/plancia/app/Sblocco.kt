package it.plancia.app

import android.view.*
import android.widget.*

/** Primo avvio e sblocco. */
class Sblocco(m: MainActivity) : Pagina(m) {
    private val a = m.archivio; private val nuovo = a.stato == Archivio.Stato.NUOVO; private var fa = false; private var scelto = false
    private val pw: EditText = v.campo(tipo = Vista.Scrive.PASSWORD, suggerimento = T.r("Password principale"), tocca = { stato() }).apply { gravity = Gravity.CENTER; contentDescription = T.r("Password principale"); v.alla(this) { vai() } }
    private val errore = v.testo("", 16, Colori.MALE).apply { gravity = Gravity.CENTER; visibility = View.GONE }
    private val entra = v.bottone("", Vista.Tipo.PIENO) { vai() }
    private val dito = v.bottone(T.r("Usa l'impronta"), icona = "finger") { tocca() }
    private val nota = v.testo("", 16, Colori.TENUE).apply { gravity = Gravity.CENTER }
    override val vista: View = ScrollView(m).apply {
        isFillViewport = true; setBackgroundColor(Colori.FONDO)
        val dice = if (nuovo) T.r("Scrivi la password principale del PC, poi scegli il tuo drive (Google Drive, OneDrive, Dropbox, kDrive…) e il file archivio.plancia.") else if (m.aperte.isNotEmpty()) T.r("Le sessioni aperte sono ancora collegate.") else T.r("Scrivi la password principale.")
        val d = v.colonna(v.testo(if (nuovo) T.r("I tuoi server, anche qui") else T.r("Plancia è bloccata"), 25, forte = true).apply { gravity = Gravity.CENTER }, v.testo(dice, 16, Colori.TENUE).apply { gravity = Gravity.CENTER }, pw, errore, entra, dito, nota, spazio = 14)
        d.addView(v.figura(Segno(v.dp(64)), 64), 0, LinearLayout.LayoutParams(v.dp(64), v.dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = v.dp(8) })
        // Le icone vicino a un testo centrato: il pulsante dell'impronta resta largo quanto gli altri.
        addView(FrameLayout(m).apply { setPadding(v.dp(24), v.dp(24), v.dp(24), v.dp(24)); addView(d, FrameLayout.LayoutParams(minOf(v.dp(360), resources.displayMetrics.widthPixels - v.dp(48)), -2, Gravity.CENTER)) })
    }
    private fun stato() { v.acceso(entra, !fa && pw.text.isNotEmpty()); v.acceso(dito, !fa); entra.text = if (fa) T.r("Un momento…") else if (nuovo) T.r("Scegli il file") else T.r("Sblocca") }
    private fun male(e: Exception) { fa = false; errore.text = e.message ?: e.javaClass.simpleName; errore.visibility = View.VISIBLE; stato() }
    private fun parte() { fa = true; errore.visibility = View.GONE; stato() }
    private fun vai() {
        if (fa || pw.text.isEmpty()) return
        // Se è sbagliata si riscrive: il campo si svuota subito, i byte appena ricavata la chiave.
        fun prova(come: (ByteArray) -> Unit, no: (Exception) -> Unit) { val p = v.prendi(pw); parte(); m.archivia({ try { come(p) } finally { p.fill(0) } }, no) { fa = false } }
        if (!nuovo) return prova(a::sblocca, ::male)
        fun adotta() { if (pw.text.isNotEmpty()) prova(a::adotta) { scelto = false; male(it) } }
        if (scelto && m.pref.uri.isNotEmpty()) adotta() else m.scegliFile { scelto = true; adotta() }
    }
    private fun tocca() { if (fa) return; parte(); m.archivia({ a.sbloccaImpronta() }, ::male) { fa = false; stato() } }
    override fun aggiorna() {
        val f = a.impronta; dito.visibility = if (f == "acceso") View.VISIBLE else View.GONE; nota.visibility = if (f == "scaduto" || f == "vecchio") View.VISIBLE else View.GONE
        nota.text = if (f == "scaduto") T.r("Questa volta serve la password: te la chiedo ogni 30 giorni, così non la dimentichi") else T.r("La password principale è cambiata: scrivi quella nuova, poi torna l'impronta."); stato()
        if (f == "acceso" && a.proponi && m.hasWindowFocus()) { a.proponi = false; tocca() }
    }
    init { stato() }
}
