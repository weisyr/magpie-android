# Embedded web layout regression checks

This is a wrapper-only fix. It does not change the gateway/kernel, account data,
menu actions, download/update implementation, target SDK, or release version.
The transparent **原生菜单** button overlays the existing logo/wordmark without
adding a row. It keeps a button label, keyboard activation and focus outline.
The existing internal-origin checks remain in MainActivity.

## Automated browser checks

Prerequisites: JDK 17, Node.js and Playwright Chromium. Install test dependencies
outside this repository (no runtime Android dependency is added):

```sh
npm install --prefix /tmp/magpie-web-tests playwright@1.58.2
/tmp/magpie-web-tests/node_modules/.bin/playwright install chromium
NODE_PATH=/tmp/magpie-web-tests/node_modules node scripts/test-web-layout.cjs
```

The test compiles the actual `WebLayout.java` and executes its returned JavaScript.
It checks 320/360/393/760px viewports, light/dark modes, long update labels,
multiline banners, a reduced-height viewport, resize and 125–200% CSS text zoom.
It also checks menu and keyboard activation, reinjection, SPA brand replacement,
missing-brand fallback, navigation/input handlers, nested vertical/horizontal
scrolling, hidden scrollbars, modal stacking and the update open/dismiss buttons.

To run the same fixture with the real upstream stylesheet (and, optionally,
webzoom.js) instead of the minimal layout-contract CSS:

```sh
MAGPIE_WEB_CSS=/path/to/magpie/internal/gui/assets/app.css \
MAGPIE_WEB_ZOOM=/path/to/magpie/internal/gui/assets/webzoom.js \
NODE_PATH=/tmp/magpie-web-tests/node_modules node scripts/test-web-layout.cjs
```

With `MAGPIE_WEB_ZOOM` set, the suite also loads the real `webzoom.js`, calls
`webZoom()` at 125/150/200%, and verifies that the injected `magpie-android-phone`
class — computed from the same zoom-aware `matchMedia(PHONE_NAV)` query upstream
uses — stays in sync even when the zoom was persisted before page load (saved
initial 150%/200% on a wide landscape viewport). On a phone-class short/zoomed
viewport the header is capped and independently scrollable so the update tools
never push the content or fixed bottom tabs out of the window.

Reference checked during this fix: `yetone/magpie` commit
`ab33f789c11c2909a75ab0b49032b03a34eeaae4`,
`internal/gui/assets/app.css`. This tests upstream **CSS** on a fixture, not the
entire upstream application or every historical kernel version.

## Required Android/device checks

Browser tests do **not** prove Android system-bar/keyboard behavior. Before a
release, verify on supported Android versions and the affected device:

- Portrait and both landscape orientations, cutouts, split screen; gesture and
  three-button navigation. Web header begins below the actual status bar; bottom
  tabs end immediately above the actual system navigation area, with no extra
  resource-height padding. Keep system navigation usable.
- Open/type/close the keyboard, including while an update is downloading. Header,
  content and tabs stay in the resized viewport; a focused input remains usable.
- Tap the logo/wordmark to open the original native menu. Exercise its existing
  actions and return to the web page; check TalkBack and keyboard focus.
- Show/hide update availability, download progress and error/retry states. Test
  long labels, increased text size and switching every tab; no outer overflow.
- Scroll long pages and nested tables/editors in both directions; selection,
  copy, uploads, internal navigation and external links still work. No scrollbars.
- Open web dialogs: the transparent menu must not intercept their touches.
- Rotate and change themes while open. Exercise the gateway error page, back,
  background WebView release/restore and renderer recovery: all use the same
  fitted viewport and both WebView scrollbar flags remain disabled.

The window deliberately uses framework decor fitting plus the existing
`adjustResize`, **not** edge-to-edge plus guessed system-bar dimensions. Do not
reintroduce layout-fullscreen/hide-navigation flags or duplicate child safe-area
padding. Revisit this model if the target SDK is raised to an edge-to-edge-enforced
version. No kernel update or app-data reset is needed for this layout patch.
