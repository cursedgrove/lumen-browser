package com.lumen.browser

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.URLUtil
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.BasicSelectionActionDelegate
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.net.URLEncoder
import kotlin.concurrent.thread

/** One browser tab. The session can be replaced if its content process crashes. */
class Tab(var session: GeckoSession) {
    var title = "New tab"
    var url = ""
    var canGoBack = false
    var canGoForward = false
    var progress = 100
}

/** The GeckoRuntime must only be created once per process. */
object Gecko {
    private var runtime: GeckoRuntime? = null
    fun get(context: Context): GeckoRuntime = runtime ?: GeckoRuntime.create(
        context.applicationContext,
        GeckoRuntimeSettings.Builder()
            .aboutConfigEnabled(true)
            .consoleOutput(false)
            .build()
    ).also { runtime = it }
}

class MainActivity : Activity() {

    private lateinit var runtime: GeckoRuntime
    private lateinit var store: Store
    private lateinit var prompts: Prompts
    private val handler = Handler(Looper.getMainLooper())

    // Views
    private lateinit var geckoView: GeckoView
    private lateinit var claudeView: GeckoView
    private lateinit var claudePanel: LinearLayout
    private lateinit var tabBar: View
    private lateinit var toolbar: View
    private lateinit var tabStrip: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var urlBar: EditText
    private lateinit var progress: ProgressBar
    private lateinit var btnBack: ImageButton
    private lateinit var btnForward: ImageButton
    private lateinit var btnReload: ImageButton
    private lateinit var btnStar: ImageButton
    private lateinit var extActions: LinearLayout

    // Tabs
    private val tabs = mutableListOf<Tab>()
    private var current = -1
    private val currentTab get() = tabs.getOrNull(current)

    // Claude panel
    private lateinit var claudeSession: GeckoSession

    // Add-ons
    private var bridge: WebExtension? = null
    private val ports = HashMap<GeckoSession, WebExtension.Port>()
    private val extensions = LinkedHashMap<String, WebExtension>()
    private val defaultActions = HashMap<String, WebExtension.Action>()
    private val actionButtons = HashMap<String, ImageButton>()
    private var pendingSend = false
    private var fullScreen = false

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = Store(this)
        prompts = Prompts(this)
        bindViews()

        runtime = Gecko.get(this)
        setUpAddonController()

