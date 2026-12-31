package dev.kugou.kugouhook.targets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SymbolCacheStoreTest {

    @Test
    fun completeSymbolSnapshotRoundTripsEveryCatalogEntry() {
        fun method(name: String) = MethodRef("example.Owner", name, listOf("String"))
        fun field(name: String) = FieldRef("example.Owner", name)

        val original = ResolvedSymbols.empty("host:apk:m1", ResolvedSymbols.SOURCE_DEXKIT).copy(
            scanMs = 123,
            splashDispatcherClass = "example.SplashDispatcher",
            splashGateMethod = method("splashGate"),
            innerAdBinderClasses = listOf("example.BinderA", "example.BinderB"),
            commentAdEntryMethod = method("commentAd"),
            homeMstcRequestMethod = method("homeMstc"),
            specialHeaderCloseMethod = method("specialHeader"),
            bluetoothPromoMethod = method("bluetoothPromo"),
            dressOpImageGetter = method("dressImage"),
            feeFrontRunnerClass = "example.FeeFrontRunner",
            pendantTouchMethod = method("pendantTouch"),
            listenPromptShowMethod = method("listenPromptShow"),
            homeBadgeBindMethod = method("homeBadgeBind"),
            homePromoCardPrepareMethod = method("homePromoPrepare"),
            homeOperationRenderMethod = method("homeOperationRender"),
            rewardQualificationMethod = method("rewardQualification"),
            rewardSubmitMethod = method("rewardSubmit"),
            homeFreeListenAddMethod = method("homeFreeListenAdd"),
            vipContactShowMethod = method("vipContactShow"),
            homeKingKongUpdateMethod = method("kingKongUpdate"),
            mineLinkLoadMethod = method("mineLinkLoad"),
            playerMedalShowMethod = method("playerMedalShow"),
            homeFeedItemDecorMethod = method("homeFeedItemDecor"),
            favBannerCarouselMethod = method("favBannerCarousel"),
            favAgentAbMethod = method("favAgentAb"),
            favBannerSetupMethod = method("favBannerSetup"),
            homeBadgeGetterMethod = method("homeBadgeGetter"),
            homeOperationSlotField = field("homeOperationSlot"),
            mineHeaderBindMethod = method("mineHeaderBind"),
            mineBadgeField = field("mineBadge"),
            audiobookBindMethod = method("audiobookBind"),
            mineFreeListenBindMethod = method("mineFreeListenBind"),
            mineFreeListenInitMethod = method("mineFreeListenInit"),
            queueBannerUpdateMethod = method("queueBannerUpdate"),
            queueBannerField = field("queueBanner"),
            playbarTrialMethod = method("playbarTrial"),
            playbarTrialField = field("playbarTrial"),
            listenPromptRootField = field("listenPromptRoot"),
            listenPromptBindMethod = method("listenPromptBind"),
            updateManagerClass = "example.UpdateManager",
            singerDetailViewClass = "example.SingerDetailView",
            fxNotificationShowMethod = method("fxNotificationShow"),
            perfModeGuideRenderMethod = method("perfModeGuideRender"),
            tabCustomTabsFilterMethod = method("tabCustomTabsFilter"),
            tabCustomizedQueryMethod = method("tabCustomizedQuery"),
            vipOverdueDialogShowMethod = method("vipOverdueDialogShow"),
            videoVipSubmitMethod = MethodRef("example.Owner", "videoVipSubmit", listOf("long", "org.json.JSONObject")),
            videoVipExchangeClass = "example.VideoVipExchange",
            vipQualityGuideShowMethod = method("vipQualityGuideShow")
        )

        val restored = ResolvedSymbols.fromJson(original.toJson())

        assertEquals(original, restored)
        assertEquals(48, restored?.resolvedCount())
        assertEquals(48, restored?.totalCount())
    }

    @Test
    fun symbolInventoryDrivesResolvedAndTotalCounts() {
        val empty = ResolvedSymbols.empty()
        assertEquals(48, empty.totalCount())
        assertEquals(0, empty.resolvedCount())

        val partial = empty.copy(
            splashDispatcherClass = "example.Dispatcher",
            rewardSubmitMethod = MethodRef("example.Reward", "submit", listOf("String")),
            innerAdBinderClasses = listOf("example.Binder")
        )
        assertEquals(3, partial.resolvedCount())
    }

    @Test
    fun fingerprintIncludesEveryApkAndBothVersions() {
        val dir = Files.createTempDirectory("symbol-fingerprint").toFile()
        try {
            val base = File(dir, "base.apk").apply { writeText("base") }
            val split = File(dir, "split.apk").apply { writeText("split") }
            val initial = SymbolCacheStore.fingerprint(listOf(base.path, split.path), 20929, 7)

            split.writeText("split changed")
            val changedSplit = SymbolCacheStore.fingerprint(listOf(base.path, split.path), 20929, 7)

            assertNotEquals(initial, changedSplit)
            assertNotEquals(initial, SymbolCacheStore.fingerprint(listOf(base.path, split.path), 20930, 7))
            assertNotEquals(initial, SymbolCacheStore.fingerprint(listOf(base.path, split.path), 20929, 8))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeAndLoadRoundTripOnlyForMatchingFingerprint() {
        val dir = Files.createTempDirectory("symbol-cache").toFile()
        val snapshots = mutableMapOf<String, ResolvedSymbols>()
        val codec = object {
            var next = 0
            fun encode(snapshot: ResolvedSymbols): String = "snapshot-${next++}".also { snapshots[it] = snapshot }
            fun decode(raw: String): ResolvedSymbols? = snapshots[raw]
        }
        try {
            val expected = "host:base:m1"
            val scanned = ResolvedSymbols.empty(expected, ResolvedSymbols.SOURCE_DEXKIT)
            val store = SymbolCacheStore(
                hostDataDir = dir.path,
                fingerprint = expected,
                resolver = null,
                encode = codec::encode,
                decode = codec::decode,
                validate = { true }
            )

            store.store(scanned)
            val loaded = store.load()

            assertEquals(ResolvedSymbols.SOURCE_CACHE, loaded?.source)
            assertEquals(expected, loaded?.fingerprint)

            store.store(scanned.copy(scanMs = 456))
            assertEquals(456L, store.load()?.scanMs)
            val previousContents = File(dir, "cache/kugouhook.symbols.json").readText()
            SymbolCacheStore(
                hostDataDir = dir.path,
                fingerprint = expected,
                resolver = null,
                encode = { error("encode failed") },
                decode = codec::decode,
                validate = { true }
            ).store(scanned.copy(scanMs = 789))
            assertEquals(previousContents, File(dir, "cache/kugouhook.symbols.json").readText())
            assertEquals(456L, store.load()?.scanMs)

            assertNull(
                SymbolCacheStore(
                    hostDataDir = dir.path,
                    fingerprint = "different-host",
                    resolver = null,
                    encode = codec::encode,
                    decode = codec::decode,
                    validate = { true }
                ).load()
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun refusesFailedOrStaleScansAndRejectsInvalidCacheEntries() {
        val dir = Files.createTempDirectory("symbol-cache-invalid").toFile()
        val snapshots = mutableMapOf<String, ResolvedSymbols>()
        val codec = object {
            var next = 0
            fun encode(snapshot: ResolvedSymbols): String = "snapshot-${next++}".also { snapshots[it] = snapshot }
            fun decode(raw: String): ResolvedSymbols? = snapshots[raw]
        }
        try {
            val expected = "host:apk:m1"
            val store = SymbolCacheStore(
                hostDataDir = dir.path,
                fingerprint = expected,
                resolver = null,
                encode = codec::encode,
                decode = codec::decode,
                validate = { true }
            )
            store.store(ResolvedSymbols.empty("old", ResolvedSymbols.SOURCE_DEXKIT))
            store.store(ResolvedSymbols.empty(expected, ResolvedSymbols.SOURCE_ERROR, "scan failed"))
            assertNull(store.load())

            val invalid = ResolvedSymbols.empty(expected, ResolvedSymbols.SOURCE_DEXKIT)
                .copy(schemaVersion = ResolvedSymbols.SCHEMA_VERSION - 1)
            store.store(invalid)
            assertNull(store.load())

            store.store(ResolvedSymbols.empty(expected, ResolvedSymbols.SOURCE_DEXKIT))
            val rejectingStore = SymbolCacheStore(
                hostDataDir = dir.path,
                fingerprint = expected,
                resolver = null,
                encode = codec::encode,
                decode = codec::decode,
                validate = { false }
            )
            assertNull(rejectingStore.load())
            val throwingValidator = SymbolCacheStore(
                hostDataDir = dir.path,
                fingerprint = expected,
                resolver = null,
                encode = codec::encode,
                decode = codec::decode,
                validate = { error("validator failed") }
            )
            assertNull(throwingValidator.load())
            assertTrue(File(dir, "cache/kugouhook.symbols.json").isFile)
        } finally {
            dir.deleteRecursively()
        }
    }
}
