package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 隐藏歌单详情页歌单列表顶部的「AI智能推荐相似歌曲 > / 去听听」横条。
 *
 * 定位（Frida + rust_ASC 实测，`20.6.4` 与 `20.8.8` 一致）：
 * - 视图位于 `MyCloudSongListFragment` 的列表头容器 `Y0` 内（`0x7f0abfad id/fd50`，
 *   内含 `SkinCommonIconText id/bcj` 文案 `"AI智能推荐相似歌曲"` 与右侧按钮 `id/bck id/bcl` `"去听听"`）。
 * - 唯一显隐开关为 `MyCloudSongListFragment#eY()`（20.6.4 为 `OX()`）中的
 *   `AiRecUtil.n(boolean)`：返回 `false` 时，`OU()`（20.6.4 `yU()`）会直接走 `!O3` 分支，
 *   不插入或立即移除并隐藏 `a1`，同时停掉 `LU()` 曝光上报，且不留空白占位。
 *
 * `com.kugou.android.mymusic.playlist.airec.AiRecUtil` 为未混淆类，且仅此一个
 * `static boolean (boolean)` 方法（`n(boolean)`），可按 Tier 2 纯反射唯一签名跨版本直配。
 */
class PlaylistAiRecommendFeature : Feature {

    override val id = "playlist-ai-recommend"

    private val logged = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "vip.ui.playlistAiRecommend"
        val utilClass = ctx.resolver.findClass(AI_REC_UTIL_CLASS)
        if (utilClass == null) {
            ctx.hooks.reportLoss(hookId, "$AI_REC_UTIL_CLASS not found")
            return
        }

        val entryGate = ctx.resolver.findUniqueMethod(utilClass) { m ->
            Modifier.isStatic(m.modifiers) &&
                m.returnType == Boolean::class.javaPrimitiveType &&
                m.parameterCount == 1 &&
                m.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }
        if (entryGate == null) {
            ctx.hooks.reportLoss(hookId, "$AI_REC_UTIL_CLASS#n(boolean) not matched")
            return
        }

        ctx.hooks.install(hookId, entryGate) {
            if (logged.compareAndSet(false, true)) {
                ctx.log.info("disabled playlist AI recommend row (AiRecUtil#${entryGate.name} -> false)")
            }
            false
        }
    }

    private companion object {
        const val AI_REC_UTIL_CLASS = "com.kugou.android.mymusic.playlist.airec.AiRecUtil"
    }
}
