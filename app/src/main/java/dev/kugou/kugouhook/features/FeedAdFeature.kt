package dev.kugou.kugouhook.features

import android.graphics.Rect
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import dev.kugou.kugouhook.runtime.ClassResolver
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 推荐流广告拦截规则：
 * 1. `CopyOnWriteArrayList.add(E)` / `add(int, E)` / `addAll(Collection)` / `addAll(int, Collection)` 数据层过滤；
 *    - 判定优先覆盖统一父类 `TingRecAdBean`（含 `OneshotBean`），再兜底类名 `AdBean` / `module` 含 `_ad`；
 * 2. 推荐流广告 binder（GDT / Inner / TME / TMEAuto / MultiBanner / Oneshot）渲染压扁为 0×0 并隐藏。
 *
 * 性能优化：全局 hook `CopyOnWriteArrayList` 时必须**先判包名**（`isFeedBean`）
 * 再判广告标记（`isAdBean`），避免 EventBus 与系统集合热路径上的无谓反射开销；
 * 反射查找 `module` 字段由 [ClassResolver.findField] 缓存。
 */
class FeedAdFeature : Feature {

    override val id = "feed-ad"

    private val seenKinds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile
    private var tingRecAdBeanClass: Class<*>? = null

    override fun install(ctx: FeatureContext) {
        tingRecAdBeanClass = ctx.resolver.findClass(KugouTargets.FeedAd.TING_REC_AD_BEAN)
        installAddFilter(ctx)
        installAddAtFilter(ctx)
        installAddAllFilter(ctx)
        installAddAllAtFilter(ctx)
        installInnerAdCardBlock(ctx)
        installItemDecorationGapFix(ctx)
    }

    private fun installAddFilter(ctx: FeatureContext) {
        val listClass = ctx.resolver.findClass(KugouTargets.FeedAd.COW_LIST) ?: return
        val addOne = listClass.declaredMethods.firstOrNull {
            it.name == "add" && it.parameterTypes.size == 1
        }
        if (addOne == null) {
            ctx.hooks.reportLoss("ad.add.filter", "add(E) overload not found")
            return
        }
        addOne.isAccessible = true

        ctx.hooks.installBooleanFilter("ad.add.filter", addOne) { args ->
            shouldBlockBean(ctx, args.firstOrNull(), "add")
        }
    }

    private fun installAddAtFilter(ctx: FeatureContext) {
        val listClass = ctx.resolver.findClass(KugouTargets.FeedAd.COW_LIST) ?: return
        val addAt = listClass.declaredMethods.firstOrNull {
            it.name == "add" &&
                it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        }
        if (addAt == null) {
            ctx.hooks.reportLoss("ad.addAt.filter", "add(int, E) overload not found")
            return
        }
        addAt.isAccessible = true

        ctx.hooks.install("ad.addAt.filter", addAt, requireVoid = true) { chain ->
            if (shouldBlockBean(ctx, chain.args.getOrNull(1), "add@${chain.args.getOrNull(0)}")) {
                return@install null
            }
            chain.proceed()
        }
    }

    private fun shouldBlockBean(ctx: FeatureContext, bean: Any?, op: String): Boolean {
        if (bean == null || !isFeedBean(bean)) return false

        val isAd = isAdBean(ctx.resolver, bean)
        val key = bean.javaClass.simpleName
        if (seenKinds.size < MAX_KINDS && seenKinds.add(key)) {
            val module = readModuleField(ctx.resolver, bean)
            ctx.log.info("feed bean: $key module=${module ?: "-"} ad=$isAd")
        }
        if (isAd) {
            ctx.log.info("blocked ad bean ($op): $key")
            return true
        }
        return false
    }

    private fun installAddAllFilter(ctx: FeatureContext) {
        val listClass = ctx.resolver.findClass(KugouTargets.FeedAd.COW_LIST) ?: return
        val addAll = listClass.declaredMethods.firstOrNull {
            it.name == "addAll" && it.parameterTypes.size == 1
        } ?: return
        addAll.isAccessible = true

        ctx.hooks.install("ad.addAll.filter", addAll) { chain ->
            val coll = chain.args.firstOrNull() as? Collection<*>
            val adCount = coll?.count { it != null && isFeedBean(it) && isAdBean(ctx.resolver, it) } ?: 0
            if (coll != null && adCount > 0) {
                ctx.log.info("blocked addAll containing $adCount ad bean(s)")
                @Suppress("UNCHECKED_CAST")
                val list = chain.thisObject as? MutableCollection<Any?>
                if (list != null) {
                    val filtered = coll.filter { it == null || !(isFeedBean(it) && isAdBean(ctx.resolver, it)) }
                    if (filtered.isEmpty()) false else list.addAll(filtered)
                } else {
                    chain.proceed()
                }
            } else {
                chain.proceed()
            }
        }
    }

    private fun installAddAllAtFilter(ctx: FeatureContext) {
        val listClass = ctx.resolver.findClass(KugouTargets.FeedAd.COW_LIST) ?: return
        val addAllAt = listClass.declaredMethods.firstOrNull {
            it.name == "addAll" &&
                it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                Collection::class.java.isAssignableFrom(it.parameterTypes[1])
        } ?: return
        addAllAt.isAccessible = true

        ctx.hooks.install("ad.addAllAt.filter", addAllAt) { chain ->
            val index = chain.args.getOrNull(0) as? Int
            val coll = chain.args.getOrNull(1) as? Collection<*>
            val adCount = coll?.count { it != null && isFeedBean(it) && isAdBean(ctx.resolver, it) } ?: 0
            if (index != null && coll != null && adCount > 0) {
                ctx.log.info("blocked addAll@$index containing $adCount ad bean(s)")
                @Suppress("UNCHECKED_CAST")
                val list = chain.thisObject as? MutableList<Any?>
                if (list != null) {
                    val filtered = coll.filter { it == null || !(isFeedBean(it) && isAdBean(ctx.resolver, it)) }
                    if (filtered.isEmpty()) false else list.addAll(index, filtered)
                } else {
                    chain.proceed()
                }
            } else {
                chain.proceed()
            }
        }
    }

