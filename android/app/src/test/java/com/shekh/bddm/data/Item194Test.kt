package com.shekh.bddm.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Item 194: automatic update check, notification once per version, dismissible banner. */
class Item194Test {

    private class MemStore : UpdateStore {
        override var lastCheckMs = 0L
        override var notifiedVersion = ""
        override var dismissedVersion = ""
        override var availableVersion = ""
        override var availableUrl = ""
    }

    private val h6 = UpdatePolicy.CHECK_INTERVAL_MS
    private val arm64 = listOf("arm64-v8a", "armeabi-v7a")

    private fun newer(v: String, apk: String? = "https://github.com/shekh-shehab/BDDM/releases/download/android-v$v/BDDM-Android-$v-arm64-v8a.apk") =
        JSONObject().put("ok", true).put("newer", true).put("version", v)
            .put("url", "https://github.com/shekh-shehab/BDDM/releases/tag/android-v$v")
            .also { if (apk != null) it.put("apkArm64", apk).put("apk", apk) }
            .toString()

    private fun upToDate(v: String) = JSONObject().put("ok", true).put("newer", false).put("version", v).toString()
    private fun error() = JSONObject().put("error", "could not check for updates").toString()

    private class Rig(var current: String = "1.9.3", var enabled: Boolean = true, var now: Long = 1_000_000_000L) {
        val store = MemStore()
        var response: String? = null
        var fetchThrows = false
        var fetches = 0
        var notifyResult = true
        val notified = mutableListOf<UpdatePolicy.Available>()
        val flow = UpdateFlow(
            store = store,
            currentVersion = { current },
            autoEnabled = { enabled },
            fetch = { fetches++; if (fetchThrows) throw RuntimeException("boom"); response },
            pickApk = { o, abis -> OpenPolicy.pickApkUrl(o, abis) },
            abis = { listOf("arm64-v8a", "armeabi-v7a") },
            notify = { notified.add(it); notifyResult },
            clock = { now },
        )
    }

    // ---- throttling ----

    @Test fun autoCheckRunsFirstTimeAndRecordsTime() {
        val r = Rig(); r.response = upToDate("1.9.3")
        assertTrue(r.flow.autoCheck())
        assertEquals(1, r.fetches)
        assertEquals(r.now, r.store.lastCheckMs)
    }

    @Test fun autoCheckDoesNotRepeatWithin6Hours() {
        val r = Rig(); r.response = upToDate("1.9.3")
        r.flow.autoCheck()
        r.now += h6 - 1
        assertFalse(r.flow.autoCheck())
        r.now += 0
        assertEquals(1, r.fetches)
    }

    @Test fun autoCheckRunsAgainAfter6Hours() {
        val r = Rig(); r.response = upToDate("1.9.3")
        r.flow.autoCheck()
        r.now += h6
        assertTrue(r.flow.autoCheck())
        assertEquals(2, r.fetches)
    }

    @Test fun autoCheckRespectsSettingOff() {
        val r = Rig(enabled = false); r.response = newer("1.9.4")
        assertFalse(r.flow.autoCheck())
        assertEquals(0, r.fetches)
        assertTrue(r.notified.isEmpty())
        assertNull(r.flow.banner.value)
    }

    @Test fun throttlePolicyHandlesClockGoingBackwards() {
        assertTrue(UpdatePolicy.shouldAutoCheck(true, 5_000L, 1_000L))
        assertFalse(UpdatePolicy.shouldAutoCheck(false, 0L, 1_000L))
    }

    // ---- notify once per version ----

    @Test fun notifiesOncePerNewVersion() {
        val r = Rig(); r.response = newer("1.9.4")
        r.flow.autoCheck()
        assertEquals(1, r.notified.size)
        assertEquals("1.9.4", r.notified[0].version)
        assertTrue(r.notified[0].url.endsWith("BDDM-Android-1.9.4-arm64-v8a.apk"))
        r.now += h6
        r.flow.autoCheck()
        r.now += h6
        r.flow.autoCheck()
        assertEquals("same version must not notify again", 1, r.notified.size)
        assertEquals("1.9.4", r.flow.banner.value?.version)
    }

    @Test fun notifiesAgainWhenNewerVersionSupersedes() {
        val r = Rig(); r.response = newer("1.9.4")
        r.flow.autoCheck()
        r.flow.dismiss("1.9.4")
        assertNull(r.flow.banner.value)
        r.response = newer("1.9.5")
        r.now += h6
        r.flow.autoCheck()
        assertEquals(2, r.notified.size)
        assertEquals("1.9.5", r.notified[1].version)
        assertEquals("1.9.5", r.flow.banner.value?.version)
    }

    @Test fun failedNotificationIsRetriedNextCheck() {
        val r = Rig(); r.response = newer("1.9.4"); r.notifyResult = false
        r.flow.autoCheck()
        assertEquals("", r.store.notifiedVersion)
        r.notifyResult = true
        r.now += h6
        r.flow.autoCheck()
        assertEquals(2, r.notified.size)
        assertEquals("1.9.4", r.store.notifiedVersion)
    }

    // ---- banner / dismiss ----

    @Test fun dismissHidesBannerForThatVersionOnly() {
        val r = Rig(); r.response = newer("1.9.4")
        r.flow.autoCheck()
        assertEquals("1.9.4", r.flow.banner.value?.version)
        r.flow.dismiss("1.9.4")
        assertNull(r.flow.banner.value)
        r.now += h6
        r.flow.autoCheck()
        assertNull("dismissed version stays hidden", r.flow.banner.value)
    }

