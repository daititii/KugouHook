package dev.kugou.kugouhook.runtime

import dev.kugou.kugouhook.targets.KugouTargets
import dev.kugou.kugouhook.targets.ResolvedSymbols

enum class FeatureCategory {
    CORE,
    PROBE
}

/** 宿主版本档位：`V20649` 是审计基线，其余是已实机验证的兼容档。 */
enum class HostProfile {
    V20649,
    V20889,
    V20929,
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
            KugouTargets.VERSION_20889 -> HostProfile.V20889
            KugouTargets.VERSION_20929 -> HostProfile.V20929
            else -> HostProfile.UNKNOWN
        }

    val profileLabel: String
        get() = if (profile == HostProfile.UNKNOWN) "unknown" else profile.name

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
 */
interface Feature {
    val id: String
    val category: FeatureCategory get() = FeatureCategory.CORE
    val requiresAuditedVersion: Boolean get() = false

    fun isEnabled(ctx: FeatureContext): Boolean = true

    fun install(ctx: FeatureContext)
}
