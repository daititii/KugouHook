package dev.kugou.kugouhook.targets

import dev.kugou.kugouhook.runtime.ClassResolver
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Method

/**
 * 精确方法引用，按 `(className, methodName, paramTypes)` 唯一标识并缓存，
 * 防止宿主升级后方法名撞到其他重载。
 */
data class MethodRef(
    val className: String,
    val methodName: String,
    val paramTypes: List<String> = emptyList()
) {
    fun resolve(resolver: ClassResolver): Method? =
        resolver.findMethodExactTypes(className, methodName, paramTypes)

    fun toJson(): JSONObject = JSONObject().apply {
        put("className", className)
        put("methodName", methodName)
        put("paramTypes", JSONArray(paramTypes))
    }

    override fun toString(): String = "$className#$methodName(${paramTypes.joinToString(",")})"

    companion object {
        fun fromJson(obj: JSONObject?): MethodRef? {
            if (obj == null) return null
            val cls = obj.optString("className", "").trim()
            val name = obj.optString("methodName", "").trim()
            if (cls.isEmpty() || name.isEmpty()) return null
            val paramsArr = obj.optJSONArray("paramTypes") ?: JSONArray()
            val params = ArrayList<String>(paramsArr.length())
            for (i in 0 until paramsArr.length()) {
                paramsArr.optString(i, "").takeIf { it.isNotEmpty() }?.let { params += it }
            }
            return MethodRef(cls, name, params)
        }
    }
}

/**
 * Tier 3 跨版本语义发现结果及版本指纹缓存载体。
 */
