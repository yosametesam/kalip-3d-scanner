package com.kalip3d.scanner.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/**
 * Native Android hardware-accelerated H.264 MP4 encoder (MediaCodec + MediaMuxer)
 * for 360° turntable showcase videos. Works reliably on Android WebView (Honor Magic 8 Pro &
 * Meta Quest 3) where browser MediaRecorder / blob downloads fail silently.
 */
class TurntableMp4Encoder(
    private val width: Int = 640,
    private val height: Int = 480,
    private val fps: Int = 24,
    private val bitRate: Int = 2_400_000
) {
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var tempFile: File? = null
    private var trackIndex: Int = -1
    private var muxerStarted: Boolean = false
    private var frameIndex: Long = 0L
    private var useSemiPlanar: Boolean = true

    fun start(cacheDir: File): Boolean {
        return try {
            val w = width and 1.inv()
            val h = height and 1.inv()
            tempFile = File(cacheDir, "turntable_${System.currentTimeMillis()}.mp4")
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            // Detect whether encoder prefers NV12 (semi-planar) or I420 (planar)
            val caps = enc.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val formats = caps.colorFormats
            val chosenColor = when {
                formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) -> {
                    useSemiPlanar = true
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                }
                formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) -> {
                    useSemiPlanar = false
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
                }
                else -> {
                    useSemiPlanar = true
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                }
            }
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, chosenColor)
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()

            codec = enc
            muxer = MediaMuxer(tempFile!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            trackIndex = -1
            muxerStarted = false
            frameIndex = 0L
            true
        } catch (_: Throwable) {
            releaseSilently()
            false
        }
    }

    fun pushJpegFrame(jpegBytes: ByteArray): Boolean {
        val enc = codec ?: return false
        val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: return false
        val scaled = if (bmp.width != width || bmp.height != height) {
            Bitmap.createScaledBitmap(bmp, width, height, true).also { bmp.recycle() }
        } else {
            bmp
        }
        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)
        scaled.recycle()

        val yuv = if (useSemiPlanar) {
            argbToNv12(pixels, width, height)
        } else {
            argbToI420(pixels, width, height)
        }

        val inputIdx = enc.dequeueInputBuffer(15_000)
        if (inputIdx >= 0) {
            val inputBuf = enc.getInputBuffer(inputIdx) ?: return false
            inputBuf.clear()
            inputBuf.put(yuv, 0, yuv.size.coerceAtMost(inputBuf.capacity()))
            val ptsUs = frameIndex * 1_000_000L / fps
            enc.queueInputBuffer(inputIdx, 0, yuv.size.coerceAtMost(inputBuf.capacity()), ptsUs, 0)
            frameIndex++
        }
        drainEncoder(endOfStream = false)
        return true
    }

    fun finishAndSaveToMovies(context: Context, filename: String): SavedExportResult {
        val enc = codec ?: return SavedExportResult(false, "", null, 0, "video/mp4", "Encoder not started")
        try {
            val inputIdx = enc.dequeueInputBuffer(15_000)
            if (inputIdx >= 0) {
                val ptsUs = frameIndex * 1_000_000L / fps
                enc.queueInputBuffer(inputIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            drainEncoder(endOfStream = true)
            val file = tempFile
            releaseSilently()
            if (file == null || !file.exists() || file.length() == 0L) {
                return SavedExportResult(false, "", null, 0, "video/mp4", "Empty MP4 output")
            }
            val bytes = file.readBytes()
            file.delete()
            return MediaStoreExportManager.saveVideoToMovies(context, filename, bytes, "video/mp4")
        } catch (t: Throwable) {
            releaseSilently()
            return SavedExportResult(false, "", null, 0, "video/mp4", t.message ?: "MP4 finalize failed")
        }
    }

    private fun drainEncoder(endOfStream: Boolean) {
        val enc = codec ?: return
        val mux = muxer ?: return
        val info = MediaCodec.BufferInfo()
        val timeoutUs = if (endOfStream) 10_000L else 0L

        while (true) {
            val outIdx = enc.dequeueOutputBuffer(info, timeoutUs)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        trackIndex = mux.addTrack(enc.outputFormat)
                        mux.start()
                        muxerStarted = true
                    }
                }
                outIdx >= 0 -> {
                    val outBuf = enc.getOutputBuffer(outIdx)
                    if (outBuf != null && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0 && muxerStarted) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        mux.writeSampleData(trackIndex, outBuf, info)
                    }
                    enc.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }
    }

    fun releaseSilently() {
        try { codec?.stop() } catch (_: Throwable) {}
        try { codec?.release() } catch (_: Throwable) {}
        try { if (muxerStarted) muxer?.stop() } catch (_: Throwable) {}
        try { muxer?.release() } catch (_: Throwable) {}
        codec = null
        muxer = null
        muxerStarted = false
    }

    companion object {
        fun argbToNv12(argb: IntArray, width: Int, height: Int): ByteArray {
            val frameSize = width * height
            val yuv = ByteArray(frameSize * 3 / 2)
            var yIndex = 0
            var uvIndex = frameSize
            for (j in 0 until height) {
                for (i in 0 until width) {
                    val c = argb[j * width + i]
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF
                    val y = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                    yuv[yIndex++] = y.toByte()
                    if (j % 2 == 0 && i % 2 == 0 && uvIndex + 1 < yuv.size) {
                        val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                        val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                        yuv[uvIndex++] = u.toByte()
                        yuv[uvIndex++] = v.toByte()
                    }
                }
            }
            return yuv
        }

        fun argbToI420(argb: IntArray, width: Int, height: Int): ByteArray {
            val frameSize = width * height
            val qSize = frameSize / 4
            val yuv = ByteArray(frameSize * 3 / 2)
            var yIndex = 0
            var uIndex = frameSize
            var vIndex = frameSize + qSize
            for (j in 0 until height) {
                for (i in 0 until width) {
                    val c = argb[j * width + i]
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF
                    val y = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                    yuv[yIndex++] = y.toByte()
                    if (j % 2 == 0 && i % 2 == 0 && vIndex < yuv.size) {
                        val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                        val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                        yuv[uIndex++] = u.toByte()
                        yuv[vIndex++] = v.toByte()
                    }
                }
            }
            return yuv
        }
    }
}
