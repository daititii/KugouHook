package dev.kugou.kugouhook.targets

import dev.kugou.kugouhook.runtime.ModuleLog
import io.github.libxposed.api.XposedModule
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindField
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.FieldMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.result.FieldData
import org.luckypray.dexkit.result.FieldUsingType
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Modifier

/**
 * 单会话 DexKit 语义扫描器（仅在版本号/APK 指纹首次变化时运行一次）。
 *
 * 原则：
 * - 每条规则独立 `runCatching`，单条失败不拖垮其余结果；
 * - 所有查询只用“接口实现 / 稳定日志字符串 / 精确签名 / 字段类型 / 调用拓扑”作为锚点，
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
            val listenPromptShowData = query("listenPromptShow", log) {
                scanUniqueStringMethodData(bridge, LISTEN_PROMPT_SHOW_ANCHOR)
            }
            val listenPromptShow = listenPromptShowData?.toRef()
            val listenPromptRootFieldData = query("listenPromptRootField", log) {
                scanListenPromptRootField(listenPromptShowData)
            }
            val listenPromptRootField = listenPromptRootFieldData?.toRef()
            val listenPromptBind = query("listenPromptBind", log) {
                scanListenPromptBind(bridge, listenPromptRootFieldData)
            }
            val homeBadgeBind = query("homeBadgeBind", log) {
                scanUniqueStringMethod(bridge, HOME_BADGE_BIND_ANCHOR)
            }
            val homeBadgeGetter = query("homeBadgeGetter", log) { scanHomeBadgeGetter(bridge) }
            val homePromoCardPrepare = query("homePromoCardPrepare", log) {
                scanUniqueStringMethod(bridge, HOME_PROMO_CARD_ANCHOR)
            }
            val homeOperationRenderData = query("homeOperationRender", log) {
                scanUniqueStringMethodData(bridge, HOME_OPERATION_RENDER_ANCHOR)
            }
            val homeOperationRender = homeOperationRenderData?.toRef()
            val homeOperationSlotField = query("homeOperationSlotField", log) {
                scanHomeOperationSlotField(homeOperationRenderData)
            }
            val rewardQualification = query("rewardQualification", log) {
                scanUniqueStringMethod(bridge, KugouTargets.AutoClaim.QUALIFICATION_ANCHOR)
            }
            val rewardSubmit = query("rewardSubmit", log) {
                scanUniqueStringMethod(bridge, KugouTargets.AutoClaim.SUBMIT_REWARD_ANCHOR)
            }
            val homeFreeListenAdd = query("homeFreeListenAdd", log) {
                scanHomeFreeListenAdd(bridge)
            }
            val vipContactShow = query("vipContactShow", log) {
                scanVipContactShow(bridge)
            }
            val homeKingKongUpdate = query("homeKingKongUpdate", log) {
                scanUniqueStringMethod(bridge, HOME_KINGKONG_UPDATE_ANCHOR)
            }
            val mineLinkLoad = query("mineLinkLoad", log) {
                scanUniqueStringMethod(bridge, MINE_LINK_LOAD_ANCHOR)
            }
            val playerMedalShow = query("playerMedalShow", log) {
                scanUniqueStringMethod(bridge, PLAYER_MEDAL_SHOW_ANCHOR)
            }
            val homeFeedItemDecor = query("homeFeedItemDecor", log) {
                scanHomeFeedItemDecor(bridge)
            }
            val favBannerCarousel = query("favBannerCarousel", log) {
                scanUniqueStringMethod(bridge, FAV_BANNER_CAROUSEL_ANCHOR)
                    ?.takeIf {
                        it.paramTypes.size in 1..2 &&
                            it.paramTypes.firstOrNull() == "java.util.List"
                    }
            }
            val favAgentAb = query("favAgentAb", log) {
                scanUniqueStringMethod(bridge, FAV_AGENT_AB_ANCHOR)
                    ?.takeIf { it.paramTypes.isEmpty() }
            }
            val favBannerSetup = query("favBannerSetup", log) {
                scanFavBannerSetup(bridge)
            }
            val mineHeaderBindData = query("mineHeaderBind", log) { scanMineHeaderBind(bridge) }
            val mineHeaderBind = mineHeaderBindData?.toRef()
            val mineBadgeField = query("mineBadgeField", log) {
                scanMineBadgeField(bridge, mineHeaderBindData?.declaredClassName)
            }
            val audiobookBind = query("audiobookBind", log) { scanAudiobookBind(bridge) }
            val mineFreeListenTile = query("mineFreeListenTile", log) { scanMineFreeListenTile(bridge) }
            val mineFreeListenBind = mineFreeListenTile?.first
            val mineFreeListenInit = mineFreeListenTile?.second
            val queueBannerPair = query("queueBanner", log) { scanQueueBanner(bridge) }
            val queueBannerUpdate = queueBannerPair?.first
            val queueBannerField = queueBannerPair?.second
            val playbarTrialPair = query("playbarTrial", log) { scanPlaybarTrial(bridge) }
            val playbarTrialMethod = playbarTrialPair?.first
            val playbarTrialField = playbarTrialPair?.second
            val updateManagerClass = query("updateManagerClass", log) { scanUpdateManagerClass(bridge) }
            val singerDetailViewClass = query("singerDetailViewClass", log) { scanSingerDetailViewClass(bridge) }
            val fxNotificationShow = query("fxNotificationShow", log) {
                scanUniqueStringMethod(bridge, FX_NOTIFICATION_SHOW_ANCHOR)
                    ?.takeIf { it.paramTypes.size == 3 }
            }
            val perfModeGuideRender = query("perfModeGuideRender", log) {
                scanPerfModeGuideRender(bridge)
            }
            val tabCustomTabsFilter = query("tabCustomTabsFilter", log) {
                scanTabCustomTabsFilter(bridge)
            }
            val tabCustomizedQuery = query("tabCustomizedQuery", log) {
                scanTabCustomizedQuery(bridge)
            }
            val vipOverdueDialogShow = query("vipOverdueDialogShow", log) {
                scanUniqueStringMethod(bridge, VIP_OVERDUE_DIALOG_ANCHOR)
                    ?.takeIf { it.paramTypes.size == 2 }
            }
            val videoVipSubmit = query("videoVipSubmit", log) {
                scanVideoVipSubmit(bridge)
            }
            val videoVipExchangeClass = query("videoVipExchangeClass", log) {
                scanVideoVipExchangeClass(bridge)
            }
            val vipQualityGuideShow = query("vipQualityGuideShow", log) {
                scanUniqueStringMethod(bridge, VIP_QUALITY_GUIDE_ANCHOR)
                    ?.takeIf { it.paramTypes.size == 2 }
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
                rewardSubmitMethod = rewardSubmit,
                homeFreeListenAddMethod = homeFreeListenAdd,
                vipContactShowMethod = vipContactShow,
                homeKingKongUpdateMethod = homeKingKongUpdate,
                mineLinkLoadMethod = mineLinkLoad,
                playerMedalShowMethod = playerMedalShow,
                homeFeedItemDecorMethod = homeFeedItemDecor,
                favBannerCarouselMethod = favBannerCarousel,
                favAgentAbMethod = favAgentAb,
                favBannerSetupMethod = favBannerSetup,
                homeBadgeGetterMethod = homeBadgeGetter,
                homeOperationSlotField = homeOperationSlotField,
                mineHeaderBindMethod = mineHeaderBind,
                mineBadgeField = mineBadgeField,
                audiobookBindMethod = audiobookBind,
                mineFreeListenBindMethod = mineFreeListenBind,
                mineFreeListenInitMethod = mineFreeListenInit,
                queueBannerUpdateMethod = queueBannerUpdate,
                queueBannerField = queueBannerField,
                playbarTrialMethod = playbarTrialMethod,
                playbarTrialField = playbarTrialField,
                listenPromptRootField = listenPromptRootField,
                listenPromptBindMethod = listenPromptBind,
                updateManagerClass = updateManagerClass,
                singerDetailViewClass = singerDetailViewClass,
                fxNotificationShowMethod = fxNotificationShow,
                perfModeGuideRenderMethod = perfModeGuideRender,
                tabCustomTabsFilterMethod = tabCustomTabsFilter,
                tabCustomizedQueryMethod = tabCustomizedQuery,
                vipOverdueDialogShowMethod = vipOverdueDialogShow,
                videoVipSubmitMethod = videoVipSubmit,
                videoVipExchangeClass = videoVipExchangeClass,
                vipQualityGuideShowMethod = vipQualityGuideShow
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
        val result = runCatching(block).onFailure {
            log.warn("dexkit query '$name' failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
        // 未命中必须留痕：只记异常时，宿主升级后 `resolved=37/40` 不会告诉你少了哪三项，
        // 只能靠比对缓存 JSON 反推。这里把名字直接打出来，退化点一眼可见。
        if (result == null) log.warn("dexkit query '$name' unresolved")
        return result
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
            KugouTargets.FeedAd.LOAD_TME_AD_CALLBACK,
            KugouTargets.FeedAd.LOAD_TME_AUTO_AD_CALLBACK,
            KugouTargets.FeedAd.LOAD_MULTI_BANNER_AD_CALLBACK,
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
        val oneshotBinder = bridge.findMethod(
            FindMethod.create()
                .searchPackages(KugouTargets.FeedAd.BINDER_PACKAGE)
                .matcher(
                    MethodMatcher.create()
                        .returnType(KugouTargets.FeedAd.ONESHOT_VIEW_HOLDER)
                        .paramTypes("android.view.LayoutInflater", "android.view.ViewGroup")
                )
        ).filter { !Modifier.isAbstract(it.modifiers) && !Modifier.isStatic(it.modifiers) }
            .map { it.declaredClassName }
            .distinct()
            .singleOrNull()
        oneshotBinder?.let { out += it }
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

    private fun scanHomeFreeListenAdd(bridge: DexKitBridge): MethodRef? {
        val methods = bridge.getClassData(HEADER_LAYOUT_CLASS)?.methods.orEmpty()
        return methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.paramCount == 0 &&
                m.returnTypeName == "void" &&
                m.usingStrings.any { it == FREE_LISTEN_TEXT }
        }.singleOrNull()?.toRef()
    }

    private fun scanVipContactShow(bridge: DexKitBridge): MethodRef? =
        bridge.findMethod(
            FindMethod.create()
                .searchPackages(VIP_CONTACT_PACKAGE)
                .matcher(MethodMatcher.create().usingStrings(VIP_CONTACT_SHOW_ANCHOR))
        ).filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnTypeName == "boolean" &&
                m.paramTypeNames == listOf(VIP_CONTACT_PARAM_CLASS)
        }.singleOrNull()?.toRef()

    private fun scanHomeBadgeGetter(bridge: DexKitBridge): MethodRef? {
        val refreshMethod = bridge.findMethod(
            FindMethod.create()
                .searchPackages(KugouTargets.FeedAd.BINDER_PACKAGE)
                .matcher(MethodMatcher.create().usingStrings(NAMEPLATE_REFRESH_ANCHOR))
        ).singleOrNull() ?: return null
        return refreshMethod.invokes.filter { inv ->
            inv.declaredClassName == KugouTargets.HomePromo.HOME_QUICK_HOLDER &&
                !Modifier.isStatic(inv.modifiers) &&
                inv.paramCount == 0 &&
                inv.returnTypeName == PLATE_IMAGE_VIEW
        }.distinctBy { it.descriptor }.singleOrNull()?.toRef()
    }

    private fun scanHomeOperationSlotField(renderData: MethodData?): FieldRef? =
        renderData?.usingFields.orEmpty()
            .filter {
                it.usingType == FieldUsingType.Write &&
                    it.field.declaredClassName == KugouTargets.HomePromo.HOME_QUICK_HOLDER &&
                    !Modifier.isStatic(it.field.modifiers) &&
                    it.field.typeName == "android.widget.LinearLayout"
            }
            .map { it.field }
            .distinctBy { it.descriptor }
            .singleOrNull()
            ?.toRef()

    private fun scanMineHeaderBind(bridge: DexKitBridge): MethodData? =
        bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create()
                    .usingStrings(listOf("mUserInfoHelper", "mPendantMgr"), StringMatchType.Equals)
                    .returnType("void")
                    .paramCount(3)
            )
        ).filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.paramTypeNames.size == 3 &&
                m.paramTypeNames[0] == "android.view.View" &&
                m.paramTypeNames[1] == KugouTargets.MinePromo.USER_INFO_HELPER
        }.singleOrNull()

    private fun scanMineBadgeField(bridge: DexKitBridge, ownerClassName: String?): FieldRef? {
        if (ownerClassName.isNullOrBlank()) return null
        val methods = bridge.getClassData(ownerClassName)?.methods.orEmpty()
        val soloFields = methods.mapNotNull { m ->
            val used = m.usingFields
                .map { it.field }
                .filter {
                    it.declaredClassName == ownerClassName &&
                        !Modifier.isStatic(it.modifiers) &&
                        it.typeName == PLATE_IMAGE_VIEW
                }
                .distinctBy { it.descriptor }
            if (used.size == 1) used.single() else null
        }.distinctBy { it.descriptor }
        return soloFields.singleOrNull()?.toRef()
    }

    private fun scanAudiobookBind(bridge: DexKitBridge): MethodRef? =
        bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create().usingStrings(AUDIOBOOK_BIND_ANCHOR)
            )
        ).filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnTypeName == "void" &&
                m.paramCount == 1
        }.singleOrNull()?.toRef()

    private fun scanMineFreeListenTile(bridge: DexKitBridge): Pair<MethodRef, MethodRef?>? {
        val tileName = bridge.findField(
            FindField.create()
                .searchPackages(MINE_TILE_PACKAGE)
                .matcher(FieldMatcher.create().type(ALL_DAY_PROGRESS_VIEW))
        ).map { it.declaredClassName }.distinct().singleOrNull() ?: return null
        val tileCls = bridge.getClassData(tileName) ?: return null
        val bind = tileCls.methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnTypeName == "void" &&
                m.paramCount == 1 &&
                m.usingStrings.any { it == FREE_LISTEN_TEXT }
        }.singleOrNull()?.toRef() ?: return null
        val init = tileCls.methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnTypeName == "void" &&
                m.paramTypeNames == listOf("android.view.View") &&
                m.usingFields.any { u ->
                    u.usingType == FieldUsingType.Write &&
                        u.field.declaredClassName == tileName &&
                        u.field.typeName == ALL_DAY_PROGRESS_VIEW
                }
        }.singleOrNull()?.toRef()
        return bind to init
    }

    private fun scanQueueBanner(bridge: DexKitBridge): Pair<MethodRef, FieldRef>? {
        val methods = bridge.getClassData(KugouTargets.PlayerPromo.QUEUE_LAYOUT)?.methods.orEmpty()
        val updateData = methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnTypeName == "void" &&
                m.paramTypeNames == listOf("boolean") &&
                m.invokes.any {
                    it.declaredClassName == KGUI_RELATIVE_LAYOUT &&
                        (it.methodName == "setCorner" || it.methodName == "setCornerRadius")
                }
        }.singleOrNull() ?: return null
        val bannerField = updateData.usingFields
            .map { it.field }
            .filter {
                it.declaredClassName == KugouTargets.PlayerPromo.QUEUE_LAYOUT &&
                    !Modifier.isStatic(it.modifiers) &&
                    it.typeName == "android.view.View"
            }
            .distinctBy { it.descriptor }
            .singleOrNull()
            ?.toRef() ?: return null
        return updateData.toRef() to bannerField
    }

    private fun scanPlaybarTrial(bridge: DexKitBridge): Pair<MethodRef, FieldRef>? {
        val cls = bridge.findClass(
            FindClass.create().searchPackages(PLAYBAR_PACKAGE)
        ).filter { c ->
            !Modifier.isAbstract(c.modifiers) &&
                c.fields.any { !Modifier.isStatic(it.modifiers) && it.typeName == "android.widget.PopupWindow" } &&
                c.fields.any { !Modifier.isStatic(it.modifiers) && it.typeName == SINGLE_LINE_LYRIC_VIEW }
        }.singleOrNull() ?: return null
        val trialData = cls.methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnTypeName == "boolean" &&
                m.paramTypeNames == listOf("long", "long", "long")
        }.singleOrNull() ?: return null
        val trialField = trialData.usingFields
            .map { it.field }
            .filter {
                it.declaredClassName == cls.name &&
                    !Modifier.isStatic(it.modifiers) &&
                    it.typeName == "android.widget.TextView"
            }
            .distinctBy { it.descriptor }
            .singleOrNull()
            ?.toRef() ?: return null
        return trialData.toRef() to trialField
    }

    /**
     * 迷你播放栏上方提示条的根容器字段。
     *
     * 判据是「`show type:` 方法实际读取的那个 View 系字段」，**不能写死 `android.view.View`**：
     * 实测三版同一字段（都叫 `c`，但字段名不参与判据）的类型漂移过 ——
     * 20.6.4 / 20.8.8 是 `android.view.View`，20.9.2 变成 `android.view.ViewGroup`。
     * 旧规则按类型精确等于 `View` 过滤，在 20.9.2 上过滤后为空，于是 `rootField=null`
     * 并级联让 bind 也解析失败，一次丢三条 hook。
     *
     * 放宽到 `View` 或 `ViewGroup` 后仍然唯一：show 方法里只有这一个 View 系字段被读。
     */
    private fun scanListenPromptRootField(showData: MethodData?): FieldData? =
        showData?.usingFields.orEmpty()
            .map { it.field }
            .filter {
                it.declaredClassName == KugouTargets.PlayerPromo.LISTEN_PROMPT_DELEGATE &&
                    !Modifier.isStatic(it.modifiers) &&
                    it.typeName in LISTEN_PROMPT_ROOT_TYPES
            }
            .distinctBy { it.descriptor }
            .singleOrNull()

    private fun scanListenPromptBind(bridge: DexKitBridge, rootField: FieldData?): MethodRef? {
        if (rootField == null) return null
        val methods = bridge.getClassData(KugouTargets.PlayerPromo.LISTEN_PROMPT_DELEGATE)?.methods.orEmpty()
        return methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnTypeName == "void" &&
                m.paramTypeNames == listOf("android.view.View") &&
                m.usingFields.any { u ->
                    u.usingType == FieldUsingType.Write && u.field.descriptor == rootField.descriptor
                }
        }.singleOrNull()?.toRef()
    }

    private fun scanUpdateManagerClass(bridge: DexKitBridge): String? {
        val candidates = bridge.findMethod(
            FindMethod.create()
                .searchPackages(UPGRADE_PACKAGE)
                .matcher(MethodMatcher.create().usingStrings(UPDATE_PROMPT_ANCHOR))
        ).map { it.declaredClassName }.distinct()
        return candidates.filter { clsName ->
            bridge.getClassData(clsName)?.methods.orEmpty().any { m ->
                !Modifier.isStatic(m.modifiers) &&
                    m.returnTypeName == "void" &&
                    m.paramCount == 3 &&
                    m.paramTypeNames[0] == "android.app.Activity" &&
                    m.paramTypeNames[2] == "boolean"
            }
        }.singleOrNull()
    }

    private fun scanSingerDetailViewClass(bridge: DexKitBridge): String? =
        bridge.findMethod(
            FindMethod.create()
                .searchPackages(SINGER_DETAIL_VIEW_PACKAGE)
                .matcher(MethodMatcher.create().usingStrings(SINGER_PAGE_BANNER_ANCHOR))
        ).map { it.declaredClassName }.distinct().singleOrNull()

    /**
     * 首页推荐流的间距装饰（20.6.4 `k4` / 20.8.8 `t4` / 20.9.2 `q5`）。
     *
     * 两条判据按顺序尝试，都要求唯一命中：
     *
     * 1. **结构判据（优先）**：`com.kugou.android.app.newtingtab` 包内**同时声明**
     *    `getItemOffsets` 与 `onDrawOver` 的类。20.8.8 起该装饰多了吸顶阴影绘制，
     *    实测 20.8.8 / 20.9.2 各只命中一个类（`t4` / `q5`）。
     * 2. **字符串判据（回退）**：`"TingRecMainMultiAdapter"` + 方法名 `getItemOffsets`。
     *    20.6.4 的 `k4` 没有 `onDrawOver`，结构判据在审计基线上必然落空，必须靠这条兜底。
     *
     * 之所以不再把字符串判据当首选：20.9.2 起适配器类被整体重命名，该串只剩在日志与
     * 一处 cast 里，`getClassData` 取不到类，规则会静默失配（实测 20.9.2 上
     * `resolved=37/40` 的其中一项就是它）。
     */
    private fun scanHomeFeedItemDecor(bridge: DexKitBridge): MethodRef? {
        val structural = bridge.findClass(
            FindClass.create().searchPackages(HOME_FEED_PACKAGE)
        ).filter { cls ->
            val names = cls.methods.map { it.methodName }.toSet()
            "getItemOffsets" in names && "onDrawOver" in names
        }.singleOrNull()
            ?.methods
            ?.filter { it.methodName == "getItemOffsets" }
            ?.singleOrNull()
            ?.toRef()
        if (structural != null) return structural

        return bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create().usingStrings(HOME_FEED_DECOR_ANCHOR)
            )
        ).filter { it.methodName == "getItemOffsets" }.singleOrNull()?.toRef()
    }

    private fun scanFavBannerSetup(bridge: DexKitBridge): MethodRef? {
        val owner = bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create().usingStrings(FAV_RADAR_BANNER_ANCHOR)
            )
        ).singleOrNull()?.declaredClass ?: return null
        return owner.methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnTypeName == "void" &&
                m.paramTypeNames == listOf(KugouTargets.PlayerPromo.FEE_STRENGTHEN_BAR_VIEW, "boolean")
        }.singleOrNull()?.toRef()
    }

    /**
     * 按「方法体引用了某条全 DEX 唯一的字符串」定位方法。
     *
     * 这些字符串是宿主自己的日志 tag / 固定文案，跨版本基本稳定；
     * 命中数必须恰好为 1，否则视为不可靠直接放弃（宁可丢一条，不误挂）。
     */
    private fun scanUniqueStringMethodData(bridge: DexKitBridge, anchor: String): MethodData? =
        bridge.findMethod(
            FindMethod.create().matcher(MethodMatcher.create().usingStrings(anchor))
        ).singleOrNull()

    /**
     * 首页「听歌性能模式」引导条渲染入口。
     *
     * 锚点串 `"关闭提示"` 是关闭按钮的 contentDescription 默认值，但它同时是若干埋点长串的子串，
     * 所以必须用 `StringMatchType.Equals` 精确匹配；再限定在 `com.kugou.android.app.performance`
     * 包内、非静态、返回 `void` 且第 2 参为 `boolean`，避免宿主新增同类文案后撞车。
     */
    private fun scanPerfModeGuideRender(bridge: DexKitBridge): MethodRef? =
        bridge.findMethod(
            FindMethod.create()
                .searchPackages(PERF_MODE_PACKAGE)
                .matcher(
                    MethodMatcher.create()
                        .usingStrings(listOf(PERF_MODE_GUIDE_ANCHOR), StringMatchType.Equals)
                        .returnType("void")
                        .paramCount(2)
                )
        ).filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.paramTypeNames.getOrNull(1) == "boolean"
        }.singleOrNull()?.toRef()

    private fun scanUniqueStringMethod(bridge: DexKitBridge, anchor: String): MethodRef? =
        scanUniqueStringMethodData(bridge, anchor)?.toRef()

    /**
     * 首页顶部栏目「服务端 is_custom 列表」筛选函数（20.9.4 `...tabting.x.manager.s0#b(List, boolean)`）。
     *
     * 无稳定字符串可锚：`TingTabManager.R1` 的 v20 分支把响应栏目列表和「用户是否已自定义」
     * 传给这个纯函数，按 isCustom∈{1,2} / status==1 挑出可写回的栏目。全 APK 里 `(List, boolean)
     * → List` 的方法有 26 个，但在 `...tabting.x.manager` 包内只有这一个（且全 DEX 只有 R1 调用它）。
     */
    private fun scanTabCustomTabsFilter(bridge: DexKitBridge): MethodRef? =
        bridge.findMethod(
            FindMethod.create()
                .searchPackages(TAB_CONFIG_MANAGER_PACKAGE)
                .matcher(
                    MethodMatcher.create()
                        .returnType("java.util.List")
                        .paramCount(2)
                )
        ).filter { m ->
            Modifier.isStatic(m.modifiers) &&
                m.returnTypeName == "java.util.List" &&
                m.paramTypeNames == listOf("java.util.List", "boolean")
        }.singleOrNull()?.toRef()

    /**
     * `TingTabManager` 上「用户是否已自定义顶部栏目」的公开判定方法（22.0.0 `p2()` / 22.0.2 `w2()`）。
     *
     * 按两跳关系定位：先找读取 `"KEY_IS_CUSTOMER"` 的私有无参 `boolean` helper（`F0`/`G0`），
     * 再取调用它的唯一 `public` 无参 `boolean` 方法（避免私有 helper 或返回枚举对象的方法撞车）。
     */
    private fun scanTabCustomizedQuery(bridge: DexKitBridge): MethodRef? {
        val cls = bridge.getClassData(TAB_MANAGER_CLASS) ?: return null
        val keyHelpers = cls.methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                Modifier.isPrivate(m.modifiers) &&
                m.returnTypeName == "boolean" &&
                m.paramCount == 0 &&
                m.usingStrings.any { it == TAB_IS_CUSTOMER_KEY }
        }.map { it.descriptor }.toSet()
        if (keyHelpers.isEmpty()) return null
        return cls.methods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                Modifier.isPublic(m.modifiers) &&
                m.returnTypeName == "boolean" &&
                m.paramCount == 0 &&
                m.invokes.any { it.descriptor in keyHelpers }
        }.singleOrNull()?.toRef()
    }

    /**
     * 福利页「看视频必领1天会员」(taskid=2238) 的发奖提交方法。
     *
     * 锚点 `"support_more_count"` 在 22009 / 22029 上都只被一个方法引用
     * （22009 `v72.a#g(long, JSONObject)`，22029 `l32.a#g(long, JSONObject)`）；
     * 同类的 `#f` 还含 `support_sub_ad_count`，不含本串，所以不会撞车。
     * 结构上再要求「静态 + 两参 + 返回 MusicalNoteTaskRewardResult」兜底。
     */
    private fun scanVideoVipSubmit(bridge: DexKitBridge): MethodRef? =
        bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create().usingStrings(KugouTargets.VideoVipCard.SUBMIT_ANCHOR)
            )
        ).filter { m ->
            Modifier.isStatic(m.modifiers) &&
                m.paramCount == 2 &&
                m.paramTypeNames[0] == "long" &&
                m.paramTypeNames[1] == "org.json.JSONObject" &&
                m.returnTypeName == "com.kugou.android.musicalnote.entity.MusicalNoteTaskRewardResult"
        }.singleOrNull()?.toRef()

    /**
     * 福利页 1 天会员兑换协议类（22009 `x20.a`，22029 `z00.a`）。
     *
     * 锚点是完整 URL 字面量 `gateway.kugou.com/mstc/musicsymbol/v1/gift/excharge`，
     * 它只出现在兑换协议的 `c()`（返回 `String[]`、无参）里；取声明类即得协议类。
     * 不用配置键串做锚点，是因为配置键在 `&lt;clinit&gt;` 里，DexKit 对静态构造方法的
     * usingStrings 命中不稳定。
     */
    private fun scanVideoVipExchangeClass(bridge: DexKitBridge): String? =
        bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create()
                    .usingStrings(KugouTargets.VideoVipCard.EXCHANGE_URL_ANCHOR)
                    .paramCount(0)
            )
        ).map { it.declaredClassName }.distinct().singleOrNull()

    /** 以下锚点均在 20.6.4 / 20.8.8 两个 APK 上实测唯一（20.8.8 新增特性除外）。 */
    private const val HEADER_LAYOUT_CLASS = "com.kugou.android.app.newtingtab.widget.TingRecCardHeaderLayout"
    private const val FREE_LISTEN_TEXT = "免费听"
    private const val VIP_CONTACT_PACKAGE = "com.kugou.framework.musicfees.vip.contact"
    private const val VIP_CONTACT_PARAM_CLASS = "com.kugou.framework.musicfees.vip.contact.IParam"
    private const val VIP_CONTACT_SHOW_ANCHOR = "showContact must in main thread!"
    private const val HOME_KINGKONG_UPDATE_ANCHOR = "updateHomeKingKongGuessYouLikeAd step2"
    private const val MINE_LINK_LOAD_ANCHOR = "load start force:"
    private const val PLAYER_MEDAL_SHOW_ANCHOR = "isShow 未打开播放页，不显示"
    private const val HOME_FEED_DECOR_ANCHOR = "TingRecMainMultiAdapter"
    private const val HOME_FEED_PACKAGE = "com.kugou.android.app.newtingtab"

    /** 提示条根容器的合法类型：20.9.2 起由 `View` 变为 `ViewGroup`，两者都要认。 */
    private val LISTEN_PROMPT_ROOT_TYPES = setOf("android.view.View", "android.view.ViewGroup")
    private const val FAV_BANNER_CAROUSEL_ANCHOR = "desiredEntries"
    private const val FAV_AGENT_AB_ANCHOR = "TMEAB0Myfavorite0agentban"
    private const val FAV_RADAR_BANNER_ANCHOR = "进入红心雷达探索更多心动歌曲"
    private const val LISTEN_PROMPT_SHOW_ANCHOR = "show type:"
    private const val HOME_BADGE_BIND_ANCHOR = "NameplateContainer updateView"
    private const val HOME_PROMO_CARD_ANCHOR = "prepareShow cardview"
    private const val HOME_OPERATION_RENDER_ANCHOR = "renderOperationAd"
    private const val NAMEPLATE_REFRESH_ANCHOR = "NameplateContainer refreshContacts, holder="
    private const val AUDIOBOOK_BIND_ANCHOR = "onVipStateDone-same return:"
    private const val UPDATE_PROMPT_ANCHOR = "update dialog prompt interval: "
    private const val SINGER_PAGE_BANNER_ANCHOR = "singer_page_banner"
    private const val PLATE_IMAGE_VIEW = "com.kugou.android.plate.widget.PlateImageView"
    private const val MINE_TILE_PACKAGE = "com.kugou.android.app.mine.tile"
    private const val ALL_DAY_PROGRESS_VIEW = "com.kugou.android.app.mine.widget.AllDayBannerProgressView"
    private const val KGUI_RELATIVE_LAYOUT = "com.kugou.uilib.widget.layout.relativelayout.KGUIRelativeLayout"
    private const val PLAYBAR_PACKAGE = "com.kugou.android.app.playbar"
    private const val SINGLE_LINE_LYRIC_VIEW = "com.kugou.framework.lyric3.SingleLineLyricView"
    private const val UPGRADE_PACKAGE = "com.kugou.version.upgrade"
    private const val SINGER_DETAIL_VIEW_PACKAGE = "com.kugou.android.netmusic.bills.singer.detail.ui.view"
    private const val FX_NOTIFICATION_SHOW_ANCHOR = "tryShow,  but beyondShowTimes"

    /** 20.9.2 起新增的首页「听歌性能模式」引导条：未混淆包名与关闭按钮的 contentDescription 默认值。 */
    private const val PERF_MODE_PACKAGE = "com.kugou.android.app.performance"
    private const val PERF_MODE_GUIDE_ANCHOR = "关闭提示"

    /** 20.9.2 起新增的 v20 顶部栏目配置包（`TingTabManager`、`s0` 等）。 */
    private const val TAB_CONFIG_MANAGER_PACKAGE = "com.kugou.android.app.tabting.x.manager"
    private const val TAB_MANAGER_CLASS = "com.kugou.android.app.tabting.x.manager.TingTabManager"
    private const val TAB_IS_CUSTOMER_KEY = "KEY_IS_CUSTOMER"
    private const val VIP_OVERDUE_DIALOG_ANCHOR = "showOverdueDialog navigationH5ShowStatus show"
    private const val VIP_QUALITY_GUIDE_ANCHOR = "startShowDialog askShowWillBeBlock type:"

    private fun MethodData.toRef(): MethodRef =
        MethodRef(declaredClassName, methodName, paramTypeNames)

    private fun FieldData.toRef(): FieldRef =
        FieldRef(declaredClassName, name)
}
