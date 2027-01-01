package it.plancia.app

import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*

/** A colour next to a vault's name. */
fun Widgets.spot(x: Vault): GradientDrawable? =
    Colors.named(x.color)?.let { rounded(it, 99).apply { setSize(dp(10), dp(10)) } }

/** On the lock screen: the other vaults, and one more. */
fun MainActivity.chooseVault() = sheet { close ->
    fun entry(figure: View, name: String, perform: () -> Unit) =
        v.row(figure, v.label(name, 16, rows = 1).apply { layoutParams = v.fillRest() }, spacing = 14).apply {
            minimumHeight = v.dp(50)
            background = v.ripple(null, 11)
            setOnClickListener {
                close()
                perform()
            }
        }
    v.column(v.label(T.r("Altri archivi"), 19, strong = true).apply { setPadding(0, 0, 0, v.dp(8)) }).apply {
        for (x in vaults.all) if (x.id != vault.id)
            addView(entry(v.figure(v.spot(x) ?: v.rounded(0, 0), 20).centred(), x.name) { openVault(x) }, v.wide())
        addView(entry(v.figure(v.icon("plus"), 20), T.r("Un altro archivio") + "…") { addVault() }, v.wide())
    }
}

private fun ImageView.centred() = apply { scaleType = ImageView.ScaleType.CENTER }

/** One vault at a time: what is still connected in this one would have no screen and no vault any more. */
private fun MainActivity.openVault(x: Vault) {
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

private fun MainActivity.addVault() =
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
        { name, color -> vaults.edit(x, name, color) },
    ) {
        done()
    }

/** `x` = the one that exists already. What `save` refuses is said here, next to the name. */
private fun <R> MainActivity.vaultForm(
    title: String,
    x: Vault?,
    note: String?,
    ok: String,
    save: (String, String) -> R,
    done: (R) -> Unit,
) {
    var color = x?.color ?: ""
    var busy = false
    lateinit var name: EditText
    sheet { close ->
        val error = v.label("", 16, Colors.BAD).apply { visibility = View.GONE }
        fun go() {
            if (busy) return
            busy = true
            val typed = name.text.toString()
            work(
                { save(typed, color) },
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
        v.onImeAction(name, ::go)
        v.column(v.label(title, 19, strong = true), spacing = 16).apply {
            if (note != null) addView(v.label(note, 16, Colors.MUTED), v.wide())
            addView(v.labelled(T.r("Nome"), name), v.wide())
            addView(error, v.wide())
            addView(
                v.labelled(
                    T.r("Colore"),
                    v.hues(color, resources.displayMetrics.widthPixels - v.dp(40)) { color = it },
                    T.r("Nome e colore si leggono anche con Plancia bloccata. Restano su questo telefono."),
                ),
                v.wide(),
            )
            addView(
                v.buttons(v.button(T.r("Annulla")) { close() }, v.button(ok, Widgets.Kind.FILLED) { go() }).apply {
                    gravity = Gravity.END
                },
                v.wide(),
            )
            // The first one is the app's own folder, and the open one is in use.
            if (x != null && x.id.isNotEmpty() && x.id != vault.id)
                addView(
                    v.button(T.r("Togli dall'elenco"), Widgets.Kind.RED_TEXT) {
                        close()
                        takeOff(x)
                    },
                    v.wide(),
                )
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
