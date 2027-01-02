package com.magpie.android;

/** Presentation-only adaptation of the internal magpie page, shared by every WebView rebuild. */
final class WebLayout {
    private WebLayout() {}

    /**
     * 手势返回时问网页：最上面有弹窗/菜单/对话框就只关它并返回 true，
     * 没有返回 false，壳子才回原生页。层判定与核心 webback.js 的
     * layers() 同一套标记（菜单/选单、dialog[open]、#modal），但只取
     * 弹窗层，不碰子页与上一页——页面级返回仍是直接回壳子。
     * 关闭走核心自己的 Escape/cancel 路径，未保存确认照常弹。
     */
    static String backScript() {
        return "(function(){try{"
                + "var esc=function(){document.body.dispatchEvent(new KeyboardEvent('keydown',"
                + "{key:'Escape',code:'Escape',bubbles:true,cancelable:true}));};"
                // 菜单/选单盖在弹窗之上，先关它（核心 webback 也是把这层排在最上）
                + "var menu=false;try{menu=!!((typeof agentModels!=='undefined'&&agentModels)"
                + "||(typeof agentMenu!=='undefined'&&agentMenu)"
                + "||(typeof protoMenu!=='undefined'&&protoMenu)"
                + "||(typeof pick!=='undefined'&&pick));}catch(_){}"
                + "if(menu||document.querySelector('.proto-menu')){esc();return true;}"
                + "var ds=document.querySelectorAll('dialog[open]');"
                + "if(ds.length){var d=ds[ds.length-1];"
                + "if(d.dispatchEvent(new Event('cancel',{cancelable:true})))d.close();"
                + "return true;}"
                + "var m=document.getElementById('modal');"
                + "if(m&&!m.hidden&&!m.classList.contains('out')){esc();return true;}"
                + "var pd=document.querySelector('#profiles .pd-close');"
                + "if(pd&&pd.getClientRects().length&&!pd.disabled){pd.click();return true;}"
                + "var imp=document.querySelector('.rt-gimportbtn[aria-expanded=\"true\"]');"
                + "if(imp&&imp.getClientRects().length&&!imp.disabled){imp.click();return true;}"
                + "return false;}catch(_){return false;}})();";
    }

