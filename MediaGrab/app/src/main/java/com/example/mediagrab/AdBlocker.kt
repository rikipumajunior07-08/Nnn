package com.example.mediagrab

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * AdBlock bertingkat:
 *  1. blocklist.txt bawaan (assets) + daftar filter yang diunduh (EasyList, ABPindo, Peter Lowe, uBlock),
 *     hanya aturan domain (||domain^ dan format hosts) yang dipakai;
 *  2. hanya permintaan pihak ketiga yang diblokir (permintaan satu situs dibiarkan agar situs tidak rusak);
 *  3. pop-up/pengalihan ke domain iklan diblokir, ditambah CSS dan skrip pembersih overlay iklan (COSMETIC_JS).
 */
object AdBlocker {
    private class Sumber(val id: String, val url: String, val hosts: Boolean)

    private val sumber = listOf(
        Sumber("easylist", "https://easylist.to/easylist/easylist.txt", false),
        Sumber("privacy", "https://easylist.to/easylist/easyprivacy.txt", false),
        Sumber("abpindo", "https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt", false),
        Sumber("peter", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=1&mimetype=plaintext", true),
        Sumber("ublock", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt", false)
    )

    @Volatile private var domains: Set<String> = emptySet()
    private val builtInDomains = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adnxs.com", "popads.net", "popcash.net", "exoclick.com",
        "juicyads.com", "propellerads.com", "trafficjunky.com",
        "trafficjunky.net", "adsterra.com", "onclickads.net"
    )
    private var appCtx: Context? = null

    /** Jumlah aturan domain yang aktif (untuk ditampilkan di Pengaturan). */
    var ruleCount by mutableIntStateOf(0); private set
    var updating by mutableStateOf(false); private set
    var lastResult by mutableStateOf(""); private set

    private fun sp(c: Context) = c.getSharedPreferences("adblock", Context.MODE_PRIVATE)
    private fun file(c: Context, id: String) = File(c.filesDir, "adblock_$id.txt")

    /** Muat daftar bawaan + hasil unduhan; unduh otomatis bila belum pernah atau sudah lebih dari 7 hari. */
    fun load(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        thread { baca(c); ruleCount = domains.size }
        val last = sp(c).getLong("last", 0L)
        if (System.currentTimeMillis() - last > 7L * 24 * 3600 * 1000 || !file(c, "privacy").exists()) update(c)
    }

    private fun baca(c: Context) {
        val h = HashSet<String>()
        try {
            c.assets.open("blocklist.txt").bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                    .forEach { h.add(it.split(Regex("\\s+")).last().lowercase()) }
            }
        } catch (_: Exception) { }
        for (s in sumber) {
            val f = file(c, s.id)
            if (f.exists()) try { f.forEachLine { if (it.isNotEmpty()) h.add(it) } } catch (_: Exception) { }
        }
        domains = h
    }

    /** Unduh ulang semua daftar filter (butuh internet). */
    fun update(ctx: Context? = null) {
        val c = ctx?.applicationContext ?: appCtx ?: return
        if (updating) return
        updating = true
        lastResult = "Mengunduh daftar filter…"
        thread {
            var ok = 0
            var gagal = 0
            for (s in sumber) {
                try { unduh(c, s); ok++ } catch (_: Exception) { gagal++ }
            }
            baca(c)
            ruleCount = domains.size
            if (ok > 0) sp(c).edit().putLong("last", System.currentTimeMillis()).apply()
            lastResult = "Selesai: $ok berhasil, $gagal gagal. ${domains.size} aturan aktif."
            updating = false
        }
    }

    private fun unduh(c: Context, s: Sumber) {
        val k = URL(s.url).openConnection() as HttpURLConnection
        k.connectTimeout = 15000
        k.readTimeout = 30000
        k.setRequestProperty("User-Agent", "Mozilla/5.0 MediaGrab")
        if (k.responseCode !in 200..299) throw java.io.IOException("HTTP ${k.responseCode}")
        val hasil = HashSet<String>()
        k.inputStream.bufferedReader().useLines { baris -> for (b in baris) urai(b, s.hosts)?.let { hasil.add(it) } }
        k.disconnect()
        if (hasil.isEmpty()) throw java.io.IOException("Daftar kosong")
        val tmp = File(c.filesDir, "adblock_${s.id}.tmp")
        tmp.bufferedWriter().use { w -> for (d in hasil) { w.write(d); w.write("\n") } }
        val tujuan = file(c, s.id)
        if (!tmp.renameTo(tujuan)) { tujuan.delete(); tmp.renameTo(tujuan) }
    }

    private val polaDomain = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

