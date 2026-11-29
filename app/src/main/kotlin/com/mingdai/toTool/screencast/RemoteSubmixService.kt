package com.mingdai.toTool.screencast

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Process
import kotlin.math.max
import kotlin.system.exitProcess

/**
 * Shizuku UserService：以 shell / root 身份运行，使用 scrcpy 同款
 * REMOTE_SUBMIX 音频源捕获系统播放，PCM 通过 AIDL 回调给主进程。
 * 普通应用进程没有 CAPTURE_AUDIO_OUTPUT，只有这里才拿得到该音源。
 */
class RemoteSubmixService : IRemoteSubmixService.Stub {
    private var serviceContext: Context? = null
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile
    private var running = false

    constructor() : super()

    constructor(context: Context) : super() {
        serviceContext = context
    }

    override fun start(callback: IRemoteSubmixCallback?, sampleRate: Int) {
        stopInternal()
        val rate = sampleRate.coerceIn(8_000, 192_000)
        val minBuffer = AudioRecord.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            callback?.onError("音频设备不支持 48 kHz 单声道 PCM")
            return
        }
        val audioRecord = runCatching {
            val builder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(max(minBuffer, rate * 2))
            serviceContext?.let { context ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    builder.setContext(ShellAudioContext(context))
                } else {
                    builder.setContext(context)
                }
            }
            builder.build()
        }.getOrNull()
        if (audioRecord == null || audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { audioRecord?.release() }
            callback?.onError("REMOTE_SUBMIX 初始化失败，可能没有 CAPTURE_AUDIO_OUTPUT 权限")
            return
        }
        record = audioRecord
        running = true
        thread = Thread({
            if (runCatching { audioRecord.startRecording() }.isFailure) {
                callback?.onError("REMOTE_SUBMIX 启动录音失败")
                stopInternal()
                return@Thread
            }
            val buffer = ByteArray(4096)
            while (running && !Thread.currentThread().isInterrupted) {
                val read = runCatching {
                    audioRecord.read(buffer, 0, buffer.size)
                }.getOrDefault(-1)
                if (read > 0) {
                    runCatching { callback?.onPcm(buffer.copyOf(read)) }.onFailure { break }
                } else if (read < 0) {
                    break
                }
            }
            stopInternal()
        }, "totool-remote-submix").apply {
            isDaemon = true
            start()
        }
    }

    override fun stop() {
        stopInternal()
    }

    override fun destroy() {
        stopInternal()
        exitProcess(0)
    }

    private fun stopInternal() {
        running = false
        thread?.interrupt()
        thread = null
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
    }
}

/**
 * UserService 不是正常应用进程，没有包名/attribution；AudioRecord 在 Android 12+
 * 会做权限归属检查。这里伪装成 com.android.shell，和 scrcpy 的 FakeContext 同理。
 */
private class ShellAudioContext(base: Context) : ContextWrapper(base) {
    override fun getPackageName(): String = "com.android.shell"

    override fun getOpPackageName(): String = "com.android.shell"

    override fun getApplicationContext(): Context = this

    @Suppress("unused")
    override fun getAttributionSource(): AttributionSource =
        AttributionSource.Builder(Process.myUid())
            .setPackageName("com.android.shell")
            .build()
}
