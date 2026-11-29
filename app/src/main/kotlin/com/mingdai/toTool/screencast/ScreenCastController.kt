package com.mingdai.toTool.screencast

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ScreenCastState(
    val running: Boolean = false,
    val port: Int? = null,
    val width: Int = 0,
    val height: Int = 0,
    val advanced: Boolean = false,
    val audio: Boolean = false,
    val audioBackend: String = "",
    val audioError: String? = null,
    val clients: Int = 0,
    val error: String? = null,
)

/** 投屏服务和网页共享的帧/状态。 */
object ScreenCastController {
    const val ACTION_START = "com.mingdai.toTool.screencast.START"
    const val ACTION_STOP = "com.mingdai.toTool.screencast.STOP"
    const val EXTRA_RESULT_CODE = "resultCode"
    const val EXTRA_RESULT_DATA = "resultData"
    const val EXTRA_AUDIO = "audio"
    const val TOOL_ID = "dev_screencast"

    private val _state = MutableStateFlow(ScreenCastState())
    val state: StateFlow<ScreenCastState> = _state.asStateFlow()

    internal val frames = MutableStateFlow<ByteArray?>(null)

    private val mutableAudio = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    internal val audioFrames: SharedFlow<ByteArray> get() = mutableAudio.asSharedFlow()
    private var clientCount = 0

    internal fun publish(state: ScreenCastState) {
        _state.value = state
    }

    internal fun update(transform: (ScreenCastState) -> ScreenCastState) {
        _state.update(transform)
    }

    internal fun pushFrame(jpeg: ByteArray) {
        frames.value = jpeg
    }

    internal fun pushAudio(pcm: ByteArray) {
        mutableAudio.tryEmit(pcm)
    }

    internal fun clearFrames() {
        frames.value = null
    }

    internal fun clientOpened() {
        synchronized(this) {
            clientCount++
            update { it.copy(clients = clientCount) }
        }
    }

    internal fun clientClosed() {
        synchronized(this) {
            if (clientCount > 0) clientCount--
            update { it.copy(clients = clientCount) }
        }
    }

    internal fun resetClients() {
        synchronized(this) {
            clientCount = 0
            update { it.copy(clients = 0) }
        }
    }

    fun stop(context: Context) {
        runCatching {
            context.startService(
                Intent(context, ScreenCastService::class.java).setAction(ACTION_STOP),
            )
        }
    }
}
