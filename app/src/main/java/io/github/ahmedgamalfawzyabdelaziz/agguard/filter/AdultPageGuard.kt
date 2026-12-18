package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

/**
 * Page-level adult-content guard (v0.7.8, v2 in v0.7.9).
 *
 * Domain lists block sites that are adult as a whole, but a mixed
 * video host also carries ordinary videos, so blocking its domain
 * would block everything. This guard runs inside inspected pages
 * only while adult blocking is on and judges the page itself:
 * explicit rating metadata (meta rating / RTA label) or strong
 * adult keywords across title, meta/OG/Twitter fields, JSON-LD,
 * headings, image alt text and the URL. Media is blurred from the
 * first paint until the page passes, so an adult thumbnail/poster
 * is never shown while classification runs. A match stops any
 * video and covers the page with a calm message; ordinary pages
 * on the same host are untouched once they pass.
 *
 * Back/forward cache: a restored page makes no network request,
 * so it is covered immediately and reloaded for a fresh check.
 * A page cached before this guard ever ran on it cannot be
 * reached retroactively; it is caught on its next real load.
 *
 * Honest limits: a page with no rating metadata and a neutral
 * title can pass (false negative), and a news/education page with
 * explicit words can be covered (false positive). The user
 * allowlist wins: the guard is never injected there.
 */
object AdultPageGuard {
    const val VERSION = 8

