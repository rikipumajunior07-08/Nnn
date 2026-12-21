package com.example.mediagrab

/** Pembersih iklan YouTube: buang data iklan dari respons pemutar, lewati iklan yang lolos. */
const val YOUTUBE_AD_JS = """
(function(){
  if(!/(^|\.)youtube\.com$/.test(location.hostname)) return;
  if(window.__mgYt || !window.MG || !MG.adOn()) return; window.__mgYt=1;
  var keys=['adPlacements','adSlots','playerAds','adBreakHeartbeatParams'];
  function prune(o){
    if(o && typeof o==='object'){
      keys.forEach(function(k){ delete o[k]; });
      if(o.playerResponse) keys.forEach(function(k){ delete o.playerResponse[k]; });
    }
    return o;
  }
  var parse=JSON.parse;
  JSON.parse=function(){ return prune(parse.apply(this,arguments)); };
  var json=Response.prototype.json;
  Response.prototype.json=function(){ return json.apply(this,arguments).then(prune); };
  var first=window.ytInitialPlayerResponse;
  prune(first);
  Object.defineProperty(window,'ytInitialPlayerResponse',{
    configurable:true, get:function(){ return first; }, set:function(v){ first=prune(v); }
  });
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
