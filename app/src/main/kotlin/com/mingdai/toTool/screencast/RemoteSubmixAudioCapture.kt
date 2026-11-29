package com.mingdai.toTool.screencast

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.mingdai.toTool.shizuku.ShizukuAccess
import com.mingdai.toTool.shizuku.ShizukuState
import java.util.concurrent.atomic.AtomicBoolean
import rikka.shizuku.Shizuku

/**
 * 主进程侧的 REMOTE_SUBMIX 客户端。Shizuku 就绪时绑定 UserService，
 * 让 shell/root 进程打开系统 REMOTE_SUBMIX 音频源；绑定或启动失败时回调
 * [onFailed]，投屏服务会回退到 AudioPlaybackCapture。
 */
internal class RemoteSubmixAudioCapture(
    private val context: Context,
    private val onPcmData: (ByteArray) -> Unit,
    private val onStarted: () -> Unit,
    private val onFailed: (String) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val stopped = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private var service: IRemoteSubmixService? = null
    private var args: Shizuku.UserServiceArgs? = null
    private var connection: ServiceConnection? = null

    private val callback = object : IRemoteSubmixCallback.Stub() {
        override fun onPcm(data: ByteArray?) {
            if (!stopped.get() && data != null) onPcmData(data)
        }

        override fun onError(message: String?) {
            fail(message ?: "REMOTE_SUBMIX 捕获失败")
        }
    }

    private val timeout = Runnable {
        if (!started.get() && !stopped.get()) {
            fail("连接 REMOTE_SUBMIX 服务超时")
        }
    }

    fun start(): Boolean {
        if (ShizukuAccess.state(context) != ShizukuState.READY) return false
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        }.getOrDefault(1)
        val serviceArgs = Shizuku.UserServiceArgs(
            ComponentName(context, RemoteSubmixService::class.java),
        )
            .daemon(false)
            .processNameSuffix("submix")
            .debuggable(false)
            .version(version)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (stopped.get()) return
                if (binder == null) {
                    fail("REMOTE_SUBMIX 服务返回空 Binder")
                    return
                }
                val remote = IRemoteSubmixService.Stub.asInterface(binder)
                service = remote
                runCatching {
                    remote.start(callback, 48_000)
                }.onSuccess {
                    if (!stopped.get() && started.compareAndSet(false, true)) {
                        handler.removeCallbacks(timeout)
                        onStarted()
                    }
                }.onFailure {
                    fail("启动 REMOTE_SUBMIX 失败：${it.message ?: it.javaClass.simpleName}")
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!stopped.get()) fail("REMOTE_SUBMIX 服务已断开")
            }
        }
        args = serviceArgs
        connection = conn
        return runCatching {
            Shizuku.bindUserService(serviceArgs, conn)
            handler.postDelayed(timeout, 6_000L)
            true
        }.getOrDefault(false)
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        handler.removeCallbacks(timeout)
        runCatching { service?.stop() }
        service = null
        val userServiceArgs = args
        val userServiceConnection = connection
        if (userServiceArgs != null && userServiceConnection != null) {
            runCatching {
                Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true)
            }
        }
        args = null
        connection = null
    }

    private fun fail(message: String) {
        if (!stopped.compareAndSet(false, true)) return
        handler.removeCallbacks(timeout)
        runCatching { service?.stop() }
        service = null
        val userServiceArgs = args
        val userServiceConnection = connection
        if (userServiceArgs != null && userServiceConnection != null) {
            runCatching {
                Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true)
            }
        }
        args = null
        connection = null
        onFailed(message)
    }
}
