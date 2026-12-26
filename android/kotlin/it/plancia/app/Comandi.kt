package it.plancia.app

import android.graphics.Typeface
import android.view.*
import org.json.JSONObject

/** I comandi salvati sul PC, con i campi {{da riempire}} e la prudenza per quelli rischiosi. */
class Comandi(private val m: MainActivity, private val t: Scheda) {
    private val v = m.v; private val campo = Regex("\\{\\{\\s*([^{}\\n]{1,40}?)\\s*\\}\\}")
    private fun manda(cmd: String, esegui: Boolean) { if (t.stato == Collegamento.APERTA) if (esegui) t.scrivi(cmd.replace("\n", "\r") + "\r") else t.incolla(cmd) }
    fun apri() { m.foglio { chiudi ->
        val tutti = m.archivio.tutte("snippet").sortedWith(compareBy(Ordine) { it.nome }); val d = v.colonna(v.testo(T.r("Comandi salvati"), 19, forte = true).apply { setPadding(0, 0, 0, v.dp(8)) })
        for (c in tutti) d.addView(v.colonna(v.testo(c.nome, 16, forte = true, righe = 1), v.testo(c.s("command").lineSequence().first(), 13, Colori.TENUE, righe = 1)).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = v.dp(60); background = v.tocco(null, 11); setOnClickListener { chiudi(); uno(c) } }, v.larga())
        if (tutti.isEmpty()) d.addView(v.testo(T.r("I comandi si salvano sul PC e arrivano qui da soli."), 16, Colori.TENUE).apply { gravity = Gravity.CENTER; setPadding(0, v.dp(32), 0, v.dp(32)) }, v.larga())
        d.addView(v.fila(v.bottone(T.r("Chiudi")) { chiudi() }).apply { gravity = Gravity.END }, v.larga()); d
    } }
    private fun uno(c: JSONObject) { m.foglio { chiudi ->
        val testo = c.s("command"); val nomi = campo.findAll(testo).map { it.groupValues[1] }.distinct().toList(); val valori = HashMap<String, String>(); var copia = false
        val d = v.colonna(v.testo(c.nome, 19, forte = true), spazio = 16); val vista = v.testo("", 14).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }; val sotto = v.colonna(spazio = 10); var rischio = ""
        fun cmd() = campo.replace(testo) { valori[it.groupValues[1]] ?: "" }
        fun manda(esegui: Boolean) { val x = cmd(); chiudi(); manda(x, esegui) }
        val scrivi = v.bottone(T.r("Solo scrivi")) { manda(false) }; val esegui = v.fila()
        fun stato() {
            val x = cmd(); vista.text = x; val pieno = nomi.all { !valori[it].isNullOrBlank() }; val r = Motore.rischio(x); val male = r == "pericoloso"
            if (r != rischio) {
                rischio = r; sotto.removeAllViews(); esegui.removeAllViews(); esegui.addView(v.bottone(T.r("Esegui"), if (male) Vista.Tipo.ROSSO else Vista.Tipo.PIENO) { manda(true) })
                if (male) sotto.addView(v.spunta(T.r("Comando rischioso: ho un backup o uno snapshot"), null, copia) { copia = it; stato() }, v.larga()); if (r != "lettura" && !copia) sotto.addView(PrimaFoto(m, t) { copia = true; rischio = ""; stato() }, v.larga())
            }
            v.acceso(scrivi, pieno); v.acceso(esegui.getChildAt(0), pieno && (!male || copia))
        }
        for (n in nomi) d.addView(v.etichetta(n, v.campo(fondo = Colori.FONDO) { valori[n] = it; stato() }), v.larga()); d.addView(vista, v.larga()); d.addView(sotto, v.larga())
        d.addView(v.fila(v.bottone(T.r("Indietro")) { chiudi(); apri() }, scrivi, esegui, spazio = 10).apply { gravity = Gravity.END }, v.larga()); stato(); d
    } }
}
