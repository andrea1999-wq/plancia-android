package it.plancia.app

import android.graphics.Typeface
import android.os.*
import android.view.*
import android.widget.*
import java.io.Closeable
import kotlin.math.max

/** Stato di un server e i suoi pannelli. In secondo piano non legge niente: consumerebbe batteria e rete per uno schermo spento. */
class StatoPagina(m: MainActivity, override val di: Scheda) : Pagina(m), DiAperta {
    private val r = Riquadri(v); private val corpo = v.colonna(spazio = 12).apply { setPadding(v.dp(16), v.dp(10), v.dp(16), v.dp(40)) }; private val scorre = ScrollView(m).apply { addView(corpo) }
    private val schede = FrameLayout(m).apply { setPadding(v.dp(16), 0, v.dp(16), v.dp(4)) }; private var scelto = "stato"; private var mostrati = ""
    private var letture: List<Closeable> = emptyList(); private var ora: Statistica? = null; private var dett: Dettaglio? = null; private var niente = false; private val storia = ArrayDeque<Punto>(); private var ram = false; private var fermo = false; private var viva = false
    private var pannello: Pannello? = null
    override val vista: View = v.colonna(v.fila(v.tasto("chevron", T.r("Indietro")) { m.chiudi(this) }.apply { scaleX = -1f }, v.colonna(v.testo(di.s.nome, 17, forte = true, righe = 1), v.testo(di.s.host, 13, Colori.TENUE, righe = 1)).apply { layoutParams = v.resto() }, v.tasto("terminal", T.r("Vai al terminale")) { m.chiudi(this) }, spazio = 10).apply { minimumHeight = v.dp(60); setPadding(v.dp(4), v.dp(8), v.dp(8), v.dp(8)) }, schede).apply { setBackgroundColor(Colori.FONDO); addView(scorre, v.resto(false)) }

