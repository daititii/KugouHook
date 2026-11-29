package dev.kugou.kugouhook.runtime

import dev.kugou.kugouhook.BuildConfig
import io.github.libxposed.api.XposedModule

/**
 * 模块构建身份与运行 APK 路径自报。
 *
 * 版本号在编译期由 `module.prop` 注入 [BuildConfig]，冷启动时无需再次解压模块 APK；
 * 同时通过 `module.moduleApplicationInfo.sourceDir` 报告实际加载的 APK 路径，便于排查多包/分身。
 */
internal object ModuleMeta {

    fun ownApkPath(module: XposedModule?): String? {
        runCatching {
            val info = module?.moduleApplicationInfo
            val dir = info?.sourceDir
            if (!dir.isNullOrEmpty() && dir.endsWith(".apk")) return dir
        }

        return runCatching {
            val src = ModuleMeta::class.java.protectionDomain?.codeSource?.location
                ?: return@runCatching null
            val path = java.io.File(src.toURI()).path
            path.takeIf { it.endsWith(".apk") }
        }.getOrNull()
    }

    /** 形如 `v0.1.4 (versionCode=5) apk=/data/app/…/base.apk`。 */
    fun describe(module: XposedModule?): String {
        val apkPath = ownApkPath(module) ?: "unavailable"
        return "v${BuildConfig.VERSION_NAME} (versionCode=${BuildConfig.VERSION_CODE}) apk=$apkPath"
    }
}
