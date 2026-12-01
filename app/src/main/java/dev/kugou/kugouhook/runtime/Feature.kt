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
    val isAuditedVersion: Boolean,
    val symbols: ResolvedSymbols
)

/**
 * 每个独立的功能模块或观测探针都实现该契约，由 [FeatureRegistry] 统一装配与隔离。
 */
interface Feature {
    val id: String
    val category: FeatureCategory get() = FeatureCategory.CORE
    val requiresAuditedVersion: Boolean get() = false

    fun isEnabled(ctx: FeatureContext): Boolean = true

    fun install(ctx: FeatureContext)
}
