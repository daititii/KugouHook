package dev.kugou.kugouhook.targets

import dev.kugou.kugouhook.runtime.ModuleLog
import io.github.libxposed.api.XposedModule
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Modifier

/**
 * 单会话 DexKit 语义扫描器（仅在版本号/APK 指纹首次变化时运行一次）。
 *
 * 原则：
 * - 每条规则独立 `runCatching`，单条失败不拖垮其余结果；
 * - 所有查询只用“接口实现 / 稳定日志字符串 / 精确签名 / 调用拓扑”作为锚点，
 *   且要求命中结果唯一（`singleOrNull`），拒绝模糊猜测或短混淆名兜底。
 */
internal object DexKitScanner {

    fun scan(
        hostApkPath: String,
        module: XposedModule,
        hostDataDir: String?,
        fingerprint: String,
        log: ModuleLog
    ): ResolvedSymbols {
        val startNs = System.nanoTime()
        val result = DexKitLoader.withBridge(hostApkPath, module, hostDataDir, log) { bridge ->
            val splashDispatcher = query("splashDispatcher", log) { scanSplashDispatcher(bridge) }
            val splashGate = query("splashGate", log) { scanSplashGate(bridge) }
            val innerBinders = query("innerAdBinders", log) { scanInnerAdBinders(bridge) }.orEmpty()
            val commentEntry = query("commentAdEntry", log) { scanCommentAdEntry(bridge) }
            val homeMstc = query("homeMstcRequest", log) { scanHomeMstcRequest(bridge) }
            val specialHeader = query("specialHeaderClose", log) { scanSpecialHeaderClose(bridge) }
            val bluetoothPromo = query("bluetoothPromo", log) { scanBluetoothPromo(bridge) }
            val dressGetter = query("dressOpImageGetter", log) { scanDressOpImageGetter(bridge) }
            val feeFrontRunner = query("feeFrontRunner", log) { scanFeeFrontRunner(bridge) }
            val pendantTouch = query("pendantTouch", log) { scanPendantTouch(bridge) }
            val listenPromptShow = query("listenPromptShow", log) {
                scanUniqueStringMethod(bridge, LISTEN_PROMPT_SHOW_ANCHOR)
            }
            val homeBadgeBind = query("homeBadgeBind", log) {
                scanUniqueStringMethod(bridge, HOME_BADGE_BIND_ANCHOR)
            }
            val homePromoCardPrepare = query("homePromoCardPrepare", log) {
                scanUniqueStringMethod(bridge, HOME_PROMO_CARD_ANCHOR)
            }
            val homeOperationRender = query("homeOperationRender", log) {
                scanUniqueStringMethod(bridge, HOME_OPERATION_RENDER_ANCHOR)
            }
            val rewardQualification = query("rewardQualification", log) {
                scanUniqueStringMethod(bridge, KugouTargets.AutoClaim.QUALIFICATION_ANCHOR)
            }
            val rewardSubmit = query("rewardSubmit", log) {
                scanUniqueStringMethod(bridge, KugouTargets.AutoClaim.SUBMIT_REWARD_ANCHOR)
            }

            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000
            ResolvedSymbols(
                fingerprint = fingerprint,
                source = ResolvedSymbols.SOURCE_DEXKIT,
                scanMs = elapsedMs,
                splashDispatcherClass = splashDispatcher,
                splashGateMethod = splashGate,
                innerAdBinderClasses = innerBinders,
                commentAdEntryMethod = commentEntry,
                homeMstcRequestMethod = homeMstc,
                specialHeaderCloseMethod = specialHeader,
                bluetoothPromoMethod = bluetoothPromo,
                dressOpImageGetter = dressGetter,
                feeFrontRunnerClass = feeFrontRunner,
                pendantTouchMethod = pendantTouch,
                listenPromptShowMethod = listenPromptShow,
                homeBadgeBindMethod = homeBadgeBind,
                homePromoCardPrepareMethod = homePromoCardPrepare,
                homeOperationRenderMethod = homeOperationRender,
                rewardQualificationMethod = rewardQualification,
                rewardSubmitMethod = rewardSubmit
            )
        }

        return result.getOrElse { failure ->
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000
            val msg = "${failure.javaClass.simpleName}: ${failure.message.orEmpty()}"
            log.warn("dexkit scan aborted: $msg")
            ResolvedSymbols(
                fingerprint = fingerprint,
                source = ResolvedSymbols.SOURCE_ERROR,
                scanMs = elapsedMs,
                scanError = msg
            )
        }
    }

