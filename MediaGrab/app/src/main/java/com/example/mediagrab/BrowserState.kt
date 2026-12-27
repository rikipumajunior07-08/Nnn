package com.example.mediagrab

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.*
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.widget.Toast
import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

private const val SNIFFER_JS = """
(function(){
  function isSearchPage(){
    var h=location.hostname.toLowerCase(), p=location.pathname;
    return ((h==='google.com'||h.endsWith('.google.com'))&&p==='/search')
      ||((h==='bing.com'||h.endsWith('.bing.com'))&&p==='/search')
      ||h==='duckduckgo.com'||h.endsWith('.duckduckgo.com');
  }
  if(window.__mgSniffer){
    window.__mgSetSnifferEnabled(!isSearchPage());
    return;
  }
  window.__mgSniffer=1;
  window.__mgSnifferEnabled=!isSearchPage();
  function report(url,kind,mime,label){
    if(!window.__mgSnifferEnabled||!url||!/^https?:/i.test(url)||!window.MG) return;
    MG.found(JSON.stringify({url:url,kind:kind||'',mime:mime||'',label:label||'',referrer:document.referrer||''}));
  }
  function scan(){
    if(!window.__mgSnifferEnabled) return;
    document.querySelectorAll('video,audio,source,track').forEach(function(e){
      var u=e.currentSrc||e.src;
      if(!u) return;
      var tag=e.tagName.toLowerCase(), parent=e.parentElement;
      var audio=tag==='audio'||(parent&&parent.tagName==='AUDIO');
      var label=e.srclang||e.label||'';
      report(u,tag==='track'?'subtitle':audio?'audio':'video','',label);
    });
    document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:audio"]').forEach(function(e){
      report(e.content,'video','','');
    });
  }
  window.__mgSetSnifferEnabled=function(enabled){
    window.__mgSnifferEnabled=!!enabled&&!isSearchPage();
    if(window.__mgSnifferEnabled) scan();
  };
  function watchMedia(e){
    if(!e||e.__mgWatch) return; e.__mgWatch=1;
    ['loadstart','loadedmetadata','playing','emptied'].forEach(function(n){
      e.addEventListener(n,function(){
        var u=e.currentSrc||e.src;
        if(u) report(u,e.tagName==='AUDIO'?'audio':'video','');
      },true);
    });
  }
  document.querySelectorAll('video,audio').forEach(watchMedia);
  document.addEventListener('loadstart',function(ev){watchMedia(ev.target);},true);
  document.addEventListener('playing',function(ev){watchMedia(ev.target);},true);
  var fetch0=window.fetch;
  if(fetch0) window.fetch=function(){
    var input=arguments[0], requested=typeof input==='string'?input:(input&&input.url)||'';
    return fetch0.apply(this,arguments).then(function(response){
      report(response.url||requested,'',response.headers&&response.headers.get('content-type'),'');
      return response;
    });
  };
  var open0=XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open=function(method,url){
    this.__mgUrl=String(url||'');
    this.addEventListener('load',function(){
      var mime=''; try{mime=this.getResponseHeader('content-type')||'';}catch(e){}
      report(this.responseURL||this.__mgUrl,'',mime,'');
    });
    return open0.apply(this,arguments);
  };
  scan();
  new MutationObserver(function(records){
    records.forEach(function(r){
      if(r.type==='childList') r.addedNodes.forEach(function(n){
        if(n.nodeType!==1) return;
        if(n.matches&&n.matches('video,audio')) watchMedia(n);
        if(n.querySelectorAll) n.querySelectorAll('video,audio').forEach(watchMedia);
      });
    });
    scan();
  }).observe(document,{subtree:true,childList:true,attributes:true,attributeFilter:['src','href']});
})();
"""

// Mencari player, sumber dan trek subtitle di halaman serta iframe.
private const val SCAN_JS = """
(function(){
  function scan(){
    if(window.__mgSnifferEnabled===false)return;
    document.querySelectorAll('video,audio,source,track').forEach(function(e){
      var u=e.currentSrc||e.src;if(!u)return;
      var p=e.parentElement,a=e.tagName==='AUDIO'||(p&&p.tagName==='AUDIO');
      MG.found(JSON.stringify({url:u,kind:e.tagName==='TRACK'?'subtitle':a?'audio':'video',
        label:e.srclang||e.label||'',referrer:document.referrer||''}));
    });
  }
  scan(); setTimeout(scan,3000);
})();
"""

// Mendengarkan video/audio yang BENAR-BENAR diputar (bukan pratinjau/thumbnail) lalu memberi tahu aplikasi.
private const val PLAY_JS = """
(function(){
  if(window.__mgPlay) return; window.__mgPlay=1;
  document.addEventListener('loadstart',function(ev){ var e=ev.target; if(e&&e.tagName) e.__mgLs=Date.now(); },true);
  document.addEventListener('playing',function(ev){
    var e=ev.target; if(!e||(e.tagName!=='VIDEO'&&e.tagName!=='AUDIO')) return;
    if(e.loop) return;
    if(isFinite(e.duration)&&e.duration>0&&e.duration<10) return;
    if(e.tagName==='VIDEO'){ var r=e.getBoundingClientRect(); if(r.width<180||r.height<100) return; }
    if(e.muted&&e.autoplay) return;
    if(window.MG&&MG.backgroundOn()&&!e.__mgBgPlaying){e.__mgBgPlaying=1;MG.mediaStarted();}
    var u=e.currentSrc||e.src||'';
    MG.playing(JSON.stringify({url:u,kind:e.tagName==='AUDIO'?'audio':'video',
      start:e.__mgLs||0,referrer:document.referrer||''}));
  },true);
  ['pause','ended','emptied'].forEach(function(n){document.addEventListener(n,function(ev){
    var e=ev.target;
    if(e&&e.__mgBgPlaying){e.__mgBgPlaying=0;if(window.MG)MG.mediaStopped();}
  },true);});
  window.addEventListener('pagehide',function(){
    document.querySelectorAll('video,audio').forEach(function(e){
      if(e.__mgBgPlaying){e.__mgBgPlaying=0;if(window.MG)MG.mediaStopped();}
    });
  });
})();
"""

