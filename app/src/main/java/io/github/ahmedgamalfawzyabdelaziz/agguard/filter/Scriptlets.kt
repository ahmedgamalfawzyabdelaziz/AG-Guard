package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import java.util.concurrent.atomic.AtomicReference

/**
 * Scriptlet stage: `#%#//scriptlet(...)` rules from the content
 * lists, reimplemented with our own JS. Only a well-understood
 * subset is supported; everything else stays unsupported and
 * counted, never half-applied.
 *
 * v0.5.1 set: prevent-window-open, prevent-addEventListener,
 * prevent-setTimeout, abort-on-property-read/write,
 * abort-current-inline-script, prevent-element-src-loading.
 *
 * v0.9.1 adds the most frequent missing types, measured
 * 2026-12-18 across every downloaded content list (10,926
 * scriptlet rules; the old set covered 3,066): set-constant
 * (1,312), set-cookie + trusted-set-cookie (1,671),
 * trusted-click-element (1,003), set-local/session-storage-item
 * + trusted variants (1,051), prevent-fetch (452), remove-class
 * (287), remove-attr (220), adjust-setInterval/setTimeout (519),
 * prevent-xhr (93), prevent-setInterval (62), remove-cookie
 * (16). Together ~9.7k of 10.9k rules. Still unsupported on
 * purpose: json-prune and trusted-replace-* (rewriting page
 * data/responses is a bigger breakage surface), set-attr,
 * shadow-DOM helpers, and the long tail. The new types run
 * through one shared JS runtime ([RUNTIME_JS]) fed with
 * validated (name, args) data, instead of generating bespoke
 * code per rule; every argument is validated in the builder
 * (identifier chains, cookie names, class/attr names, selector
 * and length caps) so a list line cannot inject arbitrary JS.
 *
 * Storage/lookup (v0.9.1): rules are indexed by positive domain
 * (plus a first-label index for `name.*` wildcards), so a
 * document lookup walks the host's suffixes instead of scanning
 * every rule's domain list — at all-lists scale that scan was
 * ~9.6k rules / ~32k domain entries per document. Caps:
 * [MAX_TOTAL] rules and [MAX_DOMAIN_ENTRIES] index entries;
 * past either, rules drop and count instead of growing to OOM.
 */
data class Scriptlet(val name: String, val args: List<String>)

