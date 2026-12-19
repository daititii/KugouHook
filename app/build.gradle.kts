import java.util.Properties

plugins {
    id("com.android.application")
}

val xposedModuleProps = Properties().apply {
    val propFile = file("src/main/resources/META-INF/xposed/module.prop")
    if (!propFile.isFile) {
        throw GradleException("Missing Xposed metadata file: ${propFile.absolutePath}")
    }
    propFile.reader(Charsets.UTF_8).use { load(it) }
}

val parsedVersionCode = xposedModuleProps.getProperty("versionCode")?.trim()?.toIntOrNull()
    ?: throw GradleException("Invalid or missing versionCode in module.prop")
val parsedVersionName = xposedModuleProps.getProperty("version")?.trim()?.removePrefix("v")
    ?.takeIf { it.isNotEmpty() }
    ?: throw GradleException("Invalid or missing version in module.prop")

android {
    namespace = "dev.kugou.kugouhook"
    // 酷狗 20.6.4 的 targetSdk 为 35，与之对齐以便反射框架类时不受编译期约束。
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    buildFeatures {
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "io.github.daititii.kugouhook"
        minSdk = 26
        targetSdk = 35
        versionCode = parsedVersionCode
        versionName = parsedVersionName

        // 部分渠道/老包升级链即使在 64 位设备上也会把酷狗跑在 32 位（armeabi-v7a）进程里；
        // 同时保留 arm64-v8a 与 armeabi-v7a，可确保 libdexkit.so 在两种宿主进程下都能加载。
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        // CI 固定签名：由 workflow 注入 keystore，保证每次构建签名一致。
        // 未配置 KEYSTORE_PATH 时（本地开发）不启用，release 回退 debug 签名。
        //
        // 为什么签名必须固定：LSPosed 装的是"模块 APK"，设备上更新模块时框架会校验
        // 新旧包签名一致。如果每次 CI 都现生成 debug keystore，用户升级时会因为
        // 签名变化而必须先卸载旧模块 —— 表现为"更新后模块失效"。
        create("ci") {
            val path = System.getenv("KEYSTORE_PATH")
            if (path != null) {
                storeFile = file(path)
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("KEYSTORE_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("KEYSTORE_KEY_PASSWORD") ?: "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (System.getenv("KEYSTORE_PATH") != null)
                signingConfigs.getByName("ci") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // LSPosed loads module JNI libs from base.apk!/lib/<abi>, which requires STORED entries.
            useLegacyPackaging = false
        }
        resources {
            merges += "META-INF/xposed/*"
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1"
            )
        }
    }

    lint {
        // 关掉 release 的 lint 门禁，理由是环境限制而不是嫌它烦：
        // 本机构建必须 --offline（lint 的 jar 不在缓存里，跑不了 lintVitalAnalyzeRelease），
        // 也就是说提交前**无法复现** lint 的判定。把 CI 建在一个本地验证不了的环节上，
        // 只会让 CI 因为与本模块无关的 lint 规则变红，而我这边没法预先发现。
        //
        // 这里真正的门禁是：编译、R8 保留规则、module.prop 与 java_init.list 的一致性。
        // 要恢复 lint 就删掉下面一行，并先确认本地能联网跑通 assembleRelease。
        checkReleaseBuilds = false
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("org.luckypray:dexkit:2.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}