    private fun installInnerAdCardBlock(ctx: FeatureContext) {
        val binders = ctx.symbols.innerAdBinderClasses
        if (binders.isEmpty()) {
            ctx.hooks.reportLoss("ad.innerCard.block", "no inner ad binder resolved")
            return
        }

        var installed = 0
        for (binderName in binders) {
            val binder = ctx.resolver.findClass(binderName) ?: run {
                ctx.hooks.reportLoss("ad.innerCard.block[$binderName]", "binder missing")
                continue
            }
            val tag = binderName.substringAfterLast('.')

            val create = ctx.resolver.findUniqueMethod(binder) {
                !Modifier.isStatic(it.modifiers) &&
                    Modifier.isPublic(it.modifiers) &&
                    !it.isBridge &&
                    !it.isSynthetic &&
                    it.parameterTypes.size == 2 &&
                    it.parameterTypes[0] == LayoutInflater::class.java &&
                    it.parameterTypes[1] == ViewGroup::class.java
            }
            if (create == null) {
                ctx.hooks.reportLoss("ad.innerCard.create.$tag", "create(LayoutInflater, ViewGroup) not found")
                continue
            }
            val seen = AtomicBoolean()
            ctx.hooks.install("ad.innerCard.create.$tag", create) { chain ->
                val holder = chain.proceed()
                collapse(holder, seen, "create/$tag", ctx)
                holder
            }
            installed++

            val holderType = create.returnType
            val bind = ctx.resolver.findUniqueMethod(binder) {
                !Modifier.isStatic(it.modifiers) &&
                    Modifier.isPublic(it.modifiers) &&
                    !it.isBridge &&
                    !it.isSynthetic &&
                    it.returnType == Void.TYPE &&
                    it.parameterTypes.size == 2 &&
                    it.parameterTypes[0].isAssignableFrom(holderType)
            }
            if (bind == null) {
                ctx.hooks.reportLoss("ad.innerCard.bind.$tag", "bind(holder, bean) not found")
                continue
            }
            ctx.hooks.install("ad.innerCard.bind.$tag", bind, requireVoid = true) { chain ->
                val result = chain.proceed()
                collapse(chain.args.getOrNull(0), null, null, ctx)
                result
            }
            installed++
        }

        if (installed == 0) ctx.hooks.reportLoss("ad.innerCard.block", "no ad binder hooked")
    }

    private fun installItemDecorationGapFix(ctx: FeatureContext) {
        val hookId = "ad.innerCard.itemDecor"
        val getOffsets = ctx.symbols.homeFeedItemDecorMethod?.resolve(ctx.resolver)
        if (getOffsets == null) {
            ctx.hooks.reportLoss(hookId, "homeFeedItemDecorMethod not resolved (${ctx.symbols.summary()})")
            return
        }
        val logged = AtomicBoolean()
        ctx.hooks.install(hookId, getOffsets, requireVoid = true) { chain ->
            val outRect = chain.args.getOrNull(0) as? Rect
            val view = chain.args.getOrNull(1) as? View
            if (outRect != null && view != null && view.visibility == View.GONE) {
                outRect.setEmpty()
                if (logged.compareAndSet(false, true)) {
                    ctx.log.info("cleared home feed ItemDecoration gap for collapsed GONE card (${getOffsets.declaringClass.simpleName})")
                }
                return@install null
            }
            chain.proceed()
        }
    }

    private fun collapse(holder: Any?, seen: AtomicBoolean?, label: String?, ctx: FeatureContext) {
        runCatching {
            val itemView = holder?.javaClass?.getField("itemView")?.get(holder) as? View ?: return
            val changed = itemView.visibility != View.GONE ||
                itemView.layoutParams?.let { it.width != 0 || it.height != 0 } != false
            itemView.layoutParams = ViewGroup.LayoutParams(0, 0)
            itemView.visibility = View.GONE
            if (changed) {
                val parent = itemView.parent
                if (parent != null) {
                    itemView.post {
                        runCatching {
                            parent.javaClass.getMethod("invalidateItemDecorations").invoke(parent)
                        }
                    }
                }
            }
            if (seen != null && label != null && seen.compareAndSet(false, true)) {
                ctx.log.info("collapsed inner ad card ($label)")
            }
        }
    }

    private fun isAdBean(resolver: ClassResolver, bean: Any): Boolean {
        if (tingRecAdBeanClass?.isInstance(bean) == true) return true
        if (bean.javaClass.simpleName.contains(KugouTargets.FeedAd.AD_CLASS_MARK)) return true
        return readModuleField(resolver, bean)?.contains(KugouTargets.FeedAd.AD_MODULE_MARK) == true
    }

    private fun readModuleField(resolver: ClassResolver, bean: Any): String? = runCatching {
        val field = resolver.findField(bean.javaClass, KugouTargets.FeedAd.MODULE_FIELD, maxDepth = 8)
            ?: return null
        field.get(bean) as? String
    }.getOrNull()

    private fun isFeedBean(bean: Any): Boolean =
        bean.javaClass.name.startsWith(KugouTargets.FeedAd.FEED_BEAN_PACKAGE)

    private companion object {
        const val MAX_KINDS = 40
    }
}