class ScriptletSet private constructor(
    private val byDomain: Map<String, List<Entry>>,
    private val byWildcardLabel: Map<String, List<Entry>>,
    val supportedCount: Int,
    val droppedCount: Int = 0,
) {
    internal class Entry(
        val id: Int,
        val scriptlet: Scriptlet,
        val exclusions: List<String>,
    )

    fun forHost(host: String): List<Scriptlet> {
        if (supportedCount == 0) return emptyList()
        val cleanHost = host.lowercase().removeSuffix(".")
        val result = ArrayList<Scriptlet>()
        val seen = HashSet<Int>()
        fun consider(entries: List<Entry>?) {
            if (entries == null) return
            for (entry in entries) {
                if (!seen.add(entry.id)) continue
                val excluded = entry.exclusions.any {
                    UrlRuleSet.hostMatches(cleanHost, it)
                }
                if (!excluded) result += entry.scriptlet
            }
        }
        var current = cleanHost
        while (true) {
            consider(byDomain[current])
            val dot = current.indexOf('.')
            if (dot < 0) break
            current = current.substring(dot + 1)
        }
        // `name.*` rules match only when name is the first label
        // (hostMatches semantics), so one map probe covers them.
        consider(byWildcardLabel[cleanHost.substringBefore('.')])
        return result.distinct()
    }

    companion object {
        val EMPTY = ScriptletSet(emptyMap(), emptyMap(), 0)

        val SUPPORTED = setOf(
            "prevent-window-open",
            "prevent-addEventListener",
            "prevent-setTimeout",
            "abort-on-property-read",
            "abort-on-property-write",
            "abort-current-inline-script",
            "prevent-element-src-loading",
            // v0.9.1, by measured frequency in the downloaded lists.
            "set-constant",
            "set-cookie",
            "trusted-set-cookie",
            "trusted-click-element",
            "set-local-storage-item",
            "trusted-set-local-storage-item",
            "set-session-storage-item",
            "trusted-set-session-storage-item",
            "prevent-fetch",
            "remove-class",
            "remove-attr",
            "adjust-setInterval",
            "adjust-setTimeout",
            "prevent-xhr",
            "prevent-setInterval",
            "remove-cookie",
        )

        /** Names served by the shared runtime instead of jsFor. */
        private val RUNTIME_NAMES = setOf(
            "set-constant",
            "set-cookie",
            "trusted-set-cookie",
            "trusted-click-element",
            "set-local-storage-item",
            "trusted-set-local-storage-item",
            "set-session-storage-item",
            "trusted-set-session-storage-item",
            "prevent-fetch",
            "remove-class",
            "remove-attr",
            "adjust-setInterval",
            "adjust-setTimeout",
            "prevent-xhr",
            "prevent-setInterval",
            "remove-cookie",
        )

        private val CALL = Regex(
            """^(.+)#%#//scriptlet\(\s*(['"])([a-zA-Z-]+)\2\s*(?:,(.*))?\)\s*$""",
        )
        // Quoted args, allowing backslash-escaped quotes inside
        // (the lists' syntax requires escaping special chars).
        private val ARG = Regex(
            """'((?:\\.|[^'\\])*)'|"((?:\\.|[^"\\])*)\""""
        )
        // After the name, every argument must be a quoted string.
        // An unquoted argument (e.g. a bare /regex/) must reject
        // the whole rule: silently dropping it would shift the
        // remaining args and could turn a narrow pattern into a
        // block-everything rule.
        private val ARGS_TAIL =
            Regex("""^\s*(('(?:\\.|[^'\\])*'|"(?:\\.|[^"\\])*")\s*(,\s*('(?:\\.|[^'\\])*'|"(?:\\.|[^"\\])*"))*)?$""")
        private val EVENT_TYPE = Regex("""[A-Za-z][A-Za-z0-9_.:-]*""")
        private val NUMBER = Regex("""-?\d+(\.\d+)?""")
        // Segments that would let a list line walk into prototypes.
        private val DANGEROUS_SEGMENTS =
            setOf("__proto__", "constructor", "prototype")
        private val IDENT_CHAIN =
            Regex("""[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)*""")
        private val COOKIE_NAME = Regex("""[A-Za-z0-9_.\-]+""")
        private val CLASS_NAMES =
            Regex("""[A-Za-z0-9_-]+(\|[A-Za-z0-9_-]+)*""")
        private val ATTR_NAME = Regex("""[A-Za-z][A-Za-z0-9_-]*""")
        private val SAFE_SELECTOR_ARG =
            Regex("""^[A-Za-z0-9\s\-_.,#\[\]=~^$*|:'">+()]+$""")

        /** All-lists scale measured 2026-12-18: ~9.7k; cap leaves headroom. */
        const val MAX_TOTAL = 12_000

        /** Domain index entries at that scale: ~32k; cap leaves headroom. */
        const val MAX_DOMAIN_ENTRIES = 64_000

        /** Streaming builder; past the caps, drop and count. */
        class Builder {
            private val byDomain = HashMap<String, ArrayList<Entry>>()
            private val byWildcardLabel = HashMap<String, ArrayList<Entry>>()
            private var ruleCount = 0
            private var domainEntries = 0
            var droppedCount = 0
                private set

            fun add(raw: String) {
                if (raw.length > 16_384) return
                val line = raw.trim()
                if (!line.contains("#%#")) return
                val match = CALL.matchEntire(line) ?: return
                val name = match.groupValues[3]
                if (name !in SUPPORTED) return
                if (!ARGS_TAIL.matches(match.groupValues[4])) return
                val args = ARG.findAll(match.groupValues[4])
                    .map {
                        unescapeArg(
                            it.groupValues[1].ifEmpty { it.groupValues[2] },
                        )
                    }
                    .toList()
                if (!validArgs(name, args)) return
                val domains = match.groupValues[1]
                    .split(',').map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                val positive = domains.filter { !it.startsWith("~") }
                if (positive.isEmpty()) return
                if (ruleCount >= MAX_TOTAL ||
                    domainEntries + positive.size > MAX_DOMAIN_ENTRIES
                ) {
                    droppedCount++
                    return
                }
                val entry = Entry(
                    id = ruleCount,
                    scriptlet = Scriptlet(name, args),
                    exclusions = domains
                        .filter { it.startsWith("~") }
                        .map { it.removePrefix("~") },
                )
                ruleCount++
                domainEntries += positive.size
                for (domain in positive) {
                    if (domain.endsWith(".*")) {
                        byWildcardLabel
                            .getOrPut(domain.removeSuffix(".*")) { ArrayList(2) }
                            .add(entry)
                    } else {
                        byDomain.getOrPut(domain) { ArrayList(2) }.add(entry)
                    }
                }
            }

            fun build(): ScriptletSet = ScriptletSet(
                byDomain,
                byWildcardLabel,
                ruleCount,
                droppedCount,
            )
        }

        /**
         * Argument validation at the trust boundary: list lines are
         * data, and only shapes the runtime understands may pass.
         * Invalid rules are unsupported, not half-applied.
         */
        /** Turns escaped quotes/backslashes in a quoted list arg
         *  back into the literal characters. */
        private fun unescapeArg(value: String): String {
            if ('\\' !in value) return value
            val out = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '\\' && i + 1 < value.length &&
                    value[i + 1] in "'\"\\"
                ) {
                    out.append(value[i + 1]); i += 2
                } else {
                    out.append(c); i++
                }
            }
            return out.toString()
        }

        private fun validArgs(name: String, args: List<String>): Boolean {
            if (args.size > 5 || args.any { it.length > 500 }) return false
            // No control characters in any argument: they have no
            // legitimate use in these types and break out of
            // cookie/header-shaped values.
            if (args.any { arg ->
                    arg.any { (it.code < 0x20 && it != '\t') || it.code == 0x7f }
                }) {
                return false
            }
            fun pattern(index: Int, max: Int = 500): Boolean =
                args.size <= index || args[index].length <= max
            fun safeChain(chain: String): Boolean =
                IDENT_CHAIN.matches(chain) &&
                    chain.split('.').none { it in DANGEROUS_SEGMENTS }
            // abort-current-inline-script legitimately wraps e.g.
            // EventTarget.prototype.addEventListener: prototype is
            // allowed as an intermediate segment, never final, and
            // __proto__/constructor never anywhere.
            fun safeApiChain(chain: String): Boolean {
                if (!IDENT_CHAIN.matches(chain)) return false
                val parts = chain.split('.')
                return parts.none { it == "__proto__" || it == "constructor" } &&
                    parts.last() != "prototype"
            }
            fun selector(index: Int): Boolean =
                args.size <= index || args[index].isEmpty() ||
                    (args[index].length <= 300 &&
                        SAFE_SELECTOR_ARG.matches(args[index]))
            return when (name) {
                // Documented forms take up to 4 args; runtime
                // ignores them, so accept and bound them.
                "prevent-window-open" -> args.size <= 4
                // Empty pattern = every listener of that type on
                // the rule's domains (list semantics, as below).
                "prevent-addEventListener" ->
                    args.isNotEmpty() && EVENT_TYPE.matches(args[0]) &&
                        pattern(1)
                // Empty pattern = block all of that API on the
                // rule's domains; that is the lists' documented
                // semantics, kept deliberately (domain-scoped
                // blocking, not code execution).
                // A pattern argument is required: with none, the
                // lists mean log-only, and blocking everything
                // would over-block. Empty string still means
                // block-all on the rule's domains (list semantics).
                "prevent-setTimeout", "prevent-setInterval",
                "prevent-fetch", "prevent-xhr" ->
                    args.isNotEmpty() && args.size <= 2 && pattern(0)
                "abort-on-property-read", "abort-on-property-write" ->
                    args.size == 1 && safeChain(args[0]) &&
                        !args[0].contains('.')
                // Search is optional (absent/empty = abort all
                // calls of that API on the rule's domains).
                "abort-current-inline-script" ->
                    args.size in 1..2 && safeApiChain(args[0]) &&
                        pattern(1)
                "prevent-element-src-loading" ->
                    args.size >= 2 && args[1].isNotEmpty() &&
                        args[0].lowercase() in setOf("script", "img", "iframe") &&
                        pattern(1)
                "set-constant" ->
                    args.size in 2..3 && safeChain(args[0])
                "set-cookie", "trusted-set-cookie" ->
                    args.size >= 2 && args[0].length <= 100 &&
                        COOKIE_NAME.matches(args[0]) &&
                        args[1].none { it == ';' }
                "remove-cookie" ->
                    args.size == 1 && args[0].length <= 100 &&
                        COOKIE_NAME.matches(args[0])
                "set-local-storage-item", "trusted-set-local-storage-item",
                "set-session-storage-item", "trusted-set-session-storage-item" ->
                    args.size >= 2 && args[0].isNotEmpty() &&
                        args[0].length <= 200
                "trusted-click-element" ->
                    args.isNotEmpty() && args[0].length <= 300 &&
                        SAFE_SELECTOR_ARG.matches(args[0]) &&
                        selector(1) &&
                        (args.size < 3 || args[2].isEmpty() ||
                            NUMBER.matches(args[2]))
                "remove-class" ->
                    args.isNotEmpty() && CLASS_NAMES.matches(args[0]) &&
                        selector(1)
                "remove-attr" ->
                    args.isNotEmpty() && ATTR_NAME.matches(args[0]) &&
                        selector(1)
                "adjust-setInterval", "adjust-setTimeout" ->
                    args.size <= 3 && pattern(0) &&
                        (args.size < 2 || args[1].isEmpty() ||
                            args[1] == "*" || NUMBER.matches(args[1])) &&
                        (args.size < 3 || args[2].isEmpty() ||
                            NUMBER.matches(args[2]))
                else -> false
            }
        }

        fun builder(): Builder = Builder()

        fun parse(lines: Iterable<String>): ScriptletSet {
            val builder = Builder()
            for (line in lines) builder.add(line)
            return builder.build()
        }

        /**
         * JS injected as the first script in the document. Each
         * scriptlet is isolated in try/catch: a failure must never
         * break the page (fail-open, same contract as inspection).
         */
        fun toJs(scriptlets: List<Scriptlet>): String {
            if (scriptlets.isEmpty()) return ""
            val out = StringBuilder("<script>(function(){")
            val runtime = ArrayList<Scriptlet>()
            for (scriptlet in scriptlets) {
                if (scriptlet.name in RUNTIME_NAMES) {
                    runtime += scriptlet
                } else {
                    out.append("try{(function(){")
                        .append(jsFor(scriptlet)).append("})();}catch(e){}")
                }
            }
            if (runtime.isNotEmpty()) {
                out.append("try{").append(RUNTIME_JS).append("([")
                runtime.forEachIndexed { index, scriptlet ->
                    if (index > 0) out.append(',')
                    out.append('[').append(quoted(scriptlet.name))
                    for (arg in scriptlet.args) {
                        out.append(',').append(quoted(arg))
                    }
                    out.append(']')
                }
                out.append("]);}catch(e){}")
            }
            out.append("})();</script>")
            return out.toString()
        }

        private fun quoted(value: String): String =
            "'" + value.replace("\\", "\\\\").replace("'", "\\'")
                .replace("<", "\\u003c")
                .replace("\n", "\\n").replace("\r", "\\r") + "'"

        /**
         * Shared runtime for the v0.9.1 scriptlet types. Pure
         * ASCII (HtmlInject passes bodies as ISO-8859-1), no
         * template literals, every rule isolated in try/catch,
         * observers/pollers bounded so a page pays nothing after
         * ~15s. Kept as one string so it can be executed verbatim
         * in a Node DOM harness before release.
         */
        // AG_RUNTIME_BEGIN
        private val RUNTIME_JS: String = """
(function(rules){
var matchPat=function(pat,str){
if(!pat)return true;
str=String(str==null?'':str);
if(pat.length>2&&pat.charAt(0)==='/'&&pat.charAt(pat.length-1)==='/'){
try{return new RegExp(pat.slice(1,-1)).test(str);}catch(e){return false;}}
return str.indexOf(pat)!==-1;};
var matchReq=function(pat,url,method){
if(!pat)return true;
if(pat.indexOf('method:')===0)
return String(method||'GET').toUpperCase()===pat.slice(7).toUpperCase();
return matchPat(pat,url);};
var valOf=function(v){
switch(v){
case 'undefined':return undefined;
case 'null':return null;
case 'true':return true;
case 'false':return false;
case 'emptyObj':return {};
case 'emptyArr':return [];
case 'noopFunc':return function(){};
case 'trueFunc':return function(){return true;};
case 'falseFunc':return function(){return false;};
case '':return '';
default:
if(/^-?\d+(\.\d+)?$/.test(v))return parseFloat(v);
return v;}};
var storeVal=function(v){
if(v==='emptyObj')return '{}';
if(v==='emptyArr')return '[]';
return v;};
var observe=function(fn){
try{fn();}catch(e){}
var done=false;
var stop=function(){if(done)return;done=true;
try{mo.disconnect();}catch(e){}};
var mo=null;
try{mo=new MutationObserver(function(){try{fn();}catch(e){}});
mo.observe(document.documentElement,{childList:true,subtree:true,
attributes:true,attributeFilter:['class','style']});}catch(e){}
document.addEventListener('DOMContentLoaded',function(){
try{fn();}catch(e){}});
setTimeout(stop,15000);};
var apply=function(r){
var name=r[0],a=r.slice(1);
switch(name){
case 'set-constant':{
var parts=a[0].split('.'),obj=window;
for(var i=0;i<parts.length-1;i++){
if(obj[parts[i]]==null||typeof obj[parts[i]]!=='object'){
try{Object.defineProperty(obj,parts[i],
{value:{},writable:true,configurable:true});}
catch(e){obj[parts[i]]={};}}
obj=obj[parts[i]];}
var last=parts[parts.length-1],value=valOf(a[1]);
try{Object.defineProperty(obj,last,{get:function(){return value;},
set:function(){},configurable:true});}
catch(e){try{obj[last]=value;}catch(e2){}}
break;}
case 'set-cookie':case 'trusted-set-cookie':
document.cookie=a[0]+'='+a[1]+'; path=/; max-age=15552000';
break;
case 'remove-cookie':
document.cookie=a[0]+'=; path=/; max-age=0';
break;
case 'set-local-storage-item':case 'trusted-set-local-storage-item':
case 'set-session-storage-item':
case 'trusted-set-session-storage-item':{
var store=name.indexOf('session')!==-1?
window.sessionStorage:window.localStorage;
if(a[1]==='\x24remove\x24')store.removeItem(a[0]);
else store.setItem(a[0],storeVal(a[1]));
break;}
case 'prevent-fetch':{
var of=window.fetch;
if(typeof of==='function'){window.fetch=function(input,init){
var url=typeof input==='string'?input:(input&&input.url)||'';
var method=(init&&init.method)||
(input&&input.method)||'GET';
if(matchReq(a[0],url,method))
return Promise.reject(new TypeError('blocked'));
return of.apply(window,arguments);};}
break;}
case 'prevent-xhr':{
var X=window.XMLHttpRequest;
if(X&&X.prototype){var oo=X.prototype.open,os=X.prototype.send;
X.prototype.open=function(method,url){
this.__agMethod=method;this.__agUrl=url;
return oo.apply(this,arguments);};
X.prototype.send=function(){
if(matchReq(a[0],this.__agUrl||'',this.__agMethod)){
var self=this;
setTimeout(function(){try{
self.dispatchEvent(new Event('error'));}catch(e){}},0);
return;}
return os.apply(this,arguments);};}
break;}
case 'prevent-setInterval':{
var oi=window.setInterval;
window.setInterval=function(f,d){
if(f&&matchPat(a[0],String(f)))return 0;
return oi.apply(window,arguments);};
break;}
case 'adjust-setTimeout':case 'adjust-setInterval':{
var isInterval=name==='adjust-setInterval';
var orig=isInterval?window.setInterval:window.setTimeout;
var factor=parseFloat(a[2]);
if(!(factor>0)||factor>1)factor=1;
var wrapped=function(f,d){
var args=Array.prototype.slice.call(arguments);
if(f&&matchPat(a[0],String(f))&&
(!a[1]||a[1]==='*'||String(d)===a[1]))
args[1]=Math.max(0,(d||0)*factor);
return orig.apply(window,args);};
if(isInterval)window.setInterval=wrapped;
else window.setTimeout=wrapped;
break;}
case 'remove-class':{
var classes=a[0].split('|'),sel=a[1]||'body';
observe(function(){
var els=document.querySelectorAll(sel);
for(var i=0;i<els.length;i++)
for(var j=0;j<classes.length;j++)
els[i].classList.remove(classes[j]);});
break;}
case 'remove-attr':{
var attr=a[0],sel2=a[1]||('['+attr+']');
observe(function(){
var els=document.querySelectorAll(sel2);
for(var i=0;i<els.length;i++)els[i].removeAttribute(attr);});
break;}
case 'trusted-click-element':{
var sel3=a[0],extra=a[1]||'';
var delay=Math.min(10000,Math.max(0,parseInt(a[2],10)||0));
var tries=0;
var attempt=function(){
tries++;
var el=null;
try{el=document.querySelector(sel3);}catch(e){}
var extraOk=!extra;
if(extra){try{extraOk=!!document.querySelector(extra);}
catch(e){extraOk=false;}}
if(el&&extraOk){
var tag=el.tagName;
var ok=tag==='BUTTON'||tag==='A'||tag==='INPUT'||
(el.getAttribute&&el.getAttribute('role')==='button');
if(ok&&!el.disabled){el.click();return;}
return;}
if(tries<40)setTimeout(attempt,250);};
setTimeout(attempt,delay);
break;}
}};
for(var k=0;k<rules.length;k++){
try{apply(rules[k]);}catch(e){}}
})
"""
        // AG_RUNTIME_END

        private fun jsFor(scriptlet: Scriptlet): String = when (scriptlet.name) {
            "prevent-window-open" ->
                // window.open alone is not enough (device v0.6.6: injection
                // ran, popup tab still opened): popunder scripts also use
                // a real/synthetic click on an <a target=_blank> overlay.
                // Block cross-origin _blank anchors in capture phase and
                // via synthetic .click(); same-origin links keep working.
                "window.open=function(){return{closed:false,focus:function(){}," +
                    "blur:function(){},close:function(){}," +
                    "location:{href:'',replace:function(){},assign:function(){}}," +
                    "document:{write:function(){},close:function(){}}}};" +
                    "var bad=function(a){try{var u=new URL(a.href,location.href);" +
                    "return(a.target==='_blank'||a.target==='_new')&&" +
                    "u.origin!==location.origin;}catch(e){return false;}};" +
                    "var guard=function(e){var a=e.target&&e.target.closest?" +
                    "e.target.closest('a[href]'):null;" +
                    "if(a&&bad(a)){e.preventDefault();e.stopPropagation();}};" +
                    "document.addEventListener('click',guard,true);" +
                    "document.addEventListener('auxclick',guard,true);" +
                    "var ac=HTMLAnchorElement.prototype.click;" +
                    "HTMLAnchorElement.prototype.click=function(){" +
                    "if(bad(this))return;return ac.apply(this,arguments);};"
            "prevent-addEventListener" -> {
                val type = quoted(scriptlet.args.getOrElse(0) { "" })
                val pattern = quoted(scriptlet.args.getOrElse(1) { "" })
                "var o=EventTarget.prototype.addEventListener;" +
                    "EventTarget.prototype.addEventListener=function(t,f,p){" +
                    "if(t===$type&&f&&String(f).indexOf($pattern)!==-1)return;" +
                    "return o.call(this,t,f,p);};"
            }
            "prevent-setTimeout" -> {
                val pattern = quoted(scriptlet.args.getOrElse(0) { "" })
                "var o=window.setTimeout;" +
                    "window.setTimeout=function(f,d){" +
                    "if(f&&String(f).indexOf($pattern)!==-1)return 0;" +
                    "return o.apply(window,arguments);};"
            }
            "abort-on-property-read", "abort-on-property-write" -> {
                val prop = scriptlet.args.getOrElse(0) { "" }
                if (!prop.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))) {
                    ""
                } else {
                    val trap = if (scriptlet.name.endsWith("read")) "get" else "set"
                    "Object.defineProperty(window,${quoted(prop)},{" +
                        "$trap:function(){throw new ReferenceError(${quoted(prop)});}," +
                        "configurable:true});"
                }
            }
            "abort-current-inline-script" -> {
                // Wrap the named API; if the calling inline script's
                // own text matches the pattern, abort it by throwing.
                val api = scriptlet.args.getOrElse(0) { "" }
                val pattern = quoted(scriptlet.args.getOrElse(1) { "" })
                if (!api.matches(Regex("[A-Za-z_$][A-Za-z0-9_$.]*"))) {
                    ""
                } else {
                    "var parts=${quoted(api)}.split('.'),obj=window;" +
                        "for(var i=0;i<parts.length-1;i++)obj=obj[parts[i]];" +
                        "var last=parts[parts.length-1],orig=obj[last];" +
                        "if(typeof orig==='function'){obj[last]=function(){" +
                        "var cs=document.currentScript;" +
                        "if(cs&&cs.textContent&&cs.textContent.indexOf($pattern)!==-1)" +
                        "throw new ReferenceError('aborted');" +
                        "return orig.apply(this,arguments);};}"
                }
            }
            "prevent-element-src-loading" -> {
                val tag = scriptlet.args.getOrElse(0) { "" }.lowercase()
                val pattern = quoted(scriptlet.args.getOrElse(1) { "" })
                if (tag != "script" && tag != "img" && tag != "iframe") {
                    ""
                } else {
                    val proto = when (tag) {
                        "script" -> "HTMLScriptElement"
                        "img" -> "HTMLImageElement"
                        else -> "HTMLIFrameElement"
                    }
                    "var d=Object.getOwnPropertyDescriptor($proto.prototype,'src');" +
                        "if(d&&d.set){Object.defineProperty($proto.prototype,'src',{" +
                        "get:d.get,set:function(v){" +
                        "if(v&&String(v).indexOf($pattern)!==-1)return;" +
                        "return d.set.call(this,v);},configurable:true});}"
                }
            }
            else -> ""
        }
    }
}


