package com.mingdai.toTool.screencast

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mingdai.toTool.MainActivity
import com.mingdai.toTool.R
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/** MediaProjection 捕获 + 本地 HTTP 服务；作为前台服务在后台继续投屏。 */
class ScreenCastService : Service() {
    companion object {
        private const val CHANNEL_ID = "screencast"
        private const val NOTIFICATION_ID = 4601
        private const val MAX_SIDE = 1280
        private const val FRAME_INTERVAL_MS = 66L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var server: ScreenCastServer? = null
    private var audio: ScreenAudioCapture? = null
    private var remoteAudio: RemoteSubmixAudioCapture? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var lastFrameAt = 0L
    private val stopping = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        displayManager = getSystemService(DisplayManager::class.java)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ScreenCastController.ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }
        val resultCode = intent?.getIntExtra(
            ScreenCastController.EXTRA_RESULT_CODE,
            Activity.RESULT_CANCELED,
        ) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val resultData = intent?.getParcelableExtra<Intent>(ScreenCastController.EXTRA_RESULT_DATA)
        val audioEnabled = intent?.getBooleanExtra(ScreenCastController.EXTRA_AUDIO, false) ?: false
        startForegroundWithType()
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            fail("没有拿到屏幕录制授权。")
            return START_NOT_STICKY
        }
        if (projection != null) {
            // 已经在投屏：重复 START 只忽略，不能走 stopSelf 的拆除路径，
            // 否则刚重建的会话会被 onDestroy 立刻拆掉。
            return START_NOT_STICKY
        }
        stopping.set(false)
        val manager = getSystemService(MediaProjectionManager::class.java)
        val mediaProjection = runCatching {
            manager?.getMediaProjection(resultCode, resultData)
        }.getOrNull()
        if (mediaProjection == null) {
            fail("无法创建 MediaProjection。")
            return START_NOT_STICKY
        }
        projection = mediaProjection
        mediaProjection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    stopEverything()
                }
            },
            handler,
        )
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == android.view.Display.DEFAULT_DISPLAY && projection != null) {
                    handler.post { restartCapture() }
                }
            }
        }
        displayListener = listener

        val newServer = ScreenCastServer()
        val port = newServer.start()
        if (port == null) {
            fail("端口 1027–1127 都被占用，无法启动网页服务。")
            return START_NOT_STICKY
        }
        server = newServer
        ScreenCastController.resetClients()
        val (width, height) = captureSize()
        ScreenCastController.publish(
            ScreenCastState(
                running = true,
                port = port,
                width = width,
                height = height,
                advanced = audioEnabled,
                audio = false,
            ),
        )
        if (!startCapture(mediaProjection)) {
            fail("无法创建屏幕捕获缓冲区。")
            return START_NOT_STICKY
        }
        displayManager?.registerDisplayListener(listener, handler)
        if (audioEnabled) {
            startBestAudio(mediaProjection)
        }
        updateNotification()
        return START_NOT_STICKY
    }

    private fun startBestAudio(mediaProjection: MediaProjection) {
        ScreenCastController.update {
            it.copy(audioBackend = "正在启动 REMOTE_SUBMIX", audioError = null)
        }
        val remote = RemoteSubmixAudioCapture(
            context = this,
            onPcmData = { pcm -> ScreenCastController.pushAudio(pcm) },
            onStarted = {
                handler.post {
                    if (!stopping.get()) {
                        ScreenCastController.update {
                            it.copy(
                                audio = true,
                                audioBackend = "REMOTE_SUBMIX",
                                audioError = null,
                            )
                        }
                        updateNotification()
                    }
                }
            },
            onFailed = { message ->
                handler.post {
                    if (stopping.get()) return@post
                    remoteAudio?.stop()
                    remoteAudio = null
                    ScreenCastController.update {
                        it.copy(
                            audio = false,
                            audioBackend = "尝试 AudioPlaybackCapture",
                            audioError = message,
                        )
                    }
                    startPlaybackAudio(mediaProjection, message)
                }
            },
        )
        if (remote.start()) {
            remoteAudio = remote
        } else {
            ScreenCastController.update {
                it.copy(audioBackend = "使用 AudioPlaybackCapture")
            }
            startPlaybackAudio(mediaProjection)
        }
    }

    private fun startPlaybackAudio(mediaProjection: MediaProjection, previousError: String? = null) {
        val capture = ScreenAudioCapture(mediaProjection) { message ->
            ScreenCastController.update {
                it.copy(
                    audio = false,
                    audioBackend = "不可用",
                    audioError = message,
                )
            }
        }
        if (capture.start()) {
            audio = capture
            ScreenCastController.update {
                it.copy(
                    audio = true,
                    audioBackend = "AudioPlaybackCapture",
                    audioError = null,
                )
            }
            updateNotification()
        } else {
            val detail = listOfNotNull(
                previousError?.let { "REMOTE_SUBMIX：$it" },
                capture.error ?: "AudioPlaybackCapture 启动失败",
            ).joinToString("；")
            ScreenCastController.update {
                it.copy(
                    audio = false,
                    audioBackend = "不可用",
                    audioError = detail,
                )
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (projection != null) {
            handler.post { restartCapture() }
        }
    }

    private fun startCapture(mediaProjection: MediaProjection): Boolean {
        val (width, height) = captureSize()
        if (width <= 0 || height <= 0) return false
        val imageReader = createReader(width, height) ?: return false
        val density = resources.displayMetrics.densityDpi
        val virtualDisplay = runCatching {
            mediaProjection.createVirtualDisplay(
                "toToolScreenCast",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                handler,
            )
        }.getOrNull()
        if (virtualDisplay == null) {
            imageReader.close()
            return false
        }
        reader = imageReader
        display = virtualDisplay
        ScreenCastController.update { it.copy(width = width, height = height) }
        return true
    }

    private fun createReader(width: Int, height: Int): ImageReader? {
        val imageReader = runCatching {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        }.getOrNull() ?: return null
        imageReader.setOnImageAvailableListener({ source ->
            handleImage(source)
        }, handler)
        return imageReader
    }

    private fun restartCapture() {
        val mediaProjection = projection ?: return
        val (width, height) = captureSize()
        if (width <= 0 || height <= 0) return
        val current = ScreenCastController.state.value
        if (display == null) {
            startCapture(mediaProjection)
            return
        }
        if (width == current.width && height == current.height) return

        // Android 14+ 不允许对同一个 MediaProjection 第二次 createVirtualDisplay，
        // 旋转时只能 resize + setSurface，不能重建 VirtualDisplay。
        val newReader = createReader(width, height) ?: run {
            ScreenCastController.update { it.copy(error = "无法创建新的画面缓冲区。") }
            return
        }
        val targetDisplay = display ?: run {
            newReader.close()
            return
        }
        val oldReader = reader
        try {
            targetDisplay.resize(width, height, resources.displayMetrics.densityDpi)
            targetDisplay.setSurface(newReader.surface)
            reader = newReader
            ScreenCastController.update { it.copy(width = width, height = height, error = null) }
            runCatching { oldReader?.setOnImageAvailableListener(null, null) }
            runCatching { oldReader?.close() }
        } catch (e: Exception) {
            runCatching { newReader.close() }
            ScreenCastController.update {
                it.copy(error = "无法调整投屏尺寸：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun handleImage(source: ImageReader) {
        val image = runCatching { source.acquireLatestImage() }.getOrNull() ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < FRAME_INTERVAL_MS) return
            lastFrameAt = now
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride.coerceAtLeast(1)
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val paddedWidth = image.width + rowPadding / pixelStride
            val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            val frame = if (paddedWidth != image.width) {
                Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            } else {
                padded
            }
            val jpeg = ByteArrayOutputStream()
            frame.compress(Bitmap.CompressFormat.JPEG, 60, jpeg)
            ScreenCastController.pushFrame(jpeg.toByteArray())
            if (frame !== padded) frame.recycle()
            padded.recycle()
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }

    private fun captureSize(): Pair<Int, Int> {
        val manager = getSystemService(WINDOW_SERVICE) as? WindowManager
            ?: return 0 to 0
        val width: Int
        val height: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = manager.currentWindowMetrics.bounds
            width = bounds.width()
            height = bounds.height()
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            manager.defaultDisplay.getRealMetrics(metrics)
            width = metrics.widthPixels
            height = metrics.heightPixels
        }
        if (width <= 0 || height <= 0) return 0 to 0
        val scale = (MAX_SIDE.toFloat() / max(width, height)).coerceAtMost(1f)
        val scaledWidth = ((width * scale).toInt().coerceAtLeast(2) / 2) * 2
        val scaledHeight = ((height * scale).toInt().coerceAtLeast(2) / 2) * 2
        return scaledWidth to scaledHeight
    }

    private fun fail(message: String) {
        ScreenCastController.publish(ScreenCastState(error = message))
        stopEverything()
    }

    private fun stopEverything() {
        if (!stopping.compareAndSet(false, true)) return
        displayListener?.let { listener ->
            runCatching { displayManager?.unregisterDisplayListener(listener) }
        }
        displayListener = null
        ScreenCastController.publish(ScreenCastState(error = ScreenCastController.state.value.error))
        ScreenCastController.clearFrames()
        ScreenCastController.resetClients()
        remoteAudio?.stop()
        remoteAudio = null
        audio?.stop()
        audio = null
        runCatching { display?.release() }
        display = null
        runCatching { reader?.close() }
        reader = null
        server?.stop()
        server = null
        runCatching { projection?.stop() }
        projection = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf() }
    }

    override fun onDestroy() {
        stopping.set(true)
        displayListener?.let { listener ->
            runCatching { displayManager?.unregisterDisplayListener(listener) }
        }
        displayListener = null
        remoteAudio?.stop()
        remoteAudio = null
        audio?.stop()
        audio = null
        runCatching { display?.release() }
        display = null
        runCatching { reader?.close() }
        reader = null
        server?.stop()
        server = null
        runCatching { projection?.stop() }
        projection = null
        val error = ScreenCastController.state.value.error
        ScreenCastController.publish(ScreenCastState(error = error))
        ScreenCastController.clearFrames()
        super.onDestroy()
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        runCatching { manager?.notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun startForegroundWithType() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "浏览器投屏",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "在局域网内通过浏览器查看手机屏幕"
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(): Notification {
        val state = ScreenCastController.state.value
        val text = if (state.port != null) {
            "端口 ${state.port} · ${if (state.audio) "画面 + 音频" else "仅画面"}"
        } else {
            "正在启动…"
        }
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TOOL_ID, ScreenCastController.TOOL_ID)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ScreenCastService::class.java).setAction(ScreenCastController.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("浏览器投屏")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "停止", stopIntent)
            .build()
    }
}
