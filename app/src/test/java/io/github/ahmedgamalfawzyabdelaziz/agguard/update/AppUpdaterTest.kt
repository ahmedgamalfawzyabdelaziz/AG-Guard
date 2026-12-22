package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test fun versionCompare() {
        assertTrue(AppUpdater.compareVersions("0.8.1", "0.8.0") > 0)
        assertTrue(AppUpdater.compareVersions("v1.0.0", "0.9.9") > 0)
        assertEquals(0, AppUpdater.compareVersions("0.8.0", "0.8"))
        assertTrue(AppUpdater.compareVersions("0.7.9", "0.8.0") < 0)
    }
    private val base =
        "https://github.com/ahmedgamalfawzyabdelaziz/AG-Guard/releases/download/v0.8.1"

    @Test fun parsePicksArm64AndChecksum() {
        val json = """{"tag_name":"v0.8.1","assets":[
          {"name":"AG-Guard-0.8.1-universal.apk","browser_download_url":"$base/u.apk"},
          {"name":"AG-Guard-0.8.1-arm64-v8a.apk","browser_download_url":"$base/a.apk"},
          {"name":"AG-Guard-0.8.1-arm64-v8a.apk.sha256","browser_download_url":"$base/a.apk.sha256"}]}"""
        val info = AppUpdater.parseRelease(json, "arm64-v8a")!!
        assertEquals("0.8.1", info.version); assertEquals("$base/a.apk", info.apkUrl)
        assertEquals("$base/a.apk.sha256", info.sha256Url)
        assertNull(AppUpdater.parseRelease("""{"tag_name":"v1","assets":[]}""", "arm64-v8a"))
    }

    @Test fun parseRejectsBadVersionMissingShaAndForeignUrls() {
        fun json(tag: String, apk: String, sha: String?): String {
            val shaAsset = if (sha == null) "" else
                ",{\"name\":\"AG-Guard-x-arm64-v8a.apk.sha256\"," +
                    "\"browser_download_url\":\"$sha\"}"
            return "{\"tag_name\":\"$tag\",\"assets\":[" +
                "{\"name\":\"AG-Guard-x-arm64-v8a.apk\"," +
                "\"browser_download_url\":\"$apk\"}$shaAsset]}"
        }
        // Version must be plain x.y.z (also keeps the file name safe).
        assertNull(AppUpdater.parseRelease(
            json("v0.8.1/../../evil", "$base/a.apk", "$base/a.sha256"), "arm64-v8a"))
        assertNull(AppUpdater.parseRelease(
            json("v0.8", "$base/a.apk", "$base/a.sha256"), "arm64-v8a"))
        // Checksum is mandatory.
        assertNull(AppUpdater.parseRelease(
            json("v0.8.1", "$base/a.apk", null), "arm64-v8a"))
        // Foreign / plain-http asset URLs are never fetched.
        assertNull(AppUpdater.parseRelease(
            json("v0.8.1", "https://evil.example/a.apk", "$base/a.sha256"), "arm64-v8a"))
        assertNull(AppUpdater.parseRelease(
            json("v0.8.1", "http://github.com/ahmedgamalfawzyabdelaziz/AG-Guard/releases/a.apk",
                "$base/a.sha256"), "arm64-v8a"))
        assertTrue(AppUpdater.isAllowedInitialUrl(
            "https://api.github.com/repos/ahmedgamalfawzyabdelaziz/AG-Guard/releases/latest"))
        assertFalse(AppUpdater.isAllowedInitialUrl(
            "https://api.github.com/repos/someone/else/releases/latest"))
        assertTrue(AppUpdater.isAllowedRedirectUrl(
            "https://objects.githubusercontent.com/x?sig=1"))
        assertFalse(AppUpdater.isAllowedRedirectUrl("https://evil.example/x"))
        assertFalse(AppUpdater.isAllowedRedirectUrl(
            "http://objects.githubusercontent.com/x"))
    }

    @Test fun copyCappedStopsPastCap() {
        val data = ByteArray(10_000) { 1 }
        var written = 0L
        try {
            AppUpdater.copyCapped(data.inputStream(), 1_000) { _, n -> written += n }
            org.junit.Assert.fail("expected cap failure")
        } catch (e: IllegalStateException) {
            assertTrue(written <= 1_000)
        }
        assertEquals(10_000L, AppUpdater.copyCapped(
            data.inputStream(), 20_000) { _, _ -> })
    }
    @Test fun copyCappedResumeCountsKeptPrefix() {
        val data = ByteArray(5_000) { 7 }
        var lastProgress = 0L
        val total = AppUpdater.copyCapped(
            data.inputStream(), 15_000, 10_000,
            { _, _ -> },
            { downloaded, _ -> lastProgress = downloaded },
        )
        assertEquals(15_000L, total)
        assertEquals(15_000L, lastProgress)
    }
    @Test fun segmentsCoverWholeFileWithoutGaps() {
        val ranges = AppUpdater.segments(2_536_702, 8)
        assertEquals(8, ranges.size)
        assertEquals(0L, ranges.first().first)
        assertEquals(2_536_701L, ranges.last().second)
        for (i in 1 until ranges.size) {
            assertEquals(ranges[i - 1].second + 1, ranges[i].first)
        }
        assertEquals(listOf(0L to 9L), AppUpdater.segments(10, 1))
        assertEquals(3, AppUpdater.segments(3, 8).size)
    }
    @Test fun seedSegmentsFoldsPartialPrefixIntoSegments() {
        // A kept .part prefix must resume in parallel, not force
        // the single-connection path.
        val dir = java.nio.file.Files.createTempDirectory("seed").toFile()
        try {
            val data = ByteArray(1_000) { (it % 251).toByte() }
            val part = java.io.File(dir, "x.part").apply {
                writeBytes(data.copyOf(640))
            }
            val ranges = AppUpdater.segments(1_000, 4)
            val files = ranges.indices.map { java.io.File(dir, "x.seg$it") }
            // Segment 2 already further ahead: must not be rewound.
            files[2].writeBytes(data.copyOfRange(500, 700))
            AppUpdater.seedSegments(part, ranges, files)
            assertEquals(250L, files[0].length())
            assertEquals(250L, files[1].length())
            assertEquals(200L, files[2].length())
            assertEquals(0L, files[3].length())
            assertTrue(files[0].readBytes().contentEquals(data.copyOfRange(0, 250)))
            assertTrue(files[1].readBytes().contentEquals(data.copyOfRange(250, 500)))
            assertTrue(files[2].readBytes().contentEquals(data.copyOfRange(500, 700)))
        } finally {
            dir.deleteRecursively()
        }
    }
    @Test fun sha256KnownVector() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AppUpdater.sha256Hex("abc".toByteArray()))
    }

    @Test fun autoCheckThrottledInForeground() {
        val day = UpdateChecker.INTERVAL_MS
        assertTrue(UpdateChecker.isDue(0L, 1_000_000L))
        assertFalse(UpdateChecker.isDue(1_000_000L, 1_000_000L + day - 1))
        assertTrue(UpdateChecker.isDue(1_000_000L, 1_000_000L + day))
    }

    @Test fun runningDownloadIsKeptNotRestarted() {
        // Navigating away and back re-observes the same app-scoped
        // download; starting the same version again must keep it.
        val running = UpdateDownload.State.Running("0.10.8", 50, 100, 10)
        assertTrue(UpdateDownload.shouldKeep(running, "0.10.8"))
        assertFalse(UpdateDownload.shouldKeep(running, "0.10.9"))
        assertFalse(UpdateDownload.shouldKeep(UpdateDownload.State.Idle, "0.10.8"))
        assertFalse(UpdateDownload.shouldKeep(
            UpdateDownload.State.Failed("0.10.8"), "0.10.8"))
    }

    @Test fun cancelledGenerationCannotWriteAfterImmediateRestart() {
        // Cancel + start at once, repeatedly: the superseded
        // generation's guarded writes must never run, the new
        // generation's must. (Start bumps the generation exactly
        // like cancel does; the guard is what is under test.)
        repeat(50) {
            val old = UpdateDownload.currentGeneration()
            UpdateDownload.cancel()
            val current = UpdateDownload.currentGeneration()
            var oldWrote = false
            assertFalse(UpdateDownload.guardedWrite(old) { oldWrote = true })
            assertFalse(oldWrote)
            var newWrote = false
            assertTrue(UpdateDownload.guardedWrite(current) { newWrote = true })
            assertTrue(newWrote)
        }
    }

    @Test fun copyCappedStopsWritingWhenSupersededMidStream() {
        // Generation flips after the first chunk (cancel+restart
        // during a read): no further sink write may happen.
        val data = ByteArray(400_000) { 3 }
        var writes = 0
        var written = 0L
        try {
            AppUpdater.copyCapped(
                data.inputStream(), 1_000_000, 0,
                { _, n -> written += n },
                { _, _ -> },
                { false },
                { write -> if (++writes == 1) { write(); true } else false },
            )
            org.junit.Assert.fail("expected cancellation")
        } catch (e: IllegalStateException) {
            assertEquals(128L * 1024, written)
        }
    }

    @Test fun seedSegmentsSupersededDoesNotTruncateSegment() {
        val dir = java.nio.file.Files.createTempDirectory("seed-guard").toFile()
        try {
            val data = ByteArray(1_000) { (it % 251).toByte() }
            val part = java.io.File(dir, "x.part").apply { writeBytes(data) }
            val ranges = AppUpdater.segments(1_000, 4)
            val files = ranges.indices.map { java.io.File(dir, "x.seg$it") }
            files[0].writeBytes(data.copyOf(250))
            // Superseded generation: seeding must not touch files.
            AppUpdater.seedSegments(part, ranges, files) { false }
            assertEquals(250L, files[0].length())
            assertTrue(files[0].readBytes().contentEquals(data.copyOf(250)))
            assertEquals(0L, files[1].length())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun releasesBehindCountsNewerTags() {
        val json = """[{"tag_name":"v0.10.3"},{"tag_name":"v0.10.2"},
            {"tag_name":"v0.10.1"},{"tag_name":"v0.9.9"}]"""
        assertEquals(2, AppUpdater.countReleasesBehind(json, "0.10.1"))
        assertEquals(1, AppUpdater.countReleasesBehind(json, "0.10.2"))
        assertEquals(0, AppUpdater.countReleasesBehind(json, "0.10.3"))
        assertEquals(0, AppUpdater.countReleasesBehind("[]", "0.10.1"))
    }
}