private const val YOUTUBE_MEDIA_JS = """
(function(){
  var host=location.hostname.toLowerCase();
  if(!(host==='youtube.com'||host.endsWith('.youtube.com'))||!window.MG||window.__mgYtMedia) return;
  window.__mgYtMedia=1;
  function reportPlayer(o){
    try {
      var d=o&&o.streamingData, fs=(d&&d.adaptiveFormats)||[];
      if(!d)return;
      var audio=fs.filter(function(f){return /^audio\//i.test(f.mimeType||'')&&f.url;})
        .sort(function(a,b){return (b.bitrate||0)-(a.bitrate||0);})[0];
      fs.forEach(function(f){
        if(!f.url)return;
        var m=(f.mimeType||'').split(';')[0], a=/^audio\//i.test(m);
        MG.youtube(JSON.stringify({url:f.url,mime:m,resolution:f.qualityLabel||'',
          audioUrl:(!a&&audio)?audio.url:'',referer:location.href}));
      });
      (d.formats||[]).forEach(function(f){
        if(f.url)MG.youtube(JSON.stringify({url:f.url,mime:(f.mimeType||'').split(';')[0],
          resolution:f.qualityLabel||'',referer:location.href}));
      });
    } catch(e) {}
  }
  function inspect(value){if(value&&typeof value==='object')reportPlayer(value);}
  var initial=window.ytInitialPlayerResponse;
  if(initial)inspect(initial);
  try {
    Object.defineProperty(window,'ytInitialPlayerResponse',{configurable:true,
      get:function(){return initial;},set:function(value){initial=value;inspect(value);}});
  } catch(e) {}
  var parse=JSON.parse;
  JSON.parse=function(){var value=parse.apply(this,arguments);inspect(value);return value;};
  var fetch0=window.fetch;
  if(fetch0)window.fetch=function(){
    var result=fetch0.apply(this,arguments);
    result.then(function(response){
      if(/\/youtubei\/v1\/player(?:[?&#]|$)/.test(response.url||'')){
        response.clone().json().then(inspect).catch(function(){});
      }
    });
    return result;
  };
  var open0=XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open=function(method,url){
    this.__mgYtPlayer=/\/youtubei\/v1\/player(?:[?&#]|$)/.test(String(url||''));
    if(this.__mgYtPlayer)this.addEventListener('load',function(){
      try{inspect(this.responseType==='json'?this.response:JSON.parse(this.responseText));}catch(e){}
    });
    return open0.apply(this,arguments);
  };
})();
"""

private const val DESKTOP_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

const val HOME_URL = "https://duckduckgo.com"

private fun isYoutubeHost(host: String?): Boolean =
    host.equals("youtube.com", true) || host?.endsWith(".youtube.com", true) == true

private val compoundPublicSuffixes = setOf("co.uk", "com.au", "co.jp", "com.br", "co.nz", "co.in")

private fun siteDomain(host: String?): String? {
    val labels = host?.lowercase()?.trimEnd('.')?.split('.') ?: return null
    if (labels.size < 2) return host
    val suffix = labels.takeLast(2).joinToString(".")
    return labels.takeLast(if (suffix in compoundPublicSuffixes) 3 else 2).joinToString(".")
}

private fun isSearchPage(url: String): Boolean {
    val uri = Uri.parse(url)
    val host = uri.host?.lowercase() ?: return false
    val path = uri.path ?: "/"
    return ((host == "google.com" || host.endsWith(".google.com")) && path == "/search") ||
        ((host == "bing.com" || host.endsWith(".bing.com")) && path == "/search") ||
        host == "duckduckgo.com" || host.endsWith(".duckduckgo.com")
}