    /** In primo piano e collegato: allora si legge. */
    fun davanti(si: Boolean) { if (si == viva) return; viva = si; smetti(); if (si) comincia() }
    override fun entra() = davanti(true)
    override fun esce() = davanti(false)
    private fun smetti() { letture.forEach { it.close() }; letture = emptyList(); pannello?.close(); pannello = null }
    private fun comincia() {
        if (di.stato != Collegamento.APERTA) return; di.pannelli.let { if (it == null) m.lavora({ Pannelli.trovati(di.ssh!!.exec(Pannelli.CERCA, 30)) }, {}) { l -> di.pannelli = l; tasti() } }; tasti()
        if (scelto != "stato") { corpo.removeAllViews(); pannello = Pannello.di(scelto, m, di, corpo); return }
        storia.clear(); ora = null; niente = false; disegna()
        letture = listOf(Segue(m, di, false) { x -> if (x == null) { ora = null; niente = true } else { val s = x as Statistica; ora = s; niente = false; if (storia.size >= Lettore.TENUTE) storia.removeFirst(); storia.addLast(Punto(s)) }; disegna() }, Segue(m, di, true) { if (it != null) { dett = it as Dettaglio; disegna() } })
    }
    private fun tasti() {
        val l = listOf("stato") + (di.pannelli ?: emptyList()); val k = "$l $scelto"; if (k == mostrati && schede.childCount > 0) return; mostrati = k; schede.removeAllViews(); if (l.size < 2 || di.stato != Collegamento.APERTA) return
        schede.addView(r.gruppo(l.map { when (it) { "stato" -> T.r("Stato"); "pve" -> "Proxmox"; "docker" -> T.r("Container"); else -> T.r("Dischi") } }, l.indexOf(scelto)) { scelto = l[it]; smetti(); scorre.scrollTo(0, 0); comincia() })
    }
    private var prima: Collegamento? = null
    override fun aggiorna() {
        if (di.stato == prima) return; prima = di.stato; smetti(); if (di.stato == Collegamento.APERTA) { if (viva) comincia(); return }
        schede.removeAllViews(); corpo.removeAllViews(); corpo.addView(r.vuoto(if (di.stato == Collegamento.APRE) T.r("Collegamento…") else di.perche.ifEmpty { T.r("Disconnesso") }), v.larga()); corpo.addView(v.bottone(T.r("Vai al terminale")) { m.chiudi(this) }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    private fun disegna() {
        // Mentre si tocca un grafico non si ridisegna: il valore sotto il dito scapperebbe.
        if (scelto != "stato" || fermo) return; corpo.removeAllViews(); fun su(x: View) = corpo.addView(x, v.larga())
        val s = ora ?: return su(r.vuoto(if (niente) T.r("Questo server non fornisce dati") else T.r("Leggo lo stato del server…")))
        val d = dett; val h = storia.toList()
        su(v.colonna(v.testo(s.host.ifEmpty { di.s.nome }, 19, forte = true), v.testo(listOf(s.os, s.kernel, T.r("acceso da {0}", Numeri.da(s.su))).filter { it.isNotEmpty() }.joinToString(" · "), 13.5, Colori.TENUE), spazio = 4).apply {
            if (d?.riavvio == true) addView(r.nota(T.r("Riavvio richiesto dagli aggiornamenti"), Livello.ATTENTO), v.larga()); if (!d?.rotti.isNullOrEmpty()) addView(r.nota(T.r("Servizi fermi per errore: {0}", d!!.rotti.take(3).joinToString(", ") + if (d.rotti.size > 3) "…" else ""), Livello.ATTENTO), v.larga())
        })
        fun grafico(nome: String, valore: String, sotto: String, l: Livello, dati: List<Double>?, max: Double?, dice: (Double) -> String): View {
            val t = v.testo(valore, 21, forte = true); val n = v.testo(sotto.ifEmpty { " " }, 12.5, Colori.TENUE, righe = 1)
            val g = dati?.let { Andamento(v, it, max, dice, nome, { i -> fermo = i != null; if (i == null) { t.text = valore; n.text = sotto.ifEmpty { " " } } else { t.text = dice(it[i]); val s2 = (it.size - 1 - i) * Lettore.PASSO; n.text = if (s2 == 0) T.r("adesso") else T.r("{0} fa", if (s2 < 60) "$s2 s" else "${s2 / 60} min" + if (s2 % 60 > 0) " ${s2 % 60} s" else "") } }, null) }
            return r.carta(r.capo(nome, l), t, n).apply { if (g != null) addView(g, v.larga().apply { topMargin = v.dp(8) }) }
        }
        val caldi = calori(s); val caldo = caldi.find { it.c == s.gradi }; val g = Griglia(v, 158, 10); val pm = s.mem.parte
        g.addView(grafico(T.r("Processore"), Numeri.pct(s.cpu), s.modello, Numeri.cpu(s.cpu), h.map { it.cpu }, 100.0, Numeri::pct)); g.addView(grafico(T.r("Memoria"), Numeri.pct(pm), T.r("{0} di {1}", Numeri.byte(s.mem.usato), Numeri.byte(s.mem.totale)) + if (s.swap.totale > 0) " · swap ${Numeri.byte(s.swap.usato)}" else "", Numeri.mem(pm), h.map { it.mem }, 100.0, Numeri::pct))
        if (s.gradi != null) g.addView(grafico(T.r("Temperatura"), Numeri.gradi(s.gradi), caldo?.let { c -> nomeCalore(c).toList().filter { it.isNotEmpty() }.joinToString(" · ") } ?: "", Numeri.calore(s.gradi, caldo?.nome ?: ""), h.map { it.gradi }, 100.0, Numeri::gradi)) else g.addView(grafico(T.r("Temperatura"), "–", if (s.virt.isNotEmpty() && s.virt != "none") T.r("È una macchina virtuale: guarda quella del server fisico") else T.r("Il server non ha sensori leggibili"), Livello.BENE, null, null, Numeri::gradi))
        s.carico?.let { c -> fun x(i: Int) = Numeri.num(c.getOrElse(i) { 0.0 }, 2)
        g.addView(grafico(T.r("Carico"), x(0), T.r("{0} in 5 min · {1} in 15 min · {2} core", x(1), x(2), s.core.size), Livello.BENE, h.map { it.carico }, max(max(1.0, s.core.size.toDouble()), h.maxOfOrNull { it.carico } ?: 0.0)) { Numeri.num(it, 2) }) }
        g.addView(grafico(T.r("Rete in arrivo"), Numeri.ritmo(s.rete.giu), s.rete.nome, Livello.BENE, h.map { it.giu }, null, Numeri::ritmo)); g.addView(grafico(T.r("Rete in uscita"), Numeri.ritmo(s.rete.su), s.rete.nome, Livello.BENE, h.map { it.su }, null, Numeri::ritmo))
        g.addView(grafico(T.r("Lettura dai dischi"), Numeri.ritmo(s.legge), "", Livello.BENE, h.map { it.legge }, null, Numeri::ritmo)); g.addView(grafico(T.r("Scrittura sui dischi"), Numeri.ritmo(s.scrive), "", Livello.BENE, h.map { it.scrive }, null, Numeri::ritmo))
        su(g); su(v.testo(T.r("I grafici mostrano gli ultimi 6 minuti."), 13.5, Colori.TENUE))
        su(r.carta(r.capo(T.r("Dischi")), *s.dischi.map { r.riga(it.dove, it.tipo, "${Numeri.byte(it.uso.usato)} / ${Numeri.byte(it.uso.totale)}", it.uso.parte, Numeri.disco(it.uso.parte)) }.toTypedArray(), if (s.dischi.isEmpty()) v.testo(T.r("Nessun disco leggibile"), 14, Colori.TENUE) else null))
        if (caldi.isNotEmpty()) su(r.carta(r.capo(T.r("Temperature")), *caldi.take(12).map { c -> val (n, x) = nomeCalore(c); r.riga(n, x, Numeri.gradi(c.c), c.c, Numeri.calore(c.c, c.nome)) }.toTypedArray()))
        if (s.core.isNotEmpty()) su(r.carta(r.capo(T.r("Core del processore"), nota = "${s.core.size}"), Griglia(v, 52, 8).apply { s.core.forEachIndexed { i, x -> addView(FrameLayout(m).apply { setPadding(0, v.dp(4), 0, v.dp(4)); addView(Barra(v, x, Numeri.cpu(x), T.r("Core {0}", i))) }) } }))
        for (x in s.gpu) su(r.carta(r.capo(x.nome), r.riga("GPU", "", "${Numeri.pct(x.uso)} · ${Numeri.gradi(x.c)}", x.uso, Numeri.calore(x.c)), r.riga(T.r("Memoria"), "", "${Numeri.byte(x.mem.usato)} / ${Numeri.byte(x.mem.totale)}", x.mem.parte, Numeri.mem(x.mem.parte))))
        val p = if (ram) d?.grossi ?: s.grossi else d?.top ?: s.top
        su(r.carta(v.fila(r.capo(T.r("Processi"), nota = d?.let { Numeri.num(it.quanti.toDouble()) } ?: "").apply { layoutParams = v.resto() }, r.gruppo(listOf("CPU", "RAM"), if (ram) 1 else 0, false) { ram = it == 1; disegna() }), if (p.isEmpty()) v.testo(T.r("Leggo i processi…"), 14, Colori.TENUE) else r.tabella(listOf(T.r("Nome"), "PID", "CPU", "RAM"), p.map { listOf(it.nome, it.pid.toString(), Numeri.num(it.cpu, 1) + "%", Numeri.byte(it.mem)) })))
        if (s.reti.size > 1) su(r.carta(r.capo(T.r("Schede di rete")), r.tabella(listOf(T.r("Nome"), "↓", "↑"), s.reti.take(12).map { listOf(it.nome, Numeri.ritmo(it.giu), Numeri.ritmo(it.su)) })))
    }
    /** I singoli core interessano solo se manca la lettura dell'intero processore; di un NVMe conta il valore complessivo, non i sensori interni. */
    private fun calori(s: Statistica): List<Statistica.Calore> { val intero = s.calore.any { Regex("^(Package|Tctl|Tdie)").containsMatchIn(it.etichetta) }; return s.calore.filter { !(intero && Regex("^Core \\d+$").matches(it.etichetta)) && !(it.nome == "nvme" && it.etichetta.startsWith("Sensor")) }.sortedByDescending { it.c } }
    private fun nomeCalore(t: Statistica.Calore): Pair<String, String> {
        val k = when { t.nome in listOf("coretemp", "k10temp", "zenpower", "x86_pkg_temp", "cpu_thermal") -> "CPU"; t.nome == "nvme" -> "NVMe"; t.nome == "drivetemp" -> T.r("Disco"); t.nome == "acpitz" -> T.r("Scheda madre"); t.nome in listOf("amdgpu", "nouveau", "i915") -> "GPU"; t.nome.startsWith("pch") -> "Chipset"; Regex("wifi|wlan").containsMatchIn(t.nome) -> "Wi-Fi"; else -> t.nome }
        val core = Regex("^Core (\\d+)$").find(t.etichetta); val pacco = t.etichetta.startsWith("Package"); return (if (core != null) T.r("Core {0}", core.groupValues[1]) else if (pacco) "CPU" else k) to if (core != null || pacco) "" else listOf(t.modello, if (t.etichetta == "Composite") "" else t.etichetta).filter { it.isNotEmpty() }.joinToString(" · ")
    }
}

/** Un pannello: legge, rilegge ogni tanti secondi e ridisegna. Se una lettura non riesce restano i dati di prima, con l'errore accanto. */
abstract class Pannello(protected val m: MainActivity, protected val t: Scheda, private val corpo: LinearLayout) : Closeable {
    protected val v = m.v; protected val r = Riquadri(v); private val filo = Handler(Looper.getMainLooper()); private var chiuso = false; private val occupati = HashSet<String>()
    protected inner class Dati<D>(private val script: String, private val ogni: Int, private val secondi: Int = 60, private val leggi: (Ssh.Out) -> D) {
        var ora: D? = null; var errore = ""; var legge = false; private var fermo = false; private val ancora = Runnable { carica() }
        fun carica() {
            if (chiuso || fermo || legge) return; legge = true; filo.removeCallbacks(ancora); fun fine() { legge = false; if (chiuso || fermo) return; disegna(); if (ogni > 0) filo.postDelayed(ancora, ogni * 1000L) }
            m.lavora({ val o = (t.ssh ?: throw Exception(T.r("Connessione interrotta"))).exec(script, secondi); if (o.code != 0) throw Exception(Pannelli.guaio(o)); leggi(o) }, { errore = it.message ?: ""; fine() }) { ora = it; errore = ""; fine() }
        }
        fun ferma() { fermo = true; filo.removeCallbacks(ancora) }
    }
    protected fun occupato(k: String) = k in occupati
    /** Un'azione alla volta per ogni riga: finché dura i suoi pulsanti sono fermi. Chiede conferma quando serve. */
    protected fun fai(k: String, a: Azione, dopo: (Boolean) -> Unit) {
        fun parte() {
            if (!occupati.add(k)) return; disegna(); fun fine(e: String) { occupati.remove(k); m.avvisa(e.ifEmpty { T.r("Fatto") }); if (!chiuso) { dopo(e.isEmpty()); disegna() } }
            m.lavora({ Pannelli.fallito((t.ssh ?: throw Exception(T.r("Connessione interrotta"))).exec(a.script, a.secondi)) }, { fine(it.message ?: "?") }) { fine(it) }
        }
        if (a.titolo == null) parte() else m.conferma(a.titolo, (if (a.testo.isEmpty()) "" else a.testo + "\n\n") + "${t.s.nome} (${t.s.host})\n${a.cmd}", a.ok.ifEmpty { T.r("Continua") }, a.pericolo) { parte() }
    }
    protected fun dentro(cmd: String, nome: String) = m.apri(Scheda(m, t.s, cmd to nome))
    protected abstract fun vista(): List<View>
    /** Chi sta scrivendo in un campo non deve perderlo perché è arrivata una lettura. */
    protected fun disegna(forza: Boolean = false) { if (chiuso || !forza && corpo.findFocus() is EditText) return; corpo.removeAllViews(); for (x in vista()) corpo.addView(x, v.larga()) }
    override fun close() { chiuso = true; filo.removeCallbacksAndMessages(null) }

    protected fun tasto(n: String, dice: String, attivo: Boolean = true, scelto: Boolean = false, fai: () -> Unit) = v.tasto(n, dice, if (scelto) Colori.ACCENTO else Colori.TENUE, 19, fai).apply { isEnabled = attivo; if (!attivo) alpha = .35f }
    protected fun capo(titolo: String, sotto: String, d: Dati<*>, vararg x: View) = v.fila(v.testo(titolo, 19, forte = true), v.testo(sotto, 12.5, Colori.TENUE, righe = 1).apply { layoutParams = v.resto() }, *x, tasto("refresh", T.r("Aggiorna"), !d.legge) { d.carica(); disegna() }, spazio = 12)
    protected fun attesa(d: Dati<*>) = if (d.errore.isEmpty()) listOf(r.vuoto(T.r("Leggo…"))) else listOf(r.vuoto(d.errore).apply { setTextColor(Colori.MALE) }, v.bottone(T.r("Riprova")) { d.errore = ""; d.carica(); disegna() })
    protected fun guaio(d: Dati<*>) = if (d.errore.isEmpty()) null else v.testo(d.errore, 14, Colori.MALE)
    protected fun gruppo(righe: List<View>, titolo: String? = null) = v.colonna().apply { background = v.tondo(Colori.CARTA, 12, Colori.LINEA); if (titolo != null) addView(v.testo(titolo, 12.5, Colori.TENUE, true).apply { setPadding(v.dp(15), v.dp(10), v.dp(15), v.dp(6)) }); righe.forEachIndexed { i, x -> if (i > 0) addView(v.linea()); addView(x, v.larga()) } }
    protected fun riga(acceso: Boolean, nome: String, sotto: String, l: Livello, uso: String?, tasti: List<View>) = v.colonna(v.fila(v.punto(if (acceso) Colori.OK else 0x8C939CB0.toInt()), v.colonna(v.fila(v.testo(nome, 16, forte = true), spazio = 7).apply { if (l != Livello.BENE) addView(r.segno(l)) }, v.testo(sotto, 12.5, Colori.TENUE)).apply { layoutParams = v.resto() }, v.fila(*tasti.toTypedArray()), spazio = 11), spazio = 2).apply { setPadding(v.dp(14), v.dp(9), v.dp(6), v.dp(9)); if (uso != null) addView(v.testo(uso, 13.5, Colori.TENUE).apply { setPadding(v.dp(21), 0, 0, 0) }, v.larga()) }
    protected fun sottili(l: List<Pannelli.Sottile>) = l.map { r.riga(it.nome, if (it.meta > it.dati) T.r("metadati") else Numeri.byte(it.misura), Numeri.pct(max(it.dati, it.meta)), max(it.dati, it.meta), it.livello) }

    companion object { fun di(k: String, m: MainActivity, t: Scheda, c: LinearLayout): Pannello = (when (k) { "pve" -> PannelloPve(m, t, c); "docker" -> PannelloDocker(m, t, c); else -> PannelloDischi(m, t, c) }).apply { disegna(true) } }
}

class PannelloPve(m: MainActivity, t: Scheda, c: LinearLayout) : Pannello(m, t, c) {
    private val d = Dati(Pannelli.MACCHINE, 10, leggi = Pannelli::macchine).apply { carica() }; private var aperta: Int? = null; private var foto: Dati<List<Pannelli.Foto>>? = null; private var nome = ""; private var perche = ""; private var filtro = ""
    private fun apri(g: Pannelli.Macchina) { foto?.ferma(); if (aperta == g.num) { aperta = null; foto = null } else { aperta = g.num; nome = Pannelli.nomeFoto(); perche = ""; foto = Dati(Pannelli.leggiFoto(g), 0, leggi = Pannelli::foto).apply { carica() } }; disegna(true) }
    private fun dopo() { d.carica(); foto?.carica() }
    override fun vista(): List<View> {
        val x = d.ora ?: return attesa(d); val l = x.macchine; val nodi = l.map { it.nodo }.distinct().size; val q = filtro.trim().lowercase(); val viste = l.filter { q.isEmpty() || q in "${it.num} ${it.nome} ${it.segni.joinToString(" ")} ${it.nodo}".lowercase() }
        val cerca = if (l.size > 8) v.campo(filtro, suggerimento = T.r("Filtra")) { filtro = it }.apply { minHeight = v.dp(44); v.alla(this) { clearFocus(); m.tastiera(false); disegna(true) } } else null
        return listOfNotNull(capo(x.host.ifEmpty { "Proxmox" }, T.r("{0} accese su {1}", l.count { it.stato == "running" }, l.size), d), cerca, guaio(d),
            if (x.sottili.any { it.livello != Livello.BENE }) r.carta(v.testo(T.r("Lo spazio dei dischi virtuali sta finendo. Se finisce si fermano tutte le macchine, e ogni snapshot ne usa ancora."), 14), *sottili(x.sottili).toTypedArray(), bordo = 0x8CF0C674.toInt()) else null,
            if (viste.isEmpty()) r.vuoto(if (l.isEmpty()) T.r("Nessuna macchina virtuale") else T.r("Nessun risultato")) else gruppo(viste.map { una(it, x, nodi) }))
    }
    private fun una(g: Pannelli.Macchina, x: Pannelli.Proxmox, nodi: Int): View {
        val su = g.stato == "running"; val k = "${g.num}"; val libera = !occupato(k) && g.chiusa.isEmpty(); fun va(cosa: String) = fai(k, Pannelli.corrente(g, cosa)) { dopo() }
        val sotto = listOfNotNull(if (g.lxc) "CT ${g.num}" else "VM ${g.num}", if (nodi > 1) g.nodo else null, if (g.modello) T.r("modello") else null, if (occupato(k)) T.r("in corso…") else if (g.chiusa.isNotEmpty()) T.r("occupata ({0})", g.chiusa) else if (su) T.r("accesa da {0}", Numeri.da(g.su.toDouble())) else if (g.stato == "stopped") T.r("spenta") else g.stato).joinToString(" · ")
        val tasti = if (g.modello) emptyList() else listOfNotNull(if (su && g.lxc && g.nodo == x.host) tasto("terminal", T.r("Terminale dentro {0}", g.nome)) { dentro(Pannelli.entra(g), g.titolo) } else null) + (if (su) listOf(tasto("refresh", T.r("Riavvia {0}", g.nome), libera) { va("reboot") }, tasto("power", T.r("Spegni {0}", g.nome), libera) { va("shutdown") }) else listOf(tasto("play", T.r("Accendi {0}", g.nome), libera) { va("start") })) + tasto("camera", T.r("Snapshot di {0}", g.nome), scelto = aperta == g.num) { apri(g) }
        val f = riga(su, g.nome, sotto, if (su) maxOf(Numeri.cpu(g.cpu), Numeri.mem(g.mem.parte)) else Livello.BENE, if (su) "CPU ${Numeri.pct(g.cpu)}   RAM ${Numeri.byte(g.mem.usato)} / ${Numeri.byte(g.mem.totale)}" else null, tasti)
        if (aperta == g.num) f.addView(istantanee(g, x, libera, if (su) ({ va("stop") }) else null), v.larga()); return f
    }
    private fun istantanee(g: Pannelli.Macchina, x: Pannelli.Proxmox, libera: Boolean, colpo: (() -> Unit)?): View {
        val d = foto!!; val c = v.colonna(spazio = 9).apply { setPadding(0, v.dp(6), v.dp(8), v.dp(6)) }; fun su(w: View) = c.addView(w, v.larga())
        val k = "${g.num}"
        val crea = v.bottone(if (libera) T.r("Crea snapshot") else T.r("Un momento…"), Vista.Tipo.PIENO) { m.tastiera(false); fai(k, Pannelli.scatta(g, nome, perche.trim())) { ok -> if (ok) { nome = Pannelli.nomeFoto(); perche = "" }; dopo() } }; val storto = v.testo(T.r("Il nome comincia con una lettera e può avere lettere, numeri, - e _"), 14, Colori.MALE)
        fun stato() { val b = Pannelli.nomeBuono(nome); v.acceso(crea, libera && b); storto.visibility = if (b) View.GONE else View.VISIBLE }
        su(v.campo(nome, fondo = Colori.FONDO) { nome = it; stato() }.apply { contentDescription = T.r("Nome dello snapshot") }); su(v.campo(perche, suggerimento = T.r("Perché lo fai (facoltativo)"), fondo = Colori.FONDO) { perche = it.take(200) }); su(crea); su(storto); stato()
        if (x.sottili.any { it.livello != Livello.BENE }) su(r.nota(T.r("Lo spazio è quasi finito: prima di crearne altri elimina gli snapshot che non servono."), Livello.ATTENTO)); guaio(d)?.let { su(it) }; val l = d.ora; if (l == null) { if (d.errore.isEmpty()) su(v.testo(T.r("Leggo…"), 14, Colori.TENUE)) } else if (l.isEmpty()) su(v.testo(T.r("Nessuno snapshot"), 14, Colori.TENUE))
        l?.forEach { s -> su(v.linea()); su(v.fila(v.colonna(v.testo(s.nome, 16, forte = true), v.testo(listOfNotNull(Numeri.quando(s.quando), s.testo, if (s.ram) T.r("con la memoria") else null).filter { it.isNotEmpty() }.joinToString(" · "), 12.5, Colori.TENUE)).apply { layoutParams = v.resto() }, v.bottone(T.r("Torna qui")) { fai(k, Pannelli.torna(g, s)) { dopo() } }.apply { v.acceso(this, libera) }, tasto("trash", T.r("Elimina {0}", s.nome), libera) { fai(k, Pannelli.togliFoto(g, s)) { dopo() } }, spazio = 8)) }
        if (colpo != null) su(v.testo(T.r("Non si spegne? Spegni di colpo"), 15, Colori.MALE).apply { minHeight = v.dp(44); gravity = Gravity.CENTER_VERTICAL; if (libera) setOnClickListener { colpo() } else alpha = .4f }); return c
    }
}

class PannelloDocker(m: MainActivity, t: Scheda, c: LinearLayout) : Pannello(m, t, c) {
    private val d = Dati(Pannelli.SCATOLE, 10, leggi = Pannelli::scatole).apply { carica() }; private val uso = Dati(Pannelli.USO, 15, leggi = Pannelli::uso).apply { carica() }; private var log: Dati<String>? = null; private var di: Pannelli.Scatola? = null
    override fun vista(): List<View> {
        log?.let { l -> return listOfNotNull(capo(di!!.nome, T.r("ultime 400 righe"), l, v.bottone(T.r("Indietro")) { l.ferma(); log = null; di = null; disegna(true) }), guaio(l), if (l.ora == null) (if (l.errore.isEmpty()) r.vuoto(T.r("Leggo…")) else null) else r.carta(v.testo(l.ora!!.trimEnd().ifEmpty { T.r("(nessun testo)") }, 12).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) })) }
        val l = d.ora ?: return attesa(d); val gruppi = l.groupBy { it.progetto }
        return listOfNotNull(capo(T.r("Container"), T.r("{0} attivi su {1}", l.count { it.stato == "running" }, l.size), d), guaio(d)) + gruppi.map { (p, x) -> gruppo(x.map(::una), if (p.isNotEmpty() || gruppi.size > 1) p.ifEmpty { T.r("Senza progetto") } else null) } + if (l.isEmpty()) listOf(r.vuoto(T.r("Nessun container"))) else emptyList()
    }
    private fun una(b: Pannelli.Scatola): View {
        val su = b.stato == "running"; val libera = !occupato(b.nome); val u = uso.ora?.get(b.nome); fun va(cosa: String) = fai(b.nome, Pannelli.suScatola(b, cosa)) { d.carica() }
        val tasti = listOf(tasto("list", T.r("Log di {0}", b.nome)) { di = b; log = Dati(Pannelli.registro(b), 0) { it.out }.apply { carica() }; disegna(true) }) + if (su) listOf(tasto("terminal", T.r("Terminale dentro {0}", b.nome)) { dentro(Pannelli.entra(b), T.r("Container {0}", b.nome)) }, tasto("refresh", T.r("Riavvia {0}", b.nome), libera) { va("restart") }, tasto("power", T.r("Ferma {0}", b.nome), libera) { va("stop") }) else listOf(tasto("play", T.r("Avvia {0}", b.nome), libera) { va("start") })
        return riga(su, b.nome, listOf(if (libera) b.dice else T.r("in corso…"), if (b.porte.isEmpty()) "" else T.r("porte {0}", b.porte), b.immagine).filter { it.isNotEmpty() }.joinToString(" · "), b.livello, if (su && u != null) "CPU ${Numeri.num(u.cpu, 1)}%   RAM ${u.mem}" else null, tasti)
    }
}

