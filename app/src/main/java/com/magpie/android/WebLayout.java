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
                + "+'html.magpie-android-web.magpie-android-dark .update{background:rgba(28,28,32,.62)!important;color:#f2f3f5!important;box-shadow:0 6px 22px rgba(0,0,0,.45),inset 0 0 0 .5px rgba(255,255,255,.14);}'"
                + "+'#magpie-native-menu-btn{position:absolute;inset:0;display:block;width:100%;height:100%;min-width:0;margin:0;padding:0;border:0;border-radius:4px;background:transparent!important;box-shadow:none!important;color:inherit;font-size:0;transform:none!important;cursor:pointer;-webkit-tap-highlight-color:transparent;}'"
                + "+'#magpie-native-menu-btn:focus-visible{outline:2px solid currentColor;outline-offset:2px;}'"
                + "+'#magpie-native-menu-btn.magpie-menu-fallback{position:fixed;inset:auto;top:0;left:0;width:44px;height:44px;font-size:22px;z-index:16;}';"
                + "(document.head||root).appendChild(style);}"
                // Idempotent even when onPageFinished fires twice or the SPA replaces
                // / moves its brand. No resize/scroll polling, no global touch handler.
                + "if(window.__magpieAndroidMenuSync){window.__magpieAndroidMenuSync();return;}"
                + "var old=document.getElementById('magpie-native-menu-btn');if(old)old.remove();"
                + "var b=document.createElement('button');b.id='magpie-native-menu-btn';b.type='button';"
                + "b.setAttribute('aria-label','原生菜单');b.setAttribute('title','原生菜单');"
                + "b.setAttribute('aria-haspopup','dialog');"
                + "b.addEventListener('click',function(e){e.preventDefault();e.stopPropagation();"
                + "try{MagpieAndroid.openNativeMenu();}catch(_){}});"
                + "function sync(){var brand=document.querySelector('.brand');"
                + "if(brand&&(!brand.offsetWidth||!brand.offsetHeight))brand=null;"
                + "var parent=brand||document.body;"
                + "if(b.parentNode!==parent)parent.appendChild(b);"
                + "if(!brand){if(!b.classList.contains('magpie-menu-fallback')){b.classList.add('magpie-menu-fallback');b.textContent='⋮';}}"
                + "else if(b.classList.contains('magpie-menu-fallback')){b.classList.remove('magpie-menu-fallback');b.textContent='';}}"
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
                + "var lastHandles=null;function syncSafeArea(){try{"
                + "if(!window.MagpieAndroid||!MagpieAndroid.setWebHandlesSafeArea)return;"
                + "var probe=document.createElement('div');"
                + "probe.style.cssText='position:fixed;left:0;top:0;width:0;height:0;visibility:hidden;"
                + "padding-top:env(safe-area-inset-top);padding-bottom:env(safe-area-inset-bottom);';"
                + "(document.body||root).appendChild(probe);var cs=getComputedStyle(probe);"
                + "var handles=parseFloat(cs.paddingTop)>0||parseFloat(cs.paddingBottom)>0;probe.remove();"
                + "if(handles!==lastHandles){lastHandles=handles;MagpieAndroid.setWebHandlesSafeArea(handles);}}catch(_){}}"
                + "function apply(){sync();syncTheme();syncSafeArea();}"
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
}