data class ResolvedSymbols(
    val schemaVersion: Int = SCHEMA_VERSION,
    val fingerprint: String = "",
    val source: String = SOURCE_NONE,
    val scanMs: Long = 0L,
    val scanError: String? = null,
    val splashDispatcherClass: String? = null,
    val splashGateMethod: MethodRef? = null,
    val innerAdBinderClasses: List<String> = emptyList(),
    val commentAdEntryMethod: MethodRef? = null,
    val homeMstcRequestMethod: MethodRef? = null,
    val specialHeaderCloseMethod: MethodRef? = null,
    val bluetoothPromoMethod: MethodRef? = null,
    val dressOpImageGetter: MethodRef? = null,
    val feeFrontRunnerClass: String? = null,
    val pendantTouchMethod: MethodRef? = null,
    /** 迷你条上方提示条的显示入口（20.6.4 `ListenPromptBarDelegate#w1()`，20.8.8 `#Q1()`）。 */
    val listenPromptShowMethod: MethodRef? = null,
    /** 推荐页快捷入口 VIP 角标绑定（20.6.4 `QuickItemViewHolder#S6`，20.8.8 `#B8`）。 */
    val homeBadgeBindMethod: MethodRef? = null,
    /** 推荐页「广告 VIP 自动起播卡」预备（20.6.4 `pc5.j#J`，20.8.8 `ei5.j#J`）。 */
    val homePromoCardPrepareMethod: MethodRef? = null,
    /** 推荐页快捷入口下方运营推广条渲染（20.6.4 `#y7`，20.8.8 `#b9`）。 */
    val homeOperationRenderMethod: MethodRef? = null,
    /** 免费听资格查询（20.6.4 `we5.i#n`，20.8.8 `pk5.i#l`），按 `task_video/qualification` URL 定位。 */
    val rewardQualificationMethod: MethodRef? = null,
    /** 免费听发奖提交（20.6.4 `we5.i#k`，20.8.8 `pk5.i#m`），按 `task_video/reward` URL 定位。 */
    val rewardSubmitMethod: MethodRef? = null
) {
    fun resolvedCount(): Int {
        var count = 0
        if (!splashDispatcherClass.isNullOrEmpty()) count++
        if (splashGateMethod != null) count++
        if (innerAdBinderClasses.isNotEmpty()) count++
        if (commentAdEntryMethod != null) count++
        if (homeMstcRequestMethod != null) count++
        if (specialHeaderCloseMethod != null) count++
        if (bluetoothPromoMethod != null) count++
        if (dressOpImageGetter != null) count++
        if (!feeFrontRunnerClass.isNullOrEmpty()) count++
        if (pendantTouchMethod != null) count++
        if (listenPromptShowMethod != null) count++
        if (homeBadgeBindMethod != null) count++
        if (homePromoCardPrepareMethod != null) count++
        if (homeOperationRenderMethod != null) count++
        if (rewardQualificationMethod != null) count++
        if (rewardSubmitMethod != null) count++
        return count
    }

    fun totalCount(): Int = 16

    fun summary(): String = buildString {
        append("source=$source resolved=${resolvedCount()}/${totalCount()}")
        if (scanMs > 0L) append(" scanMs=$scanMs")
        if (!scanError.isNullOrEmpty()) append(" error=$scanError")
    }

    fun toJson(): String = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("fingerprint", fingerprint)
        put("source", source)
        put("scanMs", scanMs)
        if (scanError != null) put("scanError", scanError)
        if (splashDispatcherClass != null) put("splashDispatcherClass", splashDispatcherClass)
        if (splashGateMethod != null) put("splashGateMethod", splashGateMethod.toJson())
        if (innerAdBinderClasses.isNotEmpty()) put("innerAdBinderClasses", JSONArray(innerAdBinderClasses))
        if (commentAdEntryMethod != null) put("commentAdEntryMethod", commentAdEntryMethod.toJson())
        if (homeMstcRequestMethod != null) put("homeMstcRequestMethod", homeMstcRequestMethod.toJson())
        if (specialHeaderCloseMethod != null) put("specialHeaderCloseMethod", specialHeaderCloseMethod.toJson())
        if (bluetoothPromoMethod != null) put("bluetoothPromoMethod", bluetoothPromoMethod.toJson())
        if (dressOpImageGetter != null) put("dressOpImageGetter", dressOpImageGetter.toJson())
        if (feeFrontRunnerClass != null) put("feeFrontRunnerClass", feeFrontRunnerClass)
        if (pendantTouchMethod != null) put("pendantTouchMethod", pendantTouchMethod.toJson())
        if (listenPromptShowMethod != null) put("listenPromptShowMethod", listenPromptShowMethod.toJson())
        if (homeBadgeBindMethod != null) put("homeBadgeBindMethod", homeBadgeBindMethod.toJson())
        if (homePromoCardPrepareMethod != null) put("homePromoCardPrepareMethod", homePromoCardPrepareMethod.toJson())
        if (homeOperationRenderMethod != null) put("homeOperationRenderMethod", homeOperationRenderMethod.toJson())
        if (rewardQualificationMethod != null) put("rewardQualificationMethod", rewardQualificationMethod.toJson())
        if (rewardSubmitMethod != null) put("rewardSubmitMethod", rewardSubmitMethod.toJson())
    }.toString(2)

    companion object {
        const val SCHEMA_VERSION = 2
        const val SOURCE_NONE = "none"
        const val SOURCE_CACHE = "cache"
        const val SOURCE_DEXKIT = "dexkit"
        const val SOURCE_DISABLED = "disabled"
        const val SOURCE_ERROR = "error"

        fun empty(fingerprint: String = "", source: String = SOURCE_NONE, error: String? = null) =
            ResolvedSymbols(fingerprint = fingerprint, source = source, scanError = error)

        fun fromJson(raw: String?): ResolvedSymbols? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val obj = JSONObject(raw)
                val schema = obj.optInt("schemaVersion", -1)
                if (schema != SCHEMA_VERSION) return@runCatching null
                val bindersArr = obj.optJSONArray("innerAdBinderClasses")
                val binders = if (bindersArr != null) {
                    (0 until bindersArr.length())
                        .mapNotNull { bindersArr.optString(it, "").takeIf { s -> s.isNotEmpty() } }
                } else {
                    emptyList()
                }
                ResolvedSymbols(
                    schemaVersion = schema,
                    fingerprint = obj.optString("fingerprint", ""),
                    source = obj.optString("source", SOURCE_CACHE),
                    scanMs = obj.optLong("scanMs", 0L),
                    scanError = obj.optString("scanError", "").takeIf { it.isNotEmpty() },
                    splashDispatcherClass = obj.optString("splashDispatcherClass", "").takeIf { it.isNotEmpty() },
                    splashGateMethod = MethodRef.fromJson(obj.optJSONObject("splashGateMethod")),
                    innerAdBinderClasses = binders,
                    commentAdEntryMethod = MethodRef.fromJson(obj.optJSONObject("commentAdEntryMethod")),
                    homeMstcRequestMethod = MethodRef.fromJson(obj.optJSONObject("homeMstcRequestMethod")),
                    specialHeaderCloseMethod = MethodRef.fromJson(obj.optJSONObject("specialHeaderCloseMethod")),
                    bluetoothPromoMethod = MethodRef.fromJson(obj.optJSONObject("bluetoothPromoMethod")),
                    dressOpImageGetter = MethodRef.fromJson(obj.optJSONObject("dressOpImageGetter")),
                    feeFrontRunnerClass = obj.optString("feeFrontRunnerClass", "").takeIf { it.isNotEmpty() },
                    pendantTouchMethod = MethodRef.fromJson(obj.optJSONObject("pendantTouchMethod")),
                    listenPromptShowMethod = MethodRef.fromJson(obj.optJSONObject("listenPromptShowMethod")),
                    homeBadgeBindMethod = MethodRef.fromJson(obj.optJSONObject("homeBadgeBindMethod")),
                    homePromoCardPrepareMethod = MethodRef.fromJson(obj.optJSONObject("homePromoCardPrepareMethod")),
                    homeOperationRenderMethod = MethodRef.fromJson(obj.optJSONObject("homeOperationRenderMethod")),
                    rewardQualificationMethod = MethodRef.fromJson(obj.optJSONObject("rewardQualificationMethod")),
                    rewardSubmitMethod = MethodRef.fromJson(obj.optJSONObject("rewardSubmitMethod")),
                )
            }.getOrNull()
        }
    }
}
