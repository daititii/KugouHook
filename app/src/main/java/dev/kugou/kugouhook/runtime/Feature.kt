package dev.kugou.kugouhook.runtime

import dev.kugou.kugouhook.targets.KugouTargets
import dev.kugou.kugouhook.targets.ResolvedSymbols

enum class FeatureCategory {
    CORE,
    PROBE
}

/** 宿主版本档位：`V20649` 是审计基线，`V20889` 是 20.8.8 兼容档。 */
enum class HostProfile {
    V20649,
    V20889,
    UNKNOWN
}

data class FeatureContext(
    val resolver: ClassResolver,
    val hooks: HookManager,
    val log: ModuleLog,
    val flags: Flags,
    val hostVersionCode: Long,
    val isAuditedVersion: Boolean,
    val symbols: ResolvedSymbols
) {
    val profile: HostProfile
        get() = when (hostVersionCode) {
            KugouTargets.AUDITED_VERSION_CODE -> HostProfile.V20649
            KugouTargets.V20889.VERSION_CODE -> HostProfile.V20889
            else -> HostProfile.UNKNOWN
        }

    val profileLabel: String
        get() = if (profile == HostProfile.UNKNOWN) "unknown" else profile.name
}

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
