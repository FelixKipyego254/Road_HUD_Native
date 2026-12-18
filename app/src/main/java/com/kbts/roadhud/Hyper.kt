package com.kbts.roadhud

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.ParcelFileDescriptor
import android.view.Surface

// Hyperlapse writer: every frame handed in becomes ONE frame of a 30 fps 1080p H.264 clip (HUD burned in).
class HyperRecorder(private val pfd: ParcelFileDescriptor, private val st: HudState, bitrate: Int) {
    private val W = 1920
    private val H = 1080
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val surface: Surface
    private val info = MediaCodec.BufferInfo()
    private val bp = Paint(Paint.FILTER_BITMAP_FLAG)
    private var track = -1
    private var started = false
    private var written = 0L

    init {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
    }

    fun add(bmp: Bitmap, rot: Int) {
        val c = surface.lockHardwareCanvas()
        try {
            c.drawColor(Color.BLACK)
            c.save(); c.scale(W / bmp.width.toFloat(), H / bmp.height.toFloat())
            if (rot == 180) c.rotate(180f, bmp.width / 2f, bmp.height / 2f)
            c.drawBitmap(bmp, 0f, 0f, bp); c.restore()
            Hud.draw(c, W, H, st)
        } finally { surface.unlockCanvasAndPost(c) }
        drain(false)
    }

    private fun drain(end: Boolean) {
        if (end) codec.signalEndOfInputStream()
        var tries = 0
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (end) 10_000L else 0L)
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!end || ++tries > 300) return
            } else if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat); muxer.start(); started = true
            } else if (i >= 0) {
                val buf = codec.getOutputBuffer(i)!!
                val cfg = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                if (!cfg && info.size > 0 && started) {
                    info.presentationTimeUs = written * 33_333L   // fixed 30 fps playback
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    muxer.writeSampleData(track, buf, info); written++
                }
                val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                codec.releaseOutputBuffer(i, false)
                if (eos) return
            }
        }
    }

    fun finish() {
        try { drain(true) } catch (_: Exception) {}
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
        try { if (started) muxer.stop() } catch (_: Exception) {}
        try { muxer.release() } catch (_: Exception) {}
        try { surface.release() } catch (_: Exception) {}
        try { pfd.close() } catch (_: Exception) {}
    }
}
