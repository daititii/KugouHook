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
         * - 「歌曲权益推荐」：标题（两个变体分别是 `h3.SongMemoryCard_sectionLabel` 与
         *   `div.SongMemoryCard_heroTitle`，按组件名前缀一起选）+ 紧跟的
         *   `data-module="sound_quality_effect"` 三行容器；前面的「歌曲回忆」标题与统计不受影响。
         * - 「1.5 倍加速」：从文案往上找最近的 `role="button"` 药丸整体隐藏。
         * - 用户名那一行的 VIP 徽标：它是张图（`img[alt="VIP"]`，DOM 里没有文字），
         *   按 CSS module 的组件名前缀 `UserListenCard_vipIconWrap` 选外层再隐藏；
         *   只有哈希后缀会变，前缀是文件名派生出来的，跨版本稳定。
         * - `SongMemoryCard` 的空壳：权益块清完后卡片只剩 18px 内边距，按整卡高度判断，
         *   连 `[data-module="song_memory"]` 容器一起收掉（有「歌曲回忆」统计时高度够大，不触发）。
         * - 「单曲购买 · 购买单曲，永久拥有 / 去购买」：在 `SingerMemoryCard` 里，藏它所在的 `section`。
         *
         * React 一次渲染会产生成百上千次 mutation，所以观察者必须**合并触发**；
         * 早先版本按"跑满 60 次就断开"写，结果初始挂载就把次数烧穿，歌曲数据到达后
         * 再渲染出来的区块没人管了（真机上就是这样复现的）。现在的做法：
         * 观察者常驻 + 120ms 合并 + 前 60 秒每秒兜底轮询 + `pagehide` 时释放。
         */
        val HIDE_SCRIPT = """
            (function () {
              if (window.__kgSidebarPromo) { window.__kgSidebarPromo(); return 'refresh'; }
              var pending = false;
              var stopped = false;
              var observer = null;
              var timer = null;
              function hide() {
                var i, all;
                // 「歌曲权益推荐」标题：页面有两个变体，标签类型和类名都不一样——
                // 有「歌曲回忆」时是 h3.SongMemoryCard_sectionLabel，只剩权益时是
                // div.SongMemoryCard_heroTitle。按组件名前缀一起选，再用文本确认。
                // 用 textContent 而不是 innerText：后者会强制 layout，这段每 120ms 跑一次。
                all = document.querySelectorAll(
                  '[class*="SongMemoryCard_heroTitle"],[class*="SongMemoryCard_sectionLabel"]');
                for (i = 0; i < all.length; i++) {
                  if ((all[i].textContent || '').replace(/\s+/g, '') !== '歌曲权益推荐') continue;
                  all[i].style.display = 'none';
                  var head = all[i].parentElement;
                  if (head && (head.textContent || '').replace(/\s+/g, '') === '歌曲权益推荐') {
                    head.style.display = 'none';
                  }
                }
                // 三行权益的容器本身带 data-module，直接按属性藏，不依赖它在 DOM 里的位置
                all = document.querySelectorAll('[data-module="sound_quality_effect"]');
                for (i = 0; i < all.length; i++) all[i].style.display = 'none';
                // 用户名那一行的 VIP 徽标（图片，无文字）：CSS module 只哈希后缀，
                // 组件名前缀 `UserListenCard_vipIconWrap` 是稳定的
                all = document.querySelectorAll('[class*="UserListenCard_vipIconWrap"]');
                for (i = 0; i < all.length; i++) all[i].style.display = 'none';
                all = document.querySelectorAll('img[alt="VIP"]');
                for (i = 0; i < all.length; i++) {
                  var wrap = all[i], wg = 0, wrapped = false;
                  while (wrap && wg < 4) {
                    if (wrap.getAttribute && wrap.getAttribute('role') === 'button') {
                      wrap.style.display = 'none';
                      wrapped = true;
                      break;
                    }
                    wrap = wrap.parentElement;
                    wg++;
                  }
                  if (!wrapped) all[i].style.display = 'none';
                }
                // 「1.5 倍加速」药丸：文案定位 → 最近的 role=button（用 textContent，不触发布局）
                all = document.querySelectorAll('span');
                for (i = 0; i < all.length; i++) {
                  if ((all[i].textContent || '').replace(/\s+/g, '') !== '1.5倍加速') continue;
                  var node = all[i], guard = 0;
                  while (node && guard < 5) {
                    if (node.getAttribute && node.getAttribute('role') === 'button') { node.style.display = 'none'; break; }
                    node = node.parentElement;
                    guard++;
                  }
                }
                // 权益块清完后，整张卡只剩一层 18px 空壳（只剩内边距），连容器一起收掉；
                // 有「歌曲回忆」统计时卡高明显超过阈值，不会被误伤。
                all = document.querySelectorAll('[data-module="song_memory"]');
                for (i = 0; i < all.length; i++) {
                  var memCard = all[i].querySelector('[class*="SongMemoryCard_card"]');
                  if (!memCard) continue;
                  if (memCard.getBoundingClientRect().height <= 24) all[i].style.display = 'none';
                }
                // 「单曲购买 · 购买单曲，永久拥有 / 去购买」：整段 section 藏掉
                var wraps = document.querySelectorAll('[class*="SingerMemoryCard_wrap"]');
                for (i = 0; i < wraps.length; i++) {
                  var nodes = wraps[i].querySelectorAll('div,span,h1,h2,h3');
                  for (var n2 = 0; n2 < nodes.length; n2++) {
                    if ((nodes[n2].textContent || '').replace(/\s+/g, '') !== '单曲购买') continue;
                    var section = nodes[n2].closest ? nodes[n2].closest('section') : null;
                    (section || nodes[n2]).style.display = 'none';
                    break;
                  }
                }
              }
              // React 一次渲染会产生成百上千次 mutation，必须合并，否则会把观察者烧穿
              function schedule() {
                if (pending || stopped) return;
                pending = true;
                setTimeout(function () { pending = false; if (!stopped) hide(); }, 120);
              }
              window.__kgSidebarPromo = schedule;
              hide();
              if (window.MutationObserver && document.documentElement) {
                observer = new MutationObserver(schedule);
                observer.observe(document.documentElement, { childList: true, subtree: true });
              }
              // 兜底：有些重渲染不触发 childList，前 60 秒每秒再兜一遍
              var ticks = 0;
              timer = setInterval(function () {
                ticks++;
                hide();
                if (ticks >= 60) { clearInterval(timer); timer = null; }
              }, 1000);
              window.addEventListener('pagehide', function () {
                stopped = true;
                if (observer) { observer.disconnect(); observer = null; }
                if (timer) { clearInterval(timer); timer = null; }
              }, false);
              return 'installed';
            })()
        """.trimIndent()
    }
}