/** Satu tab browser: WebView sendiri, alamat, judul, dan media yang terdeteksi di halamannya. */
class TabState(
    val id: Int, private val context: Context, val prefs: Prefs, startUrl: String,
    savedTitle: String = "", loadNow: Boolean = true, private val onChanged: () -> Unit = {}
) {
    var address by mutableStateOf("")
    var title by mutableStateOf("")
    var progress by mutableFloatStateOf(0f)
    var canGoBack by mutableStateOf(false)
    var desktop by mutableStateOf(false)
    var zoomPercent by mutableIntStateOf(100)        // zoom halaman saat ini (100% = ukuran biasa)
    private var curScale = 0f
    val media = mutableStateListOf<MediaItem>()
    val probeErrors = mutableStateMapOf<String, String>()
    val variants = mutableStateMapOf<String, List<HlsOption>>()   // m3u8 -> pilihan kualitas
    val dashVariants = mutableStateMapOf<String, List<DashOption>>()
    val sizes = mutableStateMapOf<String, Long>()                 // url -> ukuran (byte)
    val probed = mutableStateMapOf<String, Boolean>()             // url -> pemeriksaan selesai
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Media hasil sniff jaringan yang BELUM ditampilkan: baru dipromosikan saat video diputar / layar diketuk.
    private class Pending(val item: MediaItem, val ts: Long)
    private val pending = ArrayList<Pending>()
    var pendingCount by mutableIntStateOf(0)
    /** Tautan yang baru ditekan lama; layar peramban menampilkan pilihannya. */
    var longLink by mutableStateOf<String?>(null)
    @Volatile private var pageHost: String? = null
    @Volatile private var searchPage = isSearchPage(startUrl)
    @Volatile private var navigationHost: String? = siteDomain(Uri.parse(startUrl).host)
    @Volatile private var lastTap = 0L
    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f

    private val main = Handler(Looper.getMainLooper())
    private var created = false
    private var activeMediaElements = 0
    private var playbackServiceStarted = false
    private var loadFailed = false
    private var failedUrl: String? = null
    private var errorShown = false
    private var pendingUrl: String? = null     // tab hasil pemulihan yang baru dimuat saat dibuka
    private var mobileUa: String = ""
    var verificationHost by mutableStateOf<String?>(null)
        private set
    val verificationMode: Boolean
        get() = verificationHost != null && verificationHost == siteDomain(Uri.parse(address).host)
    private inner class BackgroundWebView(context: Context) : WebView(context) {
        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(if (prefs.youtubeFeatures) android.view.View.VISIBLE else visibility)
        }
    }

    val webView: WebView by lazy {
        BackgroundWebView(context).also {
            created = true
            mobileUa = it.settings.userAgentString
            it.setBackgroundColor(0xFF0A0A0A.toInt())
            setup(it)
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun adOn(): Boolean = prefs.adBlock

    @JavascriptInterface
    fun backgroundOn(): Boolean = prefs.youtubeFeatures

    @JavascriptInterface
    fun mediaStarted() {
        if (!prefs.youtubeFeatures) return
        synchronized(this@TabState) {
            activeMediaElements++
            if (activeMediaElements == 1) {
                playbackServiceStarted = true
                PlaybackService.start(context)
            }
        }
    }

    @JavascriptInterface
    fun mediaStopped() {
        synchronized(this@TabState) {
            activeMediaElements = (activeMediaElements - 1).coerceAtLeast(0)
            if (activeMediaElements == 0 && playbackServiceStarted) {
                playbackServiceStarted = false
                PlaybackService.stop(context)
            }
        }
    }

    @JavascriptInterface
    fun youtube(json: String) {
        val data = try { JSONObject(json) } catch (_: Exception) { return }
        val url = data.optString("url")
        if (!url.startsWith("http")) return
        val mime = data.optString("mime")
        val type = MediaSniffer.match(url, mime) ?: when {
            mime.startsWith("audio/") -> "m4a"
            else -> "mp4"
        }
        val audioUrl = data.optString("audioUrl").takeIf { it.startsWith("http") }
        val headers = mutableMapOf("Referer" to address)
        data.optString("referer").takeIf { it.startsWith("http") }?.let { headers["Referer"] = it }
        val item = MediaItem(
            url, type, headers, audioUrl = audioUrl,
            resolution = data.optString("resolution").takeIf { it.isNotBlank() }
        )
        main.post { promote(item) }
    }

        @JavascriptInterface
        fun found(s: String) {
            if (searchPage) return
            val data = try { JSONObject(s) } catch (_: Exception) { null }
            val url = data?.optString("url") ?: s.substringBeforeLast('|', "")
            if (!url.startsWith("http")) return
            val kind = data?.optString("kind").orEmpty()
            val detected = MediaSniffer.match(url, data?.optString("mime"))
            if (data != null && kind.isBlank() && detected == null) return
            val type = detected ?: if (kind == "subtitle") "vtt" else if (kind == "audio") "mp3" else "mp4"
            val referrer = data?.optString("referrer").orEmpty()
            val label = data?.optString("label")?.takeIf { it.isNotBlank() }
            val headers = if (referrer.isNotBlank()) mapOf("Referer" to referrer) else emptyMap()
            main.post {
                if (media.none { it.url == url }) addMedia(MediaItem(url, type, headers, language = label))
            }
        }

        /** Dipanggil JS saat video/audio mulai diputar: "url|jenis|waktuMulaiMuat". */
        @JavascriptInterface
        fun playing(s: String) {
            if (searchPage) return
            val data = try { JSONObject(s) } catch (_: Exception) { null }
            if (data != null) {
                val url = data.optString("url")
                val kind = data.optString("kind")
                val start = data.optLong("start")
                val referrer = data.optString("referrer")
                main.post {
                    if (url.startsWith("http") && referrer.isNotBlank()) {
                        val existing = pending.firstOrNull { it.item.url == url }?.item
                        promote(existing?.copy(headers = existing.headers + ("Referer" to referrer))
                            ?: MediaItem(url, MediaSniffer.match(url) ?: if (kind == "audio") "mp3" else "mp4",
                                mapOf("Referer" to referrer)))
                    } else onPlaying(url, kind, start)
                }
                return
            }
            val i2 = s.lastIndexOf('|')
            if (i2 < 1) return
            val i1 = s.lastIndexOf('|', i2 - 1)
            if (i1 < 0) return
            val url = s.substring(0, i1)
            val kind = s.substring(i1 + 1, i2)
            val start = s.substring(i2 + 1).toLongOrNull() ?: 0L
            main.post { onPlaying(url, kind, start) }
        }
    }

    private fun addPending(item: MediaItem, ts: Long) {
        if (shouldIgnoreYoutubeItem(item) || MediaSniffer.isStreamingFragment(item.url)) return
        if (media.any { it.url == item.url } || pending.any { it.item.url == item.url }) return
        pending.add(Pending(item.copy(headers = buildHeaders(item)), ts))
        if (pending.size > 200) pending.removeAt(0)
        pendingCount = pending.size
    }

    private fun promote(item: MediaItem) {
        if (shouldIgnoreYoutubeItem(item) || MediaSniffer.isStreamingFragment(item.url)) return
        pending.removeAll { it.item.url == item.url }
        pendingCount = pending.size
        addMedia(item)
    }

    /** Video diputar: tampilkan hanya media yang dimuat pemutar itu. */
    private fun onPlaying(url: String, kind: String, start: Long) {
        val now = System.currentTimeMillis()
        if (url.startsWith("http")) {
            val type = MediaSniffer.match(url) ?: if (kind == "audio") "mp3" else "mp4"
            promote(pending.firstOrNull { it.item.url == url }?.item ?: MediaItem(url, type))
            return
        }
        // blob: (hls.js / MSE): ambil playlist yang diminta sekitar saat video mulai dimuat
        val from = if (start > 0) start - 8_000 else now - 20_000
        val win = pending.filter { it.ts in from..now }
        val use = win.filter { it.item.type == "m3u8" || it.item.type == "mpd" }.ifEmpty { win.takeLast(1) }
        use.forEach { promote(it.item) }
    }

    /** Cadangan: tampilkan semua media yang ditemukan di halaman (termasuk pratinjau). */
    fun showAllPending() {
        pending.toList().forEach { promote(it.item) }
    }

    init {
        if (loadNow) webView.loadUrl(startUrl)
        else { pendingUrl = startUrl; address = startUrl; title = savedTitle }
    }

    /** Muat halaman tab hasil pemulihan (dipanggil saat tab dipilih). */
    fun ensureLoaded() {
        pendingUrl?.let { pendingUrl = null; webView.loadUrl(it) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setup(wv: WebView) {
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            setSupportMultipleWindows(true)           // pop-up ditangani di onCreateWindow
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            setSupportZoom(true)                       // zoom dua jari + tombol zoom mode desktop
            builtInZoomControls = true
            displayZoomControls = false
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downAt = ev.eventTime; downX = ev.x; downY = ev.y }
                MotionEvent.ACTION_UP ->
                    if (ev.eventTime - downAt < 400 && abs(ev.x - downX) < 30 && abs(ev.y - downY) < 30)
                        lastTap = System.currentTimeMillis()
            }
            false
        }
        // Tekan lama pada tautan (teks atau gambar). Selain tautan, perilaku bawaan tetap jalan.
        wv.setOnLongClickListener {
            val type = wv.hitTestResult.type
            if (type != WebView.HitTestResult.SRC_ANCHOR_TYPE &&
                type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) return@setOnLongClickListener false
            val msg = Handler(Looper.getMainLooper()) { m ->
                m.data.getString("url")?.takeIf { it.startsWith("http") }?.let { longLink = it }
                true
            }.obtainMessage()
            wv.requestFocusNodeHref(msg)
            true
        }
        wv.addJavascriptInterface(Bridge(), "MG")
        // Harus jalan sebelum skrip YouTube; di WebView lama disuntik saat halaman mulai dimuat
        val earlyScript = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (earlyScript) {
            WebViewCompat.addDocumentStartJavaScript(wv, SNIFFER_JS, setOf("*"))
            WebViewCompat.addDocumentStartJavaScript(wv, PLAY_JS, setOf("*"))
            WebViewCompat.addDocumentStartJavaScript(
                wv, YOUTUBE_MEDIA_JS, setOf("https://youtube.com", "https://*.youtube.com")
            )
            WebViewCompat.addDocumentStartJavaScript(
                wv, YOUTUBE_AD_JS, setOf("https://youtube.com", "https://*.youtube.com")
            )
            WebViewCompat.addDocumentStartJavaScript(
                wv, YOUTUBE_BACKGROUND_JS, setOf("https://youtube.com", "https://*.youtube.com")
            )
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: android.view.View, callback: CustomViewCallback) {
                val a = context as? Activity
                if (a == null) callback.onCustomViewHidden() else Fullscreen.show(a, view, callback)
            }

            override fun onHideCustomView() { Fullscreen.hide() }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress = newProgress / 100f
            }

            override fun onCreateWindow(
                view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message
            ): Boolean {
                if (prefs.adBlock && !verificationMode) return false // blokir pop-up saat AdBlock aktif
                val temp = WebView(context)
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        view.loadUrl(r.url.toString()); v.destroy(); return true
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = temp
                resultMsg.sendToTarget()
                return true
            }

            override fun onReceivedTitle(view: WebView, t: String?) {
                title = t ?: ""
                History.setTitle(view.url ?: "", title)
                onChanged()
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView, request: WebResourceRequest
            ): WebResourceResponse? {
                val u = request.url
                if (prefs.adBlock && !verificationMode && AdBlocker.shouldBlock(u.host, pageHost)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                val url = u.toString()
                if (searchPage) return null
                MediaSniffer.match(url)?.let { type ->
                    val headers = request.requestHeaders.toMutableMap()
                    if (headers.keys.none { it.equals("Referer", true) } && address.isNotBlank()) {
                        headers["Referer"] = address
                    }
                    val item = MediaItem(url, type, headers)
                    val ts = System.currentTimeMillis()
                    // Diketuk baru-baru ini = kemungkinan besar pengguna memutar video ini
                    val tapped = ts - lastTap < 6_000
                    main.post {
                        if (media.any { it.url == url } || !prefs.detectOnPlay || tapped) promote(item)
                        else addPending(item, ts)
                    }
                }
                return null
            }

            private var lastResourceInjection = 0L

            override fun onLoadResource(view: WebView, url: String) {
                val now = System.currentTimeMillis()
                if (now - lastResourceInjection > 1_000) {
                    lastResourceInjection = now
                    view.evaluateJavascript(SNIFFER_JS + SCAN_JS + PLAY_JS, null)
                }
                if (searchPage) return
                MediaSniffer.match(url)?.let { type ->
                    main.post {
                        val item = MediaItem(url, type, mapOf("Referer" to (address.ifBlank { url })))
                        if (media.any { it.url == url } || !prefs.detectOnPlay ||
                            System.currentTimeMillis() - lastTap < 6_000) promote(item)
                        else addPending(item, now)
                    }
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val s = request.url.scheme
                if (s != "http" && s != "https") return true   // blokir intent://, market://, dll.
                val host = request.url.host
                if (request.isForMainFrame && request.hasGesture()) {
                    navigationHost = siteDomain(host)
                } else if (prefs.adBlock && !verificationMode && request.isForMainFrame) {
                    val targetSite = siteDomain(host)
                    if (targetSite != null && navigationHost != null && targetSite != navigationHost) return true
                }
                // Pengalihan paksa ke domain luar dan domain iklan/popunder dibatalkan.
                return prefs.adBlock && !verificationMode && AdBlocker.shouldBlock(host, pageHost)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                val u = request.url.toString()
                loadFailed = true
                failedUrl = u
                errorShown = true
                view.loadDataWithBaseURL(
                    u, errorHtml(u, error.errorCode, error.description?.toString() ?: ""),
                    "text/html", "utf-8", u
                )
            }

            override fun onScaleChanged(view: WebView?, oldScale: Float, newScale: Float) {
                curScale = newScale
                val d = context.resources.displayMetrics.density
                if (d > 0f) zoomPercent = (newScale / d * 100f).roundToInt()
            }

            override fun onPageCommitVisible(view: WebView, url: String) { applyDesktopViewport(view) }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                address = url
                pageHost = Uri.parse(url).host
                searchPage = isSearchPage(url)
                if (errorShown) errorShown = false
                else { loadFailed = false; clearMedia() }
                view.evaluateJavascript(PLAY_JS, null)
                view.evaluateJavascript(SNIFFER_JS + SCAN_JS, null)
                view.evaluateJavascript(YOUTUBE_MEDIA_JS, null)
                if (prefs.adBlock && !verificationMode) view.evaluateJavascript(AdBlocker.COSMETIC_JS, null)
                else view.evaluateJavascript(AdBlocker.DISABLE_COSMETIC_JS, null)
                view.evaluateJavascript("window.__mgSetSnifferEnabled(${!verificationMode && !searchPage})", null)
                if (!earlyScript) view.evaluateJavascript(YOUTUBE_AD_JS, null)
                if (!earlyScript) view.evaluateJavascript(YOUTUBE_BACKGROUND_JS, null)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                address = url
                val oldSearchPage = searchPage
                pageHost = Uri.parse(url).host
                searchPage = isSearchPage(url)
                if (!oldSearchPage && searchPage) clearMedia()
                view.evaluateJavascript("window.__mgSetSnifferEnabled(${!verificationMode && !searchPage})", null)
                if (prefs.adBlock && !verificationMode) view.evaluateJavascript(AdBlocker.COSMETIC_JS, null)
                else view.evaluateJavascript(AdBlocker.DISABLE_COSMETIC_JS, null)
                canGoBack = view.canGoBack()
                // judul belum tentu milik alamat baru; diisi lewat onReceivedTitle / onPageFinished
                if (!errorShown) History.add(url, "")
                onChanged()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!loadFailed) History.setTitle(url, view.title ?: "")
                applyDesktopViewport(view)
                canGoBack = view.canGoBack()
                view.evaluateJavascript(PLAY_JS, null)
                view.evaluateJavascript(SNIFFER_JS + SCAN_JS, null)
                view.evaluateJavascript(YOUTUBE_MEDIA_JS, null)
                if (prefs.adBlock && !verificationMode) view.evaluateJavascript(AdBlocker.COSMETIC_JS, null)
                else view.evaluateJavascript(AdBlocker.DISABLE_COSMETIC_JS, null)
                view.evaluateJavascript("window.__mgSetSnifferEnabled(${!verificationMode && !searchPage})", null)
            }
        }

        // Unduhan file biasa yang dipicu situs
        wv.setDownloadListener { url, ua, cd, mime, _ ->
            val name = URLUtil.guessFileName(url, cd, mime)
            val ext = MediaSniffer.match(name) ?: MediaSniffer.match(url, mime)
            download(MediaItem(url, ext ?: "file", mapOf("User-Agent" to ua), name))
        }
    }

    /** Muat ulang halaman yang tadi gagal (dipanggil saat jaringan tersedia lagi). */
    fun retryIfFailed() {
        if (!created || !loadFailed) return
        failedUrl?.let { loadFailed = false; webView.loadUrl(it) }
    }

    private fun networkDiag(): String {
        val cm = context.getSystemService(ConnectivityManager::class.java)
            ?: return "Status jaringan tidak diketahui."
        val n = cm.activeNetwork
            ?: return "HP tidak terhubung ke jaringan apa pun (cek mode pesawat, data seluler, atau Wi-Fi)."
        val c = cm.getNetworkCapabilities(n) ?: return "Status jaringan tidak diketahui."
        val via = when {
            c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "data seluler"
            else -> "jaringan lain"
        }
        return if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            "Terhubung lewat $via, tetapi situs ini tidak dapat dijangkau."
        else "Terhubung lewat $via, tetapi Android menilai jaringan ini belum punya akses internet."
    }

    private fun errorHtml(url: String, code: Int, desc: String): String {
        fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        return "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><style>" +
            "body{margin:0;padding:28px 22px;background:#1C1C1E;color:#F3F3F3;font-family:sans-serif}" +
            "h1{font-size:20px;margin:0 0 8px}p,li{color:#A1A1AA;font-size:14px;line-height:1.5}" +
            "code{color:#4CC2FF;font-size:12px;word-break:break-all}" +
            "a.b{display:inline-block;margin-top:18px;padding:11px 20px;border-radius:6px;background:#0078D4;color:#fff;text-decoration:none;font-size:14px}" +
            "</style></head><body><h1>Tidak dapat terhubung</h1><p>" + esc(networkDiag()) + "</p>" +
            "<p><code>" + esc(url) + "</code><br>Kode: " + code + " - " + esc(desc) + "</p><ul>" +
            "<li>Cek mode pesawat, data seluler, atau Wi-Fi.</li>" +
            "<li>Izinkan MediaGrab memakai data seluler: Pengaturan &gt; Aplikasi &gt; MediaGrab &gt; Penggunaan data.</li>" +
            "<li>Matikan Penghemat data, VPN, atau DNS pribadi sementara.</li></ul>" +
            "<a class=\"b\" href=\"" + esc(url) + "\">Coba lagi</a></body></html>"
    }

    fun load(text: String) {
        pendingUrl = null
        val t = text.trim()
        if (t.isEmpty()) return
        val target = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.contains('.') && !t.contains(' ') -> "https://$t"
            else -> "https://duckduckgo.com/?q=" + Uri.encode(t)
        }
        navigationHost = siteDomain(Uri.parse(target).host)
        webView.loadUrl(target)
    }

    fun toggleDesktop() {
        desktop = !desktop
        webView.settings.apply {
            userAgentString = if (desktop) DESKTOP_UA else mobileUa
            useWideViewPort = desktop
            loadWithOverviewMode = desktop
        }
        webView.reload()
    }

    /** Paksa lebar halaman desktop (mis. 1280 px) lewat meta viewport; 0 = biarkan situs menentukan. */
    private fun applyDesktopViewport(view: WebView) {
        val w = prefs.desktopWidth
        if (!desktop || w <= 0) return
        view.evaluateJavascript(
            "(function(){var m=document.querySelector('meta[name=viewport]');" +
                "if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m);}" +
                "m.setAttribute('content','width=" + w + ",user-scalable=yes,minimum-scale=0.1,maximum-scale=5');})();",
            null
        )
    }

    /** Muat ulang agar lebar desktop yang baru dipilih berlaku. */
    fun reapplyDesktop() { if (created && desktop) webView.reload() }

    fun zoomIn() { if (created) webView.zoomIn() }
    fun zoomOut() { if (created) webView.zoomOut() }

    /** Kembalikan zoom ke ukuran pas lebar layar (atau 100% bila mode desktop mati/otomatis). */
    fun resetZoom() {
        if (!created) return
        val w = prefs.desktopWidth
        val d = context.resources.displayMetrics.density
        val fit = if (desktop && w > 0 && webView.width > 0) webView.width.toFloat() / w else d
        if (curScale > 0f && fit > 0f) {
            try { webView.zoomBy((fit / curScale).coerceIn(0.01f, 100f)) } catch (_: Exception) { }
        }
    }

    fun clearData() {
        webView.clearCache(true)
        webView.clearHistory()
        History.clear()
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        Toast.makeText(context, "Cache, riwayat, dan cookie dihapus", Toast.LENGTH_SHORT).show()
    }

    fun buildHeaders(item: MediaItem): Map<String, String> {
        val h = item.headers
            .filterKeys { !it.equals("Range", true) && !it.equals("Accept-Encoding", true) && !it.equals("Host", true) }
            .toMutableMap()
        fun has(name: String) = h.keys.any { it.equals(name, true) }
        val referer = h.entries.firstOrNull { it.key.equals("Referer", true) }?.value
            ?.takeIf { it.isNotBlank() } ?: address
        if (!has("Referer") && referer.isNotBlank()) h["Referer"] = referer
        if (!has("Origin")) {
            Uri.parse(referer).let { uri ->
                if (uri.scheme != null && uri.authority != null) h["Origin"] = "${uri.scheme}://${uri.authority}"
            }
        }
        if (!has("Cookie")) CookieManager.getInstance().getCookie(item.url)?.let { h["Cookie"] = it }
        if (!has("User-Agent")) h["User-Agent"] = webView.settings.userAgentString
        return h
    }

    private fun addMedia(item: MediaItem) {
        if (shouldIgnoreYoutubeItem(item) || MediaSniffer.isStreamingFragment(item.url)) return
        val existing = media.firstOrNull { it.url == item.url }
        media.removeAll { it.url == item.url }
        val captured = item.copy(headers = buildHeaders(item))
        media.add(0, if (existing == null) captured else captured.copy(
            headers = existing.headers + captured.headers,
            name = captured.name ?: existing.name,
            resolution = captured.resolution ?: existing.resolution,
            language = captured.language ?: existing.language
        ))
        if (existing == null) probe(item)
    }

    fun toggleVerificationMode() {
        val host = siteDomain(Uri.parse(address).host) ?: return
        val activate = !verificationMode
        verificationHost = if (activate) host else null
        val enabled = !activate
        webView.evaluateJavascript("window.__mgSetSnifferEnabled($enabled)", null)
        if (prefs.adBlock && enabled) webView.evaluateJavascript(AdBlocker.COSMETIC_JS, null)
        else webView.evaluateJavascript(AdBlocker.DISABLE_COSMETIC_JS, null)
    }

    /** Periksa media di latar belakang: varian kualitas HLS atau ukuran file. */
    /** Analisis ulang yang gagal, dipanggil saat panel dibuka. */
    fun retryFailedProbes() {
        media.filter { it.url in probeErrors }.forEach { probeErrors.remove(it.url); probe(it) }
    }

    private fun probe(item: MediaItem) {
        val h = buildHeaders(item)
        scope.launch {
            try {
                if (item.type == "m3u8") {
                    // Cookie CDN bisa baru terpasang setelah pemutar jalan, jadi percobaan ulang memakai cookie terbaru.
                    for (attempt in 1..5) {
                        try {
                            val headers = if (attempt == 1) h else buildHeaders(
                                item.copy(headers = item.headers.filterKeys { !it.equals("Cookie", true) })
                            )
                            variants[item.url] = HlsInfo.load(item.url, headers)
                            probeErrors.remove(item.url)
                            break
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            probeErrors[item.url] = e.message ?: e.javaClass.simpleName
                            if (attempt < 5) kotlinx.coroutines.delay(2000L * attempt)
                        }
                    }
                }
                else if (item.type == "mpd") dashVariants[item.url] = DashInfo.load(item.url, h)
                else {
                    val len = MediaProbe.size(item.url, h)
                    if (len > 0) {
                        sizes[item.url] = len
                        if (len < 150L * 1024L && isYoutubeMedia(item)) {
                            media.removeAll { it.url == item.url }
                            pending.removeAll { it.item.url == item.url }
                            pendingCount = pending.size
                            sizes.remove(item.url)
                        }
                    }
                }
            } catch (_: Exception) { }
            if (media.any { it.url == item.url }) probed[item.url] = true
            else probed.remove(item.url)
        }
    }

    private fun isYoutubeMedia(item: MediaItem): Boolean {
        val source = item.headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
            ?: address
        return isYoutubeHost(Uri.parse(source).host) || isYoutubeHost(Uri.parse(item.url).host)
    }

    private fun shouldIgnoreYoutubeItem(item: MediaItem): Boolean {
        val uri = Uri.parse(item.url)
        val searchSound = uri.path.orEmpty().startsWith("/s/search/audio/")
        return searchSound && isYoutubeMedia(item)
    }

    fun clearMedia() {
        media.clear(); variants.clear(); probeErrors.clear(); dashVariants.clear(); sizes.clear(); probed.clear()
        pending.clear(); pendingCount = 0
    }

    /** Media yang ditampilkan: playlist varian anak dari master disembunyikan. */
    fun visibleMedia(): List<MediaItem> {
        val children = HashSet<String>()
        for ((k, opts) in variants) for (o in opts) {
            if (o.url != k) children.add(o.url)
            o.audioUrl?.let { children.add(it) }
        }
        return media.filter { m ->
            if (m.url in children) return@filter false
            // klip HLS sangat pendek (< 10 dtk) hampir selalu pratinjau
            val d = variants[m.url]?.maxOfOrNull { it.durationSec } ?: -1.0
            !(prefs.hideShort && d in 0.0..10.0)
        }
    }

    fun download(item: MediaItem, opts: DlOptions = DlOptions()) {
        Downloader.enqueue(item.copy(headers = buildHeaders(item)), opts)
        Toast.makeText(
            context,
            if (opts.startNow) "Ditambahkan ke Unduhan" else "Ditambahkan (dijeda)",
            Toast.LENGTH_SHORT
        ).show()
    }

    fun destroy() {
        scope.cancel()
        synchronized(this) {
            activeMediaElements = 0
            if (playbackServiceStarted) {
                playbackServiceStarted = false
                PlaybackService.stop(context)
            }
        }
        if (!created) return
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.destroy()
    }
}

