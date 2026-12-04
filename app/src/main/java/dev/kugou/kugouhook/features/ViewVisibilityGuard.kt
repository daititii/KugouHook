package dev.kugou.kugouhook.features

import android.view.View
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.ModuleLog
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 共享视图可见性守卫：统一安装一条 `View.setVisibility(int)` hook，防止宿主异步动画或状态同步
 * 把已隐藏的角标/运营槽位/横幅重新设为可见。
 *
 * 性能约定：回调内先用整型 `view.id` 做廉价快速过滤，命中白名单 ID 才查 `WeakHashMap`，
 * 避免全应用高频 `setVisibility` 调用竞争锁。
 */
class ViewVisibilityGuard {

    private val installed = AtomicBoolean(false)
    private val boundBadges = Collections.synchronizedMap(WeakHashMap<View, Unit>())
    private val operationSlots = Collections.synchronizedMap(WeakHashMap<View, Unit>())
    private val feeBanners = Collections.synchronizedMap(WeakHashMap<View, (View) -> Boolean>())
    private val playAllGroups = Collections.synchronizedMap(WeakHashMap<View, (View) -> Boolean>())

    private val badgeIdsLock = Any()
    @Volatile
    private var badgeIds: IntArray = IntArray(0)

    /** 登记一个「属于角标/运营卡」的控件 id，让 `setVisibility(VISIBLE)` 重显时被拦住。 */
    fun registerBadgeId(id: Int) {
        if (id == View.NO_ID) return
        synchronized(badgeIdsLock) {
            val current = badgeIds
            for (i in current.indices) {
                if (current[i] == id) return
            }
            val next = current.copyOf(current.size + 1)
            next[current.size] = id
            badgeIds = next
        }
    }

    private fun registerBadgeIds(vararg ids: Int) {
        for (id in ids) registerBadgeId(id)
    }

    @Volatile
    private var feeBannerId: Int = View.NO_ID

    @Volatile
    private var operationSlotId: Int = View.NO_ID

    @Volatile
    private var playAllGroupId: Int = View.NO_ID

    fun ensureInstalled(ctx: FeatureContext) {
        if (!installed.compareAndSet(false, true)) return
        val visibility = ctx.resolver.findExactVoid(View::class.java, "setVisibility", Integer.TYPE)
        ctx.hooks.onTeardown(HOOK_ID) { clear() }
        ctx.hooks.install(HOOK_ID, visibility, requireVoid = true) { chain ->
            val view = chain.thisObject as? View
            if (view != null && chain.args.getOrNull(0) != View.GONE && shouldKeepHidden(view)) {
                null
            } else {
                chain.proceed()
            }
        }
    }

    private fun shouldKeepHidden(view: View): Boolean {
        val id = view.id
        if (isBadgeId(id)) {
            return boundBadges.containsKey(view)
        }
        val fbId = feeBannerId
        if (fbId != View.NO_ID && id == fbId) {
            val predicate = feeBanners[view] ?: return false
            return predicate(view)
        }
        val opId = operationSlotId
        if (opId != View.NO_ID && id == opId) {
            return operationSlots.containsKey(view)
        }
        val paId = playAllGroupId
        if (paId != View.NO_ID && id == paId) {
            val predicate = playAllGroups[view] ?: return false
            return predicate(view)
        }
        return false
    }

    fun hideBadge(view: View?, seen: AtomicBoolean, label: String, log: ModuleLog) {
        if (view == null) return
        boundBadges[view] = Unit
        if (view.visibility == View.GONE) return
        view.visibility = View.GONE
        if (seen.compareAndSet(false, true)) log.info("hidden $label")
    }

    fun hideOnce(view: View?, seen: AtomicBoolean, label: String, log: ModuleLog) {
        if (view == null || view.visibility != View.VISIBLE) return
        view.visibility = View.GONE
        if (seen.compareAndSet(false, true)) log.info("hidden $label")
    }

    fun markOperationSlot(view: View) {
        operationSlotId = view.id
        operationSlots[view] = Unit
    }

    fun unmarkOperationSlot(view: View) {
        operationSlots.remove(view)
    }

    fun markFeeBanner(view: View, shouldHide: (View) -> Boolean) {
        feeBannerId = view.id
        feeBanners[view] = shouldHide
    }

    fun markPlayAllGroup(view: View, shouldHide: (View) -> Boolean) {
        playAllGroupId = view.id
        playAllGroups[view] = shouldHide
    }

    fun clear() {
        feeBannerId = View.NO_ID
        operationSlotId = View.NO_ID
        playAllGroupId = View.NO_ID
        boundBadges.clear()
        operationSlots.clear()
        feeBanners.clear()
        playAllGroups.clear()
        synchronized(badgeIdsLock) { badgeIds = IntArray(0) }
    }

    private fun isBadgeId(id: Int): Boolean {
        if (id == View.NO_ID) return false
        val ids = badgeIds
        for (i in ids.indices) {
            if (ids[i] == id) return true
        }
        return false
    }

    private companion object {
        const val HOOK_ID = "vip.ui.keepBadgeHidden"
    }
}
