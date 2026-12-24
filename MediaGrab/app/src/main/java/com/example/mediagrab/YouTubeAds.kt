package com.example.mediagrab

/** Pembersih iklan YouTube: buang data iklan dari respons pemutar, lewati iklan yang lolos. */
const val YOUTUBE_AD_JS = """
(function(){
  if(!(location.hostname==='youtube.com'||location.hostname.endsWith('.youtube.com'))) return;
  if(window.__mgYt || !window.MG || !MG.adOn()) return; window.__mgYt=1;
  var keys=['adPlacements','adSlots','playerAds','adBreakHeartbeatParams'];
  function prune(o){
    if(o && typeof o==='object'){
      keys.forEach(function(k){ delete o[k]; });
      if(o.playerResponse) keys.forEach(function(k){ delete o.playerResponse[k]; });
    }
    return o;
  }
  var json=Response.prototype.json;
  Response.prototype.json=function(){ return json.apply(this,arguments).then(function(v){reportPlayer(v);return prune(v);}); };
  var first=window.ytInitialPlayerResponse;
  prune(first);
  Object.defineProperty(window,'ytInitialPlayerResponse',{
    configurable:true, get:function(){ return first; }, set:function(v){ first=prune(v); }
  });
  function reportPlayer(o){
    try {
      var d=o&&o.streamingData, fs=(d&&d.adaptiveFormats)||[];
      var audio=fs.filter(function(f){return /^audio\//.test(f.mimeType||'')&&f.url;})
        .sort(function(a,b){return (b.bitrate||0)-(a.bitrate||0);})[0];
      fs.forEach(function(f){
        if(!f.url) return;
        var m=(f.mimeType||'').split(';')[0], isAudio=/^audio\//.test(m);
        MG.youtube(JSON.stringify({url:f.url,mime:m,resolution:f.qualityLabel||'',audioUrl:(!isAudio&&audio)?audio.url:'',referer:location.href}));
      });
      (d&&d.formats||[]).forEach(function(f){
        if(f.url) MG.youtube(JSON.stringify({url:f.url,mime:(f.mimeType||'').split(';')[0],resolution:f.qualityLabel||'',audioUrl:'',referer:location.href}));
      });
    } catch(e) {}
  }
  reportPlayer(first);
  var parse=JSON.parse;
  JSON.parse=function(){ var v=parse.apply(this,arguments); reportPlayer(v); return prune(v); };
  var css='ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,ytd-promoted-sparkles-web-renderer,'
   +'ytd-banner-promo-renderer,ytd-companion-slot-renderer,#player-ads,#masthead-ad,ytm-promoted-sparkles-web-renderer,'
   +'ytm-companion-ad-renderer,ytm-promoted-video-renderer,ad-slot-renderer,.ytp-ad-overlay-container{display:none!important}';
  var st;
  var muted=false;
  setInterval(function(){
    if(!st && document.documentElement){ st=document.createElement('style'); st.textContent=css; document.documentElement.appendChild(st); }
    var v=document.querySelector('.ad-showing video');
    if(v){
      if(!v.muted){ v.muted=true; muted=true; }
      if(isFinite(v.duration)) v.currentTime=v.duration;
      var b=document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');
      if(b) b.click();
    } else if(muted){
      var m=document.querySelector('video'); if(m) m.muted=false;
      muted=false;
    }
  },300);
})();
"""

const val YOUTUBE_BACKGROUND_JS = """
(function(){
  if(!(location.hostname==='youtube.com'||location.hostname.endsWith('.youtube.com'))||!window.MG||!MG.backgroundOn()) return;
  try {
    Object.defineProperty(document,'hidden',{configurable:true,get:function(){return false;}});
    Object.defineProperty(document,'visibilityState',{configurable:true,get:function(){return 'visible';}});
    document.addEventListener('visibilitychange',function(e){e.stopImmediatePropagation();},true);
  } catch(e) {}
})();
"""
