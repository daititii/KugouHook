package dev.kugou.kugouhook.features

import android.os.Handler
import android.os.Looper
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.HostProfile
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 播放页右滑的「听歌回忆」侧栏 H5 里推广块隐藏。
 *
 * 这一页整块是 H5（`activity.kugou.com/sidebar/v-<build>/index.html`），装在专用宿主
 * `PlayerLeftSlideWebFragment` 的 X5/TBS `WebView` 中；React 渲染的 DOM 不在 Android View
 * 树里，必须通过 `evaluateJavascript` 注入声明式 CSS 与观察者脚本隐藏：
 * - 「歌曲权益推荐」标题（`SongMemoryCard_sectionLabel` / `SongMemoryCard_heroTitle` 变体）与三行容器
 *   `[data-module="sound_quality_effect"]`（清完若仅剩空壳则可逆折叠 `[data-module="song_memory"]`）
 * - 今日听歌卡片里的「1.5 倍加速」黄色药丸
 * - 用户名旁的 VIP 徽标（`UserListenCard_vipIconWrap` / `img[alt="VIP"]`）
 * - 「单曲购买 · 购买单曲，永久拥有 / 去购买」所在 `section`
 *
 * 相比对全局 `WebView#loadUrl` 盲等 1200ms，这里直接挂在专用宿主 `PlayerLeftSlideWebFragment` 上：
 * - `onPageFinishedSendApm()`：H5 文档就绪时由 `@JavascriptInterface` 线程触发，切回主线程注入；
 * - `onPageSelectedAfterAnimation(MenuCard, int, int)`：侧栏滑开（`arg2 == 0`）时幂等补注，
 *   兼顾弱网延迟就绪与切歌后重刷。
 */
class SidebarWebPromoFeature : Feature {

    override val id = "sidebar-web-promo"

    private val seen = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "web.sidebarPromo"
        val fragmentClass = ctx.resolver.findClass(KugouTargets.V20889.SIDEBAR_FRAGMENT)
        if (fragmentClass == null) {
            if (ctx.profile == HostProfile.V20649) {
                ctx.log.info(
                    "${KugouTargets.V20889.SIDEBAR_FRAGMENT} not present on ${ctx.hostVersionCode} " +
                        "(new in 20.8.8)"
                )
            } else {
                ctx.hooks.reportLoss(hookId, "${KugouTargets.V20889.SIDEBAR_FRAGMENT} not found")
            }
            return
        }

        val x5WebView = ctx.resolver.findClass(KugouTargets.V20889.X5_WEBVIEW)
        val valueCallback = ctx.resolver.findClass(KugouTargets.V20889.X5_VALUE_CALLBACK)
        val getWebView = runCatching {
            fragmentClass.getMethod(KugouTargets.V20889.SIDEBAR_GET_WEBVIEW)
                .apply { isAccessible = true }
        }.getOrNull()
        val evaluateJs = if (x5WebView != null && valueCallback != null) {
            runCatching {
                x5WebView.getMethod(
                    "evaluateJavascript",
                    String::class.java,
                    valueCallback
                ).apply { isAccessible = true }
            }.getOrNull()
        } else {
            null
        }
        if (getWebView == null || evaluateJs == null) {
            ctx.hooks.reportLoss(hookId, "sidebar WebView#evaluateJavascript unavailable")
            return
        }

