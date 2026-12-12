package com.example.domain.model

enum class FormatCategory {
    COMBINED,
    VIDEO_ONLY,
    AUDIO_ONLY,
}

enum class EngineType(val key: String, val label: String) {
    MULTI_SEGMENT("multi_segment", "Segmented"),
    SINGLE_STREAM("single_stream", "Stream"),
    HLS_PLAYLIST("hls_playlist", "HLS"),
    YTDLP("ytdlp", "yt-dlp");

    companion object {
        fun fromKey(key: String): EngineType = entries.find { it.key == key } ?: MULTI_SEGMENT
    }
}

enum class DownloadEngineMode(val key: String, val label: String, val description: String) {
    MDM_AUTO("mdm_auto", "MDM (Default)", "Fast multi-connection Rust/Segmented engine"),
    YTDLP("ytdlp", "yt-dlp Default", "yt-dlp built-in downloader (best for tricky sites)");

    companion object {
        fun fromKey(key: String): DownloadEngineMode = entries.find { it.key == key } ?: MDM_AUTO
    }
}

enum class DownloadState(val key: String, val label: String) {
    QUEUED("queued", "Queued"),
    FETCHING("fetching", "Resolving"),
    DOWNLOADING("downloading", "Downloading"),
    PAUSED("paused", "Paused"),
    MERGING("merging", "Muxing & Saving"),
    UPLOADING("uploading", "Uploading"),
    COMPLETED("completed", "Completed"),
    FAILED("failed", "Failed"),
    CANCELLED("cancelled", "Cancelled");

    val isActive: Boolean
        get() = this == QUEUED || this == FETCHING || this == DOWNLOADING || this == PAUSED || this == MERGING || this == UPLOADING

    val isRunning: Boolean
        get() = this == QUEUED || this == FETCHING || this == DOWNLOADING || this == MERGING || this == UPLOADING

    companion object {
        fun fromKey(key: String): DownloadState = entries.find { it.key == key } ?: QUEUED
    }
}

enum class TelegramUploadState(val key: String) {
    NONE("none"),
    QUEUED("queued"),
    UPLOADING("uploading"),
    UPLOADED("uploaded"),
    FAILED("failed");

    companion object {
        fun fromKey(key: String): TelegramUploadState = entries.find { it.key == key } ?: NONE
    }
}

enum class ExtractionErrorKind {
    AUTH_REQUIRED,
    EXTRACTOR_OR_NETWORK,
    UNSUPPORTED,
    HTTP_400,
    HTTP_403,
    HTTP_429,
    NETWORK,
    NO_FORMATS,
    EXPIRED_URL,
}

/**
 * Real extraction pipeline stages, reported by the extractor as work
 * actually happens (no fake percentages). Displayed by the loading sheet.
 */
enum class ExtractionStage(val label: String) {
    DETECTING_PLATFORM("Detecting platform…"),
    RESOLVING_LINK("Resolving link…"),
    EXTRACTING_MEDIA("Extracting media information…"),
    FINDING_FORMATS("Finding available formats…"),
    PREPARING_OPTIONS("Preparing download options…"),
}

data class PlaylistEntry(
    val id: String,
    val title: String,
    val url: String,
    val thumbnailUrl: String? = null,
    val durationSec: Int? = null,
    val uploader: String? = null,
    val directFormats: List<FormatOption> = emptyList(),
)

data class FormatOption(
    val formatId: String,
    val ext: String,
    val resolution: String,
    val height: Int,
    val width: Int,
    val fps: Int,
    val vcodec: String,
    val acodec: String,
    val filesize: Long?,
    val filesizeApprox: Long?,
    val tbrKbps: Double?,
    val formatNote: String,
    val protocol: String,
    val url: String,
    val httpHeaders: Map<String, String> = emptyMap(),
    val language: String? = null,
    val dynamicRange: String? = null,
    val pairedAudioUrl: String? = null,
    val pairedAudioExt: String? = null,
) {
    val isVideoOnly: Boolean
        get() = vcodec != "none" && acodec == "none"

    val isAudioOnly: Boolean
        get() = vcodec == "none" && acodec != "none"

    val isCombined: Boolean
        get() = vcodec != "none" && acodec != "none"

    val category: FormatCategory
        get() = when {
            isAudioOnly -> FormatCategory.AUDIO_ONLY
            isVideoOnly -> FormatCategory.VIDEO_ONLY
            else -> FormatCategory.COMBINED
        }

    val isHls: Boolean
        get() = protocol.contains("m3u8", ignoreCase = true) ||
            url.contains(".m3u8", ignoreCase = true)

    val effectiveSizeBytes: Long?
        get() = filesize ?: filesizeApprox

    val isEstimatedSize: Boolean
        get() = filesize == null && filesizeApprox != null

    val qualityBadge: String
        get() {
            val cleanNote = formatNote.takeUnless { it.isBlank() || it.equals("null", ignoreCase = true) }
            val cleanRes = resolution.takeUnless { it.isBlank() || it.equals("null", ignoreCase = true) }
            return when {
                isAudioOnly -> cleanNote ?: "${tbrKbps?.toInt() ?: 128} kbps"
                height >= 4320 -> "8K"
                height >= 2160 -> "4K"
                height >= 1440 -> "1440p"
                height > 0 && fps >= 50 -> "${height}p${fps}"
                height > 0 -> "${height}p"
                cleanNote != null -> cleanNote
                cleanRes != null -> cleanRes
                formatId.equals("hd", ignoreCase = true) -> "HD"
                formatId.equals("sd", ignoreCase = true) -> "SD"
                else -> ext.uppercase().ifBlank { "VIDEO" }
            }
        }
}

data class MediaInfoResult(
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String?,
    val durationSec: Int?,
    val siteName: String,
    val cookieSiteUsed: String?,
    val formats: List<FormatOption>,
    val isDirectFile: Boolean = false,
    val directMimeType: String? = null,
    val directFileSize: Long? = null,
    val directFileName: String? = null,
    val acceptsRanges: Boolean = true,
    val entries: List<PlaylistEntry> = emptyList(),
) {
    val isCollection: Boolean
        get() = entries.isNotEmpty()
}
