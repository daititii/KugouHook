package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.HostProfile
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 清理全屏插屏与多页悬浮挂件广告位：
 * - `mobile_window`：`MobileWindowResult#getAds()` 返回空列表，拦截所有 CPM 全屏弹窗；
 * - `multi_page_pendant` / `multi_page_pendant_playbar_pet`：
 *   - 跳过 `HomePendantManager#requestAndUpdate` / `begToDisplay` / `handleTaskCenterBarPet`
 *     （不影响同类的非广告挂件 `updateM53HeadsetPendant`）；
 *   - 跳过播放栏宠物展示 `TaskCenterPetView#*(HomePendantADBean, *)`；
 *   - 跳过播放页自由听挂件加载 `PlayerFreeModeWidgetUtils#*(TaskCenterDataPreloadListener)` 并回调 `a(false)`。
 */
class PopupAndPendantAdFeature : Feature {

    override val id = "popup-and-pendant-ads"

    private val loggedMobileWindow = AtomicBoolean()
    private val loggedPendantReq = AtomicBoolean()
    private val loggedPet = AtomicBoolean()
    private val loggedPlayerLoad = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installMobileWindow(ctx)
        installHomePendant(ctx)
        installTaskCenterPet(ctx)
        installPlayerWidgetLoad(ctx)
    }

    private fun installMobileWindow(ctx: FeatureContext) {
        val getAds = ctx.resolver.findMethod(MOBILE_WINDOW_RESULT, "getAds")
        ctx.hooks.install("ad.cpm.mobileWindow", getAds) {
            if (loggedMobileWindow.compareAndSet(false, true)) {
                ctx.log.info("blocked mobile_window CPM ads (MobileWindowResult#getAds -> empty)")
            }
            Collections.emptyList<Any>()
        }
    }

    private fun installHomePendant(ctx: FeatureContext) {
        val mgr = ctx.resolver.findClass(HOME_PENDANT_MANAGER)
        if (mgr == null) {
            ctx.hooks.reportLoss("ad.pendant.homeRequest", "$HOME_PENDANT_MANAGER not found")
            return
        }

        val req = ctx.resolver.findMethod(HOME_PENDANT_MANAGER, "requestAndUpdate", "boolean", "boolean", "boolean")
        ctx.hooks.install("ad.pendant.homeRequest", req, requireVoid = true) {
            if (loggedPendantReq.compareAndSet(false, true)) {
                ctx.log.info("blocked multi_page_pendant network query (HomePendantManager#requestAndUpdate)")
            }
            null
        }

        val begDisplay = mgr.declaredMethods.firstOrNull {
            !Modifier.isStatic(it.modifiers) &&
                it.name == "begToDisplay" &&
                it.parameterCount == 1 &&
                it.returnType == java.lang.Void.TYPE
        }?.apply { isAccessible = true }
        ctx.hooks.install("ad.pendant.homeDisplay", begDisplay, requireVoid = true) { null }

        val petDispatch = mgr.declaredMethods.firstOrNull {
            !Modifier.isStatic(it.modifiers) &&
                it.name == "handleTaskCenterBarPet" &&
                it.parameterCount == 2 &&
                it.returnType == java.lang.Void.TYPE
        }?.apply { isAccessible = true }
        ctx.hooks.install("ad.pendant.homePetDispatch", petDispatch, requireVoid = true) { null }
    }

    private fun installTaskCenterPet(ctx: FeatureContext) {
        val hookId = "ad.pendant.playbarPet"
        val petCls = ctx.resolver.findClass(TASK_CENTER_PET_VIEW)
        if (petCls == null) {
            ctx.hooks.reportLoss(hookId, "$TASK_CENTER_PET_VIEW not found")
            return
        }
        val showMethod = petCls.declaredMethods.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 2 &&
                m.parameterTypes[0].name == HOME_PENDANT_AD_BEAN
        }?.apply { isAccessible = true }
        ctx.hooks.install(hookId, showMethod, requireVoid = true) {
            if (loggedPet.compareAndSet(false, true)) {
                ctx.log.info("blocked multi_page_pendant_playbar_pet (TaskCenterPetView#${showMethod?.name})")
            }
            null
        }
    }

    private fun installPlayerWidgetLoad(ctx: FeatureContext) {
        val hookId = "ad.pendant.playerWidgetLoad"
        val utilsCls = ctx.resolver.findClass(PLAYER_FREE_MODE_UTILS)
        if (utilsCls == null) {
            if (ctx.profile == HostProfile.V20649) {
                ctx.log.info("$PLAYER_FREE_MODE_UTILS not present on ${ctx.hostVersionCode}")
            } else {
                ctx.hooks.reportLoss(hookId, "$PLAYER_FREE_MODE_UTILS not found")
            }
            return
        }
        val loadMethod = utilsCls.declaredMethods.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 1 &&
                m.parameterTypes[0].name == PRELOAD_LISTENER
        }?.apply { isAccessible = true }
        val callbackFalse = ctx.resolver.findClass(PRELOAD_LISTENER)?.declaredMethods?.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 1 &&
                m.parameterTypes[0] == java.lang.Boolean.TYPE
        }?.singleOrNull()?.apply { isAccessible = true }

        ctx.hooks.install(hookId, loadMethod, requireVoid = true) { chain ->
            val listener = chain.args.getOrNull(0)
            if (listener != null && callbackFalse != null) {
                runCatching { callbackFalse.invoke(listener, false) }
            }
            if (loggedPlayerLoad.compareAndSet(false, true)) {
                ctx.log.info("blocked player multi_page_pendant preload (${utilsCls.simpleName}#${loadMethod?.name})")
            }
            null
        }
    }

    private companion object {
        const val MOBILE_WINDOW_RESULT = "com.kugou.android.cpm.model.MobileWindowResult"
        const val HOME_PENDANT_MANAGER = "com.kugou.android.app.pendant.HomePendantManager"
        const val TASK_CENTER_PET_VIEW = "com.kugou.android.ads.taskcenter.TaskCenterPetView"
        const val HOME_PENDANT_AD_BEAN = "com.kugou.android.app.pendant.entity.HomePendantADBean"
        const val PLAYER_FREE_MODE_UTILS = "com.kugou.android.app.player.utils.PlayerFreeModeWidgetUtils"
        const val PRELOAD_LISTENER = "com.kugou.android.app.player.utils.PlayerFreeModeWidgetUtils\$TaskCenterDataPreloadListener"
    }
}
