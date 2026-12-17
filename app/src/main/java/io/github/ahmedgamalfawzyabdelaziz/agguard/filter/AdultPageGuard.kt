package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

/**
 * Page-level adult-content guard (v0.7.8).
 *
 * Domain lists block sites that are adult as a whole, but a mixed
 * video host also carries ordinary videos, so blocking its domain
 * would block everything. This guard runs inside inspected pages
 * only while adult blocking is on and judges the page itself:
 * explicit rating metadata (meta rating / RTA label) or strong
 * adult keywords in the title / og:title / URL path. A match stops
 * any video and covers the page with a calm message; ordinary
 * pages on the same host are untouched.
 *
 * Honest limits: a page with no rating metadata and a neutral
 * title can pass (false negative), and a news/education page with
 * explicit words in its title can be covered (false positive).
 * The user allowlist wins: the guard is never injected there.
 */
object AdultPageGuard {
    const val VERSION = 1

    val JS: String = """
<script>(function(){try{
if(window.__agAdultGuard)return;window.__agAdultGuard=1;
var STRONG=['porn','xxx','hentai','onlyfans','sex video','adult video',
'adult movie','nude video','naked video','erotic video','hardcore',
'إباحي','اباحي','سكس','فيديو جنسي','مقطع جنسي','فيلم جنسي','عاريات','نيك'];
var MEDIUM=['nude','naked','erotic','adult','sex','عاري','عارية','جنسي','للبالغين','+18','18+'];
function meta(n){var m=document.querySelector(
'meta[name="'+n+'"],meta[property="'+n+'"]');
return m?(m.getAttribute('content')||''):'';}
function signals(){
var rating=(meta('rating')+' '+meta('RATING')).toLowerCase();
if(rating.indexOf('adult')>=0||rating.indexOf('rta-5042')>=0||
rating.indexOf('restricted to adults')>=0)return true;
var text='';
try{text=decodeURIComponent(location.pathname+location.search);}
catch(e){text=location.pathname;}
text=(document.title+' '+meta('og:title')+' '+meta('twitter:title')+
' '+text).toLowerCase();
var i,medium=0;
for(i=0;i<STRONG.length;i++)if(text.indexOf(STRONG[i])>=0)return true;
for(i=0;i<MEDIUM.length;i++)if(text.indexOf(MEDIUM[i])>=0)medium++;
return medium>=2;}
var done=false;
function block(){
if(done)return;done=true;
try{var vs=document.querySelectorAll('video,audio');
for(var i=0;i<vs.length;i++){try{vs[i].pause();
vs[i].removeAttribute('src');vs[i].load();}catch(e){}}}catch(e){}
try{fetch('/.ag-guard/popup?m=adultPage&h='+
encodeURIComponent(location.hostname),{credentials:'omit'});}catch(e){}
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
function check(){try{if(signals())block();}catch(e){}}
check();
document.addEventListener('DOMContentLoaded',check);
addEventListener('load',check);
addEventListener('pageshow',check);
var tries=0,iv=setInterval(function(){check();
if(done||++tries>=5)clearInterval(iv);},2000);
}catch(e){}})();</script>
""".trim()
}
