package dev.tg9.tg

import java.time.ZoneOffset
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataUsageTest {
    private val mb = 1024L * 1024

    @Test
    fun onWifiOnlyLongVideosWait() {
        assertFalse(Downloads.waitsForOk(14 * mb, NetKind.WIFI, mobileWhenOpened = false))
        assertTrue(Downloads.waitsForOk(16 * mb, NetKind.WIFI, mobileWhenOpened = false))
        assertFalse(Downloads.waitsForOk(14 * mb, NetKind.OTHER, mobileWhenOpened = false))
        // No network: the download would only queue, and asks nothing more than Wi-Fi does.
        assertFalse(Downloads.waitsForOk(14 * mb, NetKind.NONE, mobileWhenOpened = false))
    }

    @Test
    fun onMobileDataAnythingOverAMegabyteWaits() {
        // A photo (the viewer's 1280 px size) or a sticker opens at once.
        assertFalse(Downloads.waitsForOk(300 * 1024L, NetKind.MOBILE, mobileWhenOpened = false))
        assertFalse(Downloads.waitsForOk(mb, NetKind.MOBILE, mobileWhenOpened = false))
        // A video, a round video message, a file: size first, OK to download.
        assertTrue(Downloads.waitsForOk(mb + 1, NetKind.MOBILE, mobileWhenOpened = false))
        assertTrue(Downloads.waitsForOk(5 * mb, NetKind.ROAMING, mobileWhenOpened = false))
        // Unknown size: as before, it downloads.
        assertFalse(Downloads.waitsForOk(0, NetKind.MOBILE, mobileWhenOpened = false))
    }

    @Test
    fun downloadWhenOpenedMakesMobileLikeWifi() {
        assertFalse(Downloads.waitsForOk(5 * mb, NetKind.MOBILE, mobileWhenOpened = true))
        assertTrue(Downloads.waitsForOk(16 * mb, NetKind.MOBILE, mobileWhenOpened = true))
        assertFalse(Downloads.waitsForOk(5 * mb, NetKind.ROAMING, mobileWhenOpened = true))
    }

    private fun file(type: TdApi.FileType?, network: TdApi.NetworkType, sent: Long, received: Long) =
        TdApi.NetworkStatisticsEntryFile(type, network, sent, received)

    /** 28 Nov 2026, 10:00 UTC. */
    private val since = 1795860000

    @Test
    fun byNetworkAddsSentAndReceived() {
        val stats = TdApi.NetworkStatistics(
            since,
            arrayOf(
                file(null, TdApi.NetworkTypeMobile(), mb, 11 * mb),
                file(TdApi.FileTypeVideo(), TdApi.NetworkTypeOther(), 0, 400 * mb),
                file(TdApi.FileTypePhoto(), TdApi.NetworkTypeWiFi(), 0, 3 * mb),
                TdApi.NetworkStatisticsEntryCall(TdApi.NetworkTypeMobile(), 0, 0, 0.0),
                file(TdApi.FileTypeNone(), TdApi.NetworkTypeMobileRoaming(), 0, 0),
            ),
        )
        assertEquals("since 28 Nov · mobile 12 MB · Wi-Fi 3.0 MB · other 400 MB", DataUsage.byNetwork(stats, ZoneOffset.UTC))
    }

    @Test
    fun byNetworkWithNothingYet() {
        val stats = TdApi.NetworkStatistics(since, arrayOf(file(null, TdApi.NetworkTypeMobile(), 0, 0)))
        assertEquals("since 28 Nov · nothing yet", DataUsage.byNetwork(stats, ZoneOffset.UTC))
    }

    @Test
    fun byKindLargestFirstAndTheRestAsOther() {
        val stats = TdApi.NetworkStatistics(
            since,
            arrayOf(
                file(TdApi.FileTypeVideo(), TdApi.NetworkTypeMobile(), 0, 100 * mb),
                file(TdApi.FileTypeVideo(), TdApi.NetworkTypeWiFi(), 0, 20 * mb),
                // Messages and updates, as TDLib reports them: no file type, or fileTypeNone.
                file(null, TdApi.NetworkTypeMobile(), 2 * mb, 5 * mb),
                file(TdApi.FileTypeNone(), TdApi.NetworkTypeOther(), 0, 2 * mb),
                file(TdApi.FileTypePhoto(), TdApi.NetworkTypeMobile(), 0, 6 * mb),
                file(TdApi.FileTypeVideoNote(), TdApi.NetworkTypeMobile(), 0, 4 * mb),
                file(TdApi.FileTypeSticker(), TdApi.NetworkTypeMobile(), 0, mb),
                file(TdApi.FileTypeWallpaper(), TdApi.NetworkTypeMobile(), 0, mb / 2),
                file(TdApi.FileTypeAudio(), TdApi.NetworkTypeMobile(), 0, 0),
            ),
        )
        assertEquals(
            "videos 120 MB · messages 9.0 MB · photos 6.0 MB · video messages 4.0 MB · other 1.5 MB",
            DataUsage.byKind(stats),
        )
    }

    @Test
    fun byKindWithFewKindsHasNoOther() {
        val stats = TdApi.NetworkStatistics(
            since,
            arrayOf(
                file(null, TdApi.NetworkTypeMobile(), 0, 3 * mb),
                file(TdApi.FileTypeVoiceNote(), TdApi.NetworkTypeMobile(), 0, mb),
            ),
        )
        assertEquals("messages 3.0 MB · voice 1.0 MB", DataUsage.byKind(stats))
        assertEquals("nothing yet", DataUsage.byKind(TdApi.NetworkStatistics(since, emptyArray())))
    }
}