    @Test fun dismissedBannerStaysHiddenAfterRestartAndReturnsForNewer() {
        val r = Rig(); r.response = newer("1.9.4")
        r.flow.autoCheck()
        r.flow.dismiss("1.9.4")
        // restart: new flow over the same store
        val again = Rig(); again.store.availableVersion = r.store.availableVersion
        again.store.availableUrl = r.store.availableUrl
        again.store.dismissedVersion = r.store.dismissedVersion
        again.flow.restore()
        assertNull(again.flow.banner.value)
        again.store.availableVersion = "1.9.5"
        again.store.availableUrl = "https://github.com/x/1.9.5.apk"
        val third = Rig(); third.store.availableVersion = "1.9.5"; third.store.availableUrl = again.store.availableUrl
        third.store.dismissedVersion = "1.9.4"
        third.flow.restore()
        assertEquals("1.9.5", third.flow.banner.value?.version)
    }

    @Test fun restoreDropsUpdateOnceInstalled() {
        val r = Rig(current = "1.9.4")
        r.store.availableVersion = "1.9.4"
        r.store.availableUrl = "https://github.com/x/1.9.4.apk"
        r.flow.restore()
        assertNull(r.flow.banner.value)
        assertEquals("", r.store.availableVersion)
    }

    @Test fun manualCheckUpdatesBannerWithoutNotification() {
        val r = Rig()
        r.flow.onManualResult(newer("1.9.4"))
        assertEquals("1.9.4", r.flow.banner.value?.version)
        assertTrue(r.notified.isEmpty())
    }

    @Test fun upToDateClearsBanner() {
        val r = Rig(); r.response = newer("1.9.4")
        r.flow.autoCheck()
        assertNotNull(r.flow.banner.value)
        r.current = "1.9.4"
        r.response = upToDate("1.9.4")
        r.now += h6
        r.flow.autoCheck()
        assertNull(r.flow.banner.value)
    }

    // ---- graceful handling ----

    @Test fun errorDoesNotCrashNotifyOrClearBanner() {
        val r = Rig(); r.response = newer("1.9.4")
        r.flow.autoCheck()
        r.response = error()
        r.now += h6
        assertTrue(r.flow.autoCheck())
        assertEquals(1, r.notified.size)
        assertEquals("error keeps the known update", "1.9.4", r.flow.banner.value?.version)
    }

    @Test fun garbageOrNullResponseIsIgnored() {
        val r = Rig()
        for (bad in listOf(null, "", "not json", "{}", "[]")) {
            r.response = bad
            r.flow.autoCheck()
            r.now += h6
        }
        r.fetchThrows = true
        r.flow.autoCheck()
        assertTrue(r.notified.isEmpty())
        assertNull(r.flow.banner.value)
    }

    @Test fun upToDateDoesNotNotify() {
        val r = Rig(); r.response = upToDate("1.9.3")
        r.flow.autoCheck()
        assertTrue(r.notified.isEmpty())
        assertNull(r.flow.banner.value)
    }

    @Test fun missingUrlDoesNotNotify() {
        val r = Rig()
        r.response = JSONObject().put("ok", true).put("newer", true).put("version", "1.9.4").toString()
        r.flow.autoCheck()
        assertTrue(r.notified.isEmpty())
        assertNull(r.flow.banner.value)
    }

    @Test fun fallsBackToReleasePageWhenNoApkAsset() {
        val r = Rig()
        r.response = JSONObject().put("ok", true).put("newer", true).put("version", "1.9.4")
            .put("url", "https://github.com/shekh-shehab/BDDM/releases/tag/android-v1.9.4").toString()
        r.flow.autoCheck()
        assertEquals(1, r.notified.size)
        assertEquals("https://github.com/shekh-shehab/BDDM/releases/tag/android-v1.9.4", r.notified[0].url)
    }

    @Test fun diagnosticOrPrereleaseVersionIsIgnored() {
        val r = Rig(current = "1.9.1")
        r.response = newer("1.9.1-diag177")
        r.flow.autoCheck()
        assertTrue(r.notified.isEmpty())
    }

    @Test fun staleNewerFlagForOlderVersionIsIgnored() {
        val r = Rig(current = "1.9.4")
        r.response = newer("1.9.3")
        r.flow.autoCheck()
        assertTrue(r.notified.isEmpty())
    }

    // ---- versions ----

    @Test fun versionCompareIsNumeric() {
        assertTrue(UpdatePolicy.compareVersions("1.9.4", "1.9.3") > 0)
        assertTrue(UpdatePolicy.compareVersions("1.10.0", "1.9.9") > 0)
        assertTrue(UpdatePolicy.compareVersions("2.0.0", "1.9.9") > 0)
        assertEquals(0, UpdatePolicy.compareVersions("v1.9.4", "1.9.4"))
        assertEquals(0, UpdatePolicy.compareVersions("1.9", "1.9.0"))
        assertTrue(UpdatePolicy.compareVersions("1.9.3", "1.9.4") < 0)
    }

    @Test fun releaseVersionCheck() {
        assertTrue(UpdatePolicy.isReleaseVersion("1.9.4"))
        assertTrue(UpdatePolicy.isReleaseVersion("v1.9.4"))
        assertFalse(UpdatePolicy.isReleaseVersion("1.9.1-diag177"))
        assertFalse(UpdatePolicy.isReleaseVersion(""))
    }
}
