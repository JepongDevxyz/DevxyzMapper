package com.jepongdevxyz.devxyzmapper

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.HttpAuthHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * DevxyzMapper browser (v1.2.0) — Chrome-like, direct browsing for
 * users. Each user browses on their OWN device with their OWN
 * separate URnetwork account winner; no shared key, no built-in
 * proxy credentials.
 *
 * Routing honesty: the pill always names the real route — Demo,
 * Direct, or the applied winner. It never says Protected. Winner
 * routing uses androidx.webkit ProxyController; if the device
 * WebView does not support proxy override, the exact reason goes to
 * Diagnostics and browsing stays clearly-labelled Direct.
 */
class BrowserController(
    private val activity: Activity,
    private val prefs: SharedPreferences,
    private val secure: SecureStore,
    private val tokens: () -> Tokens,
    private val demo: () -> Boolean,
    private val liveWinner: () -> JSONObject?,
    private val toast: (String) -> Unit,
    private val copy: (String) -> Unit,
    private val diag: (String) -> Unit
) {
    private val t: Tokens get() = tokens()
    private fun dp(v: Int): Int =
        (v * activity.resources.displayMetrics.density).toInt()

    class Tab(val id: Int, val web: WebView, val incognito: Boolean) {
        var title: String = "New tab"
        var url: String = "about:blank"
    }

    private val tabs = mutableListOf<Tab>()
    private var activeId = -1
    private var nextId = 1
    private var proxyApplied = false
    private var proxyHost: String? = null
    private var proxyToken: String? = null
    private var loading = false
    private var defaultUa: String? = null

    // Views rebuilt on each view() call; WebViews themselves persist.
    private var pillView: TextView? = null
    private var titleView: TextView? = null
    private var addressView: EditText? = null
    private var progressView: ProgressBar? = null
    private var webBox: FrameLayout? = null
    private var panelBox: FrameLayout? = null
    private var findBar: LinearLayout? = null
    private var tabCountView: TextView? = null
    private var reloadIcon: ImageView? = null

    private val active: Tab? get() = tabs.firstOrNull { it.id == activeId }
    private val desktop: Boolean get() = prefs.getBoolean("browser_desktop", false)
    private val routeMode: String
        get() = prefs.getString("browser_route", "winner") ?: "winner"

    // ------------------------------------------------------------ helpers

    private fun bg(color: Int, radius: Int = 14, stroke: Int? = null) =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun text(s: String, size: Float, color: Int,
                     bold: Boolean = false) = TextView(activity).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(0f, 1.15f)
    }

    private fun iconBtn(res: Int, desc: String,
                        onClick: () -> Unit): ImageView =
        ImageView(activity).apply {
            setImageResource(res); contentDescription = desc
            imageTintList =
                android.content.res.ColorStateList.valueOf(t.ink)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { onClick() }
        }

    private fun row(vararg views: View) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }

    private fun menuButton(label: String, onClick: () -> Unit) =
        Button(activity).apply {
            text = label; textSize = 14f; isAllCaps = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(t.ink); background = bg(t.card, 12, t.line)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(50))
                .apply { bottomMargin = dp(8) }
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { onClick() }
        }

    // ------------------------------------------------------------ routing

    /**
     * Apply or clear the winner proxy override. Called whenever the
     * browser opens or route/demo/winner state may have changed.
     * The pill only claims winner routing after the platform
     * confirms the override.
     */
    fun refreshRoute() {
        val winner = if (demo()) null else liveWinner()
        val parsed = if (winner == null) null
            else MapperLogic.parseWinnerProxy(
                secure.get(SecureStore.WINNER_URL))
        val wantProxy = !demo() && routeMode != "direct" &&
            winner != null && parsed != null
        if (!wantProxy) {
            clearProxy(when {
                demo() -> "demo mode: browser Direct, winner routing off"
                routeMode == "direct" ->
                    "route mode Direct (pinili ng user)"
                winner == null -> "walang live winner: browser Direct"
                else -> "winner URL hindi ma-parse: browser Direct"
            })
            return
        }
        if (!WebViewFeature.isFeatureSupported(
                WebViewFeature.PROXY_OVERRIDE)) {
            proxyApplied = false
            diag("browser: WebView proxy override hindi supported " +
                "sa device na ito; Direct browsing, naka-label")
            paintPill(); return
        }
        val (host, port, token) = parsed!!
        proxyHost = host; proxyToken = token
        val config = ProxyConfig.Builder()
            .addProxyRule("https://$host:$port")
            .addBypassRule("api.bringyour.com")
            .build()
        ProxyController.getInstance().setProxyOverride(
            config, Executors.newSingleThreadExecutor()) {
            activity.runOnUiThread {
                proxyApplied = true
                diag("browser: winner proxy override applied " +
                    "(${MapperLogic.maskProxy(
                        secure.get(SecureStore.WINNER_URL))})")
                paintPill()
            }
        }
    }

    private fun clearProxy(reason: String) {
        proxyApplied = false; proxyHost = null; proxyToken = null
        if (WebViewFeature.isFeatureSupported(
                WebViewFeature.PROXY_OVERRIDE)) {
            ProxyController.getInstance().clearProxyOverride(
                Executors.newSingleThreadExecutor()) {
                activity.runOnUiThread { paintPill() }
            }
        }
        diag("browser: $reason")
        paintPill()
    }

    private fun pillLabel(): String {
        val w = if (demo()) null else liveWinner()
        return MapperLogic.routeLabel(demo(),
            w?.optString("country")?.ifEmpty { null },
            w?.optString("tier")?.ifEmpty { null },
            proxyApplied, routeMode)
    }

    private fun paintPill() {
        pillView?.apply {
            text = pillLabel()
            val winnerRoute = proxyApplied && !demo()
            setTextColor(if (winnerRoute) t.residential
                else if (demo()) t.carrier else t.muted)
            background = bg(t.chip, 999)
        }
        tabCountView?.text = tabs.size.toString()
    }

    /** Measured exit IP through the current route, or exact failure. */
    private fun checkExitIp() {
        toast("Sinusukat ang exit IP…")
        val winner = if (demo()) null else liveWinner()
        val parsed = if (proxyApplied && winner != null)
            MapperLogic.parseWinnerProxy(secure.get(SecureStore.WINNER_URL))
            else null
        thread {
            try {
                val ip = if (parsed != null) {
                    ProxyProbe.exitIp(parsed.first, parsed.second,
                        parsed.third).first
                } else {
                    val conn = URL("https://api.ipify.org?format=json")
                        .openConnection() as HttpURLConnection
                    conn.connectTimeout = 10000; conn.readTimeout = 15000
                    val body = conn.inputStream.bufferedReader()
                        .use { it.readText() }
                    JSONObject(body).optString("ip")
                }
                if (ip.isEmpty()) throw IllegalStateException(
                    "ipify: walang IP sa response")
                val route = if (parsed != null)
                    "winner exit (sinukat via proxy)" else "Direct exit"
                diag("browser exit check: $ip ($route)")
                activity.runOnUiThread {
                    toast("Exit IP: $ip • $route")
                }
            } catch (e: Exception) {
                diag("browser exit check failed: ${e.message}")
                activity.runOnUiThread {
                    toast("Exit check failed: ${e.message}")
                }
            }
        }
    }

    // ------------------------------------------------------------ tabs

    private fun newTab(incognito: Boolean, url: String? = null): Tab {
        val web = WebView(activity)
        if (defaultUa == null) defaultUa = web.settings.userAgentString
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = !incognito
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            if (incognito) cacheMode = WebSettings.LOAD_NO_CACHE
            userAgentString = if (desktop) DESKTOP_UA else defaultUa
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(
            web, !incognito)
        val tab = Tab(nextId++, web, incognito)
        web.webViewClient = clientFor(tab)
        web.webChromeClient = chromeFor(tab)
        web.setDownloadListener(downloadListener(tab))
        tabs.add(tab); activeId = tab.id
        web.loadUrl(url ?: HOME)
        return tab
    }

    private fun closeTab(tab: Tab) {
        tabs.remove(tab)
        if (tab.incognito) {
            // Incognito cleanup: cache/history/form data wiped and
            // session cookies removed (CookieManager is app-global,
            // so this also drops other tabs' session cookies —
            // stated in the menu note, never hidden).
            tab.web.clearCache(true)
            tab.web.clearHistory()
            tab.web.clearFormData()
            CookieManager.getInstance().removeSessionCookies(null)
            diag("browser: incognito tab closed, cache/history/" +
                "session cookies cleared")
        }
        (tab.web.parent as? FrameLayout)?.removeView(tab.web)
        tab.web.destroy()
        if (tabs.isEmpty()) newTab(false)
        if (activeId == tab.id) activeId = tabs.last().id
        attachActive(); paintChrome()
    }

    private fun attachActive() {
        val box = webBox ?: return
        box.removeAllViews()
        active?.let { tab ->
            (tab.web.parent as? FrameLayout)?.removeView(tab.web)
            box.addView(tab.web, FrameLayout.LayoutParams(
                MATCH_PARENT, MATCH_PARENT))
        }
    }

    private fun clientFor(tab: Tab) = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (url.startsWith("http://") || url.startsWith("https://") ||
                url.startsWith("about:")) return false
            return try {
                activity.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                true
            } catch (e: Exception) {
                toast("Hindi mabuksan ang link: $url")
                true
            }
        }

        override fun onPageStarted(view: WebView, url: String,
                                   favicon: android.graphics.Bitmap?) {
            if (tab.id == activeId) {
                loading = true; paintChrome()
                if (addressView?.hasFocus() != true)
                    addressView?.setText(url)
            }
            tab.url = url
        }

        override fun onPageFinished(view: WebView, url: String) {
            tab.url = url
            tab.title = view.title ?: url
            if (tab.id == activeId) { loading = false; paintChrome() }
            if (MapperLogic.mayRecordHistory(tab.incognito, url)) {
                recordHistory(tab.title, url)
            }
        }

        override fun onReceivedError(view: WebView,
                                     request: WebResourceRequest,
                                     error: WebResourceError) {
            if (request.isForMainFrame) {
                diag("browser load error: ${error.description} " +
                    "(${request.url}) route=${pillLabel()}")
                if (tab.id == activeId) {
                    loading = false; paintChrome()
                    toast("Hindi ma-load: ${error.description}")
                }
            }
        }

        override fun onReceivedHttpAuthRequest(
            view: WebView, handler: HttpAuthHandler,
            host: String, realm: String) {
            // Winner proxy auth: token is the proxy username.
            val token = proxyToken
            if (proxyApplied && host == proxyHost && token != null) {
                handler.proceed(token, "")
            } else {
                handler.cancel()
                toast("Site login hindi sinusuportahan dito: $host")
            }
        }
    }

    private fun chromeFor(tab: Tab) = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (tab.id == activeId) {
                progressView?.progress = newProgress
                progressView?.visibility =
                    if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            if (!title.isNullOrEmpty()) tab.title = title
            if (tab.id == activeId) paintChrome()
        }
    }

    private fun downloadListener(tab: Tab) = DownloadListener {
        url, userAgent, contentDisposition, mimeType, _ ->
        try {
            val name = URLUtil.guessFileName(
                url, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url))
                .setMimeType(mimeType)
                .addRequestHeader("User-Agent", userAgent)
                .setTitle(name)
                .setNotificationVisibility(
                    DownloadManager.Request
                        .VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS, name)
            val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE)
                as DownloadManager
            dm.enqueue(request)
            toast("Downloading $name — tingnan ang Downloads folder")
            diag("browser download queued: $name (route=${pillLabel()})")
        } catch (e: Exception) {
            toast("Download failed: ${e.message}")
            diag("browser download failed: ${e.message}")
        }
    }

    // ------------------------------------------------------------ storage

    private fun storedList(key: String): MutableList<JSONObject> {
        val raw = prefs.getString(key, "") ?: ""
        if (raw.isEmpty()) return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getJSONObject(it) }
                .toMutableList()
        } catch (e: Exception) { mutableListOf() }
    }

    private fun saveList(key: String, items: List<JSONObject>) {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    private fun recordHistory(title: String, url: String) {
        val items = storedList("browser_history")
            .filter { it.optString("url") != url }.toMutableList()
        items.add(0, JSONObject().put("title", title).put("url", url)
            .put("ts", System.currentTimeMillis()))
        saveList("browser_history", items.take(100))
    }

    private fun toggleBookmark() {
        val tab = active ?: return
        if (tab.incognito) {
            toast("Incognito: hindi nagse-save ng bookmark")
            return
        }
        val items = storedList("browser_bookmarks")
        val existing = items.firstOrNull {
            it.optString("url") == tab.url }
        if (existing != null) {
            items.remove(existing)
            toast("Bookmark tinanggal")
        } else {
            items.add(0, JSONObject().put("title", tab.title)
                .put("url", tab.url))
            toast("Bookmark saved • Powered by Jepong Devxyz")
        }
        saveList("browser_bookmarks", items)
    }

    // ------------------------------------------------------------ view

    fun view(): View {
        if (tabs.isEmpty()) newTab(false)
        refreshRoute()

        val rootFrame = FrameLayout(activity)
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(t.bg)
        }
        rootFrame.addView(col, FrameLayout.LayoutParams(
            MATCH_PARENT, MATCH_PARENT))

        // Connection pill + page title (real route, never "Protected")
        pillView = text(pillLabel(), 11.5f, t.muted, true).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = bg(t.chip, 999)
        }
        titleView = text(active?.title ?: "", 13f, t.muted).apply {
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(10) }
        }
        val pillRow = row(pillView!!, titleView!!).apply {
            setPadding(dp(14), dp(10), dp(14), dp(6))
        }
        col.addView(pillRow)

        // Address / search bar (Chrome-like)
        val lock = ImageView(activity).apply {
            setImageResource(R.drawable.ic_lock)
            imageTintList =
                android.content.res.ColorStateList.valueOf(t.muted)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        addressView = EditText(activity).apply {
            hint = "Mag-search o mag-type ng URL"
            setText(active?.url?.takeIf { it != "about:blank" } ?: "")
            setTextColor(t.ink); setHintTextColor(t.muted)
            textSize = 14f; maxLines = 1
            background = null
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(8) }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    go(text.toString()); true
                } else false
            }
        }
        val star = iconBtn(R.drawable.ic_star, "Bookmark") {
            toggleBookmark()
        }
        val addressRow = row(lock, addressView!!, star).apply {
            background = bg(t.cardMuted, 999, t.line)
            setPadding(dp(14), dp(2), dp(4), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT).apply {
                leftMargin = dp(12); rightMargin = dp(12)
                bottomMargin = dp(8)
            }
        }
        col.addView(addressRow)

        progressView = ProgressBar(activity, null,
            android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(3))
        }
        col.addView(progressView)

        webBox = FrameLayout(activity)
        col.addView(webBox, LinearLayout.LayoutParams(
            MATCH_PARENT, 0, 1f))
        attachActive()

        // Find-in-page bar (hidden until menu -> Find)
        findBar = buildFindBar()
        findBar!!.visibility = View.GONE
        col.addView(findBar)

        // Bottom toolbar: back / forward / reload-stop / tabs / menu
        reloadIcon = iconBtn(R.drawable.ic_rotate, "Reload or stop") {
            val web = active?.web ?: return@iconBtn
            if (loading) web.stopLoading() else web.reload()
        }
        tabCountView = text(tabs.size.toString(), 13f, t.ink, true)
            .apply {
                background = bg(t.cardMuted, 8, t.line)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { showPanel("tabs") }
            }
        val toolbar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(t.card)
            setPadding(dp(6), dp(4), dp(6), dp(6))
        }
        toolbar.addView(iconBtn(R.drawable.ic_arrow_left, "Back") {
            active?.web?.let { if (it.canGoBack()) it.goBack() }
        })
        toolbar.addView(iconBtn(R.drawable.ic_arrow_right, "Forward") {
            active?.web?.let { if (it.canGoForward()) it.goForward() }
        })
        toolbar.addView(reloadIcon)
        toolbar.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        toolbar.addView(tabCountView)
        toolbar.addView(iconBtn(R.drawable.ic_plus, "New tab") {
            newTab(false); attachActive(); paintChrome()
        })
        toolbar.addView(iconBtn(R.drawable.ic_more, "Menu") {
            showPanel("menu")
        })
        col.addView(toolbar)

        panelBox = FrameLayout(activity).apply {
            visibility = View.GONE
            setBackgroundColor(t.bg)
        }
        rootFrame.addView(panelBox, FrameLayout.LayoutParams(
            MATCH_PARENT, MATCH_PARENT))

        paintPill(); paintChrome()
        return rootFrame
    }

    private fun buildFindBar(): LinearLayout {
        val field = EditText(activity).apply {
            hint = "Find in page"
            setTextColor(t.ink); setHintTextColor(t.muted)
            textSize = 14f; maxLines = 1; background = null
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(12) }
            setOnEditorActionListener { _, _, _ ->
                active?.web?.findAllAsync(text.toString()); true
            }
        }
        val count = text("", 12f, t.muted)
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(t.card)
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        bar.addView(field); bar.addView(count)
        bar.addView(iconBtn(R.drawable.ic_arrow_left, "Previous match") {
            active?.web?.findNext(false)
        })
        bar.addView(iconBtn(R.drawable.ic_arrow_right, "Next match") {
            active?.web?.findNext(true)
        })
        bar.addView(iconBtn(R.drawable.ic_x, "Close find") {
            active?.web?.clearMatches()
            findBar?.visibility = View.GONE
        })
        return bar
    }

    private fun paintChrome() {
        titleView?.text = active?.let {
            (if (it.incognito) "Incognito • " else "") + it.title
        } ?: ""
        if (addressView?.hasFocus() != true) {
            addressView?.setText(
                active?.url?.takeIf { it != "about:blank" } ?: "")
        }
        reloadIcon?.setImageResource(
            if (loading) R.drawable.ic_x else R.drawable.ic_rotate)
        paintPill()
    }

    private fun go(input: String) {
        val url = MapperLogic.normalizeAddress(input)
        active?.web?.loadUrl(url)
        addressView?.clearFocus()
    }

    fun onBackPressed(): Boolean {
        if (panelBox?.visibility == View.VISIBLE) {
            panelBox?.visibility = View.GONE; return true
        }
        val web = active?.web ?: return false
        if (web.canGoBack()) { web.goBack(); return true }
        return false
    }

    // ------------------------------------------------------------ panels

    private fun showPanel(kind: String) {
        val box = panelBox ?: return
        box.removeAllViews()
        val scroll = ScrollView(activity)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(24))
        }
        scroll.addView(page)
        box.addView(scroll, FrameLayout.LayoutParams(
            MATCH_PARENT, MATCH_PARENT))
        box.visibility = View.VISIBLE

        val titles = mapOf("menu" to "Browser menu", "tabs" to "Tabs",
            "history" to "History", "bookmarks" to "Bookmarks")
        page.addView(row(
            text(titles[kind] ?: kind, 18f, t.ink, true).apply {
                layoutParams =
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            },
            iconBtn(R.drawable.ic_x, "Close") {
                box.visibility = View.GONE
            }))
        page.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(10))
        })

        when (kind) {
            "menu" -> menuPanel(page)
            "tabs" -> tabsPanel(page)
            "history" -> listPanel(page, "browser_history",
                "Walang history pa. Incognito tabs hindi nagse-save.")
            "bookmarks" -> listPanel(page, "browser_bookmarks",
                "Walang bookmark pa. I-tap ang star sa address bar.")
        }
    }

    private fun menuPanel(page: LinearLayout) {
        val tab = active
        page.addView(text("Route: ${pillLabel()}", 13.5f, t.ink, true))
        page.addView(text(
            "Winner routing lang pag live mode + may winner + " +
                "supported ang WebView proxy override. Kung hindi, " +
                "Direct ang browsing at naka-label — walang fake " +
                "Protected.", 12.5f, t.muted)
            .apply { setPadding(0, dp(4), 0, dp(12)) })
        page.addView(menuButton("Check exit IP (sinukat)") {
            panelBox?.visibility = View.GONE; checkExitIp()
        })
        page.addView(menuButton(
            if (routeMode == "direct")
                "Route: Direct — i-tap para winner route"
            else "Route: Winner — i-tap para Direct") {
            prefs.edit().putString("browser_route",
                if (routeMode == "direct") "winner" else "direct")
                .apply()
            refreshRoute(); showPanel("menu")
        })
        page.addView(menuButton("New tab") {
            newTab(false); attachActive(); paintChrome()
            panelBox?.visibility = View.GONE
        })
        page.addView(menuButton("New incognito tab") {
            newTab(true); attachActive(); paintChrome()
            panelBox?.visibility = View.GONE
            toast("Incognito: walang history/bookmark na ise-save")
        })
        page.addView(menuButton("Tabs (${tabs.size})") {
            showPanel("tabs")
        })
        page.addView(menuButton("History") { showPanel("history") })
        page.addView(menuButton("Bookmarks") { showPanel("bookmarks") })
        page.addView(menuButton(
            if (tab?.incognito == true)
                "Bookmark (incognito: hindi ise-save)"
            else "Bookmark this page") {
            toggleBookmark(); panelBox?.visibility = View.GONE
        })
        page.addView(menuButton(
            if (desktop) "Desktop site: ON — i-tap para mobile"
            else "Desktop site: OFF — i-tap para desktop") {
            prefs.edit().putBoolean("browser_desktop", !desktop).apply()
            tabs.forEach {
                it.web.settings.userAgentString =
                    if (!desktop) DESKTOP_UA else defaultUa
                it.web.reload()
            }
            showPanel("menu")
        })
        page.addView(menuButton("Find in page") {
            panelBox?.visibility = View.GONE
            findBar?.visibility = View.VISIBLE
        })
        page.addView(menuButton("Copy URL") {
            copy(tab?.url ?: ""); toast("URL copied")
            panelBox?.visibility = View.GONE
        })
        page.addView(menuButton("Share URL") {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, tab?.url ?: "")
            }
            activity.startActivity(
                Intent.createChooser(intent, "Share URL"))
            panelBox?.visibility = View.GONE
        })
        page.addView(text(
            "Downloads: diretso sa Downloads folder ng phone, may " +
                "notification. Incognito close: cache, history at " +
                "session cookies nililinis (session cookies ay " +
                "app-global sa Android WebView). File upload sa " +
                "websites hindi pa supported.",
            12.5f, t.muted).apply { setPadding(0, dp(8), 0, 0) })
    }

    private fun tabsPanel(page: LinearLayout) {
        for (tab in tabs.toList()) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(
                    if (tab.id == activeId) t.chip else t.card,
                    16, t.line)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    MATCH_PARENT, WRAP_CONTENT)
                    .apply { bottomMargin = dp(10) }
                setOnClickListener {
                    activeId = tab.id; attachActive(); paintChrome()
                    panelBox?.visibility = View.GONE
                }
            }
            card.addView(row(
                text((if (tab.incognito) "Incognito • " else "") +
                    tab.title, 14f, t.ink, tab.id == activeId).apply {
                    maxLines = 1
                    layoutParams =
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                },
                iconBtn(R.drawable.ic_x, "Close tab") {
                    closeTab(tab); showPanel("tabs")
                }))
            card.addView(text(tab.url, 12f, t.muted)
                .apply { maxLines = 1 })
            page.addView(card)
        }
        page.addView(menuButton("New tab") {
            newTab(false); attachActive(); paintChrome()
            panelBox?.visibility = View.GONE
        })
        page.addView(menuButton("New incognito tab") {
            newTab(true); attachActive(); paintChrome()
            panelBox?.visibility = View.GONE
        })
    }

    private fun listPanel(page: LinearLayout, key: String,
                          emptyText: String) {
        val items = storedList(key)
        if (items.isEmpty()) {
            page.addView(text(emptyText, 13.5f, t.muted))
            return
        }
        for (item in items) {
            val url = item.optString("url")
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(t.card, 16, t.line)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    MATCH_PARENT, WRAP_CONTENT)
                    .apply { bottomMargin = dp(10) }
                setOnClickListener {
                    active?.web?.loadUrl(url)
                    panelBox?.visibility = View.GONE
                }
            }
            card.addView(row(
                text(item.optString("title").ifEmpty { url },
                    14f, t.ink, true).apply {
                    maxLines = 1
                    layoutParams =
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                },
                iconBtn(R.drawable.ic_x, "Delete") {
                    val rest = storedList(key)
                        .filter { it.optString("url") != url }
                    saveList(key, rest)
                    showPanel(if (key == "browser_history")
                        "history" else "bookmarks")
                }))
            card.addView(text(url, 12f, t.muted).apply { maxLines = 1 })
            page.addView(card)
        }
        page.addView(menuButton("Clear all") {
            saveList(key, emptyList())
            showPanel(if (key == "browser_history")
                "history" else "bookmarks")
        })
    }

    companion object {
        private const val HOME = "https://www.google.com"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