    val JS: String = """
<script>(function(){try{
if(window.__agAdultGuard)return;window.__agAdultGuard=1;
var STRONG=['porn','xxx','hentai','onlyfans','pornstar','blowjob',
'creampie','camgirl','sex video','adult video','adult movie',
'nude video','naked video','erotic video','hardcore','milf',
'\u0627\u0628\u0627\u062d\u064a','\u0628\u0648\u0631\u0646','\u0633\u0643\u0633','\u0641\u064a\u062f\u064a\u0648 \u062c\u0646\u0633\u064a','\u0645\u0642\u0637\u0639 \u062c\u0646\u0633\u064a','\u0641\u064a\u0644\u0645 \u062c\u0646\u0633\u064a',
'\u0645\u0642\u0627\u0637\u0639 \u0633\u0627\u062e\u0646\u0647','\u0641\u064a\u062f\u064a\u0648 \u0633\u0627\u062e\u0646','\u0639\u0627\u0631\u064a\u0627\u062a','\u0646\u064a\u0643','\u0634\u0631\u0645\u0648\u0637\u0647','\u0642\u062d\u0628\u0647',
'\u0641\u0636\u064a\u062d\u0647 \u062c\u0646\u0633\u064a\u0647','\u062a\u0633\u0631\u064a\u0628 \u062c\u0646\u0633\u064a','\u0645\u0642\u0637\u0639 \u0645\u062e\u0644','\u0641\u064a\u062f\u064a\u0648 \u0645\u062e\u0644','\u0645\u062d\u062a\u0648\u0649 \u0645\u062e\u0644',
'\u0631\u0642\u0635 \u0639\u0627\u0631\u064a','\u062a\u0639\u0631\u064a','\u0627\u063a\u062a\u0635\u0627\u0628','\u062a\u062d\u0631\u0634 \u062c\u0646\u0633\u064a','\u0639\u0644\u0627\u0642\u0647 \u062c\u0646\u0633\u064a\u0647','\u0627\u0628\u0627\u062d\u064a\u0647',
'\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a \u0627\u0628\u0627\u062d\u064a\u0647','\u0645\u0642\u0627\u0637\u0639 \u0627\u0628\u0627\u062d\u064a\u0647','\u0627\u0641\u0644\u0627\u0645 \u0627\u0628\u0627\u062d\u064a\u0647','\u0635\u0648\u0631 \u0627\u0628\u0627\u062d\u064a\u0647',
'\u0644\u0644\u0643\u0628\u0627\u0631 \u0641\u0642\u0637','\u0645\u062d\u062a\u0648\u0649 \u0644\u0644\u0643\u0628\u0627\u0631','sex tape','leaked video','nudes'];
var MEDIUM=['nude','naked','erotic','adult','sex','fetish','bdsm',
'\u0639\u0627\u0631\u064a','\u0639\u0627\u0631\u064a\u0647','\u062c\u0646\u0633\u064a','\u062c\u0646\u0633\u064a\u0647','\u0644\u0644\u0628\u0627\u0644\u063a\u064a\u0646','\u0633\u0627\u062e\u0646','\u0634\u0647\u0648\u0627\u0646\u064a','\u0645\u062b\u064a\u0631\u0647',
'+18','18+'];
function norm(s){return String(s||'').toLowerCase()
.replace(/[\u064B-\u0652\u0640]/g,'')
.replace(/[\u0625\u0623\u0622]/g,'\u0627').replace(/\u0629/g,'\u0647').replace(/\u0649/g,'\u064a')
.replace(/[-_+./]/g,' ');}
function meta(n){var m=document.querySelector(
'meta[name="'+n+'"],meta[property="'+n+'"]');
return m?(m.getAttribute('content')||''):'';}
function beacon(m){try{var i=new Image();
i.src='/.ag-guard/popup?m='+m+'&h='+
encodeURIComponent(location.hostname);}catch(e){}}
beacon('adultGuardRan');
// Blur media before first paint until the page passes, so the
// poster/thumbnail of a page that will be blocked never shows.
var style=document.createElement('style');
try{style.nonce=document.currentScript.nonce;}catch(e){}
style.textContent='video,img{filter:blur(28px)!important}';
(document.head||document.documentElement).appendChild(style);
function unblur(){try{style.remove();}catch(e){}}
function signals(){
var rating=(meta('rating')+' '+meta('RATING')).toLowerCase();
if(rating.indexOf('adult')>=0||rating.indexOf('rta-5042')>=0||
rating.indexOf('restricted to adults')>=0)return 2;
var parts=[document.title,meta('og:title'),meta('twitter:title'),
meta('description'),meta('og:description'),meta('twitter:description'),
meta('keywords'),meta('og:image:alt'),meta('twitter:image:alt')];
try{parts.push(decodeURIComponent(location.pathname+location.search));}
catch(e){parts.push(location.pathname);}
try{var ld=document.querySelectorAll(
'script[type="application/ld+json"]');
for(var j=0;j<ld.length&&j<4;j++)
parts.push((ld[j].textContent||'').slice(0,4000));}catch(e){}
try{var hs=document.querySelectorAll('h1,h2');
for(var k=0;k<hs.length&&k<6;k++)parts.push(hs[k].textContent||'');}catch(e){}
try{var im=document.querySelectorAll('img[alt],img[title]');
for(var n=0;n<im.length&&n<40;n++)
parts.push((im[n].getAttribute('alt')||'')+' '+
(im[n].getAttribute('title')||''));}catch(e){}
try{if(document.body)parts.push(
(document.body.innerText||'').slice(0,6000));}catch(e){}
try{var as=document.querySelectorAll('a[title],a[href]');
for(var q=0;q<as.length&&q<60;q++)
parts.push((as[q].getAttribute('title')||'')+' '+
(as[q].textContent||'').slice(0,120));}catch(e){}
var text=norm(parts.join(' ')),i,medium=0;
for(i=0;i<STRONG.length;i++)
if(text.indexOf(norm(STRONG[i]))>=0)return 2;
for(i=0;i<MEDIUM.length;i++)
if(text.indexOf(norm(MEDIUM[i]))>=0)medium++;
return medium>=2?2:(medium>=1?1:0);}
var done=false,passed=false;
function block(){
if(done)return;done=true;
try{var vs=document.querySelectorAll('video,audio');
for(var i=0;i<vs.length;i++){try{vs[i].pause();
vs[i].removeAttribute('src');vs[i].removeAttribute('poster');
vs[i].load();}catch(e){}}}catch(e){}
beacon('adultPage');
var d=document.createElement('div');
d.setAttribute('dir','rtl');
d.style.cssText='position:fixed;inset:0;z-index:2147483647;'+
'background:#fff;color:#222;font-family:sans-serif;'+
'text-align:center;padding:48px 24px;box-sizing:border-box';
d.innerHTML='<h2>\u062a\u0645 \u062d\u062c\u0628 \u0647\u0630\u0627 \u0627\u0644\u0645\u062d\u062a\u0648\u0649</h2>'+
'<p>\u0647\u0630\u0647 \u0627\u0644\u0635\u0641\u062d\u0629 \u0645\u0635\u0646\u0651\u0641\u0629 \u0643\u0645\u062d\u062a\u0648\u0649 \u0644\u0644\u0628\u0627\u0644\u063a\u064a\u0646\u060c \u0648\u062d\u062c\u0628 \u0627\u0644\u0645\u062d\u062a\u0648\u0649 \u0627\u0644\u0625\u0628\u0627\u062d\u064a '+
'\u0645\u0641\u0639\u0651\u0644 \u0641\u064a AG-Guard. \u064a\u0645\u0643\u0646\u0643 \u062a\u063a\u064a\u064a\u0631 \u0630\u0644\u0643 \u0645\u0646 \u0627\u0644\u0625\u0639\u062f\u0627\u062f\u0627\u062a \u0641\u064a \u0623\u064a \u0648\u0642\u062a.</p>'+
'<p dir="ltr">This page is classified as adult content. '+
'You can change this in Settings.</p>';
(document.body||document.documentElement).appendChild(d);
try{document.documentElement.style.overflow='hidden';}catch(e){}}
var cleanChecks=0,btnHost=null;
// v7: button top frame only (it showed twice, over the player
// and below it). v8: button on EVERY page was unacceptable on
// device, so it now renders only on a weak/ambiguous signal
// (score 1: one medium keyword, not enough to block). Clean
// pages never see it; strong pages are blocked outright.
var rendered=false,topFrame=false,weak=false;
try{topFrame=(window.top===window.self);}catch(e){}
function reportBtn(){if(done||!topFrame||!weak)return;try{
if(btnHost&&btnHost.isConnected)return;
btnHost=document.createElement('button');
btnHost.textContent='\u062d\u062c\u0628 \u0647\u0630\u0647 \u0627\u0644\u0635\u0641\u062d\u0629';
btnHost.setAttribute('dir','rtl');
btnHost.style.cssText='position:fixed!important;bottom:16px!important;'+
'left:16px!important;z-index:2147483647!important;display:block!important;'+
'visibility:visible!important;opacity:1!important;pointer-events:auto!important;'+
'background:#111!important;color:#fff!important;border:2px solid #fff!important;'+
'border-radius:999px!important;padding:6px 12px!important;margin:0!important;opacity:.85!important;'+
'font-size:12px!important;line-height:1.4!important;font-family:sans-serif!important;'+
'width:auto!important;height:auto!important;max-width:45vw!important;'+
'box-shadow:0 2px 12px rgba(0,0,0,.5)!important';
btnHost.onclick=function(ev){try{ev.preventDefault();ev.stopPropagation();}catch(e){}
try{var i=new Image();
i.src='/.ag-guard/popup?m=adultReport&n=__AG_REPORT_NONCE__&h='+
encodeURIComponent(location.hostname)+'&p='+
encodeURIComponent(location.pathname);}catch(e){}
btnHost.textContent='\u062a\u0645 \u0627\u0644\u062d\u062c\u0628';setTimeout(block,400);};
(document.body||document.documentElement).appendChild(btnHost);
if(!rendered){var r=btnHost.getBoundingClientRect();
if(r.width>0&&r.height>0){rendered=true;beacon('buttonRendered');}}
}catch(e){}}
function reblur(){passed=false;cleanChecks=0;
try{(document.head||document.documentElement).appendChild(style);}
catch(e){}}
function check(){try{var sc=signals();
if(sc>=2){block();return true;}
weak=(sc===1);if(weak)reportBtn();
else if(btnHost){try{btnHost.remove();}catch(e){}btnHost=null;}
if(!passed&&document.readyState==='complete'&&++cleanChecks>=2){
passed=true;unblur();}
return false;}catch(e){return false;}}
check();
document.addEventListener('DOMContentLoaded',function(){check();});
addEventListener('load',check);
// bfcache restore makes no network request: cover at once and
// reload so the fresh request is re-checked end to end.
function backNav(){try{var n=performance.getEntriesByType('navigation')[0];
return n&&n.type==='back_forward';}catch(e){return false;}}
addEventListener('pageshow',function(e){
if(e.persisted||backNav()){beacon('bfcacheRecheck');
try{document.documentElement.style.visibility='hidden';}catch(err){}
location.reload();return;}
reblur();check();setTimeout(check,800);});
addEventListener('popstate',function(){beacon('bfcacheRecheck');
try{document.documentElement.style.visibility='hidden';}catch(err){}
setTimeout(function(){location.reload();},50);});
try{['pushState','replaceState'].forEach(function(k){
var orig=history[k];history[k]=function(){
var r=orig.apply(this,arguments);reblur();
setTimeout(check,300);setTimeout(check,1200);return r;};});}catch(e){}
try{new MutationObserver(function(){if(!done)check();})
.observe(document.querySelector('title')||document.documentElement,
{childList:true,subtree:true,characterData:true});}catch(e){}
try{new MutationObserver(function(){
if(!done&&(!btnHost||!btnHost.isConnected))reportBtn();})
.observe(document.documentElement,{childList:true});}catch(e){}
document.addEventListener('visibilitychange',function(){
if(!document.hidden&&!done){reblur();check();
setTimeout(check,800);}});
var tries=0,iv=setInterval(function(){check();
if(done||++tries>=16)clearInterval(iv);},1500);
}catch(e){}})();</script>
""".trim()
}
