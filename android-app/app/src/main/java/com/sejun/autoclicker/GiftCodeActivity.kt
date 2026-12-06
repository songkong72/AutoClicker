package com.sejun.autoclicker

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL

/**
 * 기프트 코드 자동 채우기 창(어두운 전체 화면).
 * wosrewards.com을 폰 언어와 어두운 테마로 열고, 저장해 둔 플레이어 ID 목록을 입력칸(#paragraph)에 자동 채워 준다.
 */
class GiftCodeActivity : Activity() {
    companion object {
        private const val TAG = "GiftCodeActivity"
        private const val CACHE_TTL_MS = 10 * 60 * 1000L
        @Volatile private var cachedCodes: List<String> = emptyList()
        @Volatile private var cachedAtMs: Long = 0L

        fun open(context: Context) {
            val intent = Intent(context, GiftCodeActivity::class.java)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }

        /** 설정 팝업의 쿠폰 탭에서 쓸 활성 코드 목록을 가볍게 불러온다(10분 캐시, 실패 시 빈 목록). */
        fun fetchActiveCodesAsync(onDone: (List<String>) -> Unit) {
            val now = System.currentTimeMillis()
            val prev = cachedCodes
            if (prev.isNotEmpty() && now - cachedAtMs < CACHE_TTL_MS) {
                onDone(prev)
                return
            }
            val main = Handler(Looper.getMainLooper())
            Thread {
                val found = try {
                    val conn = (URL("https://${GiftCodeAccounts.HOST}/").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 5000
                        readTimeout = 5000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
                    }
                    try {
                        if (conn.responseCode in 200..299) {
                            val html = conn.inputStream.bufferedReader().use { it.readText() }
                            GiftCodeAccounts.parseActiveCodes(html)
                        } else emptyList()
                    } finally {
                        conn.disconnect()
                    }
                } catch (_: Exception) {
                    emptyList()
                }
                if (found.isNotEmpty()) {
                    cachedCodes = found
                    cachedAtMs = System.currentTimeMillis()
                }
                main.post { onDone(if (found.isNotEmpty()) found else cachedCodes) }
            }.start()
        }
    }

    private var web: WebView? = null
    private lateinit var banner: TextView
    private lateinit var webHost: FrameLayout
    private val handler = Handler(Looper.getMainLooper())
    private var accounts: List<GiftCodeAccount> = emptyList()
    private var fillAttemptSeq = 0

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun pillBg(hex: String, radiusDp: Int = 8) = GradientDrawable().apply {
        setColor(Color.parseColor(hex))
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun localeUrl(path: String = ""): String {
        val loc = resources.configuration.locales[0]
        return GiftCodeAccounts.urlFor(loc?.language, loc?.script, loc?.country, path)
    }

    private fun reloadAccounts() {
        val prefs = getSharedPreferences("AutoClickerPrefs", MODE_PRIVATE)
        accounts = GiftCodeAccounts.decode(prefs.getString(GiftCodeAccounts.PREF_KEY, null))
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        T.use(this)
        reloadAccounts()

        val darkBar = Color.parseColor("#0F172A")
        val darkWeb = Color.parseColor("#0B1220")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(darkBar)
            fitsSystemWindows = true
        }

        // 상단 어두운 막대: ← 기프트 코드 | [ID 채우기] [복사] [⋮]
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(darkBar)
            setPadding(dp(8), 0, dp(10), 0)
        }
        bar.addView(TextView(this).apply {
            text = "←"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(40), dp(44)))

        bar.addView(TextView(this).apply {
            text = T.a.giftTitle
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })

        bar.addView(TextView(this).apply {
            text = T.a.giftFillBtn
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = pillBg("#2563EB", 8)
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener {
                reloadAccounts()
                if (accounts.isEmpty()) {
                    setBanner(T.a.giftBannerNoIds, "#1E293B", "#94A3B8")
                    Toast.makeText(this@GiftCodeActivity, T.a.giftNoIdsToCopy, Toast.LENGTH_SHORT).show()
                } else {
                    runAutoFill(allowRetry = false, notifyToast = true)
                }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })

        bar.addView(TextView(this).apply {
            text = T.a.copy
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#E2E8F0"))
            background = pillBg("#1E293B", 8)
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { copyAccountLines() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })

        val btnMore = TextView(this).apply {
            text = "⋮"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            background = pillBg("#1E293B", 8)
            gravity = Gravity.CENTER
            setOnClickListener { showMoreMenu(it) }
        }
        bar.addView(btnMore, LinearLayout.LayoutParams(dp(34), dp(34)))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))

        // 얇은 상태 띠
        banner = TextView(this).apply {
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setTextColor(Color.parseColor("#CBD5E1"))
            setBackgroundColor(Color.parseColor("#1E293B"))
            text = T.a.giftBannerLoading
        }
        root.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // WebView 컨테이너를 먼저 붙이고 setContentView를 끝낸 뒤 WebView와 시스템바 색을 안전하게 초기화한다
        webHost = FrameLayout(this).apply { setBackgroundColor(darkWeb) }
        root.addView(webHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        root.post {
            try {
                @Suppress("DEPRECATION")
                window.statusBarColor = darkBar
                @Suppress("DEPRECATION")
                window.navigationBarColor = darkBar
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    window.insetsController?.setSystemBarsAppearance(
                        0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    )
                }
            } catch (t: Throwable) {
                Log.w(TAG, "시스템 바 어두운 테마 적용 건너뜀", t)
            }
        }