    private inline fun <T> query(name: String, log: ModuleLog, block: () -> T?): T? {
        return runCatching(block).onFailure {
            log.warn("dexkit query '$name' failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    private fun scanSplashDispatcher(bridge: DexKitBridge): String? {
        val matches = bridge.findClass(
            FindClass.create().matcher(
                ClassMatcher.create().addInterface(KugouTargets.Splash.LISTENER)
            )
        ).filter { cls ->
            !Modifier.isAbstract(cls.modifiers) &&
                !cls.name.startsWith("com.tencentmusic.ad.") &&
                cls.name != KugouTargets.Splash.NAME_SPLASH_LISTENER
        }
        return matches.singleOrNull()?.name
    }

    private fun scanSplashGate(bridge: DexKitBridge): MethodRef? {
        val agentMethods = bridge.getClassData(KugouTargets.Splash.BASE_SPLASH_UNIT_AGENT)
            ?.methods.orEmpty()
        val anchorMethods = agentMethods.filter { method ->
            method.usingStrings.any { it == KugouTargets.Splash.KG_INNER_SPLASH_ANCHOR }
        }
        val candidateHelpers = anchorMethods.asSequence()
            .flatMap { it.invokes.asSequence() }
            .filter { inv ->
                Modifier.isStatic(inv.modifiers) &&
                    inv.returnTypeName == "boolean" &&
                    inv.paramTypeNames == listOf(KugouTargets.Splash.SPLASH_V4) &&
                    inv.declaredClassName != KugouTargets.Splash.BASE_SPLASH_UNIT_AGENT
            }
            .map { it.declaredClassName }
            .distinct()
            .toList()

        val found = ArrayList<MethodRef>()
        for (helperName in candidateHelpers) {
            val helperMethods = bridge.getClassData(helperName)?.methods.orEmpty()
                .filter { m ->
                    Modifier.isStatic(m.modifiers) &&
                        m.returnTypeName == "boolean" &&
                        m.paramTypeNames == listOf(KugouTargets.Splash.SPLASH_V4)
                }
            val helperDescriptors = helperMethods.map { it.descriptor }.toSet()
            // 内容总闸门被同类的其它 3 个静态开关方法（i/m/n）直接调用，特征极稳定。
            val hubGates = helperMethods.filter { target ->
                val callers = helperMethods.count { caller ->
                    caller.descriptor != target.descriptor &&
                        caller.invokes.any { inv -> inv.descriptor == target.descriptor }
                }
                helperDescriptors.size >= 3 && callers >= 2
            }
            if (hubGates.size == 1) {
                found += hubGates.single().toRef()
            }
        }
        return found.singleOrNull()
    }

    private fun scanInnerAdBinders(bridge: DexKitBridge): List<String> {
        val interfaces = listOf(
            KugouTargets.FeedAd.LOAD_GDT_AD_CALLBACK,
            KugouTargets.FeedAd.INNER_AD_LOAD_FINISH_CALLBACK
        )
        val out = LinkedHashSet<String>()
        for (iface in interfaces) {
            val matches = bridge.findClass(
                FindClass.create()
                    .searchPackages(KugouTargets.FeedAd.BINDER_PACKAGE)
                    .matcher(ClassMatcher.create().addInterface(iface))
            ).filter { !Modifier.isAbstract(it.modifiers) }
            matches.singleOrNull()?.let { out += it.name }
        }
        return out.toList()
    }

    private fun scanCommentAdEntry(bridge: DexKitBridge): MethodRef? {
        val methods = bridge.getClassData(KugouTargets.CommentAd.HOST)?.methods.orEmpty()
        return methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.paramCount == 0 &&
                m.returnTypeName == "void" &&
                m.usingStrings.any { it.contains(KugouTargets.CommentAd.NO_SHOW_AD_ANCHOR) }
        }.singleOrNull()?.toRef()
    }

    private fun scanHomeMstcRequest(bridge: DexKitBridge): MethodRef? {
        val methods = bridge.getClassData(KugouTargets.HomePromo.HOME_MSTC_HELPER)?.methods.orEmpty()
        return methods.filter { m ->
            Modifier.isStatic(m.modifiers) &&
                m.paramTypeNames == listOf("int") &&
                m.returnTypeName == "void" &&
                m.usingStrings.any { it.contains(KugouTargets.HomePromo.MSTC_REQUEST_ANCHOR) }
        }.singleOrNull()?.toRef()
    }

    private fun scanSpecialHeaderClose(bridge: DexKitBridge): MethodRef? {
        val methods = bridge.getClassData(KugouTargets.PlayerPromo.SPECIAL_HEADER_MANAGER)?.methods.orEmpty()
        return methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.paramCount == 0 &&
                m.returnTypeName == "boolean" &&
                m.usingStrings.any { it == KugouTargets.PlayerPromo.SPECIAL_HEADER_CLOSE_KEY }
        }.singleOrNull()?.toRef()
    }