class PannelloDischi(m: MainActivity, t: Scheda, c: LinearLayout) : Pannello(m, t, c) {
    private val d = Dati(Pannelli.DISCHI, 0, 120, Pannelli::dischi).apply { carica() }
    private fun eta(h: Long) = if (h >= 8766) T.r("{0} anni di lavoro", Numeri.num(h / 8766.0, 1)) else T.r("{0} giorni di lavoro", Numeri.num(h / 24.0))
    private fun peggio(l: List<Pannelli.Nota>) = l.maxOfOrNull { it.livello } ?: Livello.BENE
    private fun stato(s: String, male: Boolean) = v.testo(s, 16, if (male) Colori.MALE else Colori.TESTO, true); private fun piccolo(s: String) = v.testo(s, 12.5, Colori.TENUE); private fun note(l: List<Pannelli.Nota>) = l.map { r.nota(it.testo, it.livello) }.toTypedArray()
    override fun vista(): List<View> {
        val h = d.ora ?: return attesa(d); val niente = h.dischi.isEmpty() && h.raid.isEmpty() && h.vasche.isEmpty() && h.sottili.isEmpty()
        val dice = if (h.senzaRoot) T.r("Per leggere la salute dei dischi servono i permessi di amministratore: collegati come root, o permetti a questo utente sudo senza password") else if (h.senzaSmart) T.r("Per leggere la salute dei dischi installa smartmontools sul server.") else ""
        return listOfNotNull(capo(T.r("Salute dei dischi"), "", d), guaio(d), if (dice.isEmpty()) null else r.nota(dice), if (niente && dice.isEmpty()) r.vuoto(T.r("Nessun disco leggibile")) else null) +
            h.dischi.map { x -> r.carta(r.capo(x.modello.ifEmpty { x.dev }, peggio(x.note)), piccolo(listOf(x.dev, x.tipo, if (x.misura > 0) Numeri.byte(x.misura) else "", x.ore?.let(::eta) ?: "").filter { it.isNotEmpty() }.joinToString(" · ")), stato(if (x.dorme) T.r("Fermo: non lo sveglio per leggerlo") else if (x.bene == false) T.r("In guasto") else if (peggio(x.note) != Livello.BENE) T.r("Da controllare") else if (x.bene == true) T.r("In salute") else T.r("Non dichiara il suo stato"), x.bene == false),
                x.gradi?.let { r.riga(T.r("Temperatura"), "", Numeri.gradi(it), it, Numeri.calore(it, if (x.tipo == "NVMe") "nvme" else "drivetemp")) }, x.usura?.let { r.riga(T.r("Vita consumata"), "", Numeri.pct(it), it, Numeri.livello(it, 90, 100)) }, *note(x.note)) } +
            h.raid.map { x -> r.carta(r.capo("RAID ${x.nome}", if (x.male) Livello.MALE else Livello.BENE), piccolo(listOf(x.tipo, x.stato).filter { it.isNotEmpty() }.joinToString(" · ")), stato(if (x.male) T.r("Manca un disco: sostituiscilo prima che se ne rompa un altro") else T.r("Tutti i dischi al loro posto"), x.male), if (x.lavora.isEmpty()) null else r.nota(x.lavora)) } +
            h.vasche.map { x -> r.carta(r.capo("ZFS ${x.nome}", peggio(x.note)), r.riga(x.salute, "", "${Numeri.byte(x.uso.usato)} / ${Numeri.byte(x.uso.totale)}", x.uso.parte, Numeri.disco(x.uso.parte)), *note(x.note), if (x.giro.isEmpty()) null else piccolo(x.giro)) } +
            if (h.sottili.isEmpty()) emptyList() else listOf(r.carta(r.capo(T.r("Volumi sottili")), *sottili(h.sottili).toTypedArray(), if (h.sottili.any { it.livello != Livello.BENE }) r.nota(T.r("Se questo spazio finisce si fermano tutte le macchine che lo usano."), Livello.ATTENTO) else null))
    }
}

