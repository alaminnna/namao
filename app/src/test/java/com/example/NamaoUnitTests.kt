package com.example

import com.example.domain.logic.CookieFormatter
import com.example.domain.logic.DownloadRouter
import com.example.domain.logic.NetscapeCookie
import com.example.domain.logic.UrlExtractor
import com.example.domain.model.DownloadState
import com.example.domain.model.EngineType
import com.example.domain.model.ExtractionErrorKind
import com.example.domain.model.FormatOption
import com.example.domain.model.MediaInfoResult
import com.example.domain.model.PlaylistEntry
import com.example.service.MediaExtractionException
import com.example.service.MediaExtractorService
import com.example.service.YtDlpExtractorService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NamaoUnitTests {

    @Test
    fun `ytDlpErrorClassification distinguishes http and auth kinds`() {
        assertEquals(
            ExtractionErrorKind.HTTP_403,
            YtDlpExtractorService.classifyYtDlpError("ERROR: unable to download video data: HTTP Error 403: Forbidden"),
        )
        assertEquals(
            ExtractionErrorKind.HTTP_429,
            YtDlpExtractorService.classifyYtDlpError("HTTP Error 429: Too Many Requests"),
        )
        assertEquals(
            ExtractionErrorKind.HTTP_400,
            YtDlpExtractorService.classifyYtDlpError("HTTP Error 400: Bad Request"),
        )
        assertEquals(
            ExtractionErrorKind.AUTH_REQUIRED,
            YtDlpExtractorService.classifyYtDlpError("ERROR: Private video. Sign in if you've been granted access"),
        )
        assertEquals(
            ExtractionErrorKind.NETWORK,
            YtDlpExtractorService.classifyYtDlpError("ERROR: unable to download webpage: timed out"),
        )
        assertEquals(
            ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
            YtDlpExtractorService.classifyYtDlpError("something unexpected broke"),
        )
    }

    @Test
    fun `share and short links are detected for canonicalization`() {
        assertTrue(
            MediaExtractorService.isShareOrShortLink(
                "https://www.facebook.com/share/r/AbC123/",
                "facebook.com",
            ),
        )
        assertTrue(MediaExtractorService.isShareOrShortLink("https://fb.watch/xYz/", "fb.watch"))
        assertTrue(MediaExtractorService.isShareOrShortLink("https://vm.tiktok.com/ZMabc/", "vm.tiktok.com"))
        assertTrue(
            MediaExtractorService.isShareOrShortLink(
                "https://www.instagram.com/share/reel/AbC/",
                "instagram.com",
            ),
        )
        assertFalse(
            MediaExtractorService.isShareOrShortLink(
                "https://www.facebook.com/watch/?v=1234567890",
                "facebook.com",
            ),
        )
        assertFalse(
            MediaExtractorService.isShareOrShortLink(
                "https://www.tiktok.com/@user/video/123456",
                "tiktok.com",
            ),
        )
    }

    @Test
    fun `known social domains skip the direct-file probe`() {
        assertTrue(MediaExtractorService.isKnownSocialDomain("facebook.com"))
        assertTrue(MediaExtractorService.isKnownSocialDomain("youtube.com"))
        assertTrue(MediaExtractorService.isKnownSocialDomain("tiktok.com"))
        assertFalse(MediaExtractorService.isKnownSocialDomain("example.com"))
        assertFalse(MediaExtractorService.isKnownSocialDomain("cdn.example.net"))
    }

    @Test
    fun `extractFirstUrl pulls clean url from noisy clipboard text`() {
        val text = "Hey check this out: (https://www.youtube.com/watch?v=dQw4w9WgXcQ)!"
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            UrlExtractor.extractFirstUrl(text),
        )
        assertNull(UrlExtractor.extractFirstUrl("no link here just words"))
    }

    @Test
    fun `sanitizeFileName strips illegal characters and caps length`() {
        val sanitized = UrlExtractor.sanitizeFileName("My: Video / Test* <2026>?.mp4")
        assertFalse(sanitized.contains(":"))
        assertFalse(sanitized.contains("*"))
        assertFalse(sanitized.contains("?"))
        assertTrue(sanitized.endsWith(".mp4"))
    }

    @Test
    fun `downloadRouter routes hls, range, and non-range streams accurately`() {
        val hlsFmt = sampleFormat(id = "hls", height = 1080, protocol = "m3u8", url = "https://cdn.test/master.m3u8")
        val directInfo = MediaInfoResult(
            url = "https://cdn.test/archive.zip",
            title = "archive.zip",
            uploader = "cdn.test",
            thumbnailUrl = null,
            durationSec = null,
            siteName = "cdn.test",
            cookieSiteUsed = null,
            formats = listOf(sampleFormat(id = "direct", ext = "zip", url = "https://cdn.test/archive.zip")),
            isDirectFile = true,
            directMimeType = "application/zip",
            directFileSize = 50_000_000L,
            acceptsRanges = true,
        )

        val multiRoute = DownloadRouter.route(directInfo, directInfo.formats.first(), 8)
        assertEquals(EngineType.MULTI_SEGMENT, multiRoute.engine)
        assertEquals(8, multiRoute.connections)

        val singleRoute = DownloadRouter.route(directInfo.copy(acceptsRanges = false), directInfo.formats.first(), 8)
        assertEquals(EngineType.SINGLE_STREAM, singleRoute.engine)
        assertEquals(1, singleRoute.connections)

        val hlsRoute = DownloadRouter.route(directInfo.copy(isDirectFile = false), hlsFmt, 12)
        assertEquals(EngineType.HLS_PLAYLIST, hlsRoute.engine)
        assertEquals(6, hlsRoute.connections)
    }

    @Test
    fun `sortFormatsDescending orders by height then fps then bitrate`() {
        val f720 = sampleFormat(id = "720", height = 720, fps = 30, tbr = 1500.0)
        val f1080p60 = sampleFormat(id = "1080p60", height = 1080, fps = 60, tbr = 4500.0)
        val f1080p30 = sampleFormat(id = "1080p30", height = 1080, fps = 30, tbr = 3000.0)
        val sorted = DownloadRouter.sortFormatsDescending(listOf(f720, f1080p30, f1080p60))
        assertEquals(listOf("1080p60", "1080p30", "720"), sorted.map { it.formatId })
    }

    @Test
    fun `cookieFormatter roundtrips Netscape cookies with HttpOnly flag`() {
        val input = listOf(
            NetscapeCookie(
                domain = ".youtube.com",
                includeSubdomains = true,
                path = "/",
                secure = true,
                expiryEpochSec = 1893456000L,
                name = "SID",
                value = "abc123",
                httpOnly = true,
            ),
        )
        val txt = CookieFormatter.toNetscapeFile(input)
        assertTrue(txt.contains("#HttpOnly_.youtube.com"))
        val parsed = CookieFormatter.parseNetscapeFile(txt)
        assertEquals(1, parsed.size)
        assertEquals("SID", parsed.first().name)
        assertEquals("abc123", parsed.first().value)
        assertTrue(parsed.first().httpOnly)
        assertNotNull(CookieFormatter.toCookieHeader(parsed))
    }

    @Test
    fun `queued state counts as running to prevent foreground service race`() {
        assertTrue(DownloadState.QUEUED.isRunning)
        assertTrue(DownloadState.DOWNLOADING.isRunning)
        assertFalse(DownloadState.PAUSED.isRunning)
        assertFalse(DownloadState.COMPLETED.isRunning)
    }

    @Test
    fun `collection result and error classification distinguish profile entries and auth failures`() {
        val collection = MediaInfoResult(
            url = "https://www.tiktok.com/@lv_adnar",
            title = "@lv_adnar",
            uploader = "TikTok",
            thumbnailUrl = null,
            durationSec = null,
            siteName = "tiktok.com",
            cookieSiteUsed = null,
            formats = emptyList(),
            entries = listOf(
                PlaylistEntry(
                    id = "123",
                    title = "Sample clip",
                    url = "https://www.tiktok.com/@lv_adnar/video/123",
                    directFormats = listOf(sampleFormat(id = "mp4", height = 1080)),
                ),
            ),
        )
        assertTrue(collection.isCollection)

        val authErr = MediaExtractionException(
            message = "This video is private",
            errorKind = ExtractionErrorKind.AUTH_REQUIRED,
            rawError = "HTTP 401: Private account",
        )
        assertTrue(authErr.suggestsCookies)

        val extractorErr = MediaExtractionException(
            message = "Upstream extractor unavailable",
            errorKind = ExtractionErrorKind.EXTRACTOR_OR_NETWORK,
            rawError = "HTTP 403 / empty payload",
        )
        assertFalse(extractorErr.suggestsCookies)
    }

    @Test
    fun `prepareDisplayFormats synthesizes unified Video+Audio from DASH streams and deduplicates audio`() {
        val video1080 = FormatOption(
            formatId = "137",
            ext = "mp4",
            resolution = "1920x1080",
            height = 1080,
            width = 1920,
            fps = 30,
            vcodec = "avc1.640028",
            acodec = "none",
            filesize = 40_000_000L,
            filesizeApprox = null,
            tbrKbps = 4200.0,
            formatNote = "1080p",
            protocol = "https",
            url = "https://cdn.test/v1080.mp4",
        )
        val video720 = video1080.copy(
            formatId = "136",
            resolution = "1280x720",
            height = 720,
            width = 1280,
            tbrKbps = 2100.0,
            url = "https://cdn.test/v720.mp4",
        )
        val audio128 = FormatOption(
            formatId = "140",
            ext = "m4a",
            resolution = "Audio",
            height = 0,
            width = 0,
            fps = 0,
            vcodec = "none",
            acodec = "mp4a.40.2",
            filesize = 3_000_000L,
            filesizeApprox = null,
            tbrKbps = 128.0,
            formatNote = "Audio stream",
            protocol = "https",
            url = "https://cdn.test/a128.m4a",
        )
        val audioDrcDup = audio128.copy(
            formatId = "140-drc",
            tbrKbps = 129.0,
            formatNote = "DRC",
            url = "https://cdn.test/a128-drc.m4a",
        )
        val audioDupBucket = audio128.copy(
            formatId = "139",
            tbrKbps = 31.0,
            url = "https://cdn.test/a31_1.m4a",
        )
        val audioDupBucket2 = audio128.copy(
            formatId = "139_alt",
            tbrKbps = 32.0,
            url = "https://cdn.test/a31_2.m4a",
        )

        val prepared = DownloadRouter.prepareDisplayFormats(
            listOf(video1080, video720, audio128, audioDrcDup, audioDupBucket, audioDupBucket2),
        )
        val combined = prepared.filter { it.isCombined }
        val audioOnly = prepared.filter { it.isAudioOnly }

        assertEquals(2, combined.size)
        assertTrue(combined.any { it.height == 1080 && it.pairedAudioUrl == audio128.url })
        assertTrue(combined.any { it.height == 720 && it.formatNote.contains("Auto Merge") })
        // DRC track dropped and 31/32 kbps duplicates collapsed into one bucket
        assertEquals(2, audioOnly.size)
    }

    @Test
    fun `scaleConnectionsForSize throttles tiny files and unleashes multi-connection on large files`() {
        assertEquals(1, DownloadRouter.scaleConnectionsForSize(16, 400_000L))
        assertEquals(2, DownloadRouter.scaleConnectionsForSize(16, 1_500_000L))
        assertEquals(6, DownloadRouter.scaleConnectionsForSize(16, 8_000_000L))
        assertEquals(16, DownloadRouter.scaleConnectionsForSize(16, 50_000_000L))
    }

    @Test
    fun `canonicalizeUrl strips tracking parameters and normalizes youtu_be`() {
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            UrlExtractor.canonicalizeUrl("https://youtu.be/dQw4w9WgXcQ?si=abc123&feature=share"),
        )
        assertEquals(
            "https://www.tiktok.com/@user/video/123456",
            UrlExtractor.canonicalizeUrl("https://www.tiktok.com/@user/video/123456?_r=1&is_from_webapp=1"),
        )
    }

    private fun sampleFormat(
        id: String,
        ext: String = "mp4",
        height: Int = 0,
        fps: Int = 30,
        tbr: Double? = null,
        protocol: String = "https",
        url: String = "https://cdn.test/video.mp4",
    ) = FormatOption(
        formatId = id,
        ext = ext,
        resolution = if (height > 0) "${height}p" else ext,
        height = height,
        width = 0,
        fps = fps,
        vcodec = "h264",
        acodec = "aac",
        filesize = null,
        filesizeApprox = null,
        tbrKbps = tbr,
        formatNote = "",
        protocol = protocol,
        url = url,
    )
}
