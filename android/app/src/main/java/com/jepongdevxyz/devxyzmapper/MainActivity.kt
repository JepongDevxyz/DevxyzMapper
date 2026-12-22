package com.jepongdevxyz.devxyzmapper

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * DevxyzMapper v1.2.0 — residential line mapper, phone-only screening,
 * Chrome-like browser with honest winner-proxy routing.
 * Separate app from DevxyzHidder: Mapper finds/grades/binds the line,
 * Hidder uses it. Demo mode is ON until a backend is reachable and
 * Jepong turns it off; demo data is labelled on every screen and
 * never claims Connected/Available.
 */
class MainActivity : Activity() {

    private val prefs by lazy { getSharedPreferences("mapper", MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private lateinit var content: FrameLayout
    private var tab = "map"
    private var selectedCountry = "SG"
    private var screenLimit = 8
    private var engine: ScreeningEngine? = null
    private val secure by lazy { SecureStore(this) }
    private val browser by lazy {
        BrowserController(this, prefs, secure, { t }, { demo },
            { liveWinner() }, { toast(it) }, { copy(it) },
            { line ->
                val prev = prefs.getString("browser_diag", "") ?: ""
                prefs.edit().putString("browser_diag",
                    (prev + "\n" + line).trim().takeLast(2000)).apply()
            })
    }

    private val dark: Boolean get() = prefs.getBoolean("dark", true)
    private val demo: Boolean get() = prefs.getBoolean("demo", true)
    private val t: Tokens get() = if (dark) Theme.dark else Theme.light
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
        render()
    }

    override fun onBackPressed() {
        if (tab == "browser" && browser.onBackPressed()) return
        super.onBackPressed()
    }

    // ------------------------------------------------------------ helpers

    private fun bg(color: Int, radius: Int = 16, stroke: Int? = null) =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.15f)
        }

    private fun icon(res: Int, size: Int, color: Int) = ImageView(this).apply {
        setImageResource(res)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        imageTintList = android.content.res.ColorStateList.valueOf(color)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = bg(t.card, 20, t.line)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            .apply { bottomMargin = dp(12) }
    }

    private fun badge(label: String, color: Int): TextView = text(label, 11f, color, true).apply {
        background = bg(t.chip, 999)
        setPadding(dp(10), dp(4), dp(10), dp(4))
    }

    private fun primaryButton(label: String, onClick: () -> Unit) =
        Button(this).apply {
            text = label; textSize = 15f; isAllCaps = false
            setTextColor(t.onAccent); background = bg(t.accent, 14)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(52))
                .apply { topMargin = dp(8) }
            setOnClickListener { onClick() }
        }

    private fun ghostButton(label: String, onClick: () -> Unit) =
        Button(this).apply {
            text = label; textSize = 14f; isAllCaps = false
            setTextColor(t.ink); background = bg(t.cardMuted, 14, t.line)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(48))
                .apply { topMargin = dp(8) }
            setOnClickListener { onClick() }
        }

    private fun row(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            views.forEach { addView(it) }
        }

    private fun spacer(h: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(h))
    }

    private fun toast(msg: String) {
        val toast = Toast.makeText(this, msg, Toast.LENGTH_SHORT)
        toast.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(96))
        toast.show()
    }

    private fun demoBanner(parent: LinearLayout) {
        if (!demo) return
        val b = row(icon(R.drawable.ic_shield, 18, t.carrier),
            text("  DEMO DATA — walang totoong account na nakakabit pa",
                12.5f, t.carrier, true))
        b.background = bg(t.chip, 14)
        b.setPadding(dp(12), dp(10), dp(12), dp(10))
        b.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            .apply { bottomMargin = dp(12) }
        parent.addView(b)
    }


    // ------------------------------------------------------------ live state

    private fun liveWinner(): org.json.JSONObject? {
        val raw = prefs.getString("live_winner", "") ?: ""
        if (raw.isEmpty()) return null
        return try { org.json.JSONObject(raw) } catch (e: Exception) { null }
    }

    private fun liveCandidates(code: String): List<org.json.JSONObject> {
        val raw = prefs.getString("live_candidates_$code", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.getJSONObject(it) }
        } catch (e: Exception) { emptyList() }
    }

    private fun liveCountries(): List<Country> {
        val raw = prefs.getString("live_countries", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Country(o.optString("country_code").uppercase(),
                    o.optString("country"), o.optInt("provider_count"),
                    null, o.optString("location_id"),
                    o.optBoolean("stable"), o.optBoolean("strong_privacy"))
            }.filter { it.code.isNotEmpty() }
                .sortedByDescending { it.providers }
        } catch (e: Exception) { emptyList() }
    }

    // ------------------------------------------------------------ shell

    private fun render() {
        root.setBackgroundColor(t.bg)
        window.statusBarColor = t.bg
        content.removeAllViews()
        if (tab == "browser") {
            content.addView(browser.view())
            if (root.childCount > 1) root.removeViewAt(1)
            root.addView(bottomNav())
            return
        }
        val scroll = ScrollView(this)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(24))
        }
        scroll.addView(page)
        content.addView(scroll)

        // header
        val head = row(icon(R.drawable.ic_pin, 28, t.accent),
            text("  DevxyzMapper", 22f, t.ink, true))
        page.addView(head)
        page.addView(text("Hanap • grade • bind ng residential lines",
            13f, t.muted).apply { setPadding(dp(36), dp(2), 0, dp(14)) })
        demoBanner(page)

        when (tab) {
            "map" -> screenMap(page)
            "country" -> screenCountry(page)
            "screen" -> screenScreening(page)
            "winner" -> screenWinner(page)
            "diag" -> screenDiagnostics(page)
            "settings" -> screenSettings(page)
        }

        // bottom nav (rebuilt each render so theme/tab state stays synced)
        if (root.childCount > 1) root.removeViewAt(1)
        root.addView(bottomNav())
    }

    private fun bottomNav(): LinearLayout {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(t.card)
            setPadding(dp(6), dp(8), dp(6), dp(10))
        }
        val items = listOf(
            Triple("map", R.drawable.ic_map, "Map"),
            Triple("browser", R.drawable.ic_compass, "Browse"),
            Triple("screen", R.drawable.ic_radar, "Screen"),
            Triple("winner", R.drawable.ic_trophy, "Winner"),
            Triple("diag", R.drawable.ic_activity, "Diag"),
            Triple("settings", R.drawable.ic_settings, "Settings")
        )
        for ((id, res, label) in items) {
            val active = tab == id || (id == "map" && tab == "country")
            val color = if (active) t.accent else t.muted
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                setPadding(0, dp(4), 0, dp(2))
                setOnClickListener { tab = id; render() }
            }
            cell.addView(icon(res, 24, color))
            cell.addView(text(label, 11f, color, active))
            nav.addView(cell)
        }
        return nav
    }

    // ------------------------------------------------------------ Map

    private fun screenMap(page: LinearLayout) {
        val win = card()
        if (demo) {
            val w = DemoData.winner(selectedCountry)
            win.addView(row(icon(R.drawable.ic_trophy, 20, t.accent),
                text("  Current winner — ${w.country} (demo)", 15f, t.ink, true)))
            if (w.provider != null) {
                win.addView(spacer(8))
                win.addView(row(badge(Theme.tierLabel(w.tier ?: "unknown"),
                    Theme.tierColor(t, w.tier ?: "unknown")),
                    text("  ${w.city} • ${w.isp}", 14f, t.ink)))
                win.addView(text("Exit ${w.exitIp} • fraud ${w.fraudScore} • ${w.ms} ms",
                    13f, t.muted).apply { setPadding(0, dp(8), 0, 0) })
                win.addView(text(w.proxyMasked ?: "", 13f, t.muted)
                    .apply { setPadding(0, dp(4), 0, 0) })
            }
        } else {
            val w = liveWinner()
            win.addView(row(icon(R.drawable.ic_trophy, 20, t.accent),
                text("  Current winner" +
                    if (w != null) " — ${w.optString("country")}" else "",
                    15f, t.ink, true)))
            if (w != null) {
                win.addView(spacer(8))
                win.addView(row(badge(Theme.tierLabel(w.optString("tier")),
                    Theme.tierColor(t, w.optString("tier"))),
                    text("  ${w.optString("city")} • ${w.optString("isp")}",
                        14f, t.ink)))
                win.addView(text("Exit ${w.optString("exit_ip")} • " +
                    "${w.optInt("ms")} ms • stable",
                    13f, t.muted).apply { setPadding(0, dp(8), 0, 0) })
                win.addView(text(w.optString("proxy_masked"), 13f, t.muted)
                    .apply { setPadding(0, dp(4), 0, 0) })
            } else {
                win.addView(text("Wala pang live winner. Mag-screen muna " +
                    "sa Screen tab — fail-closed, walang fake winner.",
                    13f, t.muted).apply { setPadding(0, dp(8), 0, 0) })
            }
            val bal = prefs.getLong("balance_bytes", -1)
            if (bal >= 0) win.addView(text("Balance: " +
                MapperLogic.formatBalance(bal) + " (separate account)",
                12.5f, t.muted).apply { setPadding(0, dp(6), 0, 0) })
        }
        win.addView(ghostButton("Winner / Export") { tab = "winner"; render() })
        page.addView(win)

        page.addView(text("Countries", 16f, t.ink, true)
            .apply { setPadding(0, dp(4), 0, dp(10)) })
        val countries = if (demo) DemoData.countries
            else liveCountries().ifEmpty { DemoData.countries }
        if (!demo) {
            page.addView(ghostButton("Refresh countries (live)") {
                refreshCountries()
            })
            if (liveCountries().isEmpty()) {
                page.addView(text("Demo counts pa ang nasa baba hanggang " +
                    "ma-refresh mula sa account mo.", 12.5f, t.carrier)
                    .apply { setPadding(0, dp(6), 0, dp(10)) })
            }
        }
        for (c in countries) {
            val card = card()
            val left = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            }
            left.addView(text("${c.name}  (${c.code})", 15f, t.ink, true))
            left.addView(text("${c.providers} providers" +
                if (demo || liveCountries().isEmpty()) " • demo count" else "",
                12.5f, t.muted))
            val right = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            val screened = liveCandidates(c.code).isNotEmpty()
            when {
                demo && c.winnerTier != null ->
                    right.addView(badge(Theme.tierLabel(c.winnerTier),
                        Theme.tierColor(t, c.winnerTier)))
                !demo && screened ->
                    right.addView(badge("Screened", t.accent))
                else -> right.addView(badge("Not screened", t.unknown))
            }
            card.addView(row(left, right, icon(R.drawable.ic_chevron, 20, t.muted)))
            card.setOnClickListener {
                selectedCountry = c.code; tab = "country"; render()
            }
            page.addView(card)
        }
    }

    private fun refreshCountries() {
        val key = secure.get(SecureStore.URN_KEY)
        if (key == null) {
            toast("Ilagay muna ang separate-account key sa Settings")
            tab = "settings"; render(); return
        }
        toast("Kinukuha ang live countries…")
        thread {
            try {
                val api = UrnApi(key)
                val locs = api.locations()
                val bal = api.balanceBytes()
                prefs.edit().putString("live_countries", locs.toString())
                    .putLong("balance_bytes", bal).apply()
                ui.post { toast("Live countries updated • " +
                    "Powered by Jepong Devxyz"); render() }
            } catch (e: Exception) {
                ui.post { toast("Hindi makuha: ${e.message}") }
            }
        }
    }

    // ------------------------------------------------------------ Country

    private fun screenCountry(page: LinearLayout) {
        val all = if (demo) DemoData.countries
            else liveCountries().ifEmpty { DemoData.countries }
        val c = all.firstOrNull { it.code == selectedCountry }
            ?: DemoData.countries.first()
        page.addView(ghostButton("← Back to Map") { tab = "map"; render() })
        page.addView(spacer(10))
        page.addView(text("${c.name} (${c.code})", 20f, t.ink, true))
        page.addView(text("${c.providers} providers" +
            if (demo || liveCountries().isEmpty()) " • demo count" else " • live",
            13f, t.muted).apply { setPadding(0, dp(2), 0, dp(12)) })

        if (demo) {
            val cands = DemoData.candidates[c.code].orEmpty()
            if (cands.isEmpty()) {
                val empty = card()
                empty.addView(text("Hindi pa na-screen ang ${c.name}.",
                    14f, t.ink, true))
                empty.addView(text("Walang grade na huhulaan — Unknown " +
                    "hanggang masukat talaga.", 13f, t.muted)
                    .apply { setPadding(0, dp(6), 0, 0) })
                page.addView(empty)
            }
            for (cand in cands) {
                val card = card()
                val left = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                }
                left.addView(text("${cand.city} • ${cand.isp}", 14.5f, t.ink, true))
                left.addView(text("Exit ${cand.exitIp} • fraud " +
                    "${cand.fraudScore} • ${cand.ms} ms", 12.5f, t.muted))
                left.addView(text(cand.reasons.joinToString("; "),
                    12f, t.muted).apply { setPadding(0, dp(4), 0, 0) })
                card.addView(row(left, badge(Theme.tierLabel(cand.tier),
                    Theme.tierColor(t, cand.tier))))
                page.addView(card)
            }
        } else {
            val cands = liveCandidates(c.code)
            if (cands.isEmpty()) {
                val empty = card()
                empty.addView(text("Hindi pa na-screen ang ${c.name} " +
                    "sa phone na ito.", 14f, t.ink, true))
                empty.addView(text("Unknown ang grade hanggang masukat " +
                    "talaga sa live screening.", 13f, t.muted)
                    .apply { setPadding(0, dp(6), 0, 0) })
                page.addView(empty)
            }
            for (cand in cands) {
                val card = card()
                val left = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                }
                val title = listOf(cand.optString("city"),
                    cand.optString("isp")).filter { it.isNotEmpty() }
                    .joinToString(" • ").ifEmpty { "Exit hindi nasukat" }
                left.addView(text(title, 14.5f, t.ink, true))
                left.addView(text("Exit ${cand.optString("exit_ip")} • " +
                    "${cand.optInt("ms")} ms" +
                    if (cand.optBoolean("stable")) " • stable" else "",
                    12.5f, t.muted))
                val reasons = cand.optJSONArray("reasons")
                val reasonText = if (reasons == null) "" else
                    (0 until reasons.length())
                        .joinToString("; ") { reasons.optString(it) }
                left.addView(text(reasonText, 12f, t.muted)
                    .apply { setPadding(0, dp(4), 0, 0) })
                card.addView(row(left,
                    badge(Theme.tierLabel(cand.optString("tier")),
                        Theme.tierColor(t, cand.optString("tier")))))
                page.addView(card)
            }
        }
        page.addView(primaryButton("Screen ${c.name}") {
            tab = "screen"; render()
        })
    }

    // ------------------------------------------------------------ Screening

    private fun screenScreening(page: LinearLayout) {
        val all = if (demo) DemoData.countries
            else liveCountries().ifEmpty { DemoData.countries }
        val c = all.firstOrNull { it.code == selectedCountry }
            ?: DemoData.countries.first()
        page.addView(text("Screening — ${c.name}", 18f, t.ink, true))
        page.addView(text(
            if (demo) "Demo screening: totoong stages, demo candidates. " +
                "Walang account na ginagalaw."
            else "Live screening dito mismo sa phone mo, separate " +
                "account lang. Sariling ginawang proxies lang ang " +
                "binubura; main account hindi gagalawin.",
            13f, t.muted).apply { setPadding(0, dp(4), 0, dp(12)) })

        if (!demo && !secure.has(SecureStore.URN_KEY)) {
            val warn = card()
            warn.addView(row(icon(R.drawable.ic_lock, 20, t.carrier),
                text("  Kailangan ng separate-account key", 15f, t.ink, true)))
            warn.addView(text("Ilagay ang API key ng BAGONG separate " +
                "URnetwork account sa Settings. Huwag ang main account. " +
                "Naka-encrypt ito sa phone mo, hindi nilo-log.",
                13f, t.muted).apply { setPadding(0, dp(8), 0, 0) })
            warn.addView(primaryButton("Pumunta sa Settings") {
                tab = "settings"; render()
            })
            page.addView(warn)
        }

        val card = card()
        val stageText = text("Handa na. Pindutin ang Start.", 14f, t.ink)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            .apply {
                max = 100; progress = 0
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(10))
                    .apply { topMargin = dp(12); bottomMargin = dp(12) }
            }
        val stagesView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val resultsView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        card.addView(stageText); card.addView(bar); card.addView(stagesView)
        page.addView(card)
        page.addView(resultsView)

        val stageNames = listOf("Enumerating providers",
            "Creating screening proxies", "Probing exits",
            "Grading purity", "Binding winner (fail-closed)")
        fun paintStages(doneUpTo: Int) {
            stagesView.removeAllViews()
            stageNames.forEachIndexed { i, name ->
                val done = i < doneUpTo
                val active = i == doneUpTo
                val color = when { done -> t.ok; active -> t.accent; else -> t.muted }
                stagesView.addView(row(
                    icon(if (done) R.drawable.ic_check else R.drawable.ic_radar,
                        16, color),
                    text("  $name", 13f, color, active))
                    .apply { setPadding(0, dp(3), 0, dp(3)) })
            }
        }
        paintStages(-1)

        if (!demo) {
            val limitRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (n in listOf(4, 6, 8)) {
                val b = Button(this).apply {
                    text = "$n candidates"; textSize = 13f; isAllCaps = false
                    setTextColor(if (screenLimit == n) t.onAccent else t.ink)
                    background = bg(if (screenLimit == n) t.accent
                        else t.cardMuted, 12, t.line)
                    layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
                        .apply { rightMargin = dp(8) }
                    setOnClickListener { screenLimit = n; render() }
                }
                limitRow.addView(b)
            }
            page.addView(limitRow)
        }

        lateinit var cancelBtn: Button
        val startBtn = primaryButton(
            if (demo) "Start screening (demo)"
            else "Start live screening — ${c.name}, $screenLimit candidates") {
            if (demo) {
                thread {
                    for (i in stageNames.indices) {
                        ui.post {
                            paintStages(i)
                            bar.progress = (i * 100) / stageNames.size
                            stageText.text = stageNames[i] + "…"
                        }
                        Thread.sleep(650)
                    }
                    ui.post {
                        paintStages(stageNames.size)
                        bar.progress = 100
                        stageText.text = "Done (demo). Winner: " +
                            (DemoData.winner(c.code).provider
                                ?: "wala — fail-closed, walang fallback")
                        toast("Screening done (demo) • Powered by Jepong Devxyz")
                    }
                }
            } else {
                runPhoneScreening(c, stageText, bar, resultsView,
                    { paintStages(it) }) { running ->
                    cancelBtn.visibility =
                        if (running) View.VISIBLE else View.GONE
                }
            }
        }
        page.addView(startBtn)
        cancelBtn = ghostButton("Cancel screening") {
            engine?.cancel()
            toast("Cancelling… buburahin ang sariling ginawang proxies")
        }
        cancelBtn.visibility = View.GONE
        page.addView(cancelBtn)
        page.addView(ghostButton("Palitan ang country") { tab = "map"; render() })
    }

    private fun runPhoneScreening(c: Country, stageText: TextView,
                                  bar: ProgressBar,
                                  resultsView: LinearLayout,
                                  paint: (Int) -> Unit,
                                  setRunning: (Boolean) -> Unit) {
        val key = secure.get(SecureStore.URN_KEY)
        if (key == null) {
            stageText.text = "Walang key. Ilagay ang separate-account " +
                "key sa Settings muna."
            return
        }
        if (engine != null) {
            toast("May tumatakbo nang screening")
            return
        }
        val eng = ScreeningEngine(key)
        engine = eng
        setRunning(true)
        resultsView.removeAllViews()
        val prevWinnerId = liveWinner()?.optString("proxy_client_id") ?: ""
        thread {
            val result = eng.run(c.code, screenLimit, prevWinnerId,
                onStage = { stage, label ->
                    ui.post {
                        paint(stage)
                        bar.progress = (stage * 100) / 5
                        stageText.text = label
                    }
                },
                onCandidate = { cand ->
                    ui.post {
                        val rowCard = card()
                        val left = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(
                                0, WRAP_CONTENT, 1f)
                        }
                        val title = listOf(cand.city, cand.isp)
                            .filter { it.isNotEmpty() }
                            .joinToString(" • ")
                            .ifEmpty { "Exit hindi nasukat" }
                        left.addView(text(title, 14f, t.ink, true))
                        left.addView(text("Exit ${cand.exitIp} • " +
                            "${cand.ms} ms" +
                            if (cand.stable) " • stable" else "",
                            12.5f, t.muted))
                        left.addView(text(cand.reasons.joinToString("; "),
                            12f, t.muted).apply { setPadding(0, dp(4), 0, 0) })
                        rowCard.addView(row(left,
                            badge(Theme.tierLabel(cand.tier),
                                Theme.tierColor(t, cand.tier))))
                        resultsView.addView(rowCard)
                    }
                })
            // Persist results; winner URL encrypted, never in plain prefs.
            val arr = org.json.JSONArray()
            result.candidates.forEach { arr.put(it.toJson()) }
            val edit = prefs.edit()
                .putString("live_candidates_${c.code}", arr.toString())
                .putString("live_diag",
                    result.diagnostics.joinToString("\n"))
                .putLong("balance_bytes", result.balanceAfter)
                .putString("last_screen",
                    "${c.code} • ${result.candidates.size} candidates • " +
                    "created ${result.createdCount}, " +
                    "removed ${result.removedCount}")
            val w = result.winner
            if (w != null) {
                val wj = w.toJson()
                    .put("country", c.code)
                    .put("country_name", c.name)
                edit.putString("live_winner", wj.toString())
                secure.put(SecureStore.WINNER_URL, w.proxyUrl)
            }
            edit.apply()
            ui.post {
                engine = null
                setRunning(false)
                paint(5); bar.progress = 100
                stageText.text = when {
                    result.cancelled -> "Cancelled. Sariling proxies " +
                        "binura (${result.removedCount})."
                    w != null -> "Winner: ${w.city} • ${w.isp} " +
                        "(${w.tier}, stable). Tingnan ang Winner tab."
                    else -> "Walang winner — fail-closed. " +
                        "Tingnan ang Diag para sa exact reasons."
                }
                toast("Screening tapos • Powered by Jepong Devxyz")
            }
        }
    }

    // ------------------------------------------------------------ Winner

    private fun screenWinner(page: LinearLayout) {
        if (demo) {
            val w = DemoData.winner(selectedCountry)
            page.addView(text("Winner / Export — ${w.country} (demo)",
                18f, t.ink, true))
            page.addView(spacer(10))
            val card = card()
            if (w.provider == null) {
                card.addView(row(icon(R.drawable.ic_shield, 20, t.carrier),
                    text("  Walang winner", 15f, t.ink, true)))
                card.addView(text((w.reason ?: "") +
                    "\nFail-closed: hindi magfa-fallback sa " +
                    "carrier/datacenter/direct.",
                    13f, t.muted).apply { setPadding(0, dp(8), 0, 0) })
            } else {
                card.addView(row(badge(Theme.tierLabel(w.tier ?: "unknown"),
                    Theme.tierColor(t, w.tier ?: "unknown")),
                    text("  ${w.city} • ${w.isp}", 15f, t.ink, true)))
                card.addView(text("Exit ${w.exitIp} • fraud " +
                    "${w.fraudScore} • ${w.ms} ms", 13f, t.muted)
                    .apply { setPadding(0, dp(10), 0, 0) })
                card.addView(text("Proxy (masked):", 12f, t.muted)
                    .apply { setPadding(0, dp(14), 0, dp(4)) })
                card.addView(text(w.proxyMasked ?: "", 13.5f, t.ink).apply {
                    background = bg(t.cardMuted, 12, t.line)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                })
                card.addView(primaryButton("Copy para sa Hidder My Servers") {
                    copy(w.proxyMasked ?: "")
                    toast("Demo proxy copied (masked) • " +
                        "Powered by Jepong Devxyz")
                })
            }
            page.addView(card)
        } else {
            val w = liveWinner()
            page.addView(text("Winner / Export" +
                if (w != null) " — ${w.optString("country")}" else "",
                18f, t.ink, true))
            page.addView(spacer(10))
            val card = card()
            if (w == null) {
                card.addView(row(icon(R.drawable.ic_shield, 20, t.carrier),
                    text("  Walang live winner pa", 15f, t.ink, true)))
                card.addView(text("Mag-screen muna sa Screen tab. " +
                    "Fail-closed: Residential + stable lang ang mananalo, " +
                    "walang fallback sa carrier/datacenter/direct.",
                    13f, t.muted).apply { setPadding(0, dp(8), 0, 0) })
            } else {
                card.addView(row(badge(Theme.tierLabel(w.optString("tier")),
                    Theme.tierColor(t, w.optString("tier"))),
                    text("  ${w.optString("city")} • ${w.optString("isp")}",
                        15f, t.ink, true)))
                card.addView(text("Exit ${w.optString("exit_ip")} • " +
                    "${w.optInt("ms")} ms • stable exit",
                    13f, t.muted).apply { setPadding(0, dp(10), 0, 0) })
                card.addView(text("Proxy (masked hanggang i-copy):",
                    12f, t.muted).apply { setPadding(0, dp(14), 0, dp(4)) })
                card.addView(text(w.optString("proxy_masked"),
                    13.5f, t.ink).apply {
                    background = bg(t.cardMuted, 12, t.line)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                })
                card.addView(primaryButton("Copy para sa Hidder My Servers") {
                    val url = secure.get(SecureStore.WINNER_URL)
                    if (url.isNullOrEmpty()) {
                        toast("Walang naka-save na winner URL — " +
                            "mag-screen ulit")
                    } else {
                        copy(url)
                        toast("Proxy copied • Powered by Jepong Devxyz")
                    }
                })
                card.addView(text("I-paste sa DevxyzHidder → My Servers " +
                    "→ + Add → Host field. Label: DevxyzMapper " +
                    "${w.optString("country")} ${w.optString("city")} " +
                    "residential. Buhay ang winner proxy hanggang " +
                    "palitan ng bagong screening o mamatay ang exit.",
                    12.5f, t.muted).apply { setPadding(0, dp(10), 0, 0) })
            }
            page.addView(card)
        }
        page.addView(primaryButton("Browse" +
            if (demo) " (demo: Direct)" else " via winner") {
            tab = "browser"; render()
        })
        page.addView(ghostButton("Screen ulit") { tab = "screen"; render() })
    }

    private fun copy(s: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("DevxyzMapper proxy", s))
    }

    // ------------------------------------------------------------ Diagnostics

    private fun screenDiagnostics(page: LinearLayout) {
        page.addView(text("Diagnostics", 18f, t.ink, true))
        page.addView(spacer(10))
        val card = card()
        fun line(label: String, value: String, color: Int = t.ink) {
            card.addView(row(
                text(label, 13f, t.muted).apply {
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                },
                text(value, 13f, color, true)))
            card.addView(spacer(8))
        }
        line("Mode", if (demo) "DEMO" else "LIVE (phone-only)",
            if (demo) t.carrier else t.ok)
        val savedKey = secure.get(SecureStore.URN_KEY)
        line("Separate-account key",
            if (savedKey == null) "wala pa"
            else "saved " + MapperLogic.maskKey(savedKey))
        val bal = prefs.getLong("balance_bytes", -1)
        line("Balance", if (bal >= 0) MapperLogic.formatBalance(bal)
            else "hindi pa nasukat")
        line("Last screening",
            prefs.getString("last_screen", "")?.ifEmpty { "wala pa" }
                ?: "wala pa")
        line("Main account", "hindi gagalawin — locked", t.ok)
        line("Winner rule", "Residential + stable, fail-closed")
        line("Export", "masked hanggang copy tap")
        line("Browser route",
            if (demo) "Demo • Direct"
            else prefs.getString("browser_route", "winner")
                ?.let { if (it == "direct") "Direct (pinili)"
                        else "Winner pag supported" } ?: "Winner")
        val bdiag = prefs.getString("browser_diag", "") ?: ""
        if (bdiag.isNotEmpty()) {
            card.addView(text("Browser exact reasons:", 13f, t.muted, true)
                .apply { setPadding(0, dp(6), 0, dp(4)) })
            bdiag.lineSequence().filter { it.isNotEmpty() }
                .forEach { ln ->
                    card.addView(text("• $ln", 12.5f, t.muted)
                        .apply { setPadding(0, dp(3), 0, 0) })
                }
        }
        page.addView(card)

        val reasons = card()
        reasons.addView(text(
            if (demo) "Exact reasons (demo candidates)"
            else "Exact reasons (live, huling screening)",
            14f, t.ink, true))
        if (demo) {
            for (cand in DemoData.candidates[selectedCountry].orEmpty()) {
                reasons.addView(text("• ${cand.provider} [${cand.tier}] — " +
                    cand.reasons.joinToString("; "), 12.5f, t.muted)
                    .apply { setPadding(0, dp(6), 0, 0) })
            }
            if (DemoData.candidates[selectedCountry].isNullOrEmpty()) {
                reasons.addView(text("• $selectedCountry: not screened yet",
                    12.5f, t.muted).apply { setPadding(0, dp(6), 0, 0) })
            }
        } else {
            val diag = prefs.getString("live_diag", "") ?: ""
            if (diag.isEmpty()) {
                reasons.addView(text("• wala pang live screening",
                    12.5f, t.muted).apply { setPadding(0, dp(6), 0, 0) })
            } else {
                diag.lineSequence().forEach { ln ->
                    reasons.addView(text("• $ln", 12.5f, t.muted)
                        .apply { setPadding(0, dp(6), 0, 0) })
                }
            }
        }
        page.addView(reasons)
    }

    // ------------------------------------------------------------ Settings

    private fun screenSettings(page: LinearLayout) {
        page.addView(text("Settings", 18f, t.ink, true))
        page.addView(spacer(10))

        val keyCard = card()
        keyCard.addView(row(icon(R.drawable.ic_lock, 20, t.accent),
            text("  Separate-account API key", 15f, t.ink, true)))
        keyCard.addView(text("BAGONG separate URnetwork account lang — " +
            "HUWAG ang main account mo. Naka-encrypt sa phone " +
            "(Android Keystore), masked, hindi nilo-log o ine-export. " +
            "Dito mismo sa phone tatakbo ang screening, walang VPS " +
            "na kailangan.", 12.5f, t.carrier)
            .apply { setPadding(0, dp(6), 0, dp(10)) })
        val savedKey = secure.get(SecureStore.URN_KEY)
        keyCard.addView(text(
            if (savedKey == null) "Status: wala pang key"
            else "Status: saved " + MapperLogic.maskKey(savedKey),
            13f, if (savedKey == null) t.muted else t.ok, true))
        val bal = prefs.getLong("balance_bytes", -1)
        if (bal >= 0) keyCard.addView(text("Balance: " +
            MapperLogic.formatBalance(bal), 12.5f, t.muted)
            .apply { setPadding(0, dp(4), 0, 0) })
        val keyField = EditText(this).apply {
            hint = "urn_… (separate account)"
            setTextColor(t.ink); setHintTextColor(t.muted)
            background = bg(t.cardMuted, 12, t.line)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        keyCard.addView(keyField)
        keyCard.addView(primaryButton("Save key (encrypted)") {
            val k = keyField.text.toString().trim()
            if (!MapperLogic.validKey(k)) {
                toast("Hindi valid: dapat nagsisimula sa urn_ ang key")
            } else {
                secure.put(SecureStore.URN_KEY, k)
                keyField.setText("")
                toast("Key saved, encrypted • Powered by Jepong Devxyz")
                render()
            }
        })
        keyCard.addView(ghostButton("Test key + balance") {
            val k = secure.get(SecureStore.URN_KEY)
            if (k == null) {
                toast("I-save muna ang key")
            } else {
                thread {
                    try {
                        val api = UrnApi(k)
                        val b = api.balanceBytes()
                        val n = api.locations().length()
                        prefs.edit().putLong("balance_bytes", b).apply()
                        ui.post {
                            toast("Key OK: " +
                                MapperLogic.formatBalance(b) +
                                ", $n locations")
                            render()
                        }
                    } catch (e: Exception) {
                        ui.post { toast("Key test failed: ${e.message}") }
                    }
                }
            }
        })
        keyCard.addView(ghostButton("Clear key") {
            secure.clear(SecureStore.URN_KEY)
            toast("Key cleared sa phone na ito")
            render()
        })
        page.addView(keyCard)

        val backend = card()
        backend.addView(text("Backend (optional, Sydney service)", 15f, t.ink, true))
        backend.addView(text("Optional lang ito. Phone-only screening " +
            "na ang primary; Sydney service ay backup backend kung " +
            "gusto mo pa rin.",
            12.5f, t.muted).apply { setPadding(0, dp(4), 0, dp(10)) })
        val urlField = EditText(this).apply {
            hint = "http://13.238.120.52:8791"
            setText(prefs.getString("backend", ""))
            setTextColor(t.ink); setHintTextColor(t.muted)
            background = bg(t.cardMuted, 12, t.line)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val tokenField = EditText(this).apply {
            hint = "Mapper token (mula sa deploy, isang beses lang)"
            setText(prefs.getString("token", ""))
            setTextColor(t.ink); setHintTextColor(t.muted)
            background = bg(t.cardMuted, 12, t.line)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        backend.addView(urlField); backend.addView(tokenField)
        backend.addView(primaryButton("Save backend") {
            prefs.edit()
                .putString("backend", urlField.text.toString().trim())
                .putString("token", tokenField.text.toString().trim())
                .apply()
            toast("Saved • Powered by Jepong Devxyz")
        })
        backend.addView(ghostButton("Test connection") {
            val base = urlField.text.toString().trim()
            if (base.isEmpty()) { toast("Ilagay muna ang backend URL"); return@ghostButton }
            thread {
                try {
                    val h = ApiClient.health(base, tokenField.text.toString().trim())
                    ui.post { toast("Backend OK: mode=" + h.optString("mode")) }
                } catch (e: Exception) {
                    ui.post { toast("Hindi maabot: ${e.message}") }
                }
            }
        })
        page.addView(backend)

        val toggles = card()
        fun toggleRow(label: String, desc: String, key: String,
                      default: Boolean) {
            val left = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            }
            left.addView(text(label, 14.5f, t.ink, true))
            left.addView(text(desc, 12.5f, t.muted))
            val sw = Switch(this).apply {
                isChecked = prefs.getBoolean(key, default)
                setOnCheckedChangeListener { _, v ->
                    prefs.edit().putBoolean(key, v).apply(); render()
                }
            }
            toggles.addView(row(left, sw))
            toggles.addView(spacer(12))
        }
        toggleRow("Demo mode", "Demo data hanggang i-off mo at may key. " +
            "Naka-label lagi, walang fake Connected.", "demo", true)
        toggleRow("Dark theme", "Light/dark, parehong tokens.", "dark", true)
        page.addView(toggles)

        val locks = card()
        locks.addView(row(icon(R.drawable.ic_lock, 20, t.accent),
            text("  Safety locks", 15f, t.ink, true)))
        listOf(
            "Main URnetwork account / Hong Kong proxy — hindi gagalawin",
            "Separate account key naka-encrypt sa phone, masked, walang log",
            "Sariling ginawang proxies lang ang binubura",
            "Winner: Residential lang, fail-closed, walang fallback",
            "Export masked hanggang copy tap; winner URL encrypted",
            "Walang wallet seed, walang key sa chat",
            "Browser pill totoong route lang — walang fake Protected",
            "Bawat user sariling separate account key, walang shared key"
        ).forEach {
            locks.addView(row(icon(R.drawable.ic_check, 16, t.ok),
                text("  $it", 13f, t.ink)).apply { setPadding(0, dp(8), 0, 0) })
        }
        page.addView(locks)

        page.addView(text("DevxyzMapper v1.2.0 • Powered by Jepong Devxyz",
            12f, t.muted).apply { gravity = Gravity.CENTER })
    }
}