    private fun scanBluetoothPromo(bridge: DexKitBridge): MethodRef? {
        val methods = bridge.getClassData(KugouTargets.PlayerPromo.BT_AGGREGATION_MGR)?.methods.orEmpty()
        return methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.paramTypeNames == listOf("java.lang.String") &&
                m.returnTypeName == "void" &&
                m.usingStrings.any { it.contains(KugouTargets.PlayerPromo.BT_REQUEST_ANCHOR) }
        }.singleOrNull()?.toRef()
    }

    private fun scanDressOpImageGetter(bridge: DexKitBridge): MethodRef? {
        val methods = bridge.getClassData(KugouTargets.MinePromo.DRESS_EXPIRE_PREFS)?.methods.orEmpty()
        return methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.paramCount == 0 &&
                m.returnTypeName == "java.lang.String" &&
                m.usingStrings.any { it == KugouTargets.MinePromo.DRESS_OP_IMAGE_KEY }
        }.singleOrNull()?.toRef()
    }

    private fun scanFeeFrontRunner(bridge: DexKitBridge): String? {
        val matches = bridge.findClass(
            FindClass.create()
                .searchPackages(KugouTargets.PlayerPromo.FEE_FRONT_PACKAGE)
                .matcher(
                    ClassMatcher.create()
                        .addInterface("java.lang.Runnable")
                        .usingStrings(listOf(KugouTargets.PlayerPromo.FEE_FRONT_START_VIP_ACTION))
                )
        ).filter { !Modifier.isAbstract(it.modifiers) }
        return matches.singleOrNull()?.name
    }

    private fun scanPendantTouch(bridge: DexKitBridge): MethodRef? {
        val methods = bridge.getClassData(KugouTargets.PlayerPromo.PLAYER_PENDANT)?.methods.orEmpty()
        return methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.paramCount == 0 &&
                m.returnTypeName == "void" &&
                m.invokes.any { it.methodName == "setOnTouchListener" }
        }.singleOrNull()?.toRef()
    }

    /**
     * 按「方法体引用了某条全 DEX 唯一的字符串」定位方法。
     *
     * 这些字符串是宿主自己的日志 tag / 固定文案，跨版本基本稳定；
     * 命中数必须恰好为 1，否则视为不可靠直接放弃（宁可丢一条，不误挂）。
     */
    private fun scanUniqueStringMethod(bridge: DexKitBridge, anchor: String): MethodRef? =
        bridge.findMethod(
            FindMethod.create().matcher(MethodMatcher.create().usingStrings(anchor))
        ).singleOrNull()?.toRef()

    /** 以下锚点均在 20.6.4 / 20.8.8 两个 APK 上实测唯一。 */
    private const val LISTEN_PROMPT_SHOW_ANCHOR = "show type:"
    private const val HOME_BADGE_BIND_ANCHOR = "NameplateContainer updateView"
    private const val HOME_PROMO_CARD_ANCHOR = "prepareShow cardview"
    private const val HOME_OPERATION_RENDER_ANCHOR = "renderOperationAd"

    private fun MethodData.toRef(): MethodRef =
        MethodRef(declaredClassName, methodName, paramTypeNames)
}
