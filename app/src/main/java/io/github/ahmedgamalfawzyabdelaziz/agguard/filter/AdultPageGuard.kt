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
    const val VERSION = 5

    val JS: String = """
<script>(function(){try{
if(window.__agAdultGuard)return;window.__agAdultGuard=1;
var STRONG=['porn','xxx','hentai','onlyfans','pornstar','blowjob',
'creampie','camgirl','sex video','adult video','adult movie',
'nude video','naked video','erotic video','hardcore','milf',
'اباحي','بورن','سكس','فيديو جنسي','مقطع جنسي','فيلم جنسي',
'مقاطع ساخنه','فيديو ساخن','عاريات','نيك','شرموطه','قحبه',
'فضيحه جنسيه','تسريب جنسي','مقطع مخل','فيديو مخل','محتوى مخل',
'رقص عاري','تعري','اغتصاب','تحرش جنسي','علاقه جنسيه','اباحيه',
'فيديوهات اباحيه','مقاطع اباحيه','افلام اباحيه','صور اباحيه',
'للكبار فقط','محتوى للكبار','sex tape','leaked video','nudes'];
var MEDIUM=['nude','naked','erotic','adult','sex','fetish','bdsm',
'عاري','عاريه','جنسي','جنسيه','للبالغين','ساخن','شهواني','مثيره',
'+18','18+'];
function norm(s){return String(s||'').toLowerCase()
.replace(/[\u064B-\u0652\u0640]/g,'')
.replace(/[إأآ]/g,'ا').replace(/ة/g,'ه').replace(/ى/g,'ي')
.replace(/[-_+./]/g,' ');}
function meta(n){var m=document.querySelector(
'meta[name="'+n+'"],meta[property="'+n+'"]');
return m?(m.getAttribute('content')||''):'';}
function beacon(m){try{var i=new Image();
i.src='/.ag-guard/popup?m='+m+'&h='+
encodeURIComponent(location.hostname);}catch(e){}}
// Blur media before first paint until the page passes, so the
// poster/thumbnail of a page that will be blocked never shows.
var style=document.createElement('style');
style.textContent='video,img{filter:blur(28px)!important}';
(document.head||document.documentElement).appendChild(style);
function unblur(){try{style.remove();}catch(e){}}
function signals(){
var rating=(meta('rating')+' '+meta('RATING')).toLowerCase();
if(rating.indexOf('adult')>=0||rating.indexOf('rta-5042')>=0||
rating.indexOf('restricted to adults')>=0)return true;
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
if(text.indexOf(norm(STRONG[i]))>=0)return true;
for(i=0;i<MEDIUM.length;i++)
if(text.indexOf(norm(MEDIUM[i]))>=0)medium++;
return medium>=2;}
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
d.innerHTML='<h2>تم حجب هذا المحتوى</h2>'+
'<p>هذه الصفحة مصنّفة كمحتوى للبالغين، وحجب المحتوى الإباحي '+
'مفعّل في AG-Guard. يمكنك تغيير ذلك من الإعدادات في أي وقت.</p>'+
'<p dir="ltr">This page is classified as adult content. '+
'You can change this in Settings.</p>';
(document.body||document.documentElement).appendChild(d);
try{document.documentElement.style.overflow='hidden';}catch(e){}}
var cleanChecks=0,btnHost=null;
// v5: on device the report button never appeared — it waited for
// the page to pass classification and only ran in the top frame,
// so an embedded player page never showed it. Now it shows at
// once in every frame, inside a shadow root the page CSS cannot
// reach, pinned to documentElement with !important styles, and
// re-appended if the page removes it.
function reportBtn(){if(done)return;try{
if(btnHost&&btnHost.isConnected)return;
btnHost=document.createElement('div');
btnHost.style.cssText='all:initial!important;position:fixed!important;'+
'bottom:14px!important;inset-inline-end:14px!important;'+
'z-index:2147483647!important;display:block!important;'+
'visibility:visible!important;opacity:1!important;'+
'pointer-events:auto!important;margin:0!important;padding:0!important';
var root=btnHost.attachShadow?btnHost.attachShadow({mode:'open'}):btnHost;
var b=document.createElement('button');
b.textContent='حجب هذه الصفحة';
b.setAttribute('dir','rtl');
b.style.cssText='all:initial!important;display:block!important;'+
'position:static!important;visibility:visible!important;opacity:1!important;'+
'background:rgba(20,20,20,.85)!important;color:#fff!important;'+
'border:1px solid rgba(255,255,255,.4)!important;'+
'border-radius:999px!important;padding:10px 16px!important;'+
'font-size:14px!important;line-height:1.4!important;'+
'font-family:sans-serif!important;cursor:pointer!important;'+
'pointer-events:auto!important;box-shadow:0 2px 10px rgba(0,0,0,.4)!important';
b.onclick=function(ev){try{ev.preventDefault();ev.stopPropagation();}catch(e){}
try{var i=new Image();
i.src='/.ag-guard/popup?m=adultReport&h='+
encodeURIComponent(location.hostname)+'&p='+
encodeURIComponent(location.pathname);}catch(e){}
b.textContent='تم الحجب';setTimeout(block,400);};
root.appendChild(b);
document.documentElement.appendChild(btnHost);
}catch(e){}}
function reblur(){passed=false;cleanChecks=0;
try{(document.head||document.documentElement).appendChild(style);}
catch(e){}}
function check(){try{if(signals()){block();return true;}
if(!passed&&document.readyState==='complete'&&++cleanChecks>=2){
passed=true;unblur();}
return false;}catch(e){return false;}}
reportBtn();check();
document.addEventListener('DOMContentLoaded',function(){reportBtn();check();});
addEventListener('load',check);
// bfcache restore makes no network request: cover at once and
// reload so the fresh request is re-checked end to end.
function backNav(){try{var n=performance.getEntriesByType('navigation')[0];
return n&&n.type==='back_forward';}catch(e){return false;}}
addEventListener('pageshow',function(e){
if(e.persisted||backNav()){beacon('bfcacheRecheck');
try{document.documentElement.style.visibility='hidden';}catch(err){}
location.reload();return;}
reportBtn();reblur();check();setTimeout(check,800);});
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
var tries=0,iv=setInterval(function(){reportBtn();check();
if(done||++tries>=16)clearInterval(iv);},1500);
}catch(e){}})();</script>
""".trim()
}
