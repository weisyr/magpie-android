#!/usr/bin/env node
// npm install --prefix /tmp/magpie-web-tests playwright
// NODE_PATH=/tmp/magpie-web-tests/node_modules node scripts/test-web-layout.cjs
// Optional: MAGPIE_WEB_CSS=/path/to/upstream/app.css tests the actual upstream CSS.
// Browser fixture only: Android system bars / IME still require device validation.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { chromium } = require('playwright');

const root = path.resolve(__dirname, '..');
const temp = fs.mkdtempSync(path.join(os.tmpdir(), 'magpie-web-layout-'));
const helper = path.join(temp, 'PrintWebLayout.java');
fs.writeFileSync(helper, 'package com.magpie.android; public class PrintWebLayout { public static void main(String[] args) { System.out.print(WebLayout.script()); } }');
execFileSync('javac', ['-encoding', 'UTF-8', '-d', temp,
  path.join(root, 'app/src/main/java/com/magpie/android/WebLayout.java'), helper]);
const script = execFileSync('java', ['-cp', temp, 'com.magpie.android.PrintWebLayout'], { encoding: 'utf8' });
new Function(script); // Check the actual Java-generated script, not a duplicate.
const activity = fs.readFileSync(path.join(root, 'app/src/main/java/com/magpie/android/MainActivity.java'), 'utf8');
// Edge-to-edge, but safe area is owned by the page's env() when supported,
// falling back to native bar-height padding otherwise (no double spacing).
assert(activity.includes('SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN'));
assert(activity.includes('SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION'));
assert(!activity.includes('setOnApplyWindowInsetsListener'));
assert(activity.includes('webCard.setPadding(0, 0, 0, 0)'));
assert(activity.includes('setWebHandlesSafeArea'));
assert(activity.includes('barHeight("status_bar_height")'));
assert(activity.includes('web.setVerticalScrollBarEnabled(false)'));
assert(activity.includes('web.setHorizontalScrollBarEnabled(false)'));
assert(activity.includes('!lastInternal || !isInternal(web.getUrl())'));
assert(activity.includes('setWebThemeColor'));
assert(activity.includes('applyWebThemeIcons'));

// Minimal version-independent layout contract, matching magpie's .top / .brand /
// .actions / .view / fixed mobile #nav. Real upstream CSS can replace this fixture.
const css = process.env.MAGPIE_WEB_CSS ? fs.readFileSync(process.env.MAGPIE_WEB_CSS, 'utf8') : `
*{box-sizing:border-box;margin:0;padding:0}html,body{height:100%}
:root{--bg:#f4f4f6}:root[data-theme="dark"]{--bg:#1a1a1e}
body{display:flex;flex-direction:column;overflow:hidden;font:13px/1.4 sans-serif;background:var(--bg)}
.top{display:flex;align-items:center;gap:8px;padding:6px 12px 4px;height:auto;min-height:48px;flex:none;position:relative}
.brand{display:flex;align-items:center;gap:6px;font-weight:600;min-height:40px}
.actions{display:flex;align-items:center;gap:4px;margin-left:auto;min-height:40px}
.icon{width:30px;height:30px;flex:none}.update-wrap{display:inline-flex;position:relative}
.update{white-space:nowrap;max-width:20em;height:22px;padding:0 9px;overflow:hidden}
.view{flex:1;min-height:0;min-width:0;overflow-y:scroll;display:flex;flex-direction:column;padding:12px}
.view>*{flex-shrink:0}body{padding-bottom:50.5px}
#nav{position:fixed;left:0;right:0;bottom:0;height:50.5px;display:flex;background:#ddd;z-index:15}
#nav button{flex:1;min-width:0}[hidden]{display:none!important}
`;
const zoomScript = process.env.MAGPIE_WEB_ZOOM ? fs.readFileSync(process.env.MAGPIE_WEB_ZOOM, 'utf8') : null;
const fixture = `<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><style>${css}</style>
<style>.view{min-width:0}.test-content{height:1600px}.test-table{overflow:auto;width:100%;min-width:0;max-width:100%;height:80px;flex-shrink:0}.test-table>div{width:1600px;height:160px}.test-modal{position:fixed;inset:0;z-index:100;background:#ccc}#test-banner{flex:none;overflow-wrap:anywhere}button{font:inherit}</style>
</head><body class="web"><header class="top"><div class="brand"><span class="logo">◈</span><span>magpie</span></div>
<nav id="nav" class="seg"><button>插件</button><button>供应商</button><button>资源库</button><button>路由</button><button>用量</button></nav>
<div class="actions"><span class="update-wrap"><button class="update" id="update" hidden><svg width="12" height="12"></svg><span>更新</span></button><button class="update-hide" id="updateHide">×</button></span><button class="icon" id="refresh">↻</button><button class="icon" id="find">⌕</button><button class="icon" id="prefs">⚙</button></div></header>
<main class="view" id="view-usage"><input id="search" placeholder="搜索模型"><div class="test-table"><div>Long table/code</div></div><div class="test-content">Usage content</div></main>
<script>window.calls={menu:0,refresh:0,nav:0,update:0,hide:0,theme:[],handles:[]};window.MagpieAndroid={openNativeMenu(){calls.menu++},setWebThemeColor(c){calls.theme.push(c)},setWebHandlesSafeArea(h){calls.handles.push(h)}};document.querySelector('#refresh').onclick=()=>calls.refresh++;document.querySelector('#nav').onclick=()=>calls.nav++;document.querySelector('#update').onclick=()=>calls.update++;document.querySelector('#updateHide').onclick=()=>calls.hide++;</script></body></html>`;