/** Uno snapshot Proxmox prima di un comando che cambia qualcosa. La macchina si propone solo quando il nome nel prompt è proprio il suo: nel dubbio sceglie l'utente. */
class PrimaFoto(private val m: MainActivity, private val t: Scheda, private val fatto: () -> Unit) : LinearLayout(m) {
    private val v = m.v; private class Trovata(val da: Scheda, val g: Pannelli.Macchina, val sottili: List<Pannelli.Sottile>, val host: String)
    init { orientation = VERTICAL; showDividers = SHOW_DIVIDER_MIDDLE; dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setColor(0); setSize(1, v.dp(8)) }; inizio(false) }
    private fun inizio(cerca: Boolean) { removeAllViews(); addView(v.testo(if (cerca) T.r("Cerco la macchina su Proxmox…") else T.r("Fai prima uno snapshot"), 16, Colori.ACCENTO).apply { minHeight = v.dp(44); gravity = Gravity.CENTER_VERTICAL; compoundDrawablePadding = v.dp(8); setCompoundDrawablesWithIntrinsicBounds(v.icona("camera", 16, Colori.ACCENTO), null, null, null); if (!cerca) setOnClickListener { cerca() } }, v.larga()) }
    private fun cerca() {
        inizio(true); val qui = Regex("@([\\w-]+)").find(t.riga())?.groupValues?.get(1)?.lowercase(); val schede = m.aperte.filterIsInstance<Scheda>().filter { it.stato == Collegamento.APERTA && it.intero }
        m.lavora({
            val visti = HashSet<String>(); schede.flatMap { s -> runCatching { val x = s.ssh!!; val p = s.pannelli ?: Pannelli.trovati(x.exec(Pannelli.CERCA, 30)).also { s.pannelli = it }; if ("pve" !in p) emptyList() else { val o = x.exec(Pannelli.MACCHINE, 30); val r = Pannelli.macchine(o); r.macchine.filter { !it.modello }.map { Trovata(s, it, if (it.nodo == r.host) r.sottili else emptyList(), r.host) } } }.getOrDefault(emptyList()) }.filter { visti.add("${it.da.s.id}/${it.g.nodo}/${it.g.lxc}/${it.g.num}/${it.g.nome}") }
        }) { l -> val u = l.indices.filter { qui != null && l[it].g.nome.lowercase().substringBefore('.') == qui }; mostra(l, if (u.size == 1) u[0] else -1, qui, false) }
    }
    private fun nota(s: String, c: Int = Colori.ATTENTO) = addView(v.testo(s, 13.5, c), v.larga())
    private fun mostra(l: List<Trovata>, i: Int, qui: String?, fa: Boolean) {
        removeAllViews(); if (l.isEmpty()) return nota(T.r("Nessun Proxmox collegato: apri prima la sessione del nodo che ospita questo server.")); val f = l.getOrNull(i)
        // La scelta sta qui dentro e non in un altro foglio: questo è già un foglio.
        addView(Spinner(m).apply { background = v.tondo(Colori.FONDO, 13, Colori.LINEA); minimumHeight = v.dp(48); contentDescription = T.r("Macchina"); isEnabled = !fa; adapter = ArrayAdapter(m, android.R.layout.simple_spinner_dropdown_item, listOf(T.r("Scegli la macchina…")) + l.map { "${it.g.titolo} · ${it.da.nome}" }); setSelection(i + 1); onItemSelectedListener = object : AdapterView.OnItemSelectedListener { override fun onItemSelected(a: AdapterView<*>?, w: View?, n: Int, id: Long) { if (n - 1 != i) mostra(l, n - 1, qui, false) }; override fun onNothingSelected(a: AdapterView<*>?) {} } }, v.larga())
        addView(v.bottone(if (fa) T.r("Un momento…") else T.r("Crea snapshot")) {
            mostra(l, i, qui, true); val nome = Pannelli.nomeFoto(); val a = Pannelli.scatta(f!!.g, nome, T.r("Prima di un comando dato da Plancia"))
            m.lavora({ val e = Pannelli.fallito(f.da.ssh!!.exec(a.script, a.secondi)); if (e.isNotEmpty()) throw Exception(e)
                // Che il lavoro dica "OK" non basta: lo snapshot deve comparire davvero nell'elenco della macchina.
                if (Pannelli.foto(f.da.ssh!!.exec(Pannelli.leggiFoto(f.g), 60)).none { it.nome == nome }) throw Exception(T.r("Proxmox dice di aver creato lo snapshot {0}, ma nell'elenco non c'è", nome)) }, { m.avvisa(it.message ?: ""); mostra(l, i, qui, false) }) { // Il server che riceve il comando non può garantire da solo di avere un punto di ritorno: la spunta resta all'utente.
                if (f.da.s.id == t.s.id) { m.avvisa(T.r("Lo snapshot lo conferma lo stesso server su cui parte il comando: controllalo tu e metti la spunta a mano")); inizio(false) } else { m.avvisa(T.r("Snapshot {0} di {1} creato", nome, f.g.titolo)); fatto() } }
        }.apply { v.acceso(this, f != null && !fa) }, v.larga())
        if (l.any { it.da === t && it.host.lowercase() == qui }) nota(T.r("Questo comando parte sul Proxmox stesso: lo snapshot protegge solo la macchina che scegli, non il nodo."), Colori.MALE); if (f?.sottili?.any { it.livello != Livello.BENE } == true) nota(T.r("Lo spazio dei dischi virtuali è quasi finito e lo snapshot ne usa ancora."), Colori.MALE)
    }
}
