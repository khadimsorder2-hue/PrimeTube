package com.github.libretube.helpers

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * PrimeTube: zero-bloat native Android MediaExtractor + MediaMuxer merger.
 *
 * Combines a separate DASH video-only file and audio-only file into ONE single
 * playable `.mp4` (or `.webm`) video file without re-encoding, so high-resolution
 * YouTube downloads (720p/1080p/1440p/4K) always save as a single video with audio.
 */
object PrimeMediaMuxer {

    private const val BUFFER_SIZE = 512 * 1024 // 512 KB — low-RAM friendly

    fun mux(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        useWebm: Boolean = false
    ): Boolean {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null

        return try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoTrackIndex = findTrack(videoExtractor, "video/")
            val audioTrackIndex = findTrack(audioExtractor, "audio/")
            if (videoTrackIndex < 0 || audioTrackIndex < 0) return false

            videoExtractor.selectTrack(videoTrackIndex)
            audioExtractor.selectTrack(audioTrackIndex)

            val videoFormat = videoExtractor.getTrackFormat(videoTrackIndex)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIndex)

            val outputFormat = if (useWebm) {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            } else {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }

            muxer = MediaMuxer(outputFile.absolutePath, outputFormat)
            val muxVideoTrack = muxer.addTrack(videoFormat)
            val muxAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()

            val buffer = ByteBuffer.allocate(BUFFER_SIZE)
            val bufferInfo = MediaCodec.BufferInfo()

            copySamples(videoExtractor, muxer, muxVideoTrack, buffer, bufferInfo)
            copySamples(audioExtractor, muxer, muxAudioTrack, buffer, bufferInfo)

            muxer.stop()
            outputFile.isFile && outputFile.length() > 0L
        } catch (e: Exception) {
            e.printStackTrace()
            runCatching { outputFile.delete() }
            false
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun findTrack(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(mimePrefix)) return i
        }
        return -1
    }

    private fun copySamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        trackIndex: Int,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo
    ) {
        var lastPts = -1L
        while (true) {
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break

            val pts = extractor.sampleTime
            if (pts < 0) {
                extractor.advance()
                continue
            }
            // Ensure strictly non-decreasing timestamps for strict MediaMuxer implementations
            val safePts = if (lastPts >= 0 && pts < lastPts) lastPts else pts
            lastPts = safePts

            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = safePts
            info.flags = mapSampleFlags(extractor.sampleFlags)

            muxer.writeSampleData(trackIndex, buffer, info)
            extractor.advance()
        }
    }

    private fun mapSampleFlags(extractorFlags: Int): Int {
        var flags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }
}
