package com.versarje.dizibrowser

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var urlInput: EditText
    private lateinit var rootLayout: LinearLayout
    private lateinit var fullscreenContainer: FrameLayout
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    // Video önü reklam, bahis ve pop-up sunucu kelimeleri
    private val blockedKeywords = listOf(
        "doubleclick", "googlesyndication", "googleadservices", "popads",
        "popcash", "propellerads", "exoclick", "adsterra", "juicyads",
        "vast", "vpaid", "preroll", "midroll", "popunder", "clickadu",
        "bet", "casino", "bahis", "bonus", "slot", "rulet", "meritking",
        "grandpasha", "1xbet", "betturkey", "ads.", "adserver"
    )

    // İzin verilen harici video oynatıcı domainleri
    private val allowedVideoHosts = listOf(
        "vidmoly", "sibnet", "ok.ru", "vk.com", "dailymotion",
        "vimeo", "youtube", "googlevideo", "closeload", "rapidrame",
        "streamtape", "dood", "filemoon", "uqload"
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Ana kapsayıcı
        val mainFrame = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
        }

        // Üst çubuk + WebView dikey düzen
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Adres çubuğu satırı
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#111111"))
            setPadding(16, 16, 16, 16)
        }

        urlInput = EditText(this).apply {
            hint = "Site adresi yaz (örn: dizipal...)"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setBackgroundColor(Color.parseColor("#222222"))
            setPadding(24, 16, 24, 16)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val goBtn = Button(this).apply {
            text = "GİT"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#E50914"))
        }

        topBar.addView(urlInput)
        topBar.addView(goBtn)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setBackgroundColor(Color.BLACK)
        }

        rootLayout.addView(topBar)
        rootLayout.addView(webView)

        fullscreenContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }

        mainFrame.addView(rootLayout)
        mainFrame.addView(fullscreenContainer)
        setContentView(mainFrame)

        // WebView Ayarları
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(true) // Pop-up yakalamak için açık tutup onCreateWindow'da engelliyoruz
            javaScriptCanOpenWindowsAutomatically = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = "Mozilla/5.0 (Linux; Android 14; Honor 600) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36"
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url?.toString()?.lowercase()
                    ?: return super.shouldInterceptRequest(view, request)

                if (blockedKeywords.any { url.contains(it) }) {
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val targetUrl = request?.url ?: return false
                val targetHost = targetUrl.host?.lowercase() ?: return false
                val currentHost = Uri.parse(view?.url ?: "").host?.lowercase() ?: ""

                // Eğer tıklanan link bilinen bir reklam/bahis kelimesi içeriyorsa engelle
                if (blockedKeywords.any { targetUrl.toString().lowercase().contains(it) }) {
                    return true
                }

                // Aynı site veya izinli video oynatıcı ise aç
                if (currentHost.isEmpty() || targetHost.contains(currentHost) ||
                    allowedVideoHosts.any { targetHost.contains(it) }
                ) {
                    return false
                }

                // Dışarıya (bahis/reklam sekmesine) fırlatmaya çalışan tüm yönlendirmeleri kes
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                urlInput.setText(url ?: "")
                // Sayfa içi sabit bahis banner ve gizli overlay'leri gizle
                val hideAdsJs = """
                    javascript:(function() {
                        var selectors = ['[class*="reklam"]', '[id*="reklam"]', '[class*="banner"]', '[id*="banner"]', '[class*="popup"]', '.ads', '.ad-box'];
                        selectors.forEach(function(sel) {
                            document.querySelectorAll(sel).forEach(function(el) { el.style.display = 'none'; });
                        });
                    })()
                """.trimIndent()
                view?.evaluateJavascript(hideAdsJs, null)
            }
        }

        // Tam ekran video ve yeni sekme (pop-up) engelleme
        webView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                // Oynat tuşuna basınca açılan yeni sekme reklamlarını tamamen reddet
                return false
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.addView(view)
                fullscreenContainer.visibility = View.VISIBLE
                rootLayout.visibility = View.GONE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }

            override fun onHideCustomView() {
                if (customView == null) return
                fullscreenContainer.visibility = View.GONE
                fullscreenContainer.removeView(customView)
                customView = null
                customViewCallback?.onCustomViewHidden()
                rootLayout.visibility = View.VISIBLE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }

        val loadUrlAction = {
            var input = urlInput.text.toString().trim()
            if (input.isNotEmpty()) {
                if (!input.startsWith("http://") && !input.startsWith("https://")) {
                    input = "https://$input"
                }
                webView.loadUrl(input)
            }
        }

        goBtn.setOnClickListener { loadUrlAction() }
        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                loadUrlAction()
                true
            } else {
                false
            }
        }
    }

    override fun onBackPressed() {
        if (customView != null) {
            webView.webChromeClient?.onHideCustomView()
        } else if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}