        val main = Handler(Looper.getMainLooper())
        val onPageFinished = fragmentClass.declaredMethods.firstOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.returnType == java.lang.Void.TYPE &&
                method.parameterCount == 0 &&
                method.name == KugouTargets.V20889.SIDEBAR_PAGE_FINISHED
        }
        if (onPageFinished == null) {
            ctx.hooks.reportLoss(
                "$hookId.pageFinished",
                "${KugouTargets.V20889.SIDEBAR_PAGE_FINISHED}() not found"
            )
        } else {
            onPageFinished.isAccessible = true
            ctx.hooks.install("$hookId.pageFinished", onPageFinished, requireVoid = true) { chain ->
                val result = chain.proceed()
                val fragment = chain.thisObject
                if (fragment != null) {
                    // processHTML -> onPageFinishedSendApm 跑在 JSBridge 后台线程，X5 必须回主线程调
                    main.post { inject(ctx, fragment, getWebView, evaluateJs) }
                }
                result
            }
        }

        val onPageVisible = fragmentClass.declaredMethods.firstOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.returnType == java.lang.Void.TYPE &&
                method.parameterCount == 3 &&
                method.parameterTypes[1] == Integer.TYPE &&
                method.parameterTypes[2] == Integer.TYPE &&
                method.name == KugouTargets.V20889.SIDEBAR_PAGE_SELECTED
        }
        if (onPageVisible != null) {
            onPageVisible.isAccessible = true
            ctx.hooks.install("$hookId.pageVisible", onPageVisible, requireVoid = true) { chain ->
                val result = chain.proceed()
                val fragment = chain.thisObject
                if (fragment != null && chain.args.getOrNull(2) == 0) {
                    main.post { inject(ctx, fragment, getWebView, evaluateJs) }
                }
                result
            }
        }
    }

    private fun inject(
        ctx: FeatureContext,
        fragment: Any,
        getWebView: Method,
        evaluateJs: Method
    ) {
        runCatching {
            val webView = getWebView.invoke(fragment) ?: return@runCatching
            evaluateJs.invoke(webView, HIDE_SCRIPT, null)
            if (seen.compareAndSet(false, true)) {
                ctx.log.info("sidebar web promo hide injected (PlayerLeftSlideWebFragment)")
            }
        }
    }

    private companion object {
        /**
         * 声明式样式优先 + 合并观察者兜底动态文案：
         * - 先注入 `<style id="__kgSidebarPromoCss">`，属性/类名前缀确定的节点首帧即生效、不闪烁；
         * - 需要按 `textContent` 判断的节点（标题变体、1.5 倍加速药丸、单曲购买 section）在 120ms
         *   合并的 `MutationObserver`（`childList` + `subtree` + `characterData`）里隐藏，不做 60 秒轮询；
         * - 空壳折叠不用 `getBoundingClientRect()`（避免强制回流与慢网下永久误藏），改为仅当卡片内确实
         *   存在被清掉的推广块且剩余子元素无可见文本时折叠，并在数据补齐时自动恢复显示。
         */
        val HIDE_SCRIPT = """
            (function () {
              function ensureCss() {
                if (document.getElementById('__kgSidebarPromoCss')) return;
                var target = document.head || document.documentElement;
                if (!target) return;
                var style = document.createElement('style');
                style.id = '__kgSidebarPromoCss';
                style.textContent = '[data-module="sound_quality_effect"],[class*="UserListenCard_vipIconWrap"],img[alt="VIP"]{display:none !important;}';
                target.appendChild(style);
              }
              if (window.__kgSidebarPromo) { window.__kgSidebarPromo(); return 'refresh'; }
              var pending = false;
              var stopped = false;
              var observer = null;
              function markHidden(el) {
                if (!el) return;
                el.style.display = 'none';
                el.setAttribute('data-kg-hidden', '1');
              }
              function hide() {
                ensureCss();
                var i, all;
                all = document.querySelectorAll(
                  '[class*="SongMemoryCard_heroTitle"],[class*="SongMemoryCard_sectionLabel"]');
                for (i = 0; i < all.length; i++) {
                  if ((all[i].textContent || '').replace(/\s+/g, '') !== '歌曲权益推荐') continue;
                  markHidden(all[i]);
                  var head = all[i].parentElement;
                  if (head && (head.textContent || '').replace(/\s+/g, '') === '歌曲权益推荐') {
                    markHidden(head);
                  }
                }
                all = document.querySelectorAll('img[alt="VIP"]');
                for (i = 0; i < all.length; i++) {
                  var wrap = all[i], wg = 0;
                  while (wrap && wg < 4) {
                    if (wrap.getAttribute && wrap.getAttribute('role') === 'button') {
                      markHidden(wrap);
                      break;
                    }
                    wrap = wrap.parentElement;
                    wg++;
                  }
                }
                all = document.querySelectorAll('span');
                for (i = 0; i < all.length; i++) {
                  if ((all[i].textContent || '').replace(/\s+/g, '') !== '1.5倍加速') continue;
                  var node = all[i], guard = 0;
                  while (node && guard < 5) {
                    if (node.getAttribute && node.getAttribute('role') === 'button') {
                      markHidden(node);
                      break;
                    }
                    node = node.parentElement;
                    guard++;
                  }
                }
                var wraps = document.querySelectorAll('[class*="SingerMemoryCard_wrap"]');
                for (i = 0; i < wraps.length; i++) {
                  var nodes = wraps[i].querySelectorAll('div,span,h1,h2,h3');
                  for (var n2 = 0; n2 < nodes.length; n2++) {
                    if ((nodes[n2].textContent || '').replace(/\s+/g, '') !== '单曲购买') continue;
                    var section = nodes[n2].closest ? nodes[n2].closest('section') : null;
                    markHidden(section || nodes[n2]);
                    break;
                  }
                }
                all = document.querySelectorAll('[data-module="song_memory"]');
                for (i = 0; i < all.length; i++) {
                  var mod = all[i];
                  var memCard = mod.querySelector('[class*="SongMemoryCard_card"]');
                  if (!memCard) continue;
                  var hadPromo = !!memCard.querySelector('[data-module="sound_quality_effect"],[data-kg-hidden="1"]');
                  var hasVisibleContent = false;
                  var kids = memCard.children;
                  for (var k = 0; k < kids.length; k++) {
                    var kid = kids[k];
                    if ((kid.tagName || '').toLowerCase() === 'svg') continue;
                    if (kid.style && kid.style.display === 'none') continue;
                    if (kid.getAttribute && kid.getAttribute('data-module') === 'sound_quality_effect') continue;
                    if ((kid.textContent || '').replace(/\s+/g, '').length > 0) {
                      hasVisibleContent = true;
                      break;
                    }
                  }
                  if (hadPromo && !hasVisibleContent) {
                    mod.style.display = 'none';
                    mod.setAttribute('data-kg-empty-shell', '1');
                  } else if (hasVisibleContent && mod.getAttribute('data-kg-empty-shell') === '1') {
                    mod.style.display = '';
                    mod.removeAttribute('data-kg-empty-shell');
                  }
                }
              }
              function schedule() {
                ensureCss();
                if (pending || stopped) return;
                pending = true;
                setTimeout(function () { pending = false; if (!stopped) hide(); }, 120);
              }
              window.__kgSidebarPromo = schedule;
              hide();
              if (window.MutationObserver && document.documentElement) {
                observer = new MutationObserver(schedule);
                observer.observe(document.documentElement, {
                  childList: true,
                  subtree: true,
                  characterData: true
                });
              }
              window.addEventListener('pagehide', function () {
                stopped = true;
                if (observer) { observer.disconnect(); observer = null; }
              }, false);
              return 'installed';
            })()
        """.trimIndent()
    }
}
