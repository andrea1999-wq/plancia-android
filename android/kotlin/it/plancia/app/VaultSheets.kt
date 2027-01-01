package it.plancia.app

import android.view.*
import android.widget.*

/** A colour next to a vault's name. Without one, a ring. */
fun Widgets.spot(x: Vault): View {
    val hue = Colors.named(x.color)
    return dot(0, 12).apply { background = rounded(hue ?: 0, 99, if (hue == null) Colors.MUTED else 0) }
}

/**
 * Which vault this is, and the way to the others. It is as wide as its words, and no wider than there is room: the name
 * gives way, and not what is next to it.
 */
fun Widgets.vaultName(x: Vault, name: TextView, perform: () -> Unit) =
    row(
            spot(x),
            name.apply { layoutParams = fillRest() },
            figure(icon("apre", 16), 16),
            spacing = 9,
        )
        .apply {
            background = ripple(rounded(Colors.CARD, 14), 14)
            minimumHeight = dp(44)
            setPadding(dp(13), dp(4), dp(11), dp(4))
            contentDescription = "${name.text}. ${T.r("Altri archivi")}"
            setOnClickListener { perform() }
        }

/**
 * The other vaults, and one more. With only one there is nothing to choose from. This one stays as it is until another
 * is chosen: whoever touches the name by mistake doesn't have to type a password.
 */
fun MainActivity.chooseVault() {
    if (!vaults.several) return addVault()
    sheet({}) { close ->
        fun entry(figure: View, name: String, perform: () -> Unit) =
            v.row(
                    FrameLayout(this).apply {
                        layoutParams = v.square(20)
                        addView(
                            figure,
                            FrameLayout.LayoutParams(
                                figure.layoutParams.width,
                                figure.layoutParams.height,
                                Gravity.CENTER,
                            ),
                        )
                    },
                    v.label(name, 17, rows = 2).apply { layoutParams = v.fillRest() },
                    spacing = 14,
                )
                .apply {
                    minimumHeight = v.dp(54)
                    background = v.ripple(null, 11)
                    setOnClickListener {
                        close()
                        perform()
                    }
                }
        v.column(v.label(T.r("Altri archivi"), 19, strong = true).apply { setPadding(0, 0, 0, v.dp(8)) }).apply {
            for (x in vaults.all) if (x.id != vault.id) addView(entry(v.spot(x), x.name) { openVault(x) }, v.wide())
            addView(entry(v.figure(v.icon("plus"), 20), T.r("Un altro archivio") + "…") { addVault() }, v.wide())
        }
    }
}

/** One vault at a time: what is still connected in this one would have no screen and no vault any more. */
fun MainActivity.openVault(x: Vault) {
    if (!connections.busy) return goTo(x)
    sheet { close ->
        v.column(
            v.label(T.r("Aprire {0}?", x.name), 19, Colors.BAD, true),
            v.label(
                T.r(
                    "Sul telefono è aperto un archivio alla volta. Quello che in questo è ancora collegato si chiude: sessioni, trasferimenti e VPN."
                ),
                16,
                Colors.MUTED,
            ),
            v.buttons(
                    v.button(T.r("Annulla")) { close() },
                    v.button(T.r("Chiudi e apri"), Widgets.Kind.RED) {
                        close()
                        goTo(x)
                    },
                )
                .apply { gravity = Gravity.END },
            spacing = 16,
        )
    }
}

/** With the second vault the first needs a name too, and gets it in the same step. Until then it was just "Plancia". */
fun MainActivity.addVault() =
    vaultForm(
        T.r("Nuovo archivio"),
        null,
        T.r("Sul telefono si apre un archivio creato sul PC: poi scrivi la sua password e scegli il suo file."),
        T.r("Continua"),
        vaults::add,
        ::openVault,
    )

/** In the settings: name and colour, or off the list. */
fun MainActivity.editVault(x: Vault, done: () -> Unit) =
    vaultForm(
        T.r("Modifica archivio"),
        x,
        null,
        T.r("Salva"),
        { name, color, _ -> vaults.edit(x, name, color) },
    ) {
        done()
    }

/** `x` = the one that exists already. What `save` refuses is said here, next to the name. */
private fun <R> MainActivity.vaultForm(
    title: String,
    x: Vault?,
    note: String?,
    ok: String,
    save: (String, String, String?) -> R,
    done: (R) -> Unit,
) {
    var color = x?.color ?: vaults.freeColor()
    var busy = false
    lateinit var name: EditText
    val first =
        if (x != null || vaults.several) null
        else v.field(vaults.firstName(), fill = Colors.BACKGROUND).apply { setSelectAllOnFocus(true) }
    sheet { close ->
        val error = v.label("", 16, Colors.BAD).apply { visibility = View.GONE }
        fun go() {
            if (busy) return
            busy = true
            val (typed, other) = "${name.text}" to first?.let { "${it.text}" }
            work(
                { save(typed, color, other) },
                {
                    busy = false
                    error.text = it.message ?: it.javaClass.simpleName
                    error.visibility = View.VISIBLE
                },
            ) {
                close()
                done(it)
            }
        }
        name = v.field(x?.name ?: "", placeholder = T.r("es. Lavoro, Privato"), fill = Colors.BACKGROUND)
        for (f in listOfNotNull(name, first)) v.onImeAction(f, ::go)
        v.column(v.label(title, 19, strong = true), spacing = 16).apply {
            if (note != null) addView(v.label(note, 16, Colors.MUTED), v.wide())
            addView(
                v.labelled(if (first == null) T.r("Nome") else T.r("Nome del nuovo archivio"), name),
                v.wide(),
            )
            addView(
                v.labelled(
                    T.r("Colore"),
                    // So that they still fit if the phone is turned.
                    v.hues(color, resources.displayMetrics.run { minOf(widthPixels, heightPixels) } - v.dp(40)) {
                        color = it
                    },
                    T.r("Nome e colore si leggono anche con Plancia bloccata. Restano su questo telefono."),
                ),
                v.wide(),
            )
            if (first != null) addView(v.labelled(T.r("Nome dell'archivio che hai già"), first), v.wide())
            addView(error, v.wide())
            addView(
                v.buttons(v.button(T.r("Annulla")) { close() }, v.button(ok, Widgets.Kind.FILLED) { go() }).apply {
                    gravity = Gravity.END
                },
                v.wide(),
            )
            // The first one is the app's own folder, and the open one is in use.
            if (x != null && x.id.isNotEmpty()) {
                val off =
                    v.button(T.r("Togli dall'elenco"), Widgets.Kind.RED_TEXT) {
                        close()
                        takeOff(x)
                    }
                val open = x.id == vault.id
                v.setEnabled(off, !open)
                addView(off, v.wide())
                if (open)
                    addView(
                        v.label(T.r("Prima chiudi questo archivio"), 13, Colors.MUTED).apply {
                            gravity = Gravity.CENTER
                        },
                        v.wide(),
                    )
            }
        }
    }
    if (x == null) name.post { keyboard(true, name) }
}

private fun MainActivity.takeOff(x: Vault) =
    confirm(
        T.r("Togliere {0} dall'elenco?", x.name),
        T.r(
            "Il file sul drive e la copia su questo telefono restano. Per riaverlo aggiungi un archivio con lo stesso nome, poi ricollega il drive."
        ),
        T.r("Togli"),
    ) {
        work({ vaults.remove(x, vault) }) { refresh() }
    }