    // Keep the script here (rather than a new asset): the local APK builder deliberately
    // packages only selected assets. No gateway/kernel update is needed for this fix.
    static String script() {
        return "(function(){"
                + "var root=document.documentElement;if(!root||!document.body)return;"
                + "root.classList.add('magpie-android-web');"
                + "var id='magpie-android-layout',style=document.getElementById(id);"
                + "if(!style){style=document.createElement('style');style.id=id;"
                // Deliberately minimal: the page owns its own layout (flex shell, safe
                // areas, centering). Only touch what the task asks for: hide scrollbars
                // (keep scrolling), anchor the transparent menu on the logo, and float
                // the update pill out of the header flow so it can never reflow it.
                + "style.textContent="
                + "'html.magpie-android-web,html.magpie-android-web *{scrollbar-width:none!important;}'"
                + "+'html.magpie-android-web::-webkit-scrollbar,html.magpie-android-web *::-webkit-scrollbar{display:none!important;width:0!important;height:0!important;}'"
                + "+'html.magpie-android-web .brand{position:relative;}'"
                // Some WebViews report a bogus large env(safe-area-inset-right) on a
                // phone in portrait; the page then pads only the right and the content
                // sits left of centre. Force symmetric horizontal padding (same value
                // both sides) so the cards stay centred. Phone breakpoint only.
                + "+'@media (max-width:760px){'"
                + "+'html.magpie-android-web body>.view{padding-left:max(12px,env(safe-area-inset-left))!important;padding-right:max(12px,env(safe-area-inset-left))!important;}}'"
                // Library / Plugins pages: their sticky sub-head (.lib-head / .pm-head)
                // keeps its frosted strip at opacity 0 until JS adds .stuck, so at the
                // page top the row underneath shows through the head as a seam. Paint a
                // solid --bg strip that always reaches a bit above the head to close it.
                // Scoped to these two pages only.
                + "+'html.magpie-android-web #view-library .lib-head,html.magpie-android-web #view-plugins .pm-head{position:sticky!important;top:0!important;}'"
                + "+'html.magpie-android-web #view-library .lib-head::before,html.magpie-android-web #view-plugins .pm-head::before{opacity:1!important;top:-16px!important;bottom:-6px!important;background:var(--bg)!important;-webkit-backdrop-filter:none!important;backdrop-filter:none!important;}'"
                // Core pulses .lib-body from opacity .5 on key change (content-in);
                // on Installed's dense rows that reads as a whole-list flash.
                + "+'html.magpie-android-web #view-plugins .lib-body.enter{animation:none!important;}'"
                + "+'html.magpie-android-web .top{min-width:0;max-width:100%;}'"
                + "+'html.magpie-android-web .brand{min-width:0;}'"
                + "+'html.magpie-android-web .actions{min-width:0;max-width:100%;flex-wrap:wrap;}'"
                // The update pill becomes a floating chip: fixed, top-centre, out of the
                // header flex flow, so a long download label can never wrap the header
                // into a second row. Frosted glass (blur + translucency); colours follow
                // the page theme so text stays legible in light and dark.
                + "+'html.magpie-android-web .update-wrap{position:fixed!important;left:50%!important;top:calc(env(safe-area-inset-top) + 6px)!important;transform:translateX(-50%)!important;z-index:60;display:inline-flex!important;min-width:0;max-width:min(86vw,560px);margin:0!important;pointer-events:none;}'"
                // Never override visibility: upstream hides #update until magpie
                // actually has an update. Forcing display here showed it always.
                + "+'html.magpie-android-web .update[hidden]{display:none!important;}'"
                + "+'html.magpie-android-web .update{align-items:center;gap:6px;min-width:0;max-width:100%;height:auto!important;overflow:hidden;min-height:30px;pointer-events:auto;"
                + "padding:6px 14px!important;border:0!important;border-radius:999px!important;"
                + "background:rgba(255,255,255,.72)!important;color:#16171a!important;"
                + "-webkit-backdrop-filter:blur(16px) saturate(1.4);backdrop-filter:blur(16px) saturate(1.4);"
                + "box-shadow:0 6px 22px rgba(15,23,42,.16),inset 0 0 0 .5px rgba(0,0,0,.06);font-weight:600;"
                + "transition:background .15s,color .15s;}'"
                + "+'html.magpie-android-web .update svg{color:currentColor!important;}'"
                + "+'html.magpie-android-web .update span{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;}'"
                + "+'html.magpie-android-web .update-hide{top:-6px!important;right:-6px!important;}'"
                // Dark theme: a translucent dark glass so it blends instead of a white blob;
                // text flips to near-white for correct contrast.
                + "+'html.magpie-android-web.magpie-android-dark .update{background:rgba(28,28,32,.62)!important;color:#f2f3f5!important;box-shadow:0 6px 22px rgba(0,0,0,.45),inset 0 0 0 .5px rgba(255,255,255,.14);}';"
                + "(document.head||root).appendChild(style);}"
                // 左上角喜鹊只当 logo，不再挂透明按钮唤起原生菜单抽屉；清掉可能残留的遮罩。
                + "var old=document.getElementById('magpie-native-menu-btn');if(old)old.remove();"
                // 「导入」融进 .segs 胶囊底色：本身就是 .opt，无独立外框底色；
                // 按下/点击瞬时亮底（用 magpie-pm-press，绝不用 .on，避免核心滑块拇指跳过来）。
                + "var isId='magpie-pm-import-style',isSt=document.getElementById(isId);"
                + "if(!isSt){isSt=document.createElement('style');isSt.id=isId;(document.head||root).appendChild(isSt);}"
                // 排版（height/padding/font/line-height/text-box）全部交给核心 .opt 原生规则：
                // 覆盖 line-height 会破坏它的 text-box 字墨对中（表现为字偏低）。
                // 左右内边距收到 8px（默认 .lib-tabs .opt 是 12px）：不缩这一下整组胶囊
                // 会比行宽多出约 2px，flex 换行把「国内镜像」挤到第二行。
                + "isSt.textContent='#magpie-pm-import-btn{padding-left:8px!important;padding-right:8px!important;"
                + "border:0!important;box-shadow:none!important;"
                + "background:transparent!important;color:var(--muted)!important;cursor:pointer;"
                + "touch-action:manipulation;-webkit-tap-highlight-color:transparent;transition:none!important;}"
                + "#magpie-pm-import-btn:active,#magpie-pm-import-btn.magpie-pm-press{"
                + "background:rgba(120,120,135,.24)!important;color:var(--fg-2)!important;transition:none!important;}';"
                // Idempotent even when onPageFinished fires twice or the SPA replaces
                // its DOM. No resize/scroll polling, no global touch handler.
                + "if(window.__magpieAndroidMenuSync){window.__magpieAndroidMenuSync();return;}"
                // Report the page's real background so the shell can paint the status/
                // nav strips the same colour (dynamic, theme changes included).
                + "var lastBg='';function syncTheme(){try{"
                + "var bg=getComputedStyle(document.body).backgroundColor||getComputedStyle(root).getPropertyValue('--bg');"
                // Drive the floating pill's theme (white glass vs dark glass) from the
                // page's real background luminance, so it matches whatever theme is on.
                + "var m=/rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)/.exec(bg||'');"
                + "var dark=m?(0.299*(+m[1])+0.587*(+m[2])+0.114*(+m[3]))/255<0.5:false;"
                + "root.classList.toggle('magpie-android-dark',dark);"
                + "if(bg&&bg!==lastBg&&window.MagpieAndroid&&MagpieAndroid.setWebThemeColor){"
                + "lastBg=bg;MagpieAndroid.setWebThemeColor(bg);}}catch(_){}}"
                // Tell the shell whether the page already reserves the system safe area
                // via env(safe-area-inset-*). New magpie pages (viewport-fit=cover) do;
                // older ones do not and need the shell to pad. This keeps the top/bottom
                // spacing single (never doubled) and horizontal centering untouched.
                // Keep one persistent probe under <html> (outside body's childList
                // observer): appending/removing it on every apply() self-triggered
                // this script's MutationObserver and forced layout every frame.
                + "var lastHandles=null,areaProbe=null;function syncSafeArea(){try{"
                + "if(!window.MagpieAndroid||!MagpieAndroid.setWebHandlesSafeArea)return;"
                + "if(!areaProbe){areaProbe=document.createElement('div');"
                + "areaProbe.setAttribute('aria-hidden','true');"
                + "areaProbe.style.cssText='position:fixed;left:0;top:0;width:0;height:0;visibility:hidden;pointer-events:none;"
                + "padding-top:env(safe-area-inset-top);padding-bottom:env(safe-area-inset-bottom);';"
                + "root.appendChild(areaProbe);}var cs=getComputedStyle(areaProbe);"
                + "var handles=parseFloat(cs.paddingTop)>0||parseFloat(cs.paddingBottom)>0;"
                + "if(handles!==lastHandles){lastHandles=handles;MagpieAndroid.setWebHandlesSafeArea(handles);}}catch(_){}}"
                // 插件页「导入」：直接挂进 .lib-tabs（div.segs）末尾，跟前三枚选项共享同一块胶囊底色。
                // 幂等：已在末尾就不动 DOM；核心切标签重画时 slides() 会把 :scope > .thumb
                // prepend 回第一个位置，不影响排在最后的 impBtn，也不影响它查 :scope > .on。
                + "var impBtn=null;function syncImportBtn(){try{"
                + "var head=document.querySelector('#view-plugins .lib-head.pm-head');"
                + "if(!head)return;"
                + "var tabs=head.querySelector('.lib-tabs');"
                + "if(!tabs||!tabs.querySelector('.opt[data-seg=\"installed\"],.opt[data-sub=\"installed\"]'))return;"
                + "if(!impBtn){impBtn=document.getElementById('magpie-pm-import-btn');}"
                + "if(!impBtn){impBtn=document.createElement('button');impBtn.id='magpie-pm-import-btn';"
                + "impBtn.className='opt magpie-pm-import';impBtn.type='button';impBtn.textContent='导入';"
                + "impBtn.setAttribute('aria-label','导入本地插件');"
                + "impBtn.setAttribute('title','导入本地插件');"
                + "var pt=function(){impBtn.classList.add('magpie-pm-press');};"
                + "var pu=function(){impBtn.classList.remove('magpie-pm-press');};"
                + "impBtn.addEventListener('pointerdown',pt);"
                + "impBtn.addEventListener('touchstart',pt,{passive:true});"
                + "impBtn.addEventListener('pointerup',pu);"
                + "impBtn.addEventListener('pointercancel',pu);"
                + "impBtn.addEventListener('pointerleave',pu);"
                + "impBtn.addEventListener('touchend',pu);"
                + "impBtn.addEventListener('touchcancel',pu);"
                + "impBtn.addEventListener('click',function(e){e.preventDefault();e.stopPropagation();"
                + "impBtn.classList.add('magpie-pm-press');"
                + "setTimeout(function(){impBtn.classList.remove('magpie-pm-press');},160);"
                + "try{MagpieAndroid.importPlugins();}catch(_){}});}"
                + "if(impBtn.parentNode!==tabs||tabs.lastElementChild!==impBtn){tabs.appendChild(impBtn);}"
                + "}catch(_){}}"
                + "function apply(){syncImportBtn();syncTheme();syncSafeArea();}"
                + "window.__magpieAndroidMenuSync=apply;apply();"
                + "var pending=false;function schedule(){if(pending)return;pending=true;"
                + "requestAnimationFrame(function(){pending=false;apply();});}"
                + "new MutationObserver(schedule).observe(document.body,{childList:true,subtree:true,"
                + "attributes:true,attributeFilter:['class','style','hidden']});"
                + "new MutationObserver(schedule).observe(root,{attributes:true,"
                + "attributeFilter:['data-theme','data-colorblind','style','class']});"
            + "window.addEventListener('resize',schedule);"
                + "try{var dmq=matchMedia('(prefers-color-scheme: dark)');"
                + "if(dmq.addEventListener)dmq.addEventListener('change',schedule);else if(dmq.addListener)dmq.addListener(schedule);}catch(_){}"
                + "})();";
    }