/** Pengelola tab. Properti di bawah meneruskan ke tab yang sedang aktif. */
class BrowserState(private val context: Context, val prefs: Prefs) {
    private var nextId = 1
    val tabs = mutableStateListOf<TabState>()
    var currentIndex by mutableIntStateOf(0)
        private set

    val current: TabState get() = tabs[currentIndex.coerceIn(0, tabs.lastIndex)]

    val webView: WebView get() = current.webView
    val address: String get() = current.address
    val progress: Float get() = current.progress
    val canGoBack: Boolean get() = current.canGoBack
    val desktop: Boolean get() = current.desktop
    val media get() = current.media
    val variants get() = current.variants
    val probeErrors get() = current.probeErrors
    fun retryFailedProbes() = current.retryFailedProbes()
    val dashVariants get() = current.dashVariants
    val sizes get() = current.sizes
    val probed get() = current.probed

    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val netCb = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Handler(Looper.getMainLooper()).post { if (tabs.isNotEmpty()) current.retryIfFailed() }
        }
    }

    init { restore() }

    init {
        try { cm?.registerDefaultNetworkCallback(netCb) } catch (_: Exception) { }
    }

    fun release() {
        try { cm?.unregisterNetworkCallback(netCb) } catch (_: Exception) { }
    }

    /** Pulihkan tab dari sesi sebelumnya; hanya tab aktif yang langsung dimuat. */
    private fun restore() {
        var ok = false
        val json = prefs.loadSavedTabs()
        if (json != null) {
            try {
                val o = JSONObject(json)
                val arr = o.getJSONArray("tabs")
                val cur = o.optInt("cur", 0).coerceIn(0, maxOf(0, arr.length() - 1))
                for (i in 0 until arr.length()) {
                    val t = arr.getJSONObject(i)
                    val url = t.optString("url").ifBlank { HOME_URL }
                    tabs.add(TabState(nextId++, context, prefs, url, t.optString("title"), false, ::persist))
                }
                if (tabs.isNotEmpty()) { currentIndex = cur; ok = true }
            } catch (_: Exception) {
                tabs.forEach { it.destroy() }
                tabs.clear()
            }
        }
        if (!ok) newTab()
    }

    /** Simpan daftar tab (alamat, judul, tab aktif) agar bisa dipulihkan. */
    fun persist() {
        if (tabs.isEmpty()) return
        val arr = JSONArray()
        for (t in tabs) {
            val u = t.address.takeIf { it.startsWith("http") } ?: HOME_URL
            arr.put(JSONObject().put("url", u).put("title", t.title))
        }
        prefs.saveTabs(JSONObject().put("cur", currentIndex).put("tabs", arr).toString())
    }

    fun newTab(url: String? = null) {
        tabs.add(TabState(nextId++, context, prefs, url ?: HOME_URL, loadNow = false, onChanged = ::persist))
        currentIndex = tabs.lastIndex
        persist()
    }

    /** Buka [url] di tab baru yang langsung dimuat, tanpa pindah dari tab sekarang. */
    fun newBackgroundTab(url: String) {
        val tab = TabState(nextId++, context, prefs, url, loadNow = false, onChanged = ::persist)
        tabs.add(tab)
        tab.ensureLoaded()
        persist()
        Toast.makeText(context, "Dibuka di tab latar belakang", Toast.LENGTH_SHORT).show()
    }

    fun selectTab(i: Int) {
        if (i !in tabs.indices) return
        currentIndex = i
        tabs[i].ensureLoaded()
        persist()
    }

    fun closeTab(i: Int) {
        if (i !in tabs.indices) return
        tabs[i].destroy()
        tabs.removeAt(i)
        if (tabs.isEmpty()) { newTab(); return }
        currentIndex = when {
            currentIndex > i -> currentIndex - 1
            currentIndex >= tabs.size -> tabs.lastIndex
            else -> currentIndex
        }
        current.ensureLoaded()
        persist()
    }

    fun closeAll() {
        tabs.toList().forEach { it.destroy() }
        tabs.clear()
        newTab()
    }

    fun home() = current.load(HOME_URL)
    fun load(text: String) = current.load(text)
    fun toggleDesktop() = current.toggleDesktop()
    val zoomPercent: Int get() = current.zoomPercent
    fun zoomIn() = current.zoomIn()
    fun zoomOut() = current.zoomOut()
    fun resetZoom() = current.resetZoom()
    fun setDesktopWidth(w: Int) { prefs.changeDesktopWidth(w); current.reapplyDesktop() }
    fun clearData() = current.clearData()
    fun clearMedia() = current.clearMedia()
    fun showAllPending() = current.showAllPending()
    val pendingCount get() = current.pendingCount
    fun visibleMedia() = current.visibleMedia()
    fun download(item: MediaItem, opts: DlOptions = DlOptions()) = current.download(item, opts)

    /** Pakai [item] sebagai link baru untuk unduhan [id] yang gagal/dijeda, lalu lanjutkan. */
    fun refresh(id: Long, item: MediaItem): String? =
        Downloader.refreshLink(id, item.copy(headers = current.buildHeaders(item)))

    fun addBookmark() {
        val ok = prefs.addBookmark(address)
        Toast.makeText(context, if (ok) "Markah disimpan" else "Sudah ada di markah", Toast.LENGTH_SHORT).show()
    }
}
