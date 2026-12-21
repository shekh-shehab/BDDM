package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

/** Item 202: TikTok sensitive-content login wall / 403 fallback via mobile feed API and tikwm backup. */
class Item202Test {

    @Test
    fun detectsAllTikTokHosts() {
        assertTrue(TikTokFallback.isTikTokUrl("https://vt.tiktok.com/ZSGtWqbDo/"))
        assertTrue(TikTokFallback.isTikTokUrl("https://vm.tiktok.com/ZSGtWqbDo/"))
        assertTrue(TikTokFallback.isTikTokUrl("https://www.tiktok.com/@your_pera/video/7721063735229664513?_r=1"))
        assertTrue(TikTokFallback.isTikTokUrl("https://m.tiktok.com/v/7721063735229664513.html"))
        assertTrue(TikTokFallback.isTikTokUrl("https://tiktok.com/t/ZSGtWqbDo/"))
        assertFalse(TikTokFallback.isTikTokUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertFalse(TikTokFallback.isTikTokUrl("https://faketiktok.com/video/123456789"))
    }

    @Test
    fun extractsVideoIdFromCanonicalFormats() {
        assertEquals(
            "7721063735229664513",
            TikTokFallback.extractVideoId("https://www.tiktok.com/@your_pera/video/7721063735229664513?_r=1&_t=ZS-9CPXGYsGhkH")
        )
        assertEquals(
            "7721063735229664513",
            TikTokFallback.extractVideoId("https://m.tiktok.com/v/7721063735229664513.html")
        )
        assertEquals(
            "7721063735229664513",
            TikTokFallback.extractVideoId("https://www.tiktok.com/embed/v2/7721063735229664513")
        )
        assertNull(TikTokFallback.extractVideoId("https://vt.tiktok.com/ZSGtWqbDo/"))
    }

    @Test
    fun shouldFallbackSkipsCancellationAndNonTikTok() {
        assertTrue(TikTokFallback.shouldFallback(
            "https://vt.tiktok.com/ZSGtWqbDo/",
            "ERROR: [TikTok] 7721063735229664513: This post may not be comfortable for some audiences. Log in"
        ))
        assertTrue(TikTokFallback.shouldFallback(
            "https://www.tiktok.com/@user/video/7721063735229664513",
            "ERROR: Unable to download webpage: HTTP Error 403: Forbidden"
        ))
        assertFalse(TikTokFallback.shouldFallback(
            "https://vt.tiktok.com/ZSGtWqbDo/",
            "Download cancelled by user"
        ))
        assertFalse(TikTokFallback.shouldFallback(
            "https://www.instagram.com/reel/abc/",
            "Login required"
        ))
    }

    @Test
    fun parsesMobileAwemeFeedAndPrefersH264BestQuality() {
        val json = """
            {
              "status_code": 0,
              "aweme_list": [
                {
                  "aweme_id": "9999999999999999999",
                  "desc": "other video"
                },
                {
                  "aweme_id": "7721063735229664513",
                  "desc": "#peraaa #dance",
                  "author": { "unique_id": "your_pera", "nickname": "Peraaa" },
                  "video": {
                    "duration": 16276,
                    "cover": { "url_list": ["https://cdn.example/cover.jpg"] },
                    "play_addr_h264": {
                      "width": 576, "height": 1024, "data_size": 1315333,
                      "url_list": ["https://cdn1.example/h264.mp4", "https://cdn2.example/h264.mp4"]
                    },
                    "play_addr_bytevc1": {
                      "width": 576, "height": 1024, "data_size": 1319327,
                      "url_list": ["https://cdn1.example/hevc.mp4"]
                    },
                    "bit_rate": [
                      {
                        "is_bytevc1": 1,
                        "play_addr": {
                          "width": 480, "height": 854, "data_size": 446486,
                          "url_list": ["https://cdn1.example/480.mp4"]
                        }
                      },
                      {
                        "is_bytevc1": 1,
                        "play_addr": {
                          "width": 360, "height": 640, "data_size": 300012,
                          "url_list": ["https://cdn1.example/360.mp4"]
                        }
                      }
                    ]
                  },
                  "music": {
                    "play_url": { "url_list": ["https://cdn1.example/music.mp3"] }
                  }
                }
              ]
            }
        """.trimIndent()

        val resolved = TikTokFallback.parseAwemeFeed(json, "7721063735229664513")
        assertNotNull(resolved)
        resolved!!
        assertEquals("7721063735229664513", resolved.videoId)
        assertEquals("#peraaa #dance", resolved.title)
        assertEquals("your_pera", resolved.author)
        assertEquals(16.276, resolved.durationSec, 0.01)
        assertEquals("https://cdn.example/cover.jpg", resolved.thumbnail)
        assertEquals("https://cdn1.example/h264.mp4", resolved.streams.first().url)
        assertTrue(resolved.streams.first().h264)

        val info = TikTokFallback.toVideoInfo(resolved, "https://vt.tiktok.com/ZSGtWqbDo/")
        assertEquals("TikTok", info.site)
        assertEquals("0:16", info.duration)
        assertEquals(576, info.shortSides[1024])
        assertTrue(info.formats.any { it.id == "best" && it.note == "576p" })
        assertTrue(info.formats.any { it.id == "h:854" && it.label == "480p" })
        assertTrue(info.formats.any { it.id == "audio:best" && it.isAudio })

        val bestUrls = TikTokFallback.pickStreamUrls(resolved, "best")
        assertEquals("https://cdn1.example/h264.mp4", bestUrls.first())
        assertTrue(bestUrls.contains("https://cdn2.example/h264.mp4"))

        val lowUrls = TikTokFallback.pickStreamUrls(resolved, "h:640")
        assertEquals("https://cdn1.example/360.mp4", lowUrls.first())
    }

    @Test
    fun parsesTikWmBackupResponse() {
        val json = """
            {
              "code": 0,
              "msg": "success",
              "data": {
                "id": "7721063735229664513",
                "title": "#peraaa #dance",
                "duration": 16,
                "size": 1000000,
                "hd_size": 1315333,
                "play": "https://cdn.example/sd.mp4",
                "hdplay": "https://cdn.example/hd.mp4",
                "music": "https://cdn.example/audio.mp3",
                "cover": "https://cdn.example/cover.jpg",
                "author": { "unique_id": "your_pera" }
              }
            }
        """.trimIndent()

        val resolved = TikTokFallback.parseTikWm(json)
        assertNotNull(resolved)
        resolved!!
        assertEquals("7721063735229664513", resolved.videoId)
        assertEquals("https://cdn.example/hd.mp4", resolved.streams.first().url)
        assertEquals(listOf("https://cdn.example/hd.mp4", "https://cdn.example/sd.mp4"), TikTokFallback.pickStreamUrls(resolved, "best"))
    }

    @Test
    fun returnsNullOnInvalidOrErrorResponses() {
        assertNull(TikTokFallback.parseAwemeFeed("{}", "7721063735229664513"))
        assertNull(TikTokFallback.parseAwemeFeed("not json", "7721063735229664513"))
        assertNull(TikTokFallback.parseTikWm("""{"code":-1,"msg":"failed"}"""))
    }
}