        // Install the built-in bridge add-on first, then open tabs so every
        // session gets the bridge wired in.
        runtime.webExtensionController
            .ensureBuiltIn("resource://android/assets/bridge/", BRIDGE_ID)
            .accept({ ext ->
                bridge = ext
                runOnUiThread { startBrowsing() }
            }, { err ->
                Log.e(TAG, "Bridge add-on failed to install", err)
                runOnUiThread { startBrowsing() }
            })
    }

    private fun startBrowsing() {
        setUpClaudePanel()
        renderBookmarks()

        val launchUrl = intent?.data?.toString()
        val saved = store.savedTabs
        if (saved.isNotEmpty()) {
            saved.forEach { openTab(it, select = false) }
            selectTab(store.savedTabIndex.coerceIn(0, tabs.size - 1))
        }
        if (launchUrl != null) openTab(launchUrl)
        if (tabs.isEmpty()) openTab(store.home)

        // Attach UI to any add-ons installed in earlier runs.
        runtime.webExtensionController.list().accept({ list ->
            runOnUiThread { list?.forEach { attachExtension(it) } }
        }, { err -> Log.e(TAG, "Listing add-ons failed", err) })
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.data?.toString()?.let { if (::claudeSession.isInitialized) openTab(it) }
    }

    override fun onPause() {
        super.onPause()
        store.savedTabs = tabs.map { it.url }.filter { it.startsWith("http") }
        store.savedTabIndex = current.coerceAtLeast(0)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            Prompts.REQ_FILE -> prompts.onFileResult(if (resultCode == RESULT_OK) data else null)
            REQ_XPI -> if (resultCode == RESULT_OK) data?.data?.let { installFromFile(it) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val tab = currentTab
        when {
            fullScreen -> tab?.session?.exitFullScreen()
            tab != null && tab.canGoBack -> tab.session.goBack()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------ views

    private fun bindViews() {
        geckoView = findViewById(R.id.geckoView)
        claudeView = findViewById(R.id.claudeView)
        claudePanel = findViewById(R.id.claudePanel)
        tabBar = findViewById(R.id.tabBar)
        toolbar = findViewById(R.id.toolbar)
        tabStrip = findViewById(R.id.tabStrip)
        tabScroll = findViewById(R.id.tabScroll)
        urlBar = findViewById(R.id.urlBar)
        progress = findViewById(R.id.progress)
        btnBack = findViewById(R.id.btnBack)
        btnForward = findViewById(R.id.btnForward)
        btnReload = findViewById(R.id.btnReload)
        btnStar = findViewById(R.id.btnStar)
        extActions = findViewById(R.id.extActions)

        btnBack.setOnClickListener { currentTab?.session?.goBack() }
        btnForward.setOnClickListener { currentTab?.session?.goForward() }
        btnReload.setOnClickListener {
            val t = currentTab ?: return@setOnClickListener
            if (t.progress < 100) t.session.stop() else t.session.reload()
        }
        findViewById<View>(R.id.btnHome).setOnClickListener { load(store.home) }
        btnStar.setOnClickListener {
            val t = currentTab ?: return@setOnClickListener
            if (!t.url.startsWith("http")) return@setOnClickListener
            val added = store.toggleBookmark(t.title, t.url)
            toast(if (added) "Bookmarked" else "Bookmark removed")
            updateToolbar()
            renderBookmarks()
        }
        findViewById<View>(R.id.btnExtensions).setOnClickListener { showAddonsManager() }
        findViewById<View>(R.id.btnSend).setOnClickListener { sendToClaude() }
        findViewById<View>(R.id.btnClaude).setOnClickListener { setClaudeOpen(claudePanel.visibility != View.VISIBLE) }
        findViewById<View>(R.id.btnMenu).setOnClickListener { showMenu(it) }

        findViewById<View>(R.id.btnClaudeNew).setOnClickListener { claudeSession.loadUri(CLAUDE_URL) }
        findViewById<View>(R.id.btnClaudeWide).setOnClickListener {
            store.claudeWide = !store.claudeWide
            applyClaudeWidth()
        }
        findViewById<View>(R.id.btnClaudeClose).setOnClickListener { setClaudeOpen(false) }

        urlBar.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || enter) {
                load(toUrl(urlBar.text.toString()))
                hideKeyboard()
                true
            } else false
        }
    }

    private fun updateToolbar() {
        val t = currentTab ?: return
        if (!urlBar.hasFocus()) urlBar.setText(t.url)
        btnBack.isEnabled = t.canGoBack
        btnBack.alpha = if (t.canGoBack) 1f else 0.35f
        btnForward.isEnabled = t.canGoForward
        btnForward.alpha = if (t.canGoForward) 1f else 0.35f
        btnReload.setImageResource(if (t.progress < 100) R.drawable.ic_stop else R.drawable.ic_reload)
        progress.progress = t.progress
        progress.visibility = if (t.progress < 100) View.VISIBLE else View.INVISIBLE
        btnStar.setImageResource(
            if (store.isBookmarked(t.url)) R.drawable.ic_star_filled else R.drawable.ic_star
        )
    }

    /** Desktop-style bookmarks bar under the toolbar. */
    private fun renderBookmarks() {
        val bar = findViewById<LinearLayout>(R.id.bookmarksBar)
        bar.removeAllViews()
        val list = store.bookmarks()
        if (list.isEmpty()) {
            bar.addView(TextView(this).apply {
                text = "Bookmarks you star appear here"
                setTextColor(getColor(R.color.overlay))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(6), 0, dp(6), 0)
            })
            return
        }
        list.forEach { b ->
            bar.addView(TextView(this).apply {
                text = "★  " + b.title
                maxWidth = dp(180)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(getColor(R.color.subtext))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(0)
                }
                setOnClickListener { load(b.url) }
                setOnLongClickListener {
                    store.removeBookmark(b.url); renderBookmarks(); updateToolbar()
                    toast("Removed ${b.title}"); true
                }
            })
        }
    }

    private fun renderTabs() {
        tabStrip.removeAllViews()
        tabs.forEachIndexed { i, tab ->
            val active = i == current
            // Desktop-style tab: fixed width, rounded top corners, the active tab
            // shares the toolbar's color so it looks joined to it.
            val r = dp(8).toFloat()
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(2), 0)
                background = GradientDrawable().apply {
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                    setColor(getColor(if (active) R.color.mantle else R.color.crust))
                }
                layoutParams = LinearLayout.LayoutParams(dp(220), dp(34))
                setOnClickListener { selectTab(i) }
            }
            chip.addView(TextView(this).apply {
                text = tab.title.ifBlank { tab.url.ifBlank { "New tab" } }
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(getColor(if (active) R.color.text else R.color.subtext))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            chip.addView(TextView(this).apply {
                text = "✕"
                setTextColor(getColor(R.color.overlay))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { closeTab(i) }
            })
            tabStrip.addView(chip)
            // Thin divider between inactive tabs, like desktop browsers.
            if (!active && i + 1 != current && i != tabs.size - 1) {
                tabStrip.addView(View(this).apply {
                    setBackgroundColor(getColor(R.color.surface0))
                    layoutParams = LinearLayout.LayoutParams(dp(1), dp(18)).apply { bottomMargin = dp(8) }
                })
            }
        }
        // "+" sits right after the last tab.
        tabStrip.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_add)
            imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.subtext))
            setBackgroundColor(0)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = "New tab"
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener { openTab(store.home) }
        })
        if (current >= 0) tabStrip.post {
            tabStrip.getChildAt(current)?.let { tabScroll.smoothScrollTo(it.left - dp(40), 0) }
        }
    }

    // ------------------------------------------------------------------ tabs

    private fun newSessionSettings(): GeckoSessionSettings {
        val desktop = store.desktopMode
        return GeckoSessionSettings.Builder()
            .userAgentMode(
                if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            )
            .viewportMode(
                if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
            )
            .build()
    }

    /** Opens a tab we create ourselves (opened + loaded here). */
    private fun openTab(url: String, select: Boolean = true): Tab {
        val tab = Tab(GeckoSession(newSessionSettings()))
        wireSession(tab.session)
        tab.session.open(runtime)
        tab.url = url
        tab.session.loadUri(url)
        tabs.add(tab)
        if (select) selectTab(tabs.size - 1) else renderTabs()
        return tab
    }

    /**
     * Creates a tab for a session that Gecko will open itself (window.open, links with
     * target=_blank, add-ons calling tabs.create). Gecko requires these to be unopened.
     */
    private fun adoptTab(fallbackUrl: String?): Tab {
        val tab = Tab(GeckoSession(newSessionSettings()))
        wireSession(tab.session)
        tab.url = fallbackUrl ?: ""
        tabs.add(tab)
        selectTab(tabs.size - 1, fallbackUrl)
        return tab
    }

    private fun selectTab(index: Int, fallbackUrl: String? = null) {
        val tab = tabs.getOrNull(index) ?: return
        currentTab?.let { old ->
            if (old !== tab && old.session.isOpen) {
                old.session.setActive(false)
                runtime.webExtensionController.setTabActive(old.session, false)
            }
        }
        current = index
        attachWhenOpen(geckoView, tab.session, { currentTab === tab }, fallbackUrl) {
            tab.session.setActive(true)
            runtime.webExtensionController.setTabActive(tab.session, true)
        }
        renderTabs()
        updateToolbar()
    }

    private fun closeTab(index: Int) {
        val tab = tabs.getOrNull(index) ?: return
        if (geckoView.session === tab.session) geckoView.releaseSession()
        ports.remove(tab.session)
        tab.session.close()
        tabs.removeAt(index)
        if (tabs.isEmpty()) {
            current = -1
            openTab(store.home)
            return
        }
        current = when {
            index < current -> current - 1
            index == current -> index.coerceAtMost(tabs.size - 1)
            else -> current
        }
        val keep = current
        current = -1
        selectTab(keep)
    }

    private fun tabFor(session: GeckoSession) = tabs.firstOrNull { it.session === session }

    /**
     * Attaches [session] to [view] once it's open. Sessions created by Gecko are opened
     * by Gecko a moment later; if that never happens we open it ourselves.
     */
    private fun attachWhenOpen(
        view: GeckoView,
        session: GeckoSession,
        stillWanted: () -> Boolean,
        fallbackUrl: String? = null,
        tries: Int = 0,
        onAttached: () -> Unit = {}
    ) {
        if (!stillWanted()) return
        if (session.isOpen) {
            if (view.session !== session) {
                view.releaseSession()
                view.setSession(session)
            }
            onAttached()
        } else if (tries < 40) {
            handler.postDelayed(
                { attachWhenOpen(view, session, stillWanted, fallbackUrl, tries + 1, onAttached) }, 50
            )
        } else {
            session.open(runtime)
            fallbackUrl?.let { session.loadUri(it) }
            attachWhenOpen(view, session, stillWanted, null, 0, onAttached)
        }
    }

    private fun load(url: String) {
        val t = currentTab ?: openTab(url).also { return }
        t.url = url
        t.session.loadUri(url)
        urlBar.clearFocus()
        updateToolbar()
    }

    private fun toUrl(input: String): String {
        val s = input.trim()
        if (s.isEmpty()) return store.home
        val schemes = listOf("http://", "https://", "about:", "file:", "moz-extension:", "view-source:", "data:")
        if (schemes.any { s.startsWith(it, ignoreCase = true) }) return s
        if (!s.contains(' ') && (s.contains('.') || s.startsWith("localhost"))) return "https://$s"
        return "https://www.google.com/search?q=" + URLEncoder.encode(s, "UTF-8")
    }

    // ------------------------------------------------------------------ session wiring

    private fun wireSession(session: GeckoSession) {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                val t = tabFor(session) ?: return
                t.url = url ?: ""
                if (t === currentTab) updateToolbar()
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                tabFor(session)?.let { it.canGoBack = canGoBack; if (it === currentTab) updateToolbar() }
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                tabFor(session)?.let { it.canGoForward = canGoForward; if (it === currentTab) updateToolbar() }
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> =
                GeckoResult.fromValue(adoptTab(uri).session)
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                tabFor(session)?.let { it.progress = 5; if (it === currentTab) updateToolbar() }
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                tabFor(session)?.let { it.progress = progress; if (it === currentTab) updateToolbar() }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                val t = tabFor(session) ?: return
                t.progress = 100
                if (success) store.addHistory(t.title, t.url)
                if (t === currentTab) updateToolbar()
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                tabFor(session)?.let { it.title = title ?: ""; renderTabs() }
            }

            override fun onCloseRequest(session: GeckoSession) {
                val i = tabs.indexOfFirst { it.session === session }
                if (i >= 0) closeTab(i)
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) = setFullScreen(fullScreen)

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) =
                handleDownload(response)

            override fun onCrash(session: GeckoSession) = recover(session)
            override fun onKill(session: GeckoSession) = recover(session)
        }

        session.promptDelegate = prompts
        session.selectionActionDelegate = BasicSelectionActionDelegate(this)
        wireBridge(session)
        extensions.values.forEach { wireExtensionToSession(it, session) }
    }

    /** Replaces a crashed/killed tab session with a fresh one at the same URL. */
    private fun recover(session: GeckoSession) {
        val t = tabFor(session) ?: return
        if (geckoView.session === session) geckoView.releaseSession()
        ports.remove(session)
        session.close()
        t.session = GeckoSession(newSessionSettings())
        wireSession(t.session)
        t.session.open(runtime)
        t.session.loadUri(t.url.ifBlank { store.home })
        if (t === currentTab) selectTab(current)
    }

    private fun setFullScreen(on: Boolean) {
        fullScreen = on
        val v = if (on) View.GONE else View.VISIBLE
        tabBar.visibility = v
        toolbar.visibility = v
        findViewById<View>(R.id.bookmarksScroll).visibility = v
        progress.visibility = if (on) View.GONE else View.INVISIBLE
        claudePanel.visibility = if (on || !store.claudeOpen) View.GONE else View.VISIBLE
        if (!on) updateToolbar()
    }

    // ------------------------------------------------------------------ Claude panel

    private fun setUpClaudePanel() {
        claudeSession = GeckoSession(
            GeckoSessionSettings.Builder()
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build()
        )
        claudeSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
            // Sign-in pop-ups and links from Claude open as normal tabs.
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> =
                GeckoResult.fromValue(adoptTab(uri).session)
        }
        claudeSession.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onExternalResponse(session: GeckoSession, response: WebResponse) =
                handleDownload(response)

            override fun onCrash(session: GeckoSession) = restartClaude()
            override fun onKill(session: GeckoSession) = restartClaude()
        }
        claudeSession.promptDelegate = prompts
        claudeSession.selectionActionDelegate = BasicSelectionActionDelegate(this)
        wireBridge(claudeSession)
        claudeSession.open(runtime)
        claudeSession.loadUri(CLAUDE_URL)
        claudeView.setSession(claudeSession)
        applyClaudeWidth()
        setClaudeOpen(store.claudeOpen)
    }

    private fun restartClaude() {
        claudeView.releaseSession()
        ports.remove(claudeSession)
        claudeSession.close()
        setUpClaudePanel()
    }

    private fun setClaudeOpen(open: Boolean) {
        store.claudeOpen = open
        claudePanel.visibility = if (open) View.VISIBLE else View.GONE
    }

    private fun applyClaudeWidth() {
        claudePanel.layoutParams = claudePanel.layoutParams.apply {
            width = dp(if (store.claudeWide) 720 else 460)
        }
        findViewById<TextView>(R.id.btnClaudeWide).text = if (store.claudeWide) "Narrower" else "Wider"
    }

    /** Sends the selected text (or the page link if nothing is selected) to the Claude panel. */
    private fun sendToClaude() {
        val tab = currentTab ?: return
        val port = ports[tab.session]
        if (port == null) {
            deliverToClaude(formatShare("", tab.title, tab.url))
            return
        }
        pendingSend = true
        port.postMessage(JSONObject().put("type", "getSelection"))
        handler.postDelayed({
            if (pendingSend) {
                pendingSend = false
                deliverToClaude(formatShare("", tab.title, tab.url))
            }
        }, 800)
    }

    private fun formatShare(selection: String, title: String, url: String): String {
        val sel = selection.trim()
        return if (sel.isEmpty()) {
            "$title\n$url\n\n"
        } else {
            sel.lines().joinToString("\n") { "> $it" } + "\n\nFrom: $title — $url\n\n"
        }
    }

    private fun deliverToClaude(text: String) {
        setClaudeOpen(true)
        val port = ports[claudeSession]
        if (port != null) {
            port.postMessage(JSONObject().put("type", "insert").put("text", text))
        } else {
            copyToClipboard(text)
            toast("Copied. Paste it into Claude.")
        }
    }

    // ------------------------------------------------------------------ bridge add-on

    private fun wireBridge(session: GeckoSession) {
        val ext = bridge ?: return
        session.webExtensionController.setMessageDelegate(ext, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                ports[session] = port
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) =
                        handleBridgeMessage(message)

                    override fun onDisconnect(port: WebExtension.Port) {
                        if (ports[session] === port) ports.remove(session)
                    }
                })
            }
        }, "browser")
    }

    private fun handleBridgeMessage(message: Any) {
        val msg = message as? JSONObject ?: return
        when (msg.optString("type")) {
            "selection" -> if (pendingSend) {
                pendingSend = false
                deliverToClaude(formatShare(msg.optString("text"), msg.optString("title"), msg.optString("url")))
            }
            "inserted" -> if (!msg.optBoolean("ok")) {
                copyToClipboard(msg.optString("text"))
                toast("Couldn't find Claude's message box. Copied instead.")
            }
        }
    }

    // ------------------------------------------------------------------ add-ons

    private fun setUpAddonController() {
        val controller = runtime.webExtensionController

        controller.promptDelegate = object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                dataCollectionPermissions: Array<String>
            ): GeckoResult<WebExtension.PermissionPromptResponse> {
                val r = Reply<WebExtension.PermissionPromptResponse>()
                val name = extension.metaData.name ?: extension.id
                val details = (permissions.toList() + origins.toList())
                    .joinToString("\n") { "• $it" }
                    .ifBlank { "No special permissions." }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Add $name?")
                    .setMessage("It will be able to:\n\n$details")
                    .setPositiveButton("Add") { _, _ ->
                        r.send(WebExtension.PermissionPromptResponse(true, false, false))
                    }
                    .setNegativeButton("Cancel") { _, _ ->
                        r.send(WebExtension.PermissionPromptResponse(false, false, false))
                    }
                    .setOnCancelListener { r.send(WebExtension.PermissionPromptResponse(false, false, false)) }
                    .show()
                return r.result
            }

            override fun onUpdatePrompt(
                extension: WebExtension,
                newPermissions: Array<String>,
                newOrigins: Array<String>,
                newDataCollectionPermissions: Array<String>
            ): GeckoResult<AllowOrDeny> = GeckoResult.allow()

            override fun onOptionalPrompt(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                dataCollectionPermissions: Array<String>
            ): GeckoResult<AllowOrDeny> {
                val r = Reply<AllowOrDeny>()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("${extension.metaData.name} wants more access")
                    .setMessage((permissions.toList() + origins.toList()).joinToString("\n") { "• $it" })
                    .setPositiveButton("Allow") { _, _ -> r.send(AllowOrDeny.ALLOW) }
                    .setNegativeButton("Deny") { _, _ -> r.send(AllowOrDeny.DENY) }
                    .setOnCancelListener { r.send(AllowOrDeny.DENY) }
                    .show()
                return r.result
            }
        }

        controller.setAddonManagerDelegate(object : WebExtensionController.AddonManagerDelegate {
            override fun onInstalled(extension: WebExtension) = runOnUiThread { attachExtension(extension) }
            override fun onEnabled(extension: WebExtension) = runOnUiThread { attachExtension(extension) }
            override fun onDisabled(extension: WebExtension) = runOnUiThread { detachExtension(extension.id) }
            override fun onUninstalled(extension: WebExtension) = runOnUiThread { detachExtension(extension.id) }
        })
    }

    private val actionDelegate = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            val merged = if (session == null) {
                defaultActions[extension.id] = action
                action
            } else {
                if (session !== currentTab?.session) return
                defaultActions[extension.id]?.let { action.withDefault(it) } ?: action
            }
            runOnUiThread { showActionButton(extension, merged) }
        }

        override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action) =
            openPopup(extension)

        override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action) =
            openPopup(extension)
    }

    private val extTabDelegate = object : WebExtension.TabDelegate {
        override fun onNewTab(
            source: WebExtension, createDetails: WebExtension.CreateTabDetails
        ): GeckoResult<GeckoSession> = GeckoResult.fromValue(adoptTab(createDetails.url).session)

        override fun onOpenOptionsPage(source: WebExtension) {
            source.metaData.optionsPageUrl?.let { openTab(it) }
        }
    }

    private val sessionTabDelegate = object : WebExtension.SessionTabDelegate {
        override fun onCloseTab(source: WebExtension?, session: GeckoSession): GeckoResult<AllowOrDeny> {
            val i = tabs.indexOfFirst { it.session === session }
            if (i >= 0) closeTab(i)
            return GeckoResult.allow()
        }
    }

    private fun attachExtension(ext: WebExtension) {
        if (ext.id == BRIDGE_ID) return
        extensions[ext.id] = ext
        ext.setActionDelegate(actionDelegate)
        ext.setTabDelegate(extTabDelegate)
        tabs.forEach { wireExtensionToSession(ext, it.session) }
    }

    private fun wireExtensionToSession(ext: WebExtension, session: GeckoSession) {
        if (ext.id == BRIDGE_ID) return
        session.webExtensionController.setTabDelegate(ext, sessionTabDelegate)
    }

    private fun detachExtension(id: String) {
        extensions.remove(id)
        defaultActions.remove(id)
        actionButtons.remove(id)?.let { extActions.removeView(it) }
    }

    private fun showActionButton(ext: WebExtension, action: WebExtension.Action) {
        if (!ext.metaData.enabled) return
        val button = actionButtons.getOrPut(ext.id) {
            ImageButton(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                setPadding(dp(8), dp(8), dp(8), dp(8))
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(0)
                extActions.addView(this)
            }
        }
        button.contentDescription = action.title ?: ext.metaData.name
        button.tag = action
        button.setOnClickListener { action.click() }
        (action.icon ?: ext.metaData.icon)?.getBitmap(dp(24))?.accept({ bmp ->
            runOnUiThread { if (bmp != null) button.setImageBitmap(bmp) }
        }, { })
    }

    /** Shows an add-on's toolbar pop-up (e.g. uBlock's on/off switch) in a dialog. */
    private fun openPopup(ext: WebExtension): GeckoResult<GeckoSession> {
        val session = GeckoSession()
        val view = GeckoView(this)
        val dialog = Dialog(this)
        dialog.setContentView(view)
        dialog.setTitle(ext.metaData.name)
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) = dialog.dismiss()
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                dialog.dismiss()
                return GeckoResult.fromValue(adoptTab(uri).session)
            }
        }
        session.promptDelegate = prompts
        session.open(runtime)
        view.setSession(session)
        dialog.setOnDismissListener {
            view.releaseSession()
            session.close()
        }
        dialog.show()
        dialog.window?.setLayout(dp(420), dp(600))
        return GeckoResult.fromValue(session)
    }

    private fun showAddonsManager() {
        runtime.webExtensionController.list().accept({ list ->
            runOnUiThread { buildAddonsDialog(list.orEmpty().filter { it.id != BRIDGE_ID }) }
        }, { err -> runOnUiThread { toast("Couldn't list add-ons: ${err?.message}") } })
    }

    private fun buildAddonsDialog(list: List<WebExtension>) {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        var dialog: AlertDialog? = null

        if (list.isEmpty()) {
            column.addView(TextView(this).apply {
                text = "No add-ons yet. Tap \"Get add-ons\" to browse Firefox's add-on site, " +
                    "then open an add-on's page and choose \"Download file\" or \"Add to Firefox\"."
                setTextColor(getColor(R.color.subtext))
                setPadding(0, dp(8), 0, dp(8))
            })
        }

        list.forEach { ext ->
            val meta = ext.metaData
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(TextView(this).apply {
                text = "${meta.name ?: ext.id}  ${meta.version ?: ""}"
                setTextColor(getColor(R.color.text))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            top.addView(Switch(this).apply {
                isChecked = meta.enabled
                setOnCheckedChangeListener { _, on ->
                    val c = runtime.webExtensionController
                    val src = WebExtensionController.EnableSource.USER
                    (if (on) c.enable(ext, src) else c.disable(ext, src)).accept({ updated ->
                        runOnUiThread {
                            if (updated != null) {
                                if (on) attachExtension(updated) else detachExtension(updated.id)
                            }
                        }
                    }, { err -> runOnUiThread { toast("Failed: ${err?.message}") } })
                }
            })
            row.addView(top)

            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun btn(label: String, onClick: () -> Unit) = buttons.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { onClick() }
            })
            btn("Open") {
                val action = defaultActions[ext.id]
                if (action != null) { dialog?.dismiss(); action.click() }
                else toast("This add-on has no pop-up. It works automatically.")
            }
            if (meta.optionsPageUrl != null) btn("Settings") {
                dialog?.dismiss(); openTab(meta.optionsPageUrl!!)
            }
            btn("Remove") {
                runtime.webExtensionController.uninstall(ext).accept({
                    runOnUiThread {
                        detachExtension(ext.id)
                        toast("Removed ${meta.name}")
                        dialog?.dismiss()
                        showAddonsManager()
                    }
                }, { err -> runOnUiThread { toast("Failed: ${err?.message}") } })
            }
            row.addView(buttons)
            column.addView(row)
        }

        dialog = AlertDialog.Builder(this)
            .setTitle("Add-ons")
            .setView(ScrollView(this).apply { addView(column) })
            .setPositiveButton("Get add-ons") { _, _ -> openTab(AMO_URL) }
            .setNeutralButton("Install .xpi file") { _, _ -> pickXpi() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun installExtension(uri: String) {
        toast("Installing add-on…")
        runtime.webExtensionController.install(uri).accept({ ext ->
            runOnUiThread {
                ext?.let {
                    attachExtension(it)
                    toast("Installed ${it.metaData.name}")
                }
            }
        }, { err ->
            Log.e(TAG, "Install failed", err)
            runOnUiThread { toast("Add-on not installed: ${err?.message ?: "cancelled"}") }
        })
    }

    private fun pickXpi() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_XPI)
    }

    private fun installFromFile(uri: Uri) {
        thread {
            try {
                val out = File(cacheDir, "addon-${System.currentTimeMillis()}.xpi")
                contentResolver.openInputStream(uri)!!.use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
                runOnUiThread { installExtension(Uri.fromFile(out).toString()) }
            } catch (e: Exception) {
                runOnUiThread { toast("Couldn't read that file: ${e.message}") }
            }
        }
    }

    // ------------------------------------------------------------------ downloads

    private fun header(response: WebResponse, name: String): String? =
        response.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun handleDownload(response: WebResponse) {
        val mime = header(response, "Content-Type")?.substringBefore(';')?.trim()
        if (mime == "application/x-xpinstall" || response.uri.substringBefore('?').endsWith(".xpi")) {
            try { response.body?.close() } catch (_: Exception) {}
            installExtension(response.uri)
            return
        }
        val body = response.body ?: return
        val name = URLUtil.guessFileName(response.uri, header(response, "Content-Disposition"), mime)
        toast("Downloading $name…")
        thread {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime ?: "application/octet-stream")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val target = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
                contentResolver.openOutputStream(target)!!.use { out -> body.use { it.copyTo(out) } }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                contentResolver.update(target, values, null, null)
                runOnUiThread { toast("Saved $name to Downloads") }
            } catch (e: Exception) {
                Log.e(TAG, "Download failed", e)
                runOnUiThread { toast("Download failed: ${e.message}") }
            }
        }
    }

    // ------------------------------------------------------------------ menu

    private fun showMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, "New tab")
        menu.menu.add(0, 2, 1, "Bookmarks")
        menu.menu.add(0, 3, 2, "History")
        menu.menu.add(0, 4, 3, "Add-ons")
        menu.menu.add(0, 5, 4, "Desktop site").apply { isCheckable = true; isChecked = store.desktopMode }
        menu.menu.add(0, 6, 5, "Copy link")
        menu.menu.add(0, 7, 6, "Set this page as home")
        menu.menu.add(0, 8, 7, "Clear browsing data")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> openTab(store.home)
                2 -> showEntries("Bookmarks", store.bookmarks(), allowRemove = true)
                3 -> showEntries("History", store.history(), allowRemove = false)
                4 -> showAddonsManager()
                5 -> toggleDesktop()
                6 -> currentTab?.let { copyToClipboard(it.url); toast("Link copied") }
                7 -> currentTab?.let { store.home = it.url; toast("Home page set") }
                8 -> confirmClearData()
            }
            true
        }
        menu.show()
    }

    private fun toggleDesktop() {
        store.desktopMode = !store.desktopMode
        val desktop = store.desktopMode
        tabs.forEach {
            it.session.settings.userAgentMode =
                if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            it.session.settings.viewportMode =
                if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        }
        currentTab?.session?.reload()
        toast(if (desktop) "Desktop sites on" else "Mobile sites on")
    }

    private fun showEntries(title: String, entries: List<Store.Entry>, allowRemove: Boolean) {
        if (entries.isEmpty()) { toast("No $title yet"); return }
        val labels = entries.map { "${it.title}\n${it.url}" }.toTypedArray()
        val b = AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, which -> load(entries[which].url) }
            .setNegativeButton("Close", null)
        if (allowRemove) {
            b.setNeutralButton("Remove one…") { _, _ ->
                AlertDialog.Builder(this).setTitle("Remove bookmark")
                    .setItems(labels) { _, which ->
                        store.removeBookmark(entries[which].url); updateToolbar(); renderBookmarks()
                    }
                    .show()
            }
        } else {
            b.setNeutralButton("Clear history") { _, _ -> store.clearHistory(); toast("History cleared") }
        }
        b.show()
    }

    private fun confirmClearData() {
        AlertDialog.Builder(this)
            .setTitle("Clear browsing data?")
            .setMessage("Signs you out of sites (including Claude) and clears cookies, cache and history.")
            .setPositiveButton("Clear") { _, _ ->
                runtime.storageController.clearData(StorageController.ClearFlags.ALL)
                store.clearHistory()
                toast("Cleared")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------ helpers

    private fun copyToClipboard(text: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Lumen", text))
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(urlBar.windowToken, 0)
        urlBar.clearFocus()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "Lumen"
        private const val BRIDGE_ID = "bridge@lumen.browser"
        private const val CLAUDE_URL = "https://claude.ai/new"
        private const val AMO_URL = "https://addons.mozilla.org/android/"
        private const val REQ_XPI = 4102
    }
}
