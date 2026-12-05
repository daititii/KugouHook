package dev.kugou.kugouhook.runtime

import dev.kugou.kugouhook.targets.ResolvedSymbols

enum class FeatureCategory {
    CORE,
    PROBE
}

data class FeatureContext(
    val resolver: ClassResolver,
    val hooks: HookManager,
    val log: ModuleLog,
    val flags: Flags,
    val hostVersionCode: Long,
    val symbols: ResolvedSymbols
) {
    /**
     * 本轮是否拿到了 DexKit 符号集（缓存命中）。
     *
     * 未命中时（`source=pending`，扫描已在后台跑、扫完自动重启）各 Feature
     * 应把依赖符号的 hook 记为**待生效**而不是 `lost`：
     * 报 lost 会让 `install summary` 看起来像宿主升级后破了，
     * 而这只是首启必经的一次性过程。
     */
    val hasSymbols: Boolean
        get() = symbols.resolvedCount() > 0
}

/**
 * 每个独立的功能模块或观测探针都实现该契约，由 [FeatureRegistry] 统一装配与隔离。
 *
 * **这里没有、也不应该有"宿主版本"字段。** 目标符号一律在运行期解析（DexKit 语义锚点 +
 * 结构兜底），某个 hook 点在新版本上找不到时，由 [HostBaseline] 判定它是"这个版本没有"
 * 还是"真的丢了"，不需要任何人事先知道"这个功能是哪个版本才有的"。
 */
interface Feature {
    val id: String
    val category: FeatureCategory get() = FeatureCategory.CORE

    fun isEnabled(ctx: FeatureContext): Boolean = true

    fun install(ctx: FeatureContext)
}