    /**
     * 固定插件「已安装」列表上方那句「警告标签来自本地规则检查…」提示行，消掉列表上下跳闪。
     *
     * <p>核心机制（见 skillcheck.js rowTag）：提示是每行插件异步扫描回来后在
     * {@code .then} 里用 {@code ls.before(hint(...))} 直接插到 {@code .list} 前面的；
     * 而 plugins.js 每次重画已安装列表又 {@code body.replaceChildren()} 把提示连同列表
     * 一起抹掉，随后异步回调再把提示插回来（甚至插进已脱离 DOM 的旧列表里）。
     * 提示行 ~42px 高，一消失一出现，下面整列插件跟着上下跳，就是用户看到的闪。
     *
     * <p>这里收养核心已经生成的那一条提示 DOM（文字、链接、样式全是核心原装的），
     * 记在手里常驻复用：列表重画后在浏览器绘制前的 MutationObserver 微任务里，把它放回
     * 当前 {@code .list} 正上方并清掉核心重复插入的多余提示。提示行从此不再消失再出现，
     * 列表高度恒定。仅在插件已安装列表存在且确实有提示/警告标签时才启用。
     */
        /**
     * 已安装列表重绘防闪烁：包住核心 lazy 加载的 {@code pmDrawInstalled} 与
     * {@code skillCheck.packages.rowTag}。
     *
     * <p>核心每次重绘已安装列表都会新建列表与全部行节点并整列替换：
     * 1) logo 没走核心 {@code keepIcons}，重建会闪空；2) 警告提示行被删后由微任务再插，
     * 列表上下跳；3) 黄底扫描警告标签（.lib-scantag，如「读取凭据」）在重绘后的新行里
     * 最初不存在，随后经动态 import 的 .then 微任务甚至模块加载后才 append 进去，
     * 折行的标签会把行撑高 ~24px，导致整列闪动。
     *
     * <p>对策：
     * - 重绘前调 {@code window.keepIcons(body)} 复用图标 DOM；
     * - 重绘后同一同步任务（浏览器绘制前）把原提示行放回列表正上方，并按
     *   「行序 + 首段名字一致」把旧黄标节点暂摆回新行（带 data-pm-staged）；
     * - 核心随后调用真正的 rowTag 时，先撤掉带标记的暂存黄标再跑原装 rowTag，
     *   由核心放入真正的黄标并维护其 b 状态——不产生重复、不残留陈旧标签、不丢点击。
     * - 用属性 setter 钩住两个懒加载模块首次赋值，无轮询、无常驻 MutationObserver。
     */
    static String scanHintStableScript() {
        return "(function(){"
                + "if(window.__magpiePmDrawHook)return;window.__magpiePmDrawHook=1;"
                + "function wrapRowTagFn(orig){if(typeof orig!=='function'||orig.__magpieRtWrapped)return orig;"
                + "var f=function(){var nm=arguments[2];try{if(nm){"
                + "var st=nm.querySelectorAll('[data-pm-staged]');"
                + "for(var i=0;i<st.length;i++){if(st[i].parentNode)st[i].parentNode.removeChild(st[i]);}"
                + "}}catch(_){}return orig.apply(this,arguments);};"
                + "f.__magpieRtWrapped=1;return f;}"
                + "function wrapSkillCheck(sc){try{if(sc&&sc.packages){"
                + "sc.packages.rowTag=wrapRowTagFn(sc.packages.rowTag);}}catch(_){}return sc;}"
                + "var curSc=wrapSkillCheck(window.skillCheck);"
                + "try{Object.defineProperty(window,'skillCheck',{configurable:true,enumerable:true,"
                + "get:function(){return curSc;},set:function(v){curSc=wrapSkillCheck(v);}});}catch(_){}"
                + "function nameBox(row){return row.querySelector('.who .name')||row.querySelector('.name');}"
                + "function wrap(fn){if(typeof fn!=='function'||fn.__magpiePmWrapped)return fn;"
                + "var w=function(ctx){try{if(window.keepIcons&&ctx&&ctx.body)window.keepIcons(ctx.body);}catch(_){}"
                + "var body=ctx&&ctx.body;if(!body)return fn.apply(this,arguments);"
                + "var hint=body.querySelector('.lib-scanlisthint');"
                + "var list0=body.querySelector('.list.pm-list');"
                + "var oldRows=list0?list0.querySelectorAll('.pm-row'):[];var snap=[];"
                + "for(var i=0;i<oldRows.length;i++){var nm0=nameBox(oldRows[i]);"
                + "var tg=nm0?nm0.querySelector('.lib-scantag'):null;"
                + "var lb=nm0&&nm0.firstElementChild?nm0.firstElementChild.textContent:'';"
                + "snap.push(tg?{n:tg,l:lb}:null);}"
                + "var r=fn.apply(this,arguments);"
                + "try{var list=body.querySelector('.list.pm-list');"
                + "if(list&&hint){var all=body.querySelectorAll('.lib-scanlisthint');"
                + "for(var i=0;i<all.length;i++){if(all[i]!==hint&&all[i].parentNode)all[i].parentNode.removeChild(all[i]);}"
                + "hint.hidden=false;"
                + "if(hint.parentNode!==body||hint.nextElementSibling!==list)body.insertBefore(hint,list);}"
                + "if(list){var rows=list.querySelectorAll('.pm-row');"
                + "for(var j=0;j<rows.length&&j<snap.length;j++){var sp=snap[j];if(!sp)continue;"
                + "var nm1=nameBox(rows[j]);"
                + "if(!nm1||nm1.querySelector('.lib-scantag'))continue;"
                + "var lb1=nm1.firstElementChild?nm1.firstElementChild.textContent:'';"
                + "if(lb1!==sp.l)continue;"
                + "sp.n.setAttribute('data-pm-staged','1');nm1.appendChild(sp.n);}}"
                + "}catch(_){}return r;};"
                + "w.__magpiePmWrapped=1;return w;}"
                + "var cur=wrap(window.pmDrawInstalled);"
                + "try{Object.defineProperty(window,'pmDrawInstalled',{configurable:true,enumerable:true,"
                + "get:function(){return cur;},set:function(v){cur=wrap(v);}});}catch(_){}"
                + "})();";
    }
}
