package com.mingdai.toTool.teleprompter

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.mingdai.toTool.MainActivity
import com.mingdai.toTool.R
import com.mingdai.toTool.background.BackgroundTask
import com.mingdai.toTool.background.BackgroundTaskRegistry
import kotlin.math.roundToInt

/** 可拖动的悬浮提词窗口；用前台服务保证切到别的应用后还能继续。 */
class TeleprompterOverlayService : Service() {
    companion object {
        const val ACTION_START = "com.mingdai.toTool.teleprompter.START"
        const val ACTION_STOP = "com.mingdai.toTool.teleprompter.STOP"
        const val EXTRA_TITLE = "title"
        const val EXTRA_BODY = "body"
        const val EXTRA_SPEED = "speed"
        const val EXTRA_FONT = "font"
        const val TOOL_ID = "text_teleprompter"
        private const val TASK_ID = "teleprompter_overlay"
        private const val CHANNEL_ID = "teleprompter_overlay"
        private const val NOTIFICATION_ID = 4501
    }

    private var windowManager: WindowManager? = null
    private var root: LinearLayout? = null
    private var titleView: TextView? = null
    private var bodyView: TextView? = null
    private var scrollView: ScrollView? = null
    private var playButton: TextView? = null
    private var speedBar: SeekBar? = null
    private var fontBar: SeekBar? = null
    private var params: WindowManager.LayoutParams? = null
    private var playing = true
    private var speed = 3
    private var fontSp = 22
    private val handler = Handler(Looper.getMainLooper())
    private var scrollAccumulator = 0f
    private var lastScrollAt = 0L

    private val scrollRunnable = object : Runnable {
        override fun run() {
            if (!playing) return
            val scroller = scrollView ?: return
            val content = scroller.getChildAt(0)
            val maxScroll = ((content?.height ?: 0) - scroller.height).coerceAtLeast(0)
            if (maxScroll == 0 || scroller.scrollY >= maxScroll) {
                playing = false
                updatePlayButton()
                return
            }
            val now = SystemClock.uptimeMillis()
            val deltaMs = if (lastScrollAt == 0L) 16L else (now - lastScrollAt).coerceIn(1L, 100L)
            lastScrollAt = now
            // speed 1..20 对应约 3..60 dp/秒，最慢档足够慢。
            scrollAccumulator += speed * 3f * resources.displayMetrics.density * deltaMs / 1000f
            val step = scrollAccumulator.toInt()
            if (step > 0) {
                scrollAccumulator -= step
                scroller.scrollBy(0, step)
            }
            handler.postDelayed(this, 16L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as? WindowManager
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        if (!Settings.canDrawOverlays(this)) {
            stopEverything()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "提词器" }
        val body = intent?.getStringExtra(EXTRA_BODY).orEmpty()
        speed = (intent?.getIntExtra(EXTRA_SPEED, speed) ?: speed).coerceIn(1, 20)
        fontSp = (intent?.getIntExtra(EXTRA_FONT, fontSp) ?: fontSp).coerceIn(14, 48)
        if (root == null) {
            if (!createOverlay(title, body)) {
                stopEverything()
                return START_NOT_STICKY
            }
        } else {
            titleView?.text = title
            bodyView?.text = body
            bodyView?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fontSp.toFloat())
            speedBar?.progress = speed - 1
            fontBar?.progress = fontSp - 14
            scrollView?.scrollTo(0, 0)
            playing = true
            updatePlayButton()
            startScrollLoop()
            params?.let { layout ->
                root?.let { view -> windowManager?.updateViewLayout(view, layout) }
            }
        }
        BackgroundTaskRegistry.add(
            this,
            BackgroundTask(
                id = TASK_ID,
                toolId = TOOL_ID,
                title = "提词器悬浮窗",
                detail = title,
                keepAlive = false,
                cancel = { stopEverything() },
            ),
        )
        return START_NOT_STICKY
    }

    private fun createOverlay(title: String, body: String): Boolean {
        val manager = windowManager ?: return false
        val density = resources.displayMetrics.density
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xE61E1D22.toInt())
                cornerRadius = 20f * density
                setStroke((1f * density).roundToInt(), 0x33FFFFFF)
            }
            setPadding(
                (12f * density).roundToInt(),
                (8f * density).roundToInt(),
                (12f * density).roundToInt(),
                (8f * density).roundToInt(),
            )
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleText = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleView = titleText
        val play = controlButton("暂停") {
            playing = !playing
            updatePlayButton()
            if (playing) startScrollLoop() else handler.removeCallbacks(scrollRunnable)
        }
        playButton = play
        val close = controlButton("关闭") { stopEverything() }
        header.addView(titleText)
        header.addView(play)
        header.addView(close)
        attachDrag(header)

