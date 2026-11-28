package com.mingdai.toTool.screencast

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * 通过 AudioPlaybackCapture 捕获媒体播放（Android 10+）。不需要 root/Shizuku，
 * 但应用可以选择退出捕获；工具页仍按需求只在配置高级权限后开放此开关。
 * PCM 为 48 kHz / 单声道 / 16 bit，直接通过 WebSocket 发给浏览器。
 */
internal class ScreenAudioCapture(private val projection: MediaProjection) {
    companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNEL_MASK = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    }

    private val running = AtomicBoolean(false)
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    fun start(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_MASK, ENCODING)
        val audioRecord = runCatching {
            AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(CHANNEL_MASK)
                        .setEncoding(ENCODING)
                        .build(),
                )
                .setBufferSizeInBytes(max(minBuffer, SAMPLE_RATE))
                .build()
        }.getOrNull() ?: return false
        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord.release()
            return false
        }
        record = audioRecord
        running.set(true)
        thread = Thread({
            val buffer = ByteArray(4096)
            runCatching { audioRecord.startRecording() }
            while (running.get() && !Thread.currentThread().isInterrupted) {
                val read = runCatching {
                    audioRecord.read(buffer, 0, buffer.size)
                }.getOrDefault(-1)
                if (read > 0) {
                    ScreenCastController.pushAudio(buffer.copyOf(read))
                } else if (read < 0) {
                    break
                }
            }
            runCatching { audioRecord.stop() }
        }, "totool-cast-audio").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stop() {
        running.set(false)
        thread?.interrupt()
        thread = null
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
    }
}