(async () => {
  const browser = await chromium.launch({ headless: true, args: ['--no-sandbox', '--disable-dev-shm-usage'] });
  let cases = 0;
  try {
    // Reduced height models a resized keyboard viewport, not Android IME behavior.
    for (const [width, height] of [[320,640], [360,740], [393,852], [760,360], [360,300]]) {
      for (const colorScheme of ['light', 'dark']) {
        const page = await browser.newPage({ viewport:{width,height}, hasTouch:true, colorScheme });
        const errors = [];
        page.on('pageerror', e => errors.push(e.message));
        await page.setContent(fixture);
        await page.evaluate(() => {window.testRawRect=Element.prototype.getBoundingClientRect;window.bootPrefs={web:true};});
        if (zoomScript) await page.evaluate(zoomScript);
        await page.evaluate(script);
        await page.evaluate(script);
        assert.equal(await page.locator('#magpie-native-menu-btn').count(), 1);
        assert.equal(await page.locator('#magpie-android-layout').count(), 1);
        assert.equal(await page.locator('#magpie-native-menu-btn').getAttribute('aria-label'), '原生菜单');
        assert.equal(await page.evaluate(() => document.documentElement.classList.contains('magpie-android-web')), true);
        await page.locator('#magpie-native-menu-btn').click();
        await page.locator('#magpie-native-menu-btn').focus();
        await page.keyboard.press('Enter');
        assert.equal(await page.evaluate(() => calls.menu), 2);
        await page.locator('#refresh').click();
        await page.locator('#nav button').last().click();
        assert.equal(await page.evaluate(() => calls.refresh), 1);
        assert.equal(await page.evaluate(() => calls.nav), 1);
        await page.locator('#search').fill('test query');
        assert.equal(await page.locator('#search').inputValue(), 'test query');

        for (const state of ['none','download','banner']) {
          await page.evaluate(state => {
            const u=document.querySelector('#update');u.hidden=state==='none';
            u.querySelector('span').textContent='正在下载更新 99% · 123.45 MB/s · ' + 'very-long-version-identifier'.repeat(3);
            if(state==='banner'){
              const b=document.createElement('div');b.id='test-banner';
              b.textContent='正在下载更新，请勿关闭页面。'.repeat(4);document.body.prepend(b);
            }
          }, state);
          const m = await page.evaluate(() => {
            const rect = s => {const r=document.querySelector(s).getBoundingClientRect();return {x:r.x,y:r.y,w:r.width,h:r.height,b:r.bottom,r:r.right};};
            const view=document.querySelector('.view'), table=document.querySelector('.test-table');
            view.scrollTop=200;table.scrollLeft=150;table.scrollTop=40;
            return {w:innerWidth,h:innerHeight,body:rect('body'),top:rect('.top'),nav:rect('#nav'),view:rect('.view'),menu:rect('#magpie-native-menu-btn'),brand:rect('.brand'),
              scroll:view.scrollTop,xscroll:table.scrollLeft,yscroll:table.scrollTop,
              bar:getComputedStyle(view,'::-webkit-scrollbar').display,
              background:getComputedStyle(document.querySelector('#magpie-native-menu-btn')).backgroundColor,
              viewPadL:parseFloat(getComputedStyle(view).paddingLeft),viewPadR:parseFloat(getComputedStyle(view).paddingRight),
              updDisplay:getComputedStyle(document.querySelector('#update')).display,
              updCenter:(()=>{const r=document.querySelector('.update-wrap').getBoundingClientRect();return Math.round(r.x+r.width/2);})(),
              docW:document.documentElement.scrollWidth,docH:document.documentElement.scrollHeight};
          });
          const label = `${width}x${height}/${colorScheme}/${state}: ${JSON.stringify(m)}`;
          assert(m.docW<=m.w+1 && m.docH<=m.h+1, label);
          assert(m.top.r<=m.w+1 && m.top.y>=0, label);
          assert(Math.abs(m.nav.b-m.h)<=1, label);
          assert(m.view.b<=m.nav.y+1 && m.view.h>0, label);
          // Content must stay centred: the .view padding is symmetric left/right.
          assert(Math.abs(m.viewPadL-m.viewPadR)<=0.5, 'view padding not symmetric: '+label);
          // The update pill must respect upstream's hidden flag (only shows when a
          // real update exists) and, when shown, be horizontally centred.
          if (state==='none') assert.equal(m.updDisplay,'none','update pill must hide when no update: '+label);
          else { assert.notEqual(m.updDisplay,'none',label); assert(Math.abs(m.updCenter-m.w/2)<=2,'update pill not centred: '+label); }
          assert(Math.abs(m.menu.x-m.brand.x)<=1 && Math.abs(m.menu.y-m.brand.y)<=1, label);
          assert.equal(m.background,'rgba(0, 0, 0, 0)',label);
          assert(m.scroll>0 && m.xscroll>0 && m.yscroll>0, label);
          assert.equal(m.bar,'none',label);
          cases++;
        }
        await page.locator('#update').click();
        await page.locator('#updateHide').focus();
        await page.keyboard.press('Enter');
        assert.equal(await page.evaluate(() => calls.update), 1);
        assert.equal(await page.evaluate(() => calls.hide), 1);
        // In-place viewport changes (rotation / resized keyboard / split screen).
        for (const viewport of [{width:640,height:360},{width:320,height:300},{width,height}]) {
          await page.setViewportSize(viewport);
          const fits = await page.evaluate(() => {
            const n=document.querySelector('#nav').getBoundingClientRect();
            return document.documentElement.scrollWidth<=innerWidth+1 &&
              document.documentElement.scrollHeight<=innerHeight+1 && Math.abs(n.bottom-innerHeight)<=1;
          });
          assert(fits, `resize ${JSON.stringify(viewport)}`);
        }
        // CSS text zoom used by magpie's web settings must not enlarge the shell.
        // (Only realistic phone heights; an extreme 200% on a keyboard-tall window
        //  is not a supported combination and is validated on device.)
        for (const zoom of (height >= 640 ? [1.25,1.5,2] : [])) {
          await page.evaluate(z => {
            document.querySelector('#test-banner')?.remove();
            if(window.webZoom)window.webZoom(z*100);else document.documentElement.style.zoom=z;
          }, zoom);
          const m = await page.evaluate(() => {
            const raw = s => {const r=testRawRect.call(document.querySelector(s));return {bottom:r.bottom,right:r.right,top:r.top,height:r.height};};
            return {nav:raw('#nav'),body:raw('body'),view:raw('.view'),top:raw('.top'),actions:raw('.actions'),update:raw('.update'),brand:raw('.brand'),style:getComputedStyle(document.querySelector('.actions')).cssText};
          });
          assert(Math.abs(m.nav.bottom-height)<=1 && m.body.bottom<=height+1 && m.body.right<=width+1,
            `text zoom ${zoom} at ${width}x${height}: ${JSON.stringify(m)}`);
          assert(m.view.height>0 && m.view.bottom<=m.nav.top+1, JSON.stringify(m));
        }
        await page.evaluate(() => {if(window.webZoom)window.webZoom(100);else document.documentElement.style.zoom='';});
        // Existing brand hidden by responsive fitTop or an ancestor must not strand the menu.
        await page.evaluate(() => {document.querySelector('.brand').style.display='none';});
        await page.waitForFunction(() => document.querySelector('#magpie-native-menu-btn.magpie-menu-fallback'));
        await page.evaluate(() => {document.querySelector('.brand').style.display='';});
        await page.waitForFunction(() => document.querySelector('.brand>#magpie-native-menu-btn'));

        // SPA reparent/replacement and a future page without the known brand.
        await page.evaluate(() => document.querySelector('.brand').remove());
        await page.waitForFunction(() => document.querySelector('#magpie-native-menu-btn.magpie-menu-fallback'));
        await page.evaluate(() => {
          const brand=document.createElement('div');brand.className='brand';brand.textContent='magpie';
          document.querySelector('.top').prepend(brand);
        });
        await page.waitForFunction(() => document.querySelector('.brand>#magpie-native-menu-btn'));
        assert.equal(await page.locator('#magpie-native-menu-btn').textContent(), '');
        // A webpage dialog must remain above the transparent menu target.
        await page.evaluate(() => {const d=document.createElement('div');d.className='test-modal';document.body.appendChild(d);});
        assert(await page.evaluate(() => {
          const r=document.querySelector('.brand').getBoundingClientRect();
          return document.elementFromPoint(r.x+r.width/2,r.y+r.height/2).classList.contains('test-modal');
        }));
        assert.deepEqual(errors, []);
        await page.close();
      }
    }
    // Theme sync on a clean page: switching data-theme must report the new --bg.
    {
      const page = await browser.newPage({ viewport:{width:360,height:740}, hasTouch:true });
      const errors=[]; page.on('pageerror',e=>errors.push(e.message));
      await page.setContent(fixture);
      await page.evaluate(() => {window.bootPrefs={web:true};});
      if (zoomScript) await page.evaluate(zoomScript);
      await page.evaluate(script);
      await page.evaluate(() => {window.calls.theme=[];document.documentElement.setAttribute('data-theme','dark');});
      await page.waitForFunction(() => window.calls.theme.length>0, null, {timeout:5000});
      const themed = await page.evaluate(() => window.calls.theme[window.calls.theme.length-1]);
      assert(themed && themed.length>0 && themed!=='rgba(0, 0, 0, 0)', 'theme colour should be reported: '+themed);
      await page.evaluate(() => {window.calls.theme=[];document.documentElement.setAttribute('data-theme','light');});
      await page.waitForFunction(() => window.calls.theme.length>0, null, {timeout:5000});
      assert.deepEqual(errors, []);
      await page.close();
    }
    // Saved initial zoom + wide landscape: webzoom.js runs before our injection
    // and patches matchMedia; the phone class must follow the same query as upstream.
    if (zoomScript) {
      for (const saved of [150, 200]) {
        const page = await browser.newPage({ viewport:{width:900,height:600}, hasTouch:true });
        await page.addInitScript(z => {localStorage.setItem('magpie.textSize', String(z));}, saved);
        await page.setContent(fixture);
        await page.evaluate(() => {window.testRawRect=Element.prototype.getBoundingClientRect;window.bootPrefs={web:true};});
        await page.evaluate(zoomScript);
        const upstreamPhone = await page.evaluate(() => window.matchMedia('(max-width: 760px), (pointer: coarse) and (max-width: 1024px) and (max-height: 500px)').matches);
        await page.evaluate(script);
        const ourPhone = await page.evaluate(() => document.documentElement.classList.contains('magpie-android-phone'));
        assert.equal(ourPhone, upstreamPhone, `saved ${saved}% zoom: phone class ${ourPhone} vs upstream ${upstreamPhone}`);
        await page.close();
      }
    }
    console.log(`PASS: ${cases} viewport/theme/update layout cases; menu, keyboard activation, idempotence, SPA replacement, fallback, navigation, inputs, nested scrolling, modal stacking, Java script compilation and native source guards${zoomScript ? ', saved-initial-zoom phone-class sync' : ''}.`);
  } finally { await browser.close(); }
})().catch(e => {console.error(e);process.exitCode=1;});
