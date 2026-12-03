package dev.tg9.tg

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.drinkless.tdlib.TdApi

/** When the viewer downloads by itself and when it waits for OK. TG9 downloads nothing that
 *  isn't opened: no previews, no preloading of the next photo, nothing while no screen shows (the
 *  viewer stops its download when it leaves the screen). What's left to decide is how big a file
 *  may be before opening it asks first. Pure, for tests. */
object Downloads {
    /** On Wi-Fi, or on mobile data with "download when opened": a long video is still easy to
     *  open by mistake. */
    const val AUTO_BYTES = 15L * 1024 * 1024

    /** On mobile data: photos, stickers and short GIFs open at once; videos, round video messages
     *  and files show their size and wait for OK. */
    const val MOBILE_AUTO_BYTES = 1L * 1024 * 1024

    /** Whether a file of [bytes] (0 when unknown) waits for OK before it downloads. */
    fun waitsForOk(bytes: Long, network: NetKind, mobileWhenOpened: Boolean): Boolean {
        val limit = if (network.isMobile && !mobileWhenOpened) MOBILE_AUTO_BYTES else AUTO_BYTES
        return bytes > limit
    }
}

/** TDLib's own count of the data TG9 used (getNetworkStatistics), as Settings → Storage shows it:
 *  per network and per kind of traffic. Traffic from before TG9 told TDLib the network type
 *  (0.1.11) counts as "other". Pure, for tests. */
object DataUsage {
    private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.US)

    /** How many parts "By type" shows: the largest kinds, then "other" for the rest. */
    private const val MAX_KINDS = 5

    /** "since 28 Nov · mobile 12 MB · Wi-Fi 3.1 MB · other 412 MB" (sent and received). */
    fun byNetwork(stats: TdApi.NetworkStatistics, zone: ZoneId = ZoneId.systemDefault()): String {
        val totals = LinkedHashMap<String, Long>()
        listOf("mobile", "roaming", "Wi-Fi", "other").forEach { totals[it] = 0L }
        stats.entries.forEach { entry ->
            val key = when (network(entry)) {
                is TdApi.NetworkTypeMobile -> "mobile"
                is TdApi.NetworkTypeMobileRoaming -> "roaming"
                is TdApi.NetworkTypeWiFi -> "Wi-Fi"
                else -> "other"
            }
            totals[key] = totals.getValue(key) + bytes(entry)
        }
        val used = totals.filterValues { it > 0 }
        val since = "since " + DATE.format(Instant.ofEpochSecond(stats.sinceDate.toLong()).atZone(zone))
        if (used.isEmpty()) return "$since · nothing yet"
        return since + used.entries.joinToString("") { (name, bytes) -> " · $name ${Storage.size(bytes)}" }
    }

    /** "videos 120 MB · messages 9.4 MB · photos 6.0 MB · other 1.2 MB", largest first. */
    fun byKind(stats: TdApi.NetworkStatistics): String {
        val totals = HashMap<String, Long>()
        stats.entries.forEach { entry ->
            val name = kind(entry)
            totals[name] = (totals[name] ?: 0L) + bytes(entry)
        }
        val sorted = totals.filterValues { it > 0 }.entries.sortedByDescending { it.value }
        if (sorted.isEmpty()) return "nothing yet"
        val shown = sorted.filter { it.key != "other" }.take(MAX_KINDS - 1)
        val rest = sorted.sumOf { it.value } - shown.sumOf { it.value }
        val parts = shown.map { "${it.key} ${Storage.size(it.value)}" } + if (rest > 0) listOf("other ${Storage.size(rest)}") else emptyList()
        return parts.joinToString(" · ")
    }

    private fun network(entry: TdApi.NetworkStatisticsEntry): TdApi.NetworkType? = when (entry) {
        is TdApi.NetworkStatisticsEntryFile -> entry.networkType
        is TdApi.NetworkStatisticsEntryCall -> entry.networkType
        else -> null
    }

    private fun bytes(entry: TdApi.NetworkStatisticsEntry): Long = when (entry) {
        is TdApi.NetworkStatisticsEntryFile -> entry.sentBytes + entry.receivedBytes
        is TdApi.NetworkStatisticsEntryCall -> entry.sentBytes + entry.receivedBytes
        else -> 0L
    }

    /** Traffic not part of any file (TDLib's null or fileTypeNone) is messages, updates and the
     *  connection keeping itself alive. */
    private fun kind(entry: TdApi.NetworkStatisticsEntry): String {
        if (entry is TdApi.NetworkStatisticsEntryCall) return "calls"
        return when ((entry as? TdApi.NetworkStatisticsEntryFile)?.fileType) {
            null, is TdApi.FileTypeNone -> "messages"
            is TdApi.FileTypePhoto, is TdApi.FileTypeSelfDestructingPhoto -> "photos"
            is TdApi.FileTypeVideo, is TdApi.FileTypeSelfDestructingVideo -> "videos"
            is TdApi.FileTypeVideoNote, is TdApi.FileTypeSelfDestructingVideoNote -> "video messages"
            is TdApi.FileTypeAnimation -> "GIFs"
            is TdApi.FileTypeVoiceNote, is TdApi.FileTypeSelfDestructingVoiceNote -> "voice"
            is TdApi.FileTypeAudio -> "music"
            is TdApi.FileTypeDocument -> "files"
            is TdApi.FileTypeSticker -> "stickers"
            is TdApi.FileTypeThumbnail -> "thumbnails"
            is TdApi.FileTypeProfilePhoto -> "profile photos"
            else -> "other"
        }
    }
}
