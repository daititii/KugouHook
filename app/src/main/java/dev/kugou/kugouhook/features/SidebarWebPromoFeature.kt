package dev.kugou.kugouhook.features

import android.os.Handler
import android.os.Looper
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 播放页右滑的「听歌回忆」侧栏 H5 里两块推广：
 *
 * - 「歌曲权益推荐」三行（蝰蛇母带 2.0 音质 / 纯净人声音效 / 下载歌曲），各带「使用」「下载」按钮；
 * - 今日听歌卡片里那颗「1.5 倍加速」黄色药丸。
 *
 * 这一页整块是 H5（`activity.kugou.com/sidebar/v-<build>/index.html`），两块都在 React 渲染的
 * DOM 里，视图树里没有对应控件——`dump_views` 按文案全文匹配命中 0，
 * `WebView` 又是 X5/TBS 体系（不是 `android.webkit.WebView` 的子类），所以只能注入 JS。
 *
 * 定位用**文案**而不是类名：打包出来的类名带哈希（`SongMemoryCard_card__2TZmJ`），
 * 每次发版都变；文案是稳定的。
 *
 * 隐藏范围是量过的（这块卡片 `SongMemoryCard_card` 的子节点）：
 * `[0] svg` `[1] 歌曲回忆标题` `[2] 统计` `[3] h3 歌曲权益推荐` `[4] data-module=sound_quality_effect`，
 * 所以只藏 `[3]` 和 `[4]`，前面的「歌曲回忆」保留。
 */
class SidebarWebPromoFeature : Feature {

    override val id = "sidebar-web-promo"

    private val seen = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val x5 = ctx.resolver.findClass(KugouTargets.V20889.X5_WEBVIEW)
        if (x5 == null) {
            ctx.hooks.reportLoss("web.sidebarPromo", "${KugouTargets.V20889.X5_WEBVIEW} not found")
            return
        }
        val base = ctx.resolver.findClass(KugouTargets.V20889.BASE_WEBVIEW)

        val loaders = ArrayList<Method>()
        for (owner in listOfNotNull(x5, base)) {
            for (method in owner.declaredMethods) {
                if (Modifier.isStatic(method.modifiers)) continue
                if (method.name != "loadUrl") continue
                val types = method.parameterTypes
                if (types.isEmpty() || types[0] != String::class.java) continue
                if (loaders.none { it == method }) loaders += method
            }
        }
        if (loaders.isEmpty()) {
            ctx.hooks.reportLoss("web.sidebarPromo", "WebView#loadUrl(String) not found")
            return
        }

        val main = Handler(Looper.getMainLooper())
        val mark = KugouTargets.V20889.SIDEBAR_URL_MARK

        for (loader in loaders) {
            val hookId = "web.sidebarPromo.loadUrl"
            ctx.hooks.install(hookId, loader, requireVoid = true) { chain ->
                val result = chain.proceed()
                val url = chain.args.firstOrNull() as? String
                if (url != null && url.contains(mark) && !url.startsWith("javascript:")) {
                    val self = chain.thisObject
                    if (self != null) {
                        if (seen.compareAndSet(false, true)) {
                            ctx.log.info("sidebar web promo hide armed (${url.take(80)})")
                        }
                        // 页面是异步渲染的，稍等再注入；注入脚本自己带 MutationObserver 兜后续渲染
                        main.postDelayed(
                            { runCatching { evaluate(self, HIDE_SCRIPT) } },
                            INJECT_DELAY_MS
                        )
                    }
                }
                result
            }
        }
    }

    /** X5 的 `evaluateJavascript(String, ValueCallback)`，回调传 null 即可。 */
    private fun evaluate(target: Any, script: String) {
        val method = target.javaClass.methods.firstOrNull {
            it.name == "evaluateJavascript" &&
                it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == String::class.java
        } ?: return
        method.isAccessible = true
        method.invoke(target, script, null)
    }

    private companion object {
        const val INJECT_DELAY_MS = 1200L

        /**
         * 按文案找节点并隐藏。类名带哈希、会随发版变，文案不会。
         *
         * - 「歌曲权益推荐」：藏这个 h3，以及紧跟其后的 `data-module="sound_quality_effect"`
         *   （三行权益），前面的「歌曲回忆」标题与统计不受影响。
         * - 「1.5 倍加速」：从文案往上找最近的 `role="button"` 药丸整体隐藏。
         *
         * React 会重新渲染，所以挂 `MutationObserver` 重复执行；跑满 60 次后自动断开，
         * 避免在页面上长期留一个观察器。
         */
        val HIDE_SCRIPT = """
            (function () {
              if (window.__kgSidebarPromo) { window.__kgSidebarPromo(); return 'refresh'; }
              var ticks = 0;
              var observer = null;
              function hide() {
                var i, all;
                all = document.querySelectorAll('h3');
                for (i = 0; i < all.length; i++) {
                  var label = (all[i].innerText || '').replace(/\s+/g, '');
                  if (label !== '歌曲权益推荐') continue;
                  all[i].style.display = 'none';
                  var next = all[i].nextElementSibling;
                  if (next && next.getAttribute && next.getAttribute('data-module') === 'sound_quality_effect') {
                    next.style.display = 'none';
                  }
                }
                all = document.querySelectorAll('span');
                for (i = 0; i < all.length; i++) {
                  var text = (all[i].innerText || '').replace(/\s+/g, '');
                  if (text !== '1.5倍加速') continue;
                  var node = all[i], guard = 0;
                  while (node && guard < 5) {
                    if (node.getAttribute && node.getAttribute('role') === 'button') { node.style.display = 'none'; break; }
                    node = node.parentElement;
                    guard++;
                  }
                }
                ticks++;
                if (ticks > 60 && observer) { observer.disconnect(); observer = null; }
              }
              window.__kgSidebarPromo = hide;
              hide();
              if (window.MutationObserver && document.documentElement) {
                observer = new MutationObserver(hide);
                observer.observe(document.documentElement, { childList: true, subtree: true });
              }
              return 'installed';
            })()
        """.trimIndent()
    }
}