    internal fun urai(baris: String, hosts: Boolean): String? {
        val l = baris.trim()
        if (l.isEmpty() || l[0] == '!' || l[0] == '#' || l[0] == '[') return null
        if (hosts) {
            val b = l.substringBefore('#').trim().split(Regex("\\s+"))
            val d = when {
                b.size >= 2 && (b[0] == "0.0.0.0" || b[0] == "127.0.0.1") -> b[1]
                b.size == 1 -> b[0]
                else -> return null
            }.lowercase()
            return if (polaDomain.matches(d)) d else null
        }
        if (!l.startsWith("||") || l.contains("##") || l.contains("#@#")) return null
        val isi = l.substring(2)
        val k = isi.indexOf('^')
        if (k <= 0) return null
        val d = isi.substring(0, k).lowercase()
        val sisa = isi.substring(k + 1)
        if (sisa.isNotEmpty()) {
            if (!sisa.startsWith("$")) return null
            val o = sisa.substring(1)
            if (o.contains("domain=") || o.contains("~") || o.contains("badfilter") || o.contains("redirect") ||
                o.contains("removeparam") || o.contains("csp") || o.contains("denyallow") || o.contains("replace")) return null
        }
        return if (polaDomain.matches(d)) d else null
    }

    /** Cocokkan host dan semua domain induknya (a.b.ads.com -> b.ads.com -> ads.com). */
    fun isBlocked(host: String?): Boolean {
        var h = host?.lowercase() ?: return false
        val set = domains
        while (true) {
            if (h in builtInDomains || h in set) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
        }
    }

    private fun satuSitus(a: String, b: String): Boolean {
        if (a == b || a.endsWith(".$b") || b.endsWith(".$a")) return true
        val pa = a.split('.')
        val pb = b.split('.')
        return pa.size >= 2 && pb.size >= 2 && pa.takeLast(2) == pb.takeLast(2)
    }

    /** Blokir bila host ada di daftar DAN bukan situs yang sama dengan halaman yang dibuka. */
    fun shouldBlock(host: String?, pageHost: String?): Boolean {
        val h = host?.lowercase() ?: return false
        if (pageHost != null && satuSitus(h, pageHost.lowercase())) return false
        // Server video & gambar YouTube beda domain dengan halamannya; jangan diblokir di YouTube
        if (pageHost != null && satuSitus(pageHost.lowercase(), "youtube.com") &&
            (satuSitus(h, "googlevideo.com") || satuSitus(h, "ytimg.com"))) return false
        return isBlocked(h)
    }

    /** CSS penyembunyi iklan umum + pembersih overlay transparan yang menangkap klik (klik-jacking). */
    const val COSMETIC_JS = """
(function(){
  if(window.__mgAd) return; window.__mgAd=1;
  var css='.adsbygoogle,ins.adsbygoogle,.ad-banner,.ad-container,.ad-slot,.ad-wrapper,.advert,.advertisement,'
   +'[id^="ad-"],[id^="ads-"],[id^="div-gpt-ad"],[id^="google_ads"],'
   +'iframe[src*="doubleclick"],iframe[src*="googlesyndication"],iframe[src*="exoclick"],iframe[src*="juicyads"],'
   +'iframe[src*="trafficjunky"],iframe[src*="adsterra"],iframe[src*="popads"],a[href*="exoclick"],a[href*="juicyads"],'
   +'a[href*="trafficjunky"],a[href*="adsterra"]{display:none!important}';
  var st=document.createElement('style'); st.textContent=css; window.__mgAdStyle=st;
  (document.head||document.documentElement).appendChild(st);
  window.__mgOriginalOpen=window.__mgOriginalOpen||window.open;
  window.open=function(){ return null; };
  function sweep(){
    var w=innerWidth,h=innerHeight;
    document.querySelectorAll('div,a,iframe,section').forEach(function(e){
      var s=getComputedStyle(e);
      if(s.position!=='fixed'&&s.position!=='absolute') return;
      var r=e.getBoundingClientRect();
      if(r.width<w*0.85||r.height<h*0.85) return;
      var z=parseInt(s.zIndex)||0;
      var clear=(parseFloat(s.opacity)<0.08)||s.backgroundColor==='rgba(0, 0, 0, 0)'||s.backgroundColor==='transparent';
      if(z>=1000&&clear&&!e.querySelector('video,audio,input,button')) e.remove();
    });
  }
  var n=0; window.__mgAdInterval=setInterval(function(){
    sweep(); if(++n>20){clearInterval(window.__mgAdInterval);window.__mgAdInterval=0;}
  },1500);
})();
"""

    const val DISABLE_COSMETIC_JS = """
(function(){
  if(window.__mgAdInterval){clearInterval(window.__mgAdInterval);window.__mgAdInterval=0;}
  if(window.__mgAdStyle){window.__mgAdStyle.remove();window.__mgAdStyle=null;}
  if(window.__mgOriginalOpen){window.open=window.__mgOriginalOpen;window.__mgOriginalOpen=null;}
  window.__mgAd=0;
})();
"""
}
