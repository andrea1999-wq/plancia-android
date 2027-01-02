package it.plancia.app

import android.Manifest
import android.app.Activity
import android.content.*
import android.net.Uri
import android.os.*
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.util.concurrent.Executors
import org.json.JSONObject

/** The only activity: the screens sit one on top of the other, the questions rise from the bottom. */
class MainActivity : Activity() {
    lateinit var v: Widgets
        private set

    lateinit var prefs: Preferences
        private set

    lateinit var archive: Archive
        private set

    lateinit var fingerprints: FingerprintSensor
        private set

    lateinit var disk: Disk
        private set

    lateinit var vaults: Vaults
        private set

    /** The one this window is for. Another one gets another window: what belongs to this one goes with it. */
    lateinit var vault: Vault
        private set

    private var next: Vault? = null
    /** This window was opened to go to its vault: what comes next is the password, if there is no fingerprint. */
    var arrived = false
    val connections = Connections(this)
    /** Open terminals, files and desktops: they stay connected even with Plancia locked. */
    val openSessions = ArrayList<OpenSession>()
    private val ui = Handler(Looper.getMainLooper())
    private val queue = Executors.newSingleThreadExecutor()
    /** Only for what is written on the phone: it doesn't wait for the drive. */
    private val pen = Executors.newSingleThreadExecutor()
    private lateinit var root: FrameLayout
    private lateinit var edge: View
    private lateinit var below: FrameLayout
    private lateinit var above: FrameLayout
    private val stack = ArrayList<Page>()
    private var lockPage: UnlockPage? = null
    private val questions = ArrayList<Question>()
    private var shownQuestion: Any? = null
    private var sheet: (() -> Unit)? = null
    private var leftAt = 0L
    private val expire = Runnable { archive.lock() }
    private var picked: ((Intent?) -> Unit)? = null
    val top
        get() = stack.lastOrNull()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val lib = applicationInfo.nativeLibraryDir
        Vpn.program = "$lib/libvpn.so"
        Vpn.openvpn = "$lib/libopenvpn.so"
        Vpn.dir = cacheDir.path
        Vpn.clean()
        Vpn.mesh = "$lib/libheadscale.so"
        watchNetwork()
        Vpn.browse =
            java.util.function.Consumer { u ->
                runOnUiThread {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u)))
                    } catch (e: android.content.ActivityNotFoundException) {
                        tell(T.r("Approva questo dispositivo: {0}", u))
                    }
                }
            }
        v = Widgets(this)
        prefs = Preferences(this)
        applyLanguage()
        vaults = Vaults(this, prefs)
        vault = b?.getString(ADDING)?.let(vaults::again) ?: vaults.chosen(b?.getString(VAULT))
        arrived = b?.getBoolean(ARRIVED) ?: false
        // What was chosen for one that was never finished, if the app was closed in the middle.
        if (!vault.isNew) vaults.letGo(null)
        Vpn.home = vault.home.path
        disk = Disk(this, vaults, vault)
        fingerprints = FingerprintSensor(this, vault) { if (vaults.several) vault.name else null }
        archive = Archive(disk, fingerprints, queue, pen) { refresh() }
        archive.onLock = connections.stepCa::forgetAll
        // If this can't be written down, only the vault that opens next time is another one.
        archive.onOpen = { runCatching { vaults.opened(vault) } }
        Update.say = java.util.function.Consumer { runOnUiThread { tell(it) } }
        edge = View(this)
        below = FrameLayout(this)
        above = FrameLayout(this)
        root =
            FrameLayout(this).apply {
                setBackgroundColor(Colors.BACKGROUND)
                addView(edge, FrameLayout.LayoutParams(-1, v.dp(EDGE)))
                addView(below)
                addView(above)
                filterTouchesWhenObscured = true
            }
        setContentView(root)
        window.decorView.setBackgroundColor(Colors.BACKGROUND)
        guardScreen()
        if (Build.VERSION.SDK_INT >= 30)
            root.setOnApplyWindowInsetsListener { w, i ->
                val x =
                    i.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout()
                    )
                w.setPadding(x.left, x.top, x.right, x.bottom)
                WindowInsets.CONSUMED
            }
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { goBack() }
        work({ archive.start() }) {}
    }

    /** Headscale must know which network the phone is on, even when it moves from Wi-Fi to 5G. */
    private fun watchNetwork() {
        val c = applicationContext.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        Vpn.network = java.util.concurrent.Callable { networkLines(c.getLinkProperties(c.activeNetwork)) }
        if (!listening) {
            listening = true
            c.registerDefaultNetworkCallback(
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onLinkPropertiesChanged(n: android.net.Network, p: android.net.LinkProperties) =
                        Vpn.changed()
                }
            )
        }
    }

    /**
     * Passwords and servers must not end target in screenshots, recordings, previews of recent apps or under other
     * apps' windows.
     */
    fun guardScreen() {
        val f = WindowManager.LayoutParams.FLAG_SECURE
        if (prefs.screenshots) window.clearFlags(f) else window.addFlags(f)
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
    }

    fun applyLanguage() {
        Motore.language(if (prefs.language == "auto") java.util.Locale.getDefault().language else prefs.language)
    }

    /** A job on the vault's thread, one at a time. Errors are shown, unless `onError` does something else. */
    fun <R> onArchive(
        perform: () -> R,
        onError: (Exception) -> Unit = { tell(it.message ?: it.javaClass.simpleName) },
        then: (R) -> Unit,
    ) {
        queue.execute { runNow(perform, onError, then) }
    }

    /**
     * The outcome of a save, `e` = why it failed. That is said on the page that asked; if the page has gone or is
     * going, over what has taken its place.
     */
    fun saved(p: Page, e: String?, onError: (String) -> Unit, then: () -> Unit) = runOnUiThread {
        if (e == null) then() else if (p === top && archive.state == Archive.State.UNLOCKED) onError(e) else tell(e)
    }

    /** The same where no page waits for it. From any thread, like the one above. */
    fun saved(e: String?) {
        if (e != null) runOnUiThread { tell(e) }
    }

    /** A job that may take long: it must not hold target the saves. */
    fun <R> work(
        perform: () -> R,
        onError: (Exception) -> Unit = { tell(it.message ?: it.javaClass.simpleName) },
        then: (R) -> Unit,
    ) {
        Thread({ runNow(perform, onError, then) }, "lavoro").start()
    }

    private fun <R> runNow(perform: () -> R, onError: (Exception) -> Unit, then: (R) -> Unit) {
        try {
            val r = perform()
            runOnUiThread { if (!isDestroyed) then(r) }
        } catch (e: Exception) {
            runOnUiThread { if (!isDestroyed) onError(e) }
        }
    }

    // ---------- screens ----------
    private var drawPending = false

    /** Redraws what is visible. Several requests close together make only one. */
    fun refresh() {
        synchronized(this) {
            if (drawPending) return
            drawPending = true
        }
        ui.post {
            synchronized(this) { drawPending = false }
            if (!isDestroyed) {
                redraw()
                agree()
            }
        }
    }

    private var agreeing = false

    /** Another device, or this one while the vault was locked, may have given it another name or colour. */
    private fun agree() {
        if (agreeing || archive.state != Archive.State.UNLOCKED) return
        val own = archive.item(LABEL)
        if (!vaults.differ(vault, own)) return
        agreeing = true
        work({ vaults.agree(vault, own) }, { agreeing = false }) {
            agreeing = false
            // What was written is looked at once more, because the vault says when.
            if (it != null) archive.put(it) { e -> if (e == null) refresh() } else redraw()
        }
    }

    /** The colour of the vault along the top edge, whatever is on the screen. */
    private fun tint() {
        val hue = vaultHue
        edge.setBackgroundColor(hue ?: 0)
        val now = if (hue == null) 0 else v.dp(EDGE)
        (below.layoutParams as FrameLayout.LayoutParams).run {
            if (topMargin == now) return
            topMargin = now
        }
        below.requestLayout()
    }

    /** With one vault neither its name nor its colour says anything. */
    val vaultHue
        get() = if (vaults.several || vault.isNew) Colors.named(vault.color) else null

    private fun redraw() {
        // On the way to another vault nothing of this one is shown any more, and its fingerprint isn't asked for.
        if (archive.state == Archive.State.LOADING || next != null) return
        tint()
        if (archive.state != Archive.State.UNLOCKED) {
            if (lockPage == null) {
                keyboard(false)
                sheet?.invoke()
                showUnlock()
            }
            // What was being edited disappears with the lock; the open connections don't.
            stack.removeAll {
                it is EditPage || it is StepCaPage || it is SettingsPage || it is HostCaPage || it is HostCaEditPage
            }
            showQuestion()
            lockPage!!.refresh()
            return
        }
        if (lockPage != null || stack.isEmpty()) {
            // What was open on the lock screen is of no use here. A question already belongs to this side.
            if (lockPage != null && shownQuestion !is Question) sheet?.invoke()
            lockPage = null
            if (stack.isEmpty()) {
                stack.add(ServerList(this))
                if (Canale.BASE.isNotEmpty()) Updates.search(this, true)
            }
            show()
        }
        top!!.refresh()
        showQuestion()
    }

    private fun showUnlock() {
        lockPage = UnlockPage(this)
        below.removeAllViews()
        below.addView(lockPage!!.view)
    }

    private fun show() {
        val p = top!!
        if (below.getChildAt(0) !== p.view || below.childCount != 1) {
            below.removeAllViews()
            (p.view.parent as? ViewGroup)?.removeView(p.view)
            below.addView(p.view)
        }
        p.enter()
    }

    fun go(p: Page) {
        top?.onLeave()
        stack.remove(p)
        stack.add(p)
        show()
        p.refresh()
    }

    fun close(p: Page) {
        if (p !in stack) return
        val wasTop = p === top
        p.onLeave()
        stack.remove(p)
        if (wasTop && archive.state == Archive.State.UNLOCKED) {
            keyboard(false)
            if (stack.isEmpty()) stack.add(ServerList(this))
            show()
            top!!.refresh()
        }
    }

    /** From the screen of an open thing one goes back to the list, without closing anything. */
    fun goBack() {
        if (sheet != null) return sheet!!.invoke()
        if (lockPage != null) {
            if (vault.isNew) dropVault() else moveTaskToBack(true)
            return
        }
        val p = top ?: return finish()
        if (p.goBack()) return
        if (stack.size > 1) close(p) else moveTaskToBack(true)
    }

    /** The languages that can be chosen: the value kept in the preferences and the name to show. */
    val languages
        get() = listOf("auto" to T.r("Come il telefono"), "it" to "Italiano", "en" to "English", "de" to "Deutsch")

    /** The texts of the screens already made are in the earlier language: they are made again. */
    fun changeLanguage(code: String) {
        prefs.language = code
        applyLanguage()
        stack.indices.filter { stack[it] is ServerList }.forEach { stack[it] = ServerList(this) }
        renew()
    }

    /**
     * The texts of the lock screen are written once: with another language or another list of vaults it is made again.
     */
    fun renew() {
        if (lockPage != null) showUnlock()
        refresh()
    }

    @Deprecated("Deprecated in Java") override fun onBackPressed() = goBack()

    fun open(x: OpenSession) {
        openSessions.add(x)
        show(x)
    }

    fun show(x: OpenSession) = go(stack.find { it is SessionPage && it.session === x } ?: x.page(this))

    fun remove(x: OpenSession) {
        x.close()
        openSessions.remove(x)
        stack.filter { it is SessionPage && it.session === x }.forEach { close(it) }
        refresh()
    }

    // ---------- questions, menus and notices ----------
    fun ask(d: Question) {
        questions.add(d)
        showQuestion()
    }

    fun withdraw(d: Question) {
        questions.remove(d)
        if (shownQuestion === d) unveil()
        showQuestion()
    }

    fun confirm(title: String, text: String, ok: String, danger: Boolean = false, onYes: () -> Unit) =
        ask(Question(title, text, ok = ok, danger = danger) { if (it != null) onYes() })

    private fun showQuestion() {
        val unlocked = archive.state == Archive.State.UNLOCKED
        // The sheets of the lock screen, such as the languages, stay.
        if (!unlocked && shownQuestion is Question) unveil()
        val d = questions.firstOrNull()
        if (d == null || !unlocked || shownQuestion != null) return
        shownQuestion = d
        fun finish(r: List<String>?) {
            questions.remove(d)
            unveil()
            keyboard(false)
            d.outcome(r)
            showQuestion()
        }
        val values = d.fields.map { it.value }.toMutableList()
        val fields =
            d.fields.mapIndexed { i, c ->
                v.field(
                    c.value,
                    if (c.secret) Widgets.InputKind.PASSWORD else Widgets.InputKind.TEXT,
                    fill = Colors.BACKGROUND,
                ) {
                    values[i] = it
                }
            }
        val inside = v.column(v.label(d.title, 19, if (d.danger) Colors.BAD else Colors.TEXT, true), spacing = 16)
        if (d.text.isNotEmpty())
            inside.addView(v.label(d.text, 16, Colors.MUTED).apply { setTextIsSelectable(true) }, v.wide())
        fields.forEachIndexed { i, c ->
            inside.addView(v.labelled(d.fields[i].name, c), v.wide())
            if (i == fields.size - 1) v.onImeAction(c) { finish(values) }
        }
        inside.addView(
            v.buttons(
                    v.button(T.r("Annulla")) { finish(null) },
                    v.button(d.ok, if (d.danger) Widgets.Kind.RED else Widgets.Kind.FILLED) { finish(values) },
                )
                .apply { gravity = Gravity.END },
            v.wide(),
        )
        veil(inside) { finish(null) }
        fields.firstOrNull()?.let { focus(it) }
    }

    /** `beside` = touching next to it closes it: only where nothing has been typed. */
    private fun veil(inside: View, beside: Boolean = false, onDismiss: () -> Unit) {
        keyboard(false)
        val f =
            ScrollView(this).apply {
                background = v.rounded(Colors.CARD, 24)
                isClickable = true
                inside.setPadding(v.dp(20), v.dp(22), v.dp(20), v.dp(22))
                addView(inside)
                // A screen reader says its title as soon as it is there.
                if (Build.VERSION.SDK_INT >= 28)
                    accessibilityPaneTitle = ((inside as? ViewGroup)?.getChildAt(0) as? TextView)?.text
            }
        above.removeAllViews()
        above.addView(
            FrameLayout(this).apply {
                setBackgroundColor(0xBF05070C.toInt())
                setOnClickListener { if (beside) onDismiss() }
                addView(f, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { topMargin = v.dp(40) })
            }
        )
        // What is covered can't be touched, and a screen reader must not get there either.
        below.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        sheet = onDismiss
    }

    private fun unveil() {
        above.removeAllViews()
        below.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        shownQuestion = null
        sheet = null
    }

    /**
     * A free sheet from the bottom. Returns how to close it. `onBack` = the user went back instead: with that, touching
     * next to the sheet is enough.
     */
    fun sheet(onBack: (() -> Unit)? = null, perform: (close: () -> Unit) -> View): () -> Unit {
        val flag = Any()
        val dismiss = {
            if (shownQuestion === flag) {
                unveil()
                keyboard(false)
                // A question that waits comes after what the same touch opens: that isn't offered a second time.
                ui.post(::showQuestion)
            }
        }
        val d = perform(dismiss)
        if (shownQuestion is Question) return {}
        shownQuestion = flag
        veil(d, onBack != null) {
            dismiss()
            onBack?.invoke()
        }
        return dismiss
    }

    /** A list of entries to choose from. */
    fun choose(title: String, items: List<String>, choice: Int = -1, perform: (Int) -> Unit) = sheet { close ->
        v.column(v.label(title, 19, strong = true).apply { setPadding(0, 0, 0, v.dp(8)) }).apply {
            items.forEachIndexed { i, s ->
                addView(
                    v.label(s, 16, if (i == choice) Colors.ACCENT else Colors.TEXT).apply {
                        minHeight = v.dp(50)
                        gravity = Gravity.CENTER_VERTICAL
                        background = v.ripple(null, 11)
                        if (i == choice)
                            setCompoundDrawablesWithIntrinsicBounds(
                                null,
                                null,
                                v.icon("check", 20, Colors.ACCENT),
                                null,
                            )
                        setOnClickListener {
                            close()
                            perform(i)
                        }
                    },
                    v.wide(),
                )
            }
        }
    }

    private var notice: View? = null
    private val hideNotice = Runnable {
        notice?.let { root.removeView(it) }
        notice = null
    }

    /** `top` = next to an error, which has its place and its buttons at the bottom. */
    fun tell(s: String, top: Boolean = false) {
        ui.removeCallbacks(hideNotice)
        hideNotice.run()
        notice =
            v.label(s, 16).apply {
                background = v.rounded(Colors.NOTICE, 14)
                setPadding(v.dp(16), v.dp(14), v.dp(16), v.dp(14))
                elevation = v.dp(8).toFloat()
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        root.addView(
            notice,
            FrameLayout.LayoutParams(-1, -2, if (top) Gravity.TOP else Gravity.BOTTOM).apply {
                setMargins(v.dp(16), if (top) v.dp(72) else 0, v.dp(16), if (top) 0 else v.dp(96))
            },
        )
        ui.postDelayed(hideNotice, 5000)
    }

    fun keyboard(on: Boolean, target: View? = null) {
        val i = getSystemService(InputMethodManager::class.java)
        if (on && target != null) {
            target.requestFocus()
            i.showSoftInput(target, 0)
        } else {
            i.hideSoftInputFromWindow(root.windowToken, 0)
        }
    }

    private fun focus(e: EditText) {
        e.requestFocus()
        e.post { keyboard(true, e) }
    }

    // ---------- Android's windows ----------
    /** Opens a system window and gives the answer to `perform`; null = cancelled. */
    fun startSystem(i: Intent, perform: (Intent?) -> Unit) {
        picked = perform
        try {
            startActivityForResult(i, 1)
        } catch (e: ActivityNotFoundException) {
            picked = null
            tell(T.r("Selettore dei file non disponibile"))
            perform(null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, outcome: Int, d: Intent?) {
        if (code != 1) return
        val f = picked ?: return
        picked = null
        f(if (outcome == RESULT_OK) d else null)
    }

    /** Chooses the vault's file, on any drive. `reading` = chosen, now it is looked at. */
    fun chooseFile(
        reading: () -> Unit = {},
        onError: (Exception) -> Unit = { tell(it.message ?: it.javaClass.simpleName) },
        then: () -> Unit,
    ) =
        startSystem(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
        ) { d ->
            d?.data?.let { u ->
                reading()
                onArchive({ disk.picked(u) }, onError) { then() }
            }
        }

    fun syncNow(tellUser: Boolean) =
        onArchive({ archive.syncNow() }) {
            if (tellUser) tell(if (archive.sync == Archive.Sync.OK) T.r("Archivio sincronizzato") else archive.message)
        }

    /** Solo indirizzi web: altri tipi di collegamento potrebbero aprire app qualunque. */
    fun openWeb(u: String): Boolean {
        if (!Regex("(?i)https?://.+").matches(u)) return false
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (e: ActivityNotFoundException) {
            tell(T.r("Nessun browser trovato"))
        }
        return true
    }

    /** Only once connected, so it doesn't cover the confirmation of the server's identity. */
    fun askNotifications() = runOnUiThread {
        if (
            Build.VERSION.SDK_INT >= 33 &&
                !prefs.askNotifications &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0
        ) {
            prefs.askNotifications = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    val version: String
        get() = packageManager.getPackageInfo(packageName, 0).versionName ?: ""

    // ---------- opening a session ----------
    fun open(s: JSONObject) {
        val k = Kind.of(s.kind)
        if (s.kind == "browser") {
            if (!openWeb(s.s("url"))) tell(T.r("Indirizzo non valido"))
            else if (s.s("vpnId").isNotEmpty() || s.s("jumpId").isNotEmpty())
                tell(T.r("Il browser del telefono non passa dalla VPN o dal server ponte di Plancia"))
            return
        }
        if (s.kind == "mosh") tell(T.r("Dal telefono si apre come SSH normale"))
        else if (s.kind !in Kind.HERE) return tell(T.r("{0} funziona solo dal PC", k.name))
        when (k.how) {
            "file" -> openFiles(s)
            "desk" -> openDesk(s)
            else -> open(TermTab(this, s))
        }
    }

    override fun onResume() {
        super.onResume()
        ui.removeCallbacks(expire)
        val from = leftAt
        leftAt = 0
        if (from != 0L && SystemClock.elapsedRealtime() - from > prefs.lockPage * 60_000L) archive.lock()
        else if (from != 0L) {
            archive.checkFingerprint()
            if (archive.state == Archive.State.UNLOCKED) syncNow(false)
        }
        if (archive.state == Archive.State.UNLOCKED) (top as? StatusPage)?.inFront(true)
        refresh()
    }

    /** Another vault's window is ready before it is in front, and only then the fingerprint can be asked for. */
    override fun onWindowFocusChanged(on: Boolean) {
        super.onWindowFocusChanged(on)
        if (on && lockPage != null) refresh()
    }

    override fun onPause() {
        super.onPause()
        (top as? StatusPage)?.inFront(false)
        leftAt = SystemClock.elapsedRealtime()
        ui.postDelayed(expire, prefs.lockPage * 60_000L)
    }

    // With a split screen the app can be paused and still visible: here only being visible counts.
    override fun onStart() {
        super.onStart()
        (top as? DeskPage)?.session?.inFront = true
    }

    override fun onStop() {
        (top as? DeskPage)?.session?.inFront = false
        super.onStop()
    }

    /** Nothing stays connected and nothing asks any more. */
    private fun end() {
        top?.onLeave()
        openSessions.forEach { it.close() }
        openSessions.clear()
        questions.toList().forEach { it.outcome(null) }
        questions.clear()
        connections.end()
    }

    override fun onDestroy() {
        // The next window can be for the same vault: what was changed is written now, and nothing after this.
        archive.close()
        vaults.close()
        ui.removeCallbacksAndMessages(null)
        end()
        queue.shutdown()
        pen.shutdown()
        super.onDestroy()
    }

    // ---------- another vault ----------
    override fun onSaveInstanceState(b: Bundle) {
        super.onSaveInstanceState(b)
        val v = next ?: vault
        if (v.isNew) b.putString(ADDING, v.entry.toString()) else b.putString(VAULT, v.id)
        b.putBoolean(ARRIVED, next != null)
    }

    /**
     * First everything of this vault is closed, then the window is made again for the other one: whatever is still
     * under way has only the old window and the old vault, and finds both closed.
     */
    fun goTo(v: Vault) {
        if (next != null) return
        next = v
        archive.close()
        vaults.close()
        end()
        recreate()
    }

    /** The one being added isn't wanted any more: back to the one from before. */
    fun dropVault() {
        if (next != null || !vault.isNew || archive.state == Archive.State.UNLOCKED) return
        archive.close()
        vaults.discard(vault)
        goTo(vaults.chosen(null))
    }

    private companion object {
        const val VAULT = "archivio"
        const val ADDING = "nuovo"
        const val ARRIVED = "arrivato"
        /** How thick the line on top is. */
        const val EDGE = 4
    }
}

/** The screen of an open thing. */
interface SessionPage {
    val session: OpenSession
}

private var listening = false

/** A network's addresses and DNS, as the engine wants them. Those valid only on the cable (fe80::) are no use. */
internal fun networkLines(p: android.net.LinkProperties?): String {
    if (p == null) return ""
    fun bare(a: java.net.InetAddress) = a.hostAddress!!.substringBefore('%')
    return (p.linkAddresses
            .filter { !it.address.isLinkLocalAddress && !it.address.isLoopbackAddress }
            .map { "address=${bare(it.address)}/${it.prefixLength}" } +
            p.dnsServers.filter { !it.isLinkLocalAddress }.map { "dns=${bare(it)}" })
        .joinToString("") { it + "\n" }
}