        mountWebView(darkWeb)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun mountWebView(darkWeb: Int) {
        try {
            val wv = WebView(this).apply {
                setBackgroundColor(darkWeb)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                @Suppress("DEPRECATION")
                settings.databaseEnabled = true
                settings.javaScriptCanOpenWindowsAutomatically = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val uri = request?.url ?: return false
                        val target = uri.toString()
                        if (GiftCodeAccounts.isWosRewardsUrl(target)) return false
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, uri))
                        } catch (_: Exception) { }
                        return true
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (isFinishing || isDestroyed) return
                        try {
                            view?.evaluateJavascript(GiftCodeAccounts.buildDarkThemeScript(), null)
                        } catch (_: Throwable) { }
                        if (GiftCodeAccounts.isHomePage(url)) {
                            reloadAccounts()
                            if (accounts.isEmpty()) {
                                setBanner(T.a.giftBannerNoIds, "#1E293B", "#94A3B8")
                            } else {
                                runAutoFill(allowRetry = true, notifyToast = false)
                            }
                        } else {
                            banner.visibility = View.GONE
                        }
                    }

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        Log.w(TAG, "WebView 렌더러 종료됨")
                        destroyWebView()
                        showWebFallback("WebView renderer stopped")
                        return true
                    }
                }
            }
            try {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
            } catch (t: Throwable) {
                Log.w(TAG, "CookieManager 설정 건너뜀", t)
            }
            webHost.removeAllViews()
            webHost.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            web = wv
            wv.loadUrl(localeUrl())
        } catch (t: Throwable) {
            Log.e(TAG, "WebView 초기화 실패", t)
            showWebFallback(t.message?.take(48) ?: t.javaClass.simpleName)
        }
    }

    /** 기기 WebView가 열리지 않는 예외 상황에서도 앱이 죽지 않고 외부 브라우저로 바로 이어가게 한다. */
    private fun showWebFallback(reason: String) {
        setBanner(T.a.giftWebFallback(reason), "#451A03", "#FCD34D")
        webHost.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        box.addView(TextView(this).apply {
            text = T.a.giftWebFallback(reason)
            textSize = 14f
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        box.addView(TextView(this).apply {
            text = T.a.giftMenuBrowser
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = pillBg("#10B981", 12)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setOnClickListener { openExternalBrowser() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(18) })
        webHost.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun openExternalBrowser() {
        reloadAccounts()
        if (accounts.isNotEmpty()) {
            TextShare.copy(this, T.a.giftTitle, GiftCodeAccounts.formatLines(accounts))
            Toast.makeText(this, T.a.giftBrowserHint, Toast.LENGTH_LONG).show()
        }
        val target = web?.url?.takeIf { GiftCodeAccounts.isWosRewardsUrl(it) } ?: localeUrl()
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target))) } catch (_: Exception) { }
    }

    private fun setBanner(text: String, bgHex: String, fgHex: String) {
        banner.visibility = View.VISIBLE
        banner.text = text
        banner.setBackgroundColor(Color.parseColor(bgHex))
        banner.setTextColor(Color.parseColor(fgHex))
    }

    private fun runAutoFill(allowRetry: Boolean, notifyToast: Boolean) {
        val wv = web ?: return
        val lines = GiftCodeAccounts.formatLines(accounts)
        val count = accounts.size
        val seq = ++fillAttemptSeq
        try {
            wv.evaluateJavascript(GiftCodeAccounts.buildAutoFillScript(lines)) { raw ->
                if (isFinishing || isDestroyed || seq != fillAttemptSeq) return@evaluateJavascript
                val ok = raw?.contains("ok") == true
                if (ok) {
                    setBanner("✓ " + T.a.giftBannerFilled(count), "#064E3B", "#6EE7B7")
                    if (notifyToast) Toast.makeText(this, T.a.giftBannerFilled(count), Toast.LENGTH_SHORT).show()
                } else if (allowRetry) {
                    handler.postDelayed({
                        if (!isFinishing && !isDestroyed && seq == fillAttemptSeq) {
                            runAutoFill(allowRetry = false, notifyToast = notifyToast)
                        }
                    }, 400L)
                } else {
                    setBanner(T.a.giftBannerNotFound, "#451A03", "#FCD34D")
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "자동 채우기 스크립트 실행 실패", t)
            setBanner(T.a.giftBannerNotFound, "#451A03", "#FCD34D")
        }
    }

    private fun copyAccountLines() {
        reloadAccounts()
        if (accounts.isEmpty()) {
            Toast.makeText(this, T.a.giftNoIdsToCopy, Toast.LENGTH_SHORT).show()
            return
        }
        TextShare.copy(this, T.a.giftTitle, GiftCodeAccounts.formatLines(accounts))
    }

    private fun showMoreMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, T.a.giftMenuAddCode)
        menu.menu.add(0, 2, 1, T.a.giftMenuStatus)
        menu.menu.add(0, 3, 2, T.a.giftMenuBrowser)
        menu.menu.add(0, 4, 3, T.a.giftMenuReload)
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { web?.loadUrl(localeUrl("addgiftcode")); true }
                2 -> { web?.loadUrl(localeUrl("taskstatus")); true }
                3 -> { openExternalBrowser(); true }
                4 -> { web?.reload(); true }
                else -> false
            }
        }
        menu.show()
    }

    private fun destroyWebView() {
        val wv = web ?: return
        web = null
        try {
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.destroy()
        } catch (_: Throwable) { }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val wv = web
        if (wv != null && wv.canGoBack()) wv.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        destroyWebView()
        super.onDestroy()
    }
}