/**
 * Generic popup guard (v0.6.8), injected into every inspected HTML
 * document/subdocument when enabled. Why: video-host.example is only an iframe
 * to a rotating embed host (embed-host.example) that loads ad scripts; the
 * popunder opens inside that cross-origin iframe document, which has
 * no scriptlet rules, so rule-matched injection never reaches it.
 *
 * Policy: cross-origin window.open and synthetic clicks are blocked;
 * a trusted click on a visible, labelled external link still works.
 * Transparent/fullscreen overlay anchors (the popunder layer) are
 * blocked even on a trusted click. Same-origin navigation untouched.
 */
object PopupGuard {
    const val VERSION = 9

    // v2 (v0.7.0): v1 only blocked cross-origin window.open(url), so
    // popunder-library-style popunders still opened a tab via window.open() /
    // about:blank then setting location, trusted clicks on overlays,
    // form target=_blank, and synthetic dispatchEvent clicks. AdGuard
    // PopupBlocker wraps open/click/dispatchEvent and only allows
    // genuine user input; this mirrors that policy in-page. Blocked
    // mechanisms beacon back to the MITM (host only, no URL) so
    // diagnostics show exactly which path fired.
    val JS: String = "<script>(function(){try{" + """
var seen={};
var report=function(m,u,force){try{var h='';try{if(u)h=new URL(u,location.href).hostname;}catch(e){}
var k=m+'|'+h;if(!force&&seen[k])return;seen[k]=1;
var i=new Image();i.src='/.ag-guard/popup?m='+m+'&h='+encodeURIComponent(h);}catch(e){}};
var cross=function(u){try{var x=new URL(u,location.href);
return /^https?:$/.test(x.protocol)&&x.origin!==location.origin;}catch(e){return false;}};
var hostOf=function(u){try{return new URL(u,location.href).hostname;}catch(e){return '';}};

// v6: diagnostics v0.7.5: windowOpen blocked, overlayRemoved=0,
// clickPassed=0, yet play needed several clicks. The popunder is
// armed as a document/window click handler: first trusted click
// fires it (blocked), only later clicks reach the player. Drop
// such handlers at registration (prevent-addEventListener pattern,
// generally) and, as a backstop, make a trusted click on a paused
// video play it directly instead of feeding page handlers.
var droppedHandlers=0;
var oae=EventTarget.prototype.addEventListener;
EventTarget.prototype.addEventListener=function(t,f,p){
try{if((this===document||this===window)&&
/^(click|pointerdown|pointerup|touchstart|touchend|auxclick)$/.test(t)&&f){
var src=String(f.handleEvent||f);
if(/window\s*\.\s*open|runPop|popunder|\.open\s*\(/.test(src)){
if(droppedHandlers<20){droppedHandlers++;report('handlerDropped','',1);}
return;}}}catch(e){}
return oae.call(this,t,f,p);};
var visible=function(el){if(!el||!el.getBoundingClientRect)return false;
var r=el.getBoundingClientRect();
if(r.width<8||r.height<8)return false;
if(r.width*r.height>innerWidth*innerHeight*0.6)return false;
var cs=getComputedStyle(el);
return cs.visibility!=='hidden'&&cs.display!=='none'&&parseFloat(cs.opacity)>=0.05;};
var labelled=function(el){return !!((el.textContent||'').trim()||
(el.getAttribute&&(el.getAttribute('aria-label')||el.value))||
(el.querySelector&&el.querySelector('img,svg')));};
var overlayLike=function(el){if(!el||!el.getBoundingClientRect)return true;
var r=el.getBoundingClientRect(),a=r.width*r.height,v=innerWidth*innerHeight;
if(a>v*0.2)return true;
var cs=getComputedStyle(el);
return (cs.position==='absolute'||cs.position==='fixed')&&a>v*0.08;};
var textOf=function(el){return ((el.textContent||'').trim()||
(el.getAttribute&&el.getAttribute('aria-label'))||el.value||'').trim();};
var legitEl=function(el){return visible(el)&&!overlayLike(el)&&textOf(el).length>=2;};
var lastLegit=0,lastLegitHost='';
var noteTrusted=function(e){if(!e.isTrusted)return;
var el=e.target&&e.target.closest?e.target.closest('a[href],button,input[type=submit],input[type=button]'):null;
if(el&&legitEl(el)&&textOf(el).length>=3){lastLegit=Date.now();
lastLegitHost=el.href?hostOf(el.href):'';}};
document.addEventListener('pointerdown',noteTrusted,true);
document.addEventListener('click',noteTrusted,true);
document.addEventListener('keydown',function(e){if(e.key==='Enter')noteTrusted(e);},true);
var recentLegit=function(){return Date.now()-lastLegit<1000;};
var fake=function(){var loc={href:'',replace:function(){},assign:function(){}};
try{Object.defineProperty(loc,'href',{get:function(){return '';},
set:function(v){report('windowOpen',v);}});}catch(e){}
return{closed:false,focus:function(){},blur:function(){},close:function(){},
location:loc,document:{write:function(){},close:function(){}}};};
var ow=window.open;
var guardedOpen=function(u,t){var blank=!u||u==='about:blank';
var self=t==='_self'||t==='_top'||t==='_parent';
if(!blank&&recentLegit()&&(!lastLegitHost||hostOf(u)===lastLegitHost)){
report('allowedWindowOpen',u);return ow.apply(window,arguments);}
if(self&&!blank&&!cross(u))return ow.apply(window,arguments);
report('windowOpen',blank?'':u);return fake();};
try{Object.defineProperty(window,'open',{value:guardedOpen,writable:false,configurable:false});}
catch(e){window.open=guardedOpen;}
var baseTarget=function(){var b=document.querySelector('base[target]');
return b?b.target:'';};
var effTarget=function(el){return el.target||baseTarget();};
var blankTarget=function(el){var t=effTarget(el);
return t==='_blank'||t==='_new'||(t&&t!=='_self'&&t!=='_top'&&t!=='_parent');};
var badAnchor=function(a){return a&&blankTarget(a)&&cross(a.href);};
var legitClick=function(e,a){if(!e.isTrusted||!legitEl(a))return false;
var r=a.getBoundingClientRect();
return e.clientX>=r.left&&e.clientX<=r.right&&e.clientY>=r.top&&e.clientY<=r.bottom;};
// v4: blocking an overlay click used to consume it, so the player
// under the layer needed 3-4 clicks to start. Remove the overlay
// (and any stacked ones at the same point) and replay the click on
// whatever is underneath, so one trusted click both kills the
// popunder and presses play. `passing` marks our own replay so the
// anchor guard does not treat it as a synthetic popup click.
var passing=false;
var passThrough=function(e,a){try{if(!e.isTrusted)return;
var x=e.clientX,y=e.clientY;a.remove();
for(var i=0;i<5;i++){var el=document.elementFromPoint(x,y);
if(!el||el===document.body||el===document.documentElement)return;
var under=el.closest?el.closest('a[href]'):null;
if(under&&((blankTarget(under)&&!legitEl(under))||
(cross(under.href)&&(overlayLike(under)||!visible(under))))){
report('overlay',under.href);under.remove();continue;}
passing=true;try{oc.call(el);}finally{passing=false;}report('clickPassed','',1);return;}
}catch(err){passing=false;}};

var oc=HTMLElement.prototype.click;
// v7: playForced fired yet the video still needed more taps:
// play() can reject (player not ready / no source yet), the tap
// may land on a custom big-play layer outside the <video>, and
// some players only arm on pointerup/touchend. Listen to all
// three (deduped), press the player's own big-play button when
// present, and retry play() until 'playing' or a short deadline.
var lastPlayTry=0;
var tryPlay=function(v,attempt){
try{if(!v.paused)return;
var pr=v.play&&v.play();
if(pr&&pr.catch)pr.catch(function(){
if(attempt<4){report('playRetry','',1);
setTimeout(function(){tryPlay(v,attempt+1);},350*(attempt+1));}});
}catch(err){}};
var playAssist=function(e){if(passing||!e.isTrusted)return;
var now=Date.now();if(now-lastPlayTry<700)return;
try{var stack=document.elementsFromPoint(e.clientX,e.clientY)||[];
var v=null;for(var i=0;i<stack.length;i++)
if(stack[i].tagName==='VIDEO'){v=stack[i];break;}
if(!v){var vs=document.querySelectorAll('video');
for(var j=0;j<vs.length;j++){var vr=vs[j].getBoundingClientRect();
if(vr.width>=40&&vr.height>=40&&e.clientX>=vr.left&&
e.clientX<=vr.right&&e.clientY>=vr.top&&e.clientY<=vr.bottom){
v=vs[j];break;}}}
if(!v||!v.paused)return;
var r=v.getBoundingClientRect();
if(r.width<40||r.height<40)return;
if(e.clientY>r.bottom-Math.max(48,r.height*0.18))return;
var ctl=e.target&&e.target.closest?
e.target.closest('a[href],button,input,select,textarea,[role="button"]'):null;
var cx=r.left+r.width/2,cy=r.top+r.height/2;
var central=Math.abs(e.clientX-cx)<r.width*0.3&&
Math.abs(e.clientY-cy)<r.height*0.3;
if(ctl&&!central&&(labelled(ctl)||legitEl(ctl)))return;
lastPlayTry=now;
e.preventDefault();e.stopPropagation();
var big=null,scope=v.parentElement;
for(var d=0;d<4&&scope&&!big;d++,scope=scope.parentElement){
var cands=scope.querySelectorAll(
'button,[role="button"],[class*="play" i],[id*="play" i],[aria-label*="play" i]');
for(var c=0;c<cands.length;c++){var cr=cands[c].getBoundingClientRect();
if(cr.width>=24&&cr.height>=24&&cr.width<r.width*0.9&&
Math.abs(cr.left+cr.width/2-cx)<r.width*0.35&&
Math.abs(cr.top+cr.height/2-cy)<r.height*0.35){big=cands[c];break;}}}
if(big&&big!==ctl){passing=true;
try{oc.call(big);}catch(err){}passing=false;}
tryPlay(v,0);
v.addEventListener('playing',function h(){
v.removeEventListener('playing',h);report('playStarted','',1);});
setTimeout(function(){if(v.paused)tryPlay(v,1);},600);
report('playForced','',1);}catch(err){passing=false;}};
document.addEventListener('pointerup',playAssist,true);
document.addEventListener('touchend',playAssist,true);
document.addEventListener('click',playAssist,true);
var anchorGuard=function(e){if(passing)return;
var a=e.target&&e.target.closest?e.target.closest('a[href]'):null;
if(!a)return;
if(blankTarget(a)){if(legitClick(e,a))report('allowedAnchor',a.href);
else{report(e.isTrusted?'overlay':'synthetic',a.href);
e.preventDefault();e.stopPropagation();passThrough(e,a);}}
else if(cross(a.href)&&(overlayLike(a)||!visible(a))){
report('overlay',a.href);e.preventDefault();e.stopPropagation();
passThrough(e,a);}};
document.addEventListener('click',anchorGuard,true);
document.addEventListener('auxclick',anchorGuard,true);
var badForm=function(f,submitter){if(!f)return false;
var t=(submitter&&submitter.formTarget)||effTarget(f);
return t==='_blank'||t==='_new'||(t&&t!=='_self'&&t!=='_top'&&t!=='_parent');};
document.addEventListener('submit',function(e){var f=e.target;
if(badForm(f,e.submitter)){if(e.isTrusted&&e.submitter&&legitEl(e.submitter))
report('allowedForm',f.action);
else{report('form',f.action);e.preventDefault();e.stopPropagation();}}},true);
var ofs=HTMLFormElement.prototype.submit;
HTMLFormElement.prototype.submit=function(){if(badForm(this,null)){report('form',this.action);return;}
return ofs.apply(this,arguments);};
if(HTMLFormElement.prototype.requestSubmit){var ors=HTMLFormElement.prototype.requestSubmit;
HTMLFormElement.prototype.requestSubmit=function(s){if(badForm(this,s)){report('form',this.action);return;}
return ors.apply(this,arguments);};}
HTMLElement.prototype.click=function(){if(this.href&&blankTarget(this)){report('synthetic',this.href);return;}
return oc.apply(this,arguments);};

// v5: field diagnostics showed windowOpen blocks but no overlay
// blocks, yet play still needed several clicks: the click was eaten
// by a non-anchor ad layer (transparent div whose handler calls
// window.open), so the anchor pass-through never fired. Remove
// empty/transparent layers sitting above a <video> proactively and
// on trusted click, then replay the click on the player. Ancestors
// of the video (player wrappers) and labelled controls are kept.
var adLayer=function(el,video){if(!el||el===video)return false;
var t=el.tagName;if(t==='VIDEO'||t==='BUTTON'||t==='INPUT'||
t==='SELECT'||t==='TEXTAREA'||t==='IFRAME'||t==='BODY'||t==='HTML')return false;
if(video&&el.contains&&el.contains(video))return false;
if(legitEl(el))return false;
var r=el.getBoundingClientRect();if(r.width<40||r.height<40)return false;
var cs=getComputedStyle(el);
if(cs.position!=='absolute'&&cs.position!=='fixed')return false;
var empty=!(el.textContent||'').trim()&&
!(el.querySelector&&el.querySelector('img,svg,video,button,a[href]'));
return empty||parseFloat(cs.opacity)<0.05;};
var sweepLayers=function(){try{var vs=document.querySelectorAll('video');
for(var i=0;i<vs.length;i++){var v=vs[i],r=v.getBoundingClientRect();
if(r.width<40||r.height<40)continue;
var stack=document.elementsFromPoint(r.left+r.width/2,r.top+r.height/2)||[];
for(var j=0;j<stack.length&&stack[j]!==v;j++){
if(adLayer(stack[j],v)){stack[j].remove();report('overlayRemoved','',1);}}}}
catch(e){}};
var layerClick=function(e){if(passing||!e.isTrusted)return;
try{var stack=document.elementsFromPoint(e.clientX,e.clientY)||[];
var vi=-1;for(var i=0;i<stack.length;i++)if(stack[i].tagName==='VIDEO'){vi=i;break;}
if(vi<=0)return;
var removed=0;
for(var j=0;j<vi;j++){if(adLayer(stack[j],stack[vi])){
stack[j].remove();removed++;report('overlayRemoved','',1);}}
if(removed){e.preventDefault();e.stopPropagation();
passing=true;try{oc.call(stack[vi]);}finally{passing=false;}
report('clickPassed','',1);}}catch(err){passing=false;}};
document.addEventListener('click',layerClick,true);
document.addEventListener('DOMContentLoaded',sweepLayers);
var od=EventTarget.prototype.dispatchEvent;
EventTarget.prototype.dispatchEvent=function(e){if(e&&!e.isTrusted&&
((e.type==='click'&&this.href&&blankTarget(this))||(e.type==='submit'&&badForm(this,null)))){
report('synthetic',this.href||this.action);return false;}
return od.apply(this,arguments);};
var killMeta=function(root){try{var ms=(root.querySelectorAll?root:document)
.querySelectorAll('meta[http-equiv="refresh" i]');
for(var i=0;i<ms.length;i++){var c=ms[i].getAttribute('content')||'';
var m=c.match(/url\s*=\s*([^;]+)/i);
if(m&&cross(m[1].trim().replace(/^['"]|['"]$/g,''))){report('meta',m[1]);ms[i].remove();}}}catch(e){}};
killMeta(document);
document.addEventListener('DOMContentLoaded',function(){killMeta(document);});
try{if(window.navigation&&navigation.addEventListener){
navigation.addEventListener('navigate',function(e){try{
var u=e.destination&&e.destination.url;
if(u&&cross(u)&&!recentLegit()&&e.canIntercept){report('navigate',u);e.preventDefault();}
}catch(err){}});}}catch(e){}
var patchFrame=function(f){try{var w=f.contentWindow;if(!w)return;
var src=f.getAttribute&&f.getAttribute('src');
if(src&&src!=='about:blank')return;
if(w.open!==guardedOpen){try{Object.defineProperty(w,'open',
{value:guardedOpen,writable:false,configurable:false});
report('pristineIframe','');}catch(e){try{w.open=guardedOpen;}catch(e2){}}}}catch(e){}};
var scanFrames=function(){try{var fs=document.querySelectorAll('iframe');
for(var i=0;i<fs.length;i++)patchFrame(fs[i]);}catch(e){}};
document.addEventListener('load',function(e){
if(e.target&&e.target.tagName==='IFRAME')patchFrame(e.target);},true);
// v9 (battery): one merged observer instead of three. Cheap targeted
// work stays immediate -- killMeta only when a meta node is actually
// added or armed, patchFrame only for added iframes -- while the
// expensive sweepLayers (elementsFromPoint + computed styles) is
// coalesced to one trailing run 300ms after a mutation burst and
// skipped while the page is hidden. The click path above is
// untouched. A meta refresh can also be armed AFTER insertion by
// setting http-equiv/content attributes on an existing node, which
// childList alone never sees; the attribute filter is narrowed to
// those two names so unrelated attribute churn costs nothing, and
// killMeta also rides the visibility/interval passes as a backstop
// for anything the observer missed.
var sweepTimer=0;
var scheduleSweep=function(){if(sweepTimer||document.hidden)return;
sweepTimer=setTimeout(function(){sweepTimer=0;
if(!document.hidden)sweepLayers();},300);};
try{new MutationObserver(function(muts){try{
for(var i=0;i<muts.length;i++){
if(muts[i].type==='attributes'){
var t=muts[i].target;
if(t&&t.tagName==='META')killMeta(document);
continue;}
var added=muts[i].addedNodes;
for(var j=0;j<added.length;j++){var n=added[j];
if(!n||n.nodeType!==1)continue;
if(n.tagName==='META'||(n.querySelector&&
n.querySelector('meta[http-equiv="refresh" i]')))killMeta(document);
if(n.tagName==='IFRAME')patchFrame(n);
else if(n.querySelectorAll){var fs=n.querySelectorAll('iframe');
for(var k=0;k<fs.length;k++)patchFrame(fs[k]);}
scheduleSweep();}}}catch(e){}})
.observe(document.documentElement,{childList:true,subtree:true,
attributes:true,attributeFilter:['http-equiv','content']});}catch(e){}
document.addEventListener('visibilitychange',function(){
if(!document.hidden){killMeta(document);scanFrames();scheduleSweep();}});
setInterval(function(){if(!document.hidden){
killMeta(document);scanFrames();sweepLayers();}},15000);
""" + "}catch(e){}})();</script>"
}

/** Thread-safe holder, same contract as [UrlRuleSetHolder]. */
class ScriptletSetHolder(initial: ScriptletSet = ScriptletSet.EMPTY) {
    private val ref = AtomicReference(initial)
    fun current(): ScriptletSet = ref.get()
    fun update(next: ScriptletSet) = ref.set(next)
    fun forHost(host: String): List<Scriptlet> = ref.get().forHost(host)
}
