package com.mhrshadfm.chaostamer

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.Keep
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class WorkspaceViewMode {
    PANEL,
    SPLIT,
    INSTAGRAM,
}

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PANEL_ORIGIN = "https://appassets.androidplatform.net"
        private const val PANEL_ENTRY_URL = "$PANEL_ORIGIN/sidepanel.html"
        private const val INSTAGRAM_HOME_URL = "https://www.instagram.com/"
        private const val PREFS_NAME = "chaos_tamer_shell_prefs"
        private const val PREF_DESKTOP_UA = "desktop_ua_enabled"
        private const val PREF_KEEP_AWAKE = "keep_screen_awake_manual"
        private const val PREF_SPLIT_RATIO = "split_ratio_ig"
        private const val PRUNE_INTERVAL_MS = 300_000L // 5 minutes
        private const val STORE_FLUSH_DELAY_MS = 2_000L
        private const val PREF_PENDING_EXPORT_NAME = "pending_export_filename"
        private const val PENDING_EXPORT_CACHE_NAME = "pending-export.dat"

        // One store per PROCESS, not per Activity: an Activity recreation (font scale / locale /
        // theme change) used to create a 2nd store with its own lock on the same file while the old
        // instance could still be writing from the JavaBridge thread, losing updates.
        @Volatile
        private var sharedStore: ChaosTamerStateStore? = null

        private fun obtainSharedStore(storeFile: File): ChaosTamerStateStore {
            sharedStore?.let { return it }
            return synchronized(this) {
                sharedStore ?: ChaosTamerStateStore(storeFile).also { sharedStore = it }
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var stateStore: ChaosTamerStateStore

    private lateinit var rootColumn: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var segmentedContainer: LinearLayout
    private lateinit var modeBtnPanel: TextView
    private lateinit var modeBtnSplit: TextView
    private lateinit var modeBtnInstagram: TextView
    private lateinit var igBackBtn: TextView
    private lateinit var igReloadBtn: TextView
    private lateinit var overflowBtn: TextView

    private lateinit var stageLayout: WorkspaceStageLayout
    private lateinit var instagramWebView: WebView
    private lateinit var panelWebView: WebView
    private lateinit var splitDividerView: FrameLayout
    private lateinit var splitHandlePill: View

    private var workspaceMode: WorkspaceViewMode = WorkspaceViewMode.SPLIT
    private var desktopInstagramUa: Boolean = false
    private var manualKeepAwake: Boolean = false
    private var rawDefaultWebViewUa: String = ""

    @Volatile
    private var panelOriginTrusted: Boolean = true

    @Volatile
    private var currentInstagramUrl: String = INSTAGRAM_HOME_URL

    @Volatile
    private var activeContentReplyProxy: JavaScriptReplyProxy? = null

    private var rendererRecoveryScheduled = false
    private var clearIgHistoryOnNextPageFinish = false
    private var storeFlushScheduled = false
    private val storeFlushRunnable = Runnable {
        storeFlushScheduled = false
        stateStore.flushIfDirty()
    }

    private var pendingFileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingExportContent: String? = null
    private var pendingExportFilename: String? = null

    private val openBackupDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val callback = pendingFileChooserCallback
        pendingFileChooserCallback = null
        if (uri != null) {
            callback?.onReceiveValue(arrayOf(uri))
        } else {
            callback?.onReceiveValue(null)
        }
    }

    private val createExportDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        // The content lives only in memory; if Android killed the process while the system "Save"
        // picker was open, recover it from the cache copy instead of leaving an empty file behind.
        val content = pendingExportContent ?: readPendingExportCache()
        val filename = pendingExportFilename
            ?: getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(PREF_PENDING_EXPORT_NAME, null)
            ?: "chaos-tamer-export"
        pendingExportContent = null
        pendingExportFilename = null
        clearPendingExportCache()
        if (uri == null) {
            return@registerForActivityResult
        }
        if (content == null) {
            Toast.makeText(this, "Export data was lost — please export again.", Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        Thread {
            val error = writeExportToUri(uri, content)
            mainHandler.post {
                if (error == null) {
                    Toast.makeText(this, "Saved $filename", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Could not save file: $error", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Writes [content] to the picked document. Runs off the UI thread (slow providers e.g. Drive). */
    private fun writeExportToUri(uri: Uri, content: String): String? {
        return try {
            val outStream = try {
                contentResolver.openOutputStream(uri, "wt")
            } catch (_: Exception) {
                null
            } ?: try {
                contentResolver.openOutputStream(uri, "w")
            } catch (_: Exception) {
                null
            } ?: contentResolver.openOutputStream(uri)

            if (outStream == null) {
                throw IllegalStateException("Storage provider returned no output stream.")
            }

            outStream.use { out ->
                if (out is FileOutputStream) {
                    try {
                        out.channel.truncate(0L)
                    } catch (_: Exception) {
                        // Ignore non-seekable descriptors
                    }
                }
                out.write(content.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
            null
        } catch (err: Exception) {
            err.message ?: "storage error"
        }
    }

    private fun pendingExportCacheFile(): File = File(cacheDir, PENDING_EXPORT_CACHE_NAME)

    private fun readPendingExportCache(): String? = try {
        val f = pendingExportCacheFile()
        if (f.isFile) f.readText(StandardCharsets.UTF_8) else null
    } catch (_: Exception) {
        null
    }

    private fun clearPendingExportCache() {
        try {
            pendingExportCacheFile().delete()
        } catch (_: Exception) {
            // ignore
        }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(PREF_PENDING_EXPORT_NAME).apply()
    }

    private fun stashPendingExport(filename: String, content: String) {
        try {
            pendingExportCacheFile().writeText(content, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            // In-memory copy still works for the common case
        }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(PREF_PENDING_EXPORT_NAME, filename).apply()
    }

    private val periodicPruneRunnable = object : Runnable {
        override fun run() {
            try {
                val outcome = stateStore.pruneExpiredTimestamps()
                if (outcome.stateChanged && outcome.updatedStateJson != null) {
                    broadcastStateToWebViews(outcome.updatedStateJson)
                }
                stateStore.flushIfDirty()
            } catch (_: Exception) {
                // Disk errors must not crash the app; retried on the next tick
            }
            mainHandler.postDelayed(this, PRUNE_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        desktopInstagramUa = prefs.getBoolean(PREF_DESKTOP_UA, false)
        manualKeepAwake = prefs.getBoolean(PREF_KEEP_AWAKE, false)
        val initialSplitRatio = prefs.getFloat(PREF_SPLIT_RATIO, 0.43f).coerceIn(0.28f, 0.72f)

        val storeFile = File(filesDir, "chaos_tamer_state_v1.json")
        stateStore = obtainSharedStore(storeFile)

        buildNativeWorkspaceUi(initialSplitRatio)
        configureInstagramWebView()
        configurePanelWebView()
        applyAppTheme(stateStore.getCurrentTheme())
        setWorkspaceMode(WorkspaceViewMode.PANEL)
        updateKeepScreenOnFlag()

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (
                        (workspaceMode == WorkspaceViewMode.INSTAGRAM || workspaceMode == WorkspaceViewMode.SPLIT) &&
                        instagramWebView.canGoBack()
                    ) {
                        instagramWebView.goBack()
                        return
                    }
                    if (workspaceMode == WorkspaceViewMode.INSTAGRAM) {
                        setWorkspaceMode(WorkspaceViewMode.SPLIT)
                        return
                    }
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            },
        )

        panelWebView.loadUrl(PANEL_ENTRY_URL)
        instagramWebView.loadUrl(INSTAGRAM_HOME_URL)

        mainHandler.postDelayed(periodicPruneRunnable, PRUNE_INTERVAL_MS)
    }

    override fun onStop() {
        stateStore.flushIfDirty()
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stateStore.flushIfDirty()
        pendingFileChooserCallback?.onReceiveValue(null)
        pendingFileChooserCallback = null
        try {
            panelWebView.destroy()
            instagramWebView.destroy()
        } catch (_: Exception) {
            // Ignore WebView teardown exceptions
        }
        super.onDestroy()
    }

    private fun dp(value: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics,
        ).roundToInt()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildNativeWorkspaceUi(initialSplitRatio: Float) {
        rootColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        // Compact 44dp top native workspace switcher bar
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(5f), dp(8f), dp(5f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44f),
            )
        }

        segmentedContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
            layoutParams = LinearLayout.LayoutParams(
                0,
                dp(32f),
                1f,
            )
        }

        modeBtnPanel = createSegmentTabButton("Chaos Tamer") {
            setWorkspaceMode(WorkspaceViewMode.PANEL)
        }
        modeBtnSplit = createSegmentTabButton("Split View") {
            setWorkspaceMode(WorkspaceViewMode.SPLIT)
        }
        modeBtnInstagram = createSegmentTabButton("Instagram") {
            setWorkspaceMode(WorkspaceViewMode.INSTAGRAM)
        }

        segmentedContainer.addView(modeBtnPanel)
        segmentedContainer.addView(modeBtnSplit)
        segmentedContainer.addView(modeBtnInstagram)

        igBackBtn = createIconActionButton("‹", "Back in Instagram") {
            if (instagramWebView.canGoBack()) {
                instagramWebView.goBack()
            }
        }
        igReloadBtn = createIconActionButton("↻", "Reload Instagram") {
            instagramWebView.reload()
        }
        overflowBtn = createIconActionButton("⋮", "Workspace options") { anchor ->
            showWorkspacePopupMenu(anchor)
        }

        topBar.addView(segmentedContainer)
        topBar.addView(igBackBtn)
        topBar.addView(igReloadBtn)
        topBar.addView(overflowBtn)

        instagramWebView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        panelWebView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        splitHandlePill = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(40f), dp(4f), Gravity.CENTER)
        }

        splitDividerView = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(16f),
            )
            contentDescription = "Drag to resize Split View"
            addView(splitHandlePill)

            var dragStartRawY = 0f
            var startRatio = initialSplitRatio
            var lastTapTs = 0L

            setOnTouchListener { _, event ->
                if (workspaceMode != WorkspaceViewMode.SPLIT) return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTs < 320L) {
                            // Double-tap resets split ratio cleanly. Re-base the drag origin on the
                            // reset ratio: otherwise finger jitter (MOVE) before UP re-applied the
                            // OLD ratio and undid the reset.
                            stageLayout.splitRatio = if (stageLayout.splitRatio < 0.48f) 0.55f else 0.42f
                            saveSplitRatio(stageLayout.splitRatio)
                            dragStartRawY = event.rawY
                            startRatio = stageLayout.splitRatio
                            lastTapTs = 0L
                            return@setOnTouchListener true
                        }
                        lastTapTs = now
                        dragStartRawY = event.rawY
                        startRatio = stageLayout.splitRatio
                        parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val totalH = max(1, stageLayout.height)
                        val deltaRatio = (event.rawY - dragStartRawY) / totalH.toFloat()
                        stageLayout.splitRatio = (startRatio + deltaRatio).coerceIn(0.28f, 0.72f)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        saveSplitRatio(stageLayout.splitRatio)
                        parent?.requestDisallowInterceptTouchEvent(false)
                        true
                    }
                    else -> false
                }
            }
        }

        stageLayout = WorkspaceStageLayout(
            context = this,
            igView = instagramWebView,
            dividerView = splitDividerView,
            panelView = panelWebView,
            dividerHeightPx = dp(16f),
            minPaneHeightPx = dp(150f),
            initialRatio = initialSplitRatio,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }

        rootColumn.addView(topBar)
        rootColumn.addView(stageLayout)
        setContentView(rootColumn)
    }

    private fun saveSplitRatio(ratio: Float) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(PREF_SPLIT_RATIO, ratio)
            .apply()
    }

    private fun createSegmentTabButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { onClick() }
        }
    }

    private fun createIconActionButton(
        symbol: String,
        description: String,
        onClick: (View) -> Unit,
    ): TextView {
        return TextView(this).apply {
            text = symbol
            contentDescription = description
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            val size = dp(32f)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = dp(5f)
            }
            setOnClickListener { view -> onClick(view) }
        }
    }

    private fun hideSoftKeyboardFrom(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun setWorkspaceMode(nextMode: WorkspaceViewMode) {
        when (nextMode) {
            WorkspaceViewMode.PANEL -> {
                if (instagramWebView.hasFocus()) {
                    hideSoftKeyboardFrom(instagramWebView)
                    instagramWebView.clearFocus()
                }
                instagramWebView.isFocusable = false
                instagramWebView.isFocusableInTouchMode = false
                panelWebView.isFocusable = true
                panelWebView.isFocusableInTouchMode = true
            }
            WorkspaceViewMode.INSTAGRAM -> {
                if (panelWebView.hasFocus()) {
                    hideSoftKeyboardFrom(panelWebView)
                    panelWebView.clearFocus()
                }
                panelWebView.isFocusable = false
                panelWebView.isFocusableInTouchMode = false
                instagramWebView.isFocusable = true
                instagramWebView.isFocusableInTouchMode = true
            }
            WorkspaceViewMode.SPLIT -> {
                instagramWebView.isFocusable = true
                instagramWebView.isFocusableInTouchMode = true
                panelWebView.isFocusable = true
                panelWebView.isFocusableInTouchMode = true
            }
        }

        workspaceMode = nextMode
        stageLayout.mode = nextMode

        val showIgControls = nextMode == WorkspaceViewMode.INSTAGRAM || nextMode == WorkspaceViewMode.SPLIT
        igBackBtn.visibility = if (showIgControls) View.VISIBLE else View.GONE
        igReloadBtn.visibility = if (showIgControls) View.VISIBLE else View.GONE

        styleTopWorkspaceChrome(stateStore.getCurrentTheme() != "light")
    }

    private fun applyAppTheme(themeName: String) {
        val isDark = themeName != "light"
        val bgColor = if (isDark) Color.parseColor("#09090B") else Color.parseColor("#F8F8FA")

        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor
        rootColumn.setBackgroundColor(bgColor)
        panelWebView.setBackgroundColor(bgColor)
        instagramWebView.setBackgroundColor(bgColor)

        val insetsController = WindowInsetsControllerCompat(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = !isDark
        insetsController.isAppearanceLightNavigationBars = !isDark

        styleTopWorkspaceChrome(isDark)
    }

    private fun styleTopWorkspaceChrome(isDark: Boolean) {
        val barBg = if (isDark) Color.parseColor("#0F0F12") else Color.parseColor("#FFFFFF")
        val groupBg = if (isDark) Color.parseColor("#18181C") else Color.parseColor("#EFEFF3")
        val groupStroke = if (isDark) Color.parseColor("#27272A") else Color.parseColor("#E4E4E7")
        val activeBg = if (isDark) Color.parseColor("#27272A") else Color.parseColor("#FFFFFF")
        val activeText = if (isDark) Color.parseColor("#FAFAFA") else Color.parseColor("#18181B")
        val mutedText = if (isDark) Color.parseColor("#A1A1AA") else Color.parseColor("#71717A")

        topBar.setBackgroundColor(barBg)
        segmentedContainer.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(8f).toFloat()
            setColor(groupBg)
            setStroke(dp(1f), groupStroke)
        }

        val tabs = listOf(
            modeBtnPanel to (workspaceMode == WorkspaceViewMode.PANEL),
            modeBtnSplit to (workspaceMode == WorkspaceViewMode.SPLIT),
            modeBtnInstagram to (workspaceMode == WorkspaceViewMode.INSTAGRAM),
        )
        for ((btn, isActive) in tabs) {
            if (isActive) {
                btn.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(6f).toFloat()
                    setColor(activeBg)
                }
                btn.setTextColor(activeText)
            } else {
                btn.background = null
                btn.setTextColor(mutedText)
            }
        }

        for (actionBtn in listOf(igBackBtn, igReloadBtn, overflowBtn)) {
            actionBtn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(7f).toFloat()
                setColor(groupBg)
                setStroke(dp(1f), groupStroke)
            }
            actionBtn.setTextColor(activeText)
        }

        splitDividerView.setBackgroundColor(if (isDark) Color.parseColor("#141418") else Color.parseColor("#ECECF0"))
        splitHandlePill.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(99f).toFloat()
            setColor(if (isDark) Color.parseColor("#52525B") else Color.parseColor("#A1A1AA"))
        }
    }

    private fun updateKeepScreenOnFlag() {
        val shouldStayAwake = manualKeepAwake || stateStore.isAutomationActive()
        if (shouldStayAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun showWorkspacePopupMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val menu = popup.menu

        menu.add(0, 1, 0, "Open Instagram Home").isCheckable = false
        menu.add(0, 2, 1, "Desktop Instagram Layout").apply {
            isCheckable = true
            isChecked = desktopInstagramUa
        }
        menu.add(0, 3, 2, "Keep Screen Awake").apply {
            isCheckable = true
            isChecked = manualKeepAwake
        }
        menu.add(0, 4, 3, "Switch IG Account (Clear IG Login)")
        menu.add(0, 5, 4, "Open Current Page in IG App")

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    setWorkspaceMode(WorkspaceViewMode.INSTAGRAM)
                    instagramWebView.loadUrl(INSTAGRAM_HOME_URL)
                    true
                }
                2 -> {
                    desktopInstagramUa = !desktopInstagramUa
                    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(PREF_DESKTOP_UA, desktopInstagramUa)
                        .apply()
                    instagramWebView.settings.userAgentString =
                        InstagramUrlPolicy.buildUserAgent(rawDefaultWebViewUa, desktopInstagramUa)
                    if (workspaceMode == WorkspaceViewMode.PANEL) {
                        setWorkspaceMode(WorkspaceViewMode.SPLIT)
                    }
                    instagramWebView.reload()
                    Toast.makeText(
                        this,
                        if (desktopInstagramUa) "Switched Instagram to Desktop mode" else "Switched Instagram to Mobile mode",
                        Toast.LENGTH_SHORT,
                    ).show()
                    true
                }
                3 -> {
                    manualKeepAwake = !manualKeepAwake
                    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(PREF_KEEP_AWAKE, manualKeepAwake)
                        .apply()
                    updateKeepScreenOnFlag()
                    true
                }
                4 -> {
                    confirmSwitchInstagramSession()
                    true
                }
                5 -> {
                    openCurrentInstagramInNativeApp()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun confirmSwitchInstagramSession() {
        AlertDialog.Builder(this)
            .setTitle("Switch Instagram Account?")
            .setMessage(
                "This signs out of Instagram inside Chaos Tamer so you can log into your New Page (or another account).\n\n" +
                    "All your Chaos Tamer extracted accounts, Migrate/Drop tags, and rate-limit gauges stay 100% saved.",
            )
            .setPositiveButton("Sign Out IG Session") { _, _ ->
                val stopOutcome = stateStore.stopAllAutomationForSessionSwitch()
                // Deliver the stop commands NOW, while the old page's bridge is still known. They
                // used to be posted for later, after the proxy had already been nulled, so the old
                // page's runner kept going while cookies were being cleared.
                sendStopToInstagramContent()
                applyDispatchSideEffects(stopOutcome)
                activeContentReplyProxy = null
                instagramWebView.loadUrl("about:blank")
                val cookieManager = CookieManager.getInstance()
                cookieManager.removeAllCookies {
                    cookieManager.flush()
                    WebStorage.getInstance().deleteAllData()
                    instagramWebView.clearCache(true)
                    clearIgHistoryOnNextPageFinish = true
                    setWorkspaceMode(WorkspaceViewMode.INSTAGRAM)
                    instagramWebView.loadUrl("https://www.instagram.com/accounts/login/")
                    Toast.makeText(
                        this,
                        "Instagram session cleared — sign into your target account.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openCurrentInstagramInNativeApp() {
        val target = currentInstagramUrl.ifBlank { INSTAGRAM_HOME_URL }
        if (!target.startsWith("https://")) return
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Could not open external browser/app.", Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configurePanelWebView() {
        val assetLoader = WebViewAssetLoader.Builder()
            .setDomain("appassets.androidplatform.net")
            .addPathHandler("/") { rawPath ->
                val clean = rawPath.trimStart('/').ifEmpty { "sidepanel.html" }
                if (clean.split('/').any { it == ".." }) {
                    return@addPathHandler null
                }
                try {
                    val stream = applicationContext.assets.open("panel/$clean")
                    WebResourceResponse(guessAssetMimeType(clean), "UTF-8", stream)
                } catch (_: Exception) {
                    if (clean == "favicon.ico") {
                        WebResourceResponse("image/x-icon", null, ByteArrayInputStream(ByteArray(0)))
                    } else {
                        null
                    }
                }
            }
            .build()

        panelWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
        }

        panelWebView.addJavascriptInterface(ChaosTamerPanelJsBridge(), "ChaosTamerAndroidPanel")

        panelWebView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                return assetLoader.shouldInterceptRequest(request.url)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                val urlStr = request.url?.toString().orEmpty()
                if (urlStr.startsWith("$PANEL_ORIGIN/")) {
                    panelOriginTrusted = true
                    return false
                }
                if (urlStr.startsWith("https://")) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(urlStr)))
                    } catch (_: Exception) {
                        // Ignore missing browser handler
                    }
                }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                panelOriginTrusted = url?.startsWith("$PANEL_ORIGIN/") == true
                super.onPageStarted(view, url, favicon)
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                recoverFromRendererLoss()
                return true
            }
        }

        panelWebView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                pendingFileChooserCallback?.onReceiveValue(null)
                pendingFileChooserCallback = filePathCallback
                return try {
                    openBackupDocumentLauncher.launch(
                        arrayOf(
                            "application/json",
                            "text/json",
                            "text/plain",
                            "application/octet-stream",
                            "*/*",
                        ),
                    )
                    true
                } catch (_: Exception) {
                    pendingFileChooserCallback = null
                    filePathCallback?.onReceiveValue(null)
                    false
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    private fun configureInstagramWebView() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(instagramWebView, true)

        rawDefaultWebViewUa = instagramWebView.settings.userAgentString.orEmpty()
        instagramWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = InstagramUrlPolicy.buildUserAgent(rawDefaultWebViewUa, desktopInstagramUa)
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        val contentScriptJs = applicationContext.assets.open("panel/content.js").use { stream ->
            stream.readBytes().toString(StandardCharsets.UTF_8)
        }
        val allowedOrigins = setOf("https://www.instagram.com", "https://instagram.com")

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                instagramWebView,
                "__ChaosTamerNativeContentBridge",
                allowedOrigins,
            ) { _: WebView, message: WebMessageCompat, sourceOrigin: Uri, isMainFrame: Boolean, replyProxy: JavaScriptReplyProxy ->
                if (!isMainFrame) return@addWebMessageListener
                if (!InstagramUrlPolicy.isStrictInstagramOrigin(sourceOrigin.toString())) {
                    return@addWebMessageListener
                }
                handleInstagramBridgeMessage(message.data, replyProxy)
            }
        }

        val documentStartInstalled = if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(
                instagramWebView,
                contentScriptJs,
                allowedOrigins,
            )
            true
        } else {
            false
        }

        instagramWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                if (!request.isForMainFrame) {
                    val subScheme = request.url?.scheme?.lowercase(Locale.US).orEmpty()
                    return subScheme != "https" && subScheme != "about" && subScheme != "blob" && subScheme != "data"
                }

                val rawUrl = request.url?.toString().orEmpty()
                return when (val decision = InstagramUrlPolicy.evaluateInstagramNavigation(rawUrl)) {
                    is NavigationDecision.AllowInWebView -> false
                    is NavigationDecision.RewriteToHttps -> {
                        view.loadUrl(decision.httpsUrl)
                        true
                    }
                    is NavigationDecision.OpenExternalBrowser -> {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(decision.httpsUrl)))
                        } catch (_: Exception) {
                            // Ignore missing external handler
                        }
                        true
                    }
                    is NavigationDecision.BlockExternalScheme -> true
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                if (!url.isNullOrBlank()) {
                    currentInstagramUrl = url
                }
                if (!InstagramUrlPolicy.isStrictInstagramOrigin(url)) {
                    // Left Instagram (login redirect to facebook.com, about:blank, …): the content
                    // script is gone, so its bridge must not be treated as ready any more.
                    onInstagramContentLost()
                }
                super.onPageStarted(view, url, favicon)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    // Network error page: no content script is running behind it.
                    onInstagramContentLost()
                }
                super.onReceivedError(view, request, error)
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                recoverFromRendererLoss()
                return true
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                if (!url.isNullOrBlank()) {
                    currentInstagramUrl = url
                }
                super.doUpdateVisitedHistory(view, url, isReload)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank()) {
                    currentInstagramUrl = url
                }
                CookieManager.getInstance().flush()
                if (clearIgHistoryOnNextPageFinish && url?.startsWith("https://") == true) {
                    // Done here (not right after loadUrl) so Back can't return to the signed-out page.
                    clearIgHistoryOnNextPageFinish = false
                    view?.clearHistory()
                }
                if (!documentStartInstalled && view != null && InstagramUrlPolicy.isStrictInstagramOrigin(url)) {
                    view.evaluateJavascript(contentScriptJs, null)
                }
                super.onPageFinished(view, url)
            }
        }
    }

    private fun handleInstagramBridgeMessage(rawPayload: String?, replyProxy: JavaScriptReplyProxy) {
        if (rawPayload.isNullOrBlank()) return
        val envelope = try {
            JSONObject(rawPayload)
        } catch (_: Exception) {
            return
        }

        when (envelope.optString("kind", "")) {
            "CONTENT_READY" -> {
                activeContentReplyProxy = replyProxy
                val statePush = JSONObject()
                    .put("kind", "STATE_PUSH")
                    .put("state", JSONObject(stateStore.getStateJson()))
                    .toString()
                replyProxy.postMessage(statePush)
            }

            "RPC_REQUEST" -> {
                activeContentReplyProxy = replyProxy
                val reqId = envelope.optString("id", "")
                val innerMsg = envelope.optJSONObject("message")
                if (reqId.isEmpty() || innerMsg == null) return

                val outcome = try {
                    stateStore.dispatchContentMessage(innerMsg.toString())
                } catch (err: Exception) {
                    // Never let a storage error crash the UI thread; answer the RPC with an error.
                    val errJson = JSONObject()
                        .put("ok", false)
                        .put("error", "Native store error: ${err.message ?: err.javaClass.simpleName}")
                        .toString()
                    replyProxy.postMessage(
                        "{\"kind\":\"RPC_RESPONSE\",\"id\":${JSONObject.quote(reqId)},\"response\":$errJson}",
                    )
                    return
                }
                // responseJson is already valid JSON: splice it in instead of parse + re-serialize.
                val rpcReply =
                    "{\"kind\":\"RPC_RESPONSE\",\"id\":${JSONObject.quote(reqId)},\"response\":${outcome.responseJson}}"
                replyProxy.postMessage(rpcReply)

                applyDispatchSideEffects(outcome)
            }
        }
    }

    private fun applyDispatchSideEffects(outcome: DispatchOutcome) {
        mainHandler.post {
            if (outcome.updatedTheme != null) {
                applyAppTheme(outcome.updatedTheme)
            }
            if (outcome.stopAllContentAutomation) {
                sendStopToInstagramContent()
            }
            if (outcome.navigateProfileUrl != null) {
                val (profileUrl, openInBackground) = outcome.navigateProfileUrl
                instagramWebView.loadUrl(profileUrl)
                if (!openInBackground && workspaceMode == WorkspaceViewMode.PANEL) {
                    setWorkspaceMode(WorkspaceViewMode.SPLIT)
                }
            }
            if (outcome.controlCommand != null) {
                val (cmdType, cmdAction) = outcome.controlCommand
                dispatchControlToInstagram(cmdType, cmdAction)
            }
            if (outcome.stateChanged && outcome.updatedStateJson != null) {
                // Panel (JavaBridge thread) and content (UI thread) dispatches post these blocks
                // independently, so they can run out of order — always broadcast the newest state.
                broadcastStateToWebViews(stateStore.getStateJson())
                scheduleStoreFlush()
            }
            updateKeepScreenOnFlag()
        }
    }

    private fun scheduleStoreFlush() {
        if (storeFlushScheduled) return
        storeFlushScheduled = true
        mainHandler.postDelayed(storeFlushRunnable, STORE_FLUSH_DELAY_MS)
    }

    /**
     * The Instagram page (and the content script in it) went away without a final state patch.
     * Forget its bridge and pause any automation it was running so the UI and keep-screen-on flag
     * don't stay stuck on "running".
     */
    private fun onInstagramContentLost() {
        activeContentReplyProxy = null
        if (stateStore.isAutomationActive()) {
            val outcome = stateStore.pauseAutomationAfterContentLoss(
                "Paused — the Instagram page was closed or failed to load. Reopen it and tap Resume.",
            )
            applyDispatchSideEffects(outcome)
        } else {
            mainHandler.post { updateKeepScreenOnFlag() }
        }
    }

    /**
     * All WebViews share one renderer process. If Android kills it (memory pressure) or it crashes,
     * returning false from onRenderProcessGone kills the whole app. Recreate the Activity instead.
     */
    private fun recoverFromRendererLoss() {
        if (rendererRecoveryScheduled) return
        rendererRecoveryScheduled = true
        activeContentReplyProxy = null
        try {
            if (stateStore.isAutomationActive()) {
                stateStore.pauseAutomationAfterContentLoss(
                    "Paused — the Instagram page crashed and was reloaded. Tap Resume when ready.",
                )
            }
            stateStore.flushIfDirty()
        } catch (_: Exception) {
            // best effort
        }
        mainHandler.post {
            try {
                (panelWebView.parent as? ViewGroup)?.removeView(panelWebView)
                (instagramWebView.parent as? ViewGroup)?.removeView(instagramWebView)
            } catch (_: Exception) {
                // ignore
            }
            recreate()
        }
    }

    private fun dispatchControlToInstagram(type: String, action: String) {
        val proxy = activeContentReplyProxy ?: return
        val controlPayload = JSONObject()
            .put("kind", "CONTROL_MESSAGE")
            .put(
                "control",
                JSONObject()
                    .put("type", type)
                    .put("action", action),
            )
            .toString()
        proxy.postMessage(controlPayload)
    }

    private fun sendStopToInstagramContent() {
        dispatchControlToInstagram("CONTENT_SCRAPER_CONTROL", "stop")
        dispatchControlToInstagram("CONTENT_RUNNER_CONTROL", "stop")
    }

    private fun broadcastStateToWebViews(stateJson: String) {
        val quoted = JSONObject.quote(stateJson)
        panelWebView.evaluateJavascript(
            "window.__chaosTamerNotifyNativeState && window.__chaosTamerNotifyNativeState($quoted);",
            null,
        )
        val proxy = activeContentReplyProxy
        if (proxy != null) {
            proxy.postMessage("{\"kind\":\"STATE_PUSH\",\"state\":$stateJson}")
        }
    }

    private fun guessAssetMimeType(path: String): String {
        val lower = path.lowercase(Locale.US)
        return when {
            lower.endsWith(".html") -> "text/html"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "text/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".woff2") -> "font/woff2"
            else -> "application/octet-stream"
        }
    }

    @Keep
    inner class ChaosTamerPanelJsBridge {

        @JavascriptInterface
        fun getStateJson(): String {
            if (!panelOriginTrusted) return "{}"
            return stateStore.getStateJson()
        }

        @JavascriptInterface
        fun dispatchMessage(messageJson: String): String {
            if (!panelOriginTrusted) {
                return JSONObject()
                    .put("ok", false)
                    .put("error", "Untrusted panel origin.")
                    .toString()
            }

            // Pre-check SCRAPER_COMMAND / RUNNER_COMMAND start/resume when Instagram page isn't ready yet
            val parsed = try {
                JSONObject(messageJson)
            } catch (_: Exception) {
                null
            }
            val msgType = parsed?.optString("type", "").orEmpty()
            val action = parsed?.optString("action", "").orEmpty()

            if (
                (msgType == "SCRAPER_COMMAND" || msgType == "RUNNER_COMMAND") &&
                (action == "start" || action == "resume")
            ) {
                val igReady = activeContentReplyProxy != null &&
                    InstagramUrlPolicy.isStrictInstagramOrigin(currentInstagramUrl)
                mainHandler.post {
                    if (!InstagramUrlPolicy.isStrictInstagramOrigin(currentInstagramUrl)) {
                        instagramWebView.loadUrl(INSTAGRAM_HOME_URL)
                    }
                    if (workspaceMode == WorkspaceViewMode.PANEL) {
                        setWorkspaceMode(WorkspaceViewMode.SPLIT)
                    }
                }
                if (!igReady) {
                    return JSONObject()
                        .put("ok", false)
                        .put("state", JSONObject(stateStore.getStateJson()))
                        .put(
                            "error",
                            "Switched to Split View — sign into Instagram and open your Following list first, then tap Scan.",
                        )
                        .toString()
                }
            }

            val outcome = try {
                stateStore.dispatchPanelMessage(messageJson)
            } catch (err: Exception) {
                return JSONObject()
                    .put("ok", false)
                    .put("error", "Native store error: ${err.message ?: err.javaClass.simpleName}")
                    .toString()
            }
            applyDispatchSideEffects(outcome)
            return outcome.responseJson
        }

        @JavascriptInterface
        fun saveExportFile(filename: String, content: String, mimeType: String): Boolean {
            if (!panelOriginTrusted) return false
            val safeName = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank {
                "chaos-tamer-export.json"
            }
            val cleanMime = mimeType.substringBefore(';').trim().ifEmpty {
                if (safeName.lowercase(Locale.US).endsWith(".csv")) "text/csv" else "application/json"
            }
            mainHandler.post {
                pendingExportFilename = safeName
                pendingExportContent = content
                stashPendingExport(safeName, content)
                try {
                    val saveIntent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = cleanMime
                        putExtra(Intent.EXTRA_TITLE, safeName)
                    }
                    createExportDocumentLauncher.launch(saveIntent)
                } catch (err: Exception) {
                    Toast.makeText(
                        this@MainActivity,
                        "Could not open file saver: ${err.message}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            return true
        }

        @JavascriptInterface
        fun shareExportFile(filename: String, content: String, mimeType: String): Boolean {
            if (!panelOriginTrusted) return false
            val safeName = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank {
                "chaos-tamer-backup.json"
            }
            mainHandler.post {
                try {
                    val exportDir = File(cacheDir, "exports").apply { mkdirs() }
                    val outFile = File(exportDir, safeName)
                    outFile.writeText(content, StandardCharsets.UTF_8)
                    val uri = FileProvider.getUriForFile(
                        this@MainActivity,
                        "$packageName.fileprovider",
                        outFile,
                    )
                    val cleanMime = mimeType.substringBefore(';').trim().ifEmpty { "application/json" }
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = cleanMime
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "Chaos Tamer Backup ($safeName)")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Share Chaos Tamer Backup"))
                } catch (err: Exception) {
                    Toast.makeText(
                        this@MainActivity,
                        "Share failed: ${err.message}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            return true
        }
    }
}

/**
 * Custom dual-surface container keeping BOTH `instagramWebView` and `panelWebView` `View.VISIBLE`
 * with non-zero layout bounds across Panel, Split, and Instagram modes so Chromium never collapses
 * DOM geometry (`getBoundingClientRect` / `clientHeight`) or throttles active scan/runner timers.
 */
@SuppressLint("ViewConstructor")
class WorkspaceStageLayout(
    context: Context,
    private val igView: View,
    private val dividerView: View,
    private val panelView: View,
    private val dividerHeightPx: Int,
    private val minPaneHeightPx: Int,
    initialRatio: Float,
) : FrameLayout(context) {

    var mode: WorkspaceViewMode = WorkspaceViewMode.PANEL
        set(value) {
            field = value
            applyModeZOrderAndAccessibility()
            requestLayout()
            invalidate()
        }

    var splitRatio: Float = initialRatio
        set(value) {
            field = value.coerceIn(0.25f, 0.75f)
            if (mode == WorkspaceViewMode.SPLIT) {
                requestLayout()
            }
        }

    private var splitCompressedByIme: Boolean = false

    init {
        addView(igView)
        addView(dividerView)
        addView(panelView)
        applyModeZOrderAndAccessibility()
        viewTreeObserver.addOnGlobalFocusChangeListener { _, _ ->
            if (mode == WorkspaceViewMode.SPLIT && splitCompressedByIme) {
                applyModeZOrderAndAccessibility()
                invalidate()
            }
        }
    }

    private fun applyModeZOrderAndAccessibility() {
        when (mode) {
            WorkspaceViewMode.PANEL -> {
                panelView.translationZ = 10f
                igView.translationZ = 0f
                dividerView.translationZ = -2f
                dividerView.alpha = 0f
                dividerView.isClickable = false
                panelView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
                igView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            WorkspaceViewMode.INSTAGRAM -> {
                igView.translationZ = 10f
                panelView.translationZ = 0f
                dividerView.translationZ = -2f
                dividerView.alpha = 0f
                dividerView.isClickable = false
                igView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
                panelView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            WorkspaceViewMode.SPLIT -> {
                if (splitCompressedByIme) {
                    // When soft keyboard compresses total height below two readable panes,
                    // keep the actively focused WebView elevated so typing is never occluded.
                    val igActive = igView.hasFocus() || !panelView.hasFocus()
                    igView.translationZ = if (igActive) 10f else 0f
                    panelView.translationZ = if (igActive) 0f else 10f
                    dividerView.translationZ = -2f
                    dividerView.alpha = 0f
                    dividerView.isClickable = false
                    igView.importantForAccessibility =
                        if (igActive) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    panelView.importantForAccessibility =
                        if (igActive) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
                } else {
                    igView.translationZ = 0f
                    dividerView.translationZ = 5f
                    panelView.translationZ = 0f
                    dividerView.alpha = 1f
                    dividerView.isClickable = true
                    igView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    panelView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
                }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalW = MeasureSpec.getSize(widthMeasureSpec)
        val totalH = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(totalW, totalH)

        val exactW = MeasureSpec.makeMeasureSpec(totalW, MeasureSpec.EXACTLY)
        val canSplitCleanly = mode == WorkspaceViewMode.SPLIT && totalH > dividerHeightPx + minPaneHeightPx * 2
        val nextCompressed = mode == WorkspaceViewMode.SPLIT && !canSplitCleanly
        if (nextCompressed != splitCompressedByIme) {
            splitCompressedByIme = nextCompressed
            applyModeZOrderAndAccessibility()
        }

        if (canSplitCleanly) {
            val available = totalH - dividerHeightPx
            val igH = (available * splitRatio).roundToInt()
                .coerceIn(minPaneHeightPx, available - minPaneHeightPx)
            val panelH = available - igH

            igView.measure(exactW, MeasureSpec.makeMeasureSpec(igH, MeasureSpec.EXACTLY))
            dividerView.measure(exactW, MeasureSpec.makeMeasureSpec(dividerHeightPx, MeasureSpec.EXACTLY))
            panelView.measure(exactW, MeasureSpec.makeMeasureSpec(panelH, MeasureSpec.EXACTLY))
        } else {
            val exactH = MeasureSpec.makeMeasureSpec(max(1, totalH), MeasureSpec.EXACTLY)
            igView.measure(exactW, exactH)
            dividerView.measure(exactW, MeasureSpec.makeMeasureSpec(dividerHeightPx, MeasureSpec.EXACTLY))
            panelView.measure(exactW, exactH)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top

        if (mode == WorkspaceViewMode.SPLIT && !splitCompressedByIme && h > dividerHeightPx + minPaneHeightPx * 2) {
            val igH = igView.measuredHeight
            igView.layout(0, 0, w, igH)
            dividerView.layout(0, igH, w, igH + dividerHeightPx)
            panelView.layout(0, igH + dividerHeightPx, w, h)
        } else {
            igView.layout(0, 0, w, h)
            dividerView.layout(0, 0, w, dividerHeightPx)
            panelView.layout(0, 0, w, h)
        }
    }
}
