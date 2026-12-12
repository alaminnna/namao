package com.example.service

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

object MediaMuxerHelper {

    private const val TAG = "MediaMuxerHelper"

    /**
     * Merges a video-only file and an audio-only file into one container
     * with Android [MediaMuxer] (zero-copy, native). FFmpeg is deliberately
     * NOT bundled (it cost ~132 MB across ABIs); if MediaMuxer rejects a
     * combination the caller fails loudly instead of shipping silent video.
     */
    suspend fun muxVideoAndAudio(
        context: Context,
        videoFile: File,
        audioFile: File,
        outputFile: File,
        preferWebm: Boolean = false,
    ): Boolean = withContext(Dispatchers.IO) {
        // `context` retained for call-site compatibility; merging is pure
        // MediaExtractor/MediaMuxer (no FFmpeg binary shipped).
        @Suppress("UNUSED_PARAMETER") val unusedContext = context
        val ok = muxWithMediaMuxer(videoFile, audioFile, outputFile, preferWebm)
        if (!ok) {
            Log.w(TAG, "MediaMuxer merge failed for ${videoFile.name} + ${audioFile.name}")
            runCatching { outputFile.delete() }
        }
        ok
    }

    private fun muxWithMediaMuxer(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        preferWebm: Boolean,
    ): Boolean {
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        return try {
            videoExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
            audioExtractor = MediaExtractor().apply { setDataSource(audioFile.absolutePath) }

            val videoTrackIdx = findTrackIndex(videoExtractor, "video/")
            val audioTrackIdx = findTrackIndex(audioExtractor, "audio/")
            if (videoTrackIdx < 0 || audioTrackIdx < 0) return false

            videoExtractor.selectTrack(videoTrackIdx)
            audioExtractor.selectTrack(audioTrackIdx)

            val outputFormat = if (preferWebm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            } else {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }

            muxer = MediaMuxer(outputFile.absolutePath, outputFormat)
            val muxVideoTrack = muxer.addTrack(videoExtractor.getTrackFormat(videoTrackIdx))
            val muxAudioTrack = muxer.addTrack(audioExtractor.getTrackFormat(audioTrackIdx))
            muxer.start()

            copyTrackSamples(videoExtractor, muxer, muxVideoTrack)
            copyTrackSamples(audioExtractor, muxer, muxAudioTrack)
            muxer.stop()
            true
        } catch (e: Exception) {
            Log.w(TAG, "muxWithMediaMuxer(preferWebm=$preferWebm) failed: ${e.message}", e)
            runCatching { outputFile.delete() }
            false
        } finally {
            runCatching { videoExtractor?.release() }
            runCatching { audioExtractor?.release() }
            runCatching { muxer?.release() }
        }
    }

    private fun findTrackIndex(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(mimePrefix)) return i
        }
        return -1
    }

    private fun copyTrackSamples(extractor: MediaExtractor, muxer: MediaMuxer, muxTrackIndex: Int) {
        val buffer = ByteBuffer.allocate(4 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = extractor.sampleTime
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(muxTrackIndex, buffer, info)
            extractor.advance()
        }
    }
}
