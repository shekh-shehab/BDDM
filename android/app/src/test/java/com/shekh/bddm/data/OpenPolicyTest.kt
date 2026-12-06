package com.shekh.bddm.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OpenPolicyTest {
    @Test
    fun sameSiteTreatsSubdomainsAsOneSite() {
        assertTrue(OpenPolicy.sameSite("www.youtube.com", "youtube.com"))
        assertTrue(OpenPolicy.sameSite("m.youtube.com", "www.youtube.com"))
        assertFalse(OpenPolicy.sameSite("youtube.com", "accounts.google.com"))
        assertFalse(OpenPolicy.sameSite("news.example.com", "ads.other.com"))
    }

    @Test
    fun policyRoundTrip() {
        var json = "{}"
        json = OpenPolicy.set(json, "www.YouTube.com", OpenPolicy.BLOCK)
        assertEquals(OpenPolicy.BLOCK, OpenPolicy.get(json, "youtube.com"))
        json = OpenPolicy.set(json, "youtube.com", OpenPolicy.ASK)
        assertEquals(OpenPolicy.ASK, OpenPolicy.get(json, "youtube.com"))
        assertTrue(OpenPolicy.parse(json).isEmpty())
    }

    @Test
    fun pickApkPrefersArm64WhenDeviceIs64Bit() {
        val o = JSONObject()
            .put("apkArm64", "https://x/arm64.apk")
            .put("apkArmv7", "https://x/v7.apk")
            .put("apk", "https://x/v7.apk")
        assertEquals("https://x/arm64.apk", OpenPolicy.pickApkUrl(o, listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("https://x/v7.apk", OpenPolicy.pickApkUrl(o, listOf("armeabi-v7a")))
    }

    @Test
    fun pickApkFallsBackToLegacySingleAsset() {
        val o = JSONObject().put("apk", "https://x/BDDM-Android-1.6.0.apk")
        assertEquals("https://x/BDDM-Android-1.6.0.apk", OpenPolicy.pickApkUrl(o, listOf("arm64-v8a")))
    }

    @Test
    fun arm64OnlyReleaseWorksOnArm64AndIsNotOfferedTo32BitPhones() {
        val o = JSONObject().put("apkArm64", "https://x/BDDM-Android-1.6.2-arm64-v8a.apk").put("apk", "https://x/BDDM-Android-1.6.2-arm64-v8a.apk")
        assertEquals("https://x/BDDM-Android-1.6.2-arm64-v8a.apk", OpenPolicy.pickApkUrl(o, listOf("arm64-v8a", "armeabi-v7a", "armeabi")))
        assertNull(OpenPolicy.pickApkUrl(o, listOf("armeabi-v7a", "armeabi")))
    }

    @Test
    fun item176OpensWithoutAskingUnlessBlocked() {
        assertTrue(OpenPolicy.shouldOpenInNewTab(
            "https://news.example.com/page", "news.example.com", "other.com", OpenPolicy.ASK))
        assertTrue(OpenPolicy.shouldOpenInNewTab(
            "https://news.example.com/page", "news.example.com", "other.com", OpenPolicy.ALLOW))
        assertFalse(OpenPolicy.shouldOpenInNewTab(
            "https://news.example.com/page", "news.example.com", "other.com", OpenPolicy.BLOCK))
        // Unknown or empty policy is treated like ASK: open, don't prompt.
        assertTrue(OpenPolicy.shouldOpenInNewTab(
            "https://news.example.com/page", "news.example.com", "other.com", ""))
        assertTrue(OpenPolicy.shouldOpenInNewTab(
            "https://news.example.com/page", "news.example.com", "other.com", "maybe"))
    }

    @Test
    fun item176StillOpensSameSiteAndBlankSource() {
        assertTrue(OpenPolicy.shouldOpenInNewTab(
            "https://www.youtube.com/watch", "youtube.com", "m.youtube.com", OpenPolicy.BLOCK))
        assertTrue(OpenPolicy.shouldOpenInNewTab("", "", "other.com", OpenPolicy.BLOCK))
        assertTrue(OpenPolicy.shouldOpenInNewTab("about:blank", "example.com", "other.com", OpenPolicy.BLOCK))
        assertFalse(OpenPolicy.shouldOpenInNewTab("https://a.com/", "a.com", null, OpenPolicy.ASK))
    }
}
