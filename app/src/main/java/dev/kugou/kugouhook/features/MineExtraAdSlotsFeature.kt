package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 清理「我的」页剩余的 2 个广告位：
 * - `task_center_entrance`：乐签 / 任务中心滚动入口文案（`MusicalNoteEntranceTextManager` 选取方法返回 `null`，
 *   同时压掉网络下发与本地兜底文案 `from_local_hard_code1`，宿主自动隐藏 `UserInfoGoldCenterLayoutV2` 跑马灯）；
 * - `mine_link`：「我的」页底部/中部运营链接条（`n9.a#g` / `d8.a#g` 跳过请求并回调视图 `onLoadFailed()` 收起）。
 */
class MineExtraAdSlotsFeature : Feature {

    override val id = "mine-extra-ad-slots"

    @Volatile
    private var linkViewField: Field? = null

    @Volatile
    private var onLoadFailedMethod: Method? = null

    private val loggedTaskCenter = AtomicBoolean()
    private val loggedMineLink = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installTaskCenterEntrance(ctx)
        installMineLink(ctx)
    }

    private fun installTaskCenterEntrance(ctx: FeatureContext) {
        val hookId = "ad.mine.taskCenterEntrance"
        val mgr = ctx.resolver.findClass(MUSICAL_NOTE_MANAGER)
        if (mgr == null) {
            ctx.hooks.reportLoss(hookId, "$MUSICAL_NOTE_MANAGER not found")
            return
        }
        val selectAd = mgr.declaredMethods.firstOrNull { m ->
            Modifier.isStatic(m.modifiers) &&
                m.returnType.name == TASK_CENTER_AD_BEAN &&
                m.parameterCount == 3 &&
                m.parameterTypes[0].name == TASK_CENTER_RESULT &&
                m.parameterTypes[1] == String::class.java &&
                m.parameterTypes[2] == java.lang.Boolean.TYPE
        }?.apply { isAccessible = true }

        ctx.hooks.install(hookId, selectAd) { chain ->
            if (loggedTaskCenter.compareAndSet(false, true)) {
                ctx.log.info("blocked task_center_entrance (${mgr.simpleName}#${selectAd?.name} -> empty fallback)")
            }
            val args = chain.args
            if (args.size >= 3) {
                // `e(result, type)` calls `f(result, type, withBackup=true)` and callers dereference
                // `TaskCenterAdListBean` unconditionally; passing `null` as result lets the host build
                // its clean `DeaultText` fallback bean when `withBackup=true` and return null otherwise.
                chain.proceed(arrayOf(null, args[1], args[2]))
            } else {
                null
            }
        }
    }

    private fun installMineLink(ctx: FeatureContext) {
        val hookId = "ad.mine.link"
        val loadMethod = ctx.symbols.mineLinkLoadMethod?.resolve(ctx.resolver)
        if (loadMethod == null) {
            ctx.hooks.reportLoss(hookId, "mineLinkLoadMethod not resolved (${ctx.symbols.summary()})")
            return
        }
        val viewInterface = ctx.resolver.findClass(MINE_VIP_AD_VIEW)
        onLoadFailedMethod = runCatching {
            viewInterface?.getDeclaredMethod("onLoadFailed")?.apply { isAccessible = true }
        }.getOrNull()

        ctx.hooks.install(hookId, loadMethod, requireVoid = true) { chain ->
            notifyLoadFailed(chain.thisObject, viewInterface)
            if (loggedMineLink.compareAndSet(false, true)) {
                ctx.log.info("blocked mine_link request (${loadMethod.declaringClass.name}#${loadMethod.name})")
            }
            null
        }
    }

    private fun notifyLoadFailed(owner: Any?, viewInterface: Class<*>?) {
        if (owner == null || viewInterface == null) return
        val onFailed = onLoadFailedMethod ?: return
        val field = linkViewField ?: owner.javaClass.declaredFields.firstOrNull { f ->
            viewInterface.isAssignableFrom(f.type)
        }?.also {
            it.isAccessible = true
            linkViewField = it
        } ?: return
        runCatching {
            val view = field.get(owner)
            if (view != null) onFailed.invoke(view)
        }
    }

    private companion object {
        const val MUSICAL_NOTE_MANAGER = "com.kugou.android.musicalnote.entrance.MusicalNoteEntranceTextManager"
        const val TASK_CENTER_AD_BEAN = "com.kugou.android.ads.model.bean.TaskCenterAdListBean"
        const val TASK_CENTER_RESULT = "com.kugou.android.ads.model.bean.TaskCenterEntranceADResult"
        const val MINE_VIP_AD_VIEW = "com.kugou.android.ads.mine.vipad.MineVipAdvertisingView"
    }
}