        val scroller = ScrollView(this).apply {
            isFillViewport = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            setPadding(0, (6f * density).roundToInt(), 0, (6f * density).roundToInt())
        }
        val bodyText = TextView(this).apply {
            text = body
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fontSp.toFloat())
            setLineSpacing(6f * density, 1f)
            setPadding(0, 0, 0, (32f * density).roundToInt())
        }
        scroller.addView(bodyText)
        scrollView = scroller
        bodyView = bodyText

        val speedRow = controlRow("速度")
        val speedControl = SeekBar(this).apply {
            max = 19
            progress = speed - 1
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    speed = (progress + 1).coerceIn(1, 20)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        speedBar = speedControl
        speedRow.addView(speedControl, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val fontRow = controlRow("字号")
        val fontControl = SeekBar(this).apply {
            max = 34
            progress = fontSp - 14
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    fontSp = (progress + 14).coerceIn(14, 48)
                    bodyView?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fontSp.toFloat())
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        fontBar = fontControl
        fontRow.addView(fontControl, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        panel.addView(
            header,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        panel.addView(scroller)
        panel.addView(speedRow)
        panel.addView(fontRow)

        val layout = WindowManager.LayoutParams(
            (screenWidth * 0.92f).roundToInt(),
            (screenHeight * 0.52f).roundToInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (72f * density).roundToInt()
        }
        return try {
            manager.addView(panel, layout)
            root = panel
            params = layout
            playing = true
            updatePlayButton()
            startScrollLoop()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun controlButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(0xFFFFD7D7.toInt())
            textSize = 13f
            setPadding((10f * resources.displayMetrics.density).roundToInt(), 6, (10f * resources.displayMetrics.density).roundToInt(), 6)
            setOnClickListener { onClick() }
        }

    private fun controlRow(label: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val title = TextView(this@TeleprompterOverlayService).apply {
                text = label
                setTextColor(0xCCFFFFFF.toInt())
                textSize = 12f
                minWidth = (38f * resources.displayMetrics.density).roundToInt()
            }
            addView(title)
        }

    private fun attachDrag(view: View) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        view.setOnTouchListener { _, event ->
            val layout = params ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = layout.x
                    startY = layout.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    layout.x = startX + (event.rawX - touchX).roundToInt()
                    layout.y = startY + (event.rawY - touchY).roundToInt()
                    root?.let { windowManager?.updateViewLayout(it, layout) }
                    true
                }
                else -> false
            }
        }
    }

    private fun startScrollLoop() {
        handler.removeCallbacks(scrollRunnable)
        scrollAccumulator = 0f
        lastScrollAt = 0L
        handler.post(scrollRunnable)
    }

    private fun updatePlayButton() {
        playButton?.text = if (playing) "暂停" else "继续"
    }

    private fun stopEverything() {
        handler.removeCallbacks(scrollRunnable)
        root?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        root = null
        scrollView = null
        bodyView = null
        BackgroundTaskRegistry.remove(TASK_ID)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(scrollRunnable)
        root?.let { view -> runCatching { windowManager?.removeView(view) } }
        root = null
        BackgroundTaskRegistry.remove(TASK_ID)
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "悬浮提词",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "在其他应用上显示提词器悬浮窗"
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TOOL_ID, TOOL_ID)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, TeleprompterOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("提词器悬浮窗")
            .setContentText("点击暂停 / 继续，或关闭悬浮窗")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "关闭", stopIntent)
            .build()
    }
}
