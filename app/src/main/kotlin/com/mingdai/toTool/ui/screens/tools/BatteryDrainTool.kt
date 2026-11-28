package com.mingdai.toTool.ui.screens.tools

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mingdai.toTool.ui.components.AppDialog
import com.mingdai.toTool.ui.components.HintText
import com.mingdai.toTool.ui.components.KeepScreenOn
import com.mingdai.toTool.ui.components.MessageCard
import com.mingdai.toTool.ui.components.PrimaryButton
import com.mingdai.toTool.ui.components.SectionLabel
import com.mingdai.toTool.ui.components.SelectChip
import com.mingdai.toTool.ui.components.ToolBody
import com.mingdai.toTool.ui.components.displayStyle
import com.mingdai.toTool.ui.components.findActivity
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info

private enum class DrainMode(val label: String) {
    LIGHT("轻度"),
    STANDARD("标准"),
    EXTREME("极限"),
    BEAST("狂暴90%"),
}

private data class DrainOptions(
    val screenMax: Boolean,
    val cpu: Boolean,
    val gpu: Boolean,
    val vibrate: Boolean,
    val flashlight: Boolean,
    val camera: Boolean,
    val silentAudio: Boolean,
    val cpuLevel: Int,
    val gpuLevel: Int,
    val targetBattery: Int,
    val maxMinutes: Int,
)

private fun DrainMode.options(): DrainOptions = when (this) {
    DrainMode.LIGHT -> DrainOptions(
        screenMax = false,
        cpu = false,
        gpu = true,
        vibrate = false,
        flashlight = false,
        camera = false,
        silentAudio = false,
        cpuLevel = 1,
        gpuLevel = 1,
        targetBattery = 20,
        maxMinutes = 15,
    )
    DrainMode.STANDARD -> DrainOptions(
        screenMax = true,
        cpu = true,
        gpu = true,
        vibrate = false,
        flashlight = false,
        camera = false,
        silentAudio = false,
        cpuLevel = 4,
        gpuLevel = 4,
        targetBattery = 10,
        maxMinutes = 30,
    )
    DrainMode.EXTREME -> DrainOptions(
        screenMax = true,
        cpu = true,
        gpu = true,
        vibrate = true,
        flashlight = false,
        camera = false,
        silentAudio = true,
        cpuLevel = 5,
        gpuLevel = 5,
        targetBattery = 10,
        maxMinutes = 30,
    )
    DrainMode.BEAST -> DrainOptions(
        screenMax = true,
        cpu = true,
        gpu = true,
        vibrate = true,
        flashlight = true,
        camera = true,
        silentAudio = true,
        cpuLevel = 5,
        gpuLevel = 5,
        targetBattery = 5,
        maxMinutes = 60,
    )
}

private data class DrainBattery(val level: Int, val temperatureC: Float, val charging: Boolean)

private data class DrainSample(val elapsedMs: Long, val level: Int)

private fun parseDrainBattery(intent: Intent): DrainBattery {
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    val percent = if (scale > 0 && level >= 0) level * 100 / scale else 0
    val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    return DrainBattery(
        level = percent,
        temperatureC = if (temp >= 0) temp / 10f else 0f,
        charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL,
    )
}

private fun levelLabel(level: Int): String = when (level.coerceIn(1, 5)) {
    1 -> "很低"
    2 -> "较低"
    3 -> "适中"
    4 -> "很高"
    else -> "满载"
}

private fun formatDrainElapsed(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val seconds = total % 60
    val minutes = total / 60 % 60
    val hours = total / 3600
    return if (hours > 0) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

private fun cpuThreadCount(level: Int): Int {
    val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    return when (level.coerceIn(1, 5)) {
        1 -> 1
        2 -> max(1, cores / 2)
        3 -> max(1, cores * 2 / 3)
        4 -> max(1, cores - 1)
        else -> cores
    }
}

private class CpuBurner(level: Int) {
    private val running = AtomicBoolean(true)
    private val threads = List(cpuThreadCount(level)) { index ->
        Thread({
            var value = 1.0 + index
            while (running.get() && !Thread.currentThread().isInterrupted) {
                repeat(80_000) {
                    value = value * 1.0000001192092896 + 0.0000001
                    if (value > 1.0e12) value = 1.0
                }
                sink = value
            }
        }, "totool-cpu-burn-$index").apply {
            priority = Thread.NORM_PRIORITY + 1
            isDaemon = true
        }
    }

    fun start() {
        threads.forEach { it.start() }
    }

    fun stop() {
        running.set(false)
        threads.forEach { it.interrupt() }
    }

    companion object {
        @Volatile
        private var sink: Double = 0.0
    }
}

private class SilentAudioPlayer {
    private val running = AtomicBoolean(true)
    private var track: AudioTrack? = null
    private var thread: Thread? = null

    fun start() {
        val sampleRate = 48_000
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return
        val audioTrack = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(max(minBuffer, sampleRate / 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return
        track = audioTrack
        thread = Thread({
            val buffer = ShortArray(max(512, sampleRate / 10))
            runCatching { audioTrack.play() }
            while (running.get() && !Thread.currentThread().isInterrupted) {
                if (audioTrack.write(buffer, 0, buffer.size) < 0) break
            }
        }, "totool-silent-audio").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        runCatching { track?.pause() }
        runCatching { track?.flush() }
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
        thread?.interrupt()
        thread = null
    }
}

private fun findTorchCameraId(manager: CameraManager): String? = runCatching {
    manager.cameraIdList.firstOrNull { id ->
        manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    }
}.getOrNull()

private fun vibratorFor(context: Context): Vibrator? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
}

@Composable
fun BatteryDrainTool(padding: PaddingValues) {
    val context = LocalContext.current
    val colors = MiuixTheme.colorScheme
    val activity = context.findActivity()
    val lifecycleOwner = LocalLifecycleOwner.current

    var mode by remember { mutableStateOf(DrainMode.STANDARD) }
    var screenMax by remember { mutableStateOf(true) }
    var cpuStress by remember { mutableStateOf(true) }
    var gpuStress by remember { mutableStateOf(true) }
    var vibrate by remember { mutableStateOf(false) }
    var flashlight by remember { mutableStateOf(false) }
    var cameraLoad by remember { mutableStateOf(false) }
    var silentAudio by remember { mutableStateOf(false) }
    var cpuLevel by remember { mutableIntStateOf(4) }
    var gpuLevel by remember { mutableIntStateOf(4) }
    var targetBattery by remember { mutableIntStateOf(10) }
    var maxMinutes by remember { mutableIntStateOf(30) }

    var battery by remember { mutableStateOf<DrainBattery?>(null) }
    var running by remember { mutableStateOf(false) }
    var startLevel by remember { mutableIntStateOf(0) }
    var startAt by remember { mutableLongStateOf(0L) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var samples by remember { mutableStateOf(listOf<DrainSample>()) }
    var endReason by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var helpOpen by remember { mutableStateOf(false) }
    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var pendingStart by remember { mutableStateOf(false) }

    fun applyMode(next: DrainMode) {
        mode = next
        val options = next.options()
        screenMax = options.screenMax
        cpuStress = options.cpu
        gpuStress = options.gpu
        vibrate = options.vibrate
        flashlight = options.flashlight
        cameraLoad = options.camera
        silentAudio = options.silentAudio
        cpuLevel = options.cpuLevel
        gpuLevel = options.gpuLevel
        targetBattery = options.targetBattery
        maxMinutes = options.maxMinutes
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        cameraGranted = granted
        if (!granted) {
            flashlight = false
            cameraLoad = false
            pendingStart = false
            error = "未授予相机权限，已关闭闪光灯和相机负载。"
        }
    }

    fun stopDrain(reason: String) {
        if (!running) return
        running = false
        endReason = reason
    }

    fun startDrain() {
        val snapshot = battery
        if (snapshot == null) {
            error = "正在读取电池信息，请稍后再试。"
            return
        }
        if (snapshot.charging) {
            error = "设备正在充电，请拔掉充电器后再开始耗电测试。"
            return
        }
        if (snapshot.level <= targetBattery) {
            error = "当前电量 ${snapshot.level}% 已不高于目标电量，请调低目标电量。"
            return
        }
        if ((flashlight || cameraLoad) && !cameraGranted) {
            pendingStart = true
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        startLevel = snapshot.level
        startAt = SystemClock.elapsedRealtime()
        elapsedMs = 0L
        samples = listOf(DrainSample(0L, snapshot.level))
        endReason = null
        error = null
        running = true
    }

    LaunchedEffect(pendingStart, cameraGranted) {
        if (pendingStart && cameraGranted) {
            pendingStart = false
            startDrain()
        }
    }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent != null) battery = parseDrainBattery(intent)
            }
        }
        val sticky = ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        if (sticky != null) battery = parseDrainBattery(sticky)
        onDispose { context.unregisterReceiver(receiver) }
    }

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val limitMs = maxMinutes * 60_000L
        while (running) {
            elapsedMs = SystemClock.elapsedRealtime() - startAt
            if (elapsedMs >= limitMs) {
                stopDrain("已达到最长运行时间 $maxMinutes 分钟。")
                break
            }
            delay(500)
        }
    }

    LaunchedEffect(running, battery?.level, battery?.charging, targetBattery) {
        if (!running) return@LaunchedEffect
        val snapshot = battery ?: return@LaunchedEffect
        when {
            snapshot.charging -> stopDrain("检测到设备开始充电，测试已停止。")
            snapshot.level <= targetBattery -> stopDrain("已达到目标电量 ${snapshot.level}%。")
        }
        if (running && samples.lastOrNull()?.level != snapshot.level) {
            samples = samples + DrainSample(elapsedMs, snapshot.level)
        }
    }

    KeepScreenOn(running)

    val screenMaxActive = running && screenMax
    DisposableEffect(screenMaxActive, activity) {
        val window = activity?.window
        val previous = window?.attributes?.screenBrightness ?: -1f
        if (screenMaxActive && window != null) {
            val attributes = window.attributes
            attributes.screenBrightness = 1f
            window.attributes = attributes
        }
        onDispose {
            if (screenMaxActive && window != null) {
                val attributes = window.attributes
                attributes.screenBrightness = previous
                window.attributes = attributes
            }
        }
    }

    DisposableEffect(running, cpuStress, cpuLevel) {
        val burner = if (running && cpuStress) CpuBurner(cpuLevel).also { it.start() } else null
        onDispose { burner?.stop() }
    }

    DisposableEffect(running, silentAudio) {
        val player = if (running && silentAudio) SilentAudioPlayer().also { it.start() } else null
        onDispose { player?.stop() }
    }

    DisposableEffect(running, vibrate) {
        val vibrator = if (running && vibrate) vibratorFor(context) else null
        if (vibrator?.hasVibrator() == true) {
            runCatching {
                vibrator.vibrate(
                    VibrationEffect.createWaveform(longArrayOf(0L, 220L, 140L), 0),
                )
            }
        }
        onDispose { runCatching { vibrator?.cancel() } }
    }

    DisposableEffect(running, cameraLoad, flashlight, cameraGranted) {
        val hasCameraFeature = running && cameraGranted && (cameraLoad || flashlight)
        if (!hasCameraFeature) return@DisposableEffect onDispose {}
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val torchId = cameraManager?.let(::findTorchCameraId)
        var provider: ProcessCameraProvider? = null
        var camera: androidx.camera.core.Camera? = null
        var analysis: ImageAnalysis? = null
        var analyzerExecutor: java.util.concurrent.ExecutorService? = null
        val disposed = AtomicBoolean(false)

        if (cameraLoad) {
            val future = runCatching { ProcessCameraProvider.getInstance(context) }.getOrNull()
            if (future == null) {
                error = "无法启动相机负载：当前设备没有可用的相机。"
            } else {
                future.addListener({
                    if (disposed.get()) return@addListener
                    runCatching {
                        val cameraProvider = future.get()
                        provider = cameraProvider
                        val executor = Executors.newSingleThreadExecutor()
                        analyzerExecutor = executor
                        val imageAnalysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                            .setTargetResolution(android.util.Size(1280, 720))
                            .build()
                        imageAnalysis.setAnalyzer(executor) { image ->
                            try {
                                val plane = image.planes[0].buffer
                                var checksum = 0L
                                var index = 0
                                while (index < plane.limit()) {
                                    checksum += plane.get(index).toInt()
                                    index += 32
                                }
                                if (checksum == Long.MIN_VALUE) checksum = 0L
                            } finally {
                                image.close()
                            }
                        }
                        analysis = imageAnalysis
                        cameraProvider.unbindAll()
                        val bound = cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            imageAnalysis,
                        )
                        camera = bound
                        if (flashlight) {
                            runCatching { bound.cameraControl.enableTorch(true) }
                        }
                    }.onFailure {
                        if (!disposed.get()) {
                            error = "相机负载启动失败：${it.message ?: it.javaClass.simpleName}"
                            cameraLoad = false
                        }
                    }
                }, ContextCompat.getMainExecutor(context))
            }
        } else if (flashlight && cameraManager != null && torchId != null) {
            runCatching { cameraManager.setTorchMode(torchId, true) }
        }

        onDispose {
            disposed.set(true)
            runCatching { camera?.cameraControl?.enableTorch(false) }
            runCatching { provider?.unbindAll() }
            runCatching { analysis?.clearAnalyzer() }
            runCatching { analyzerExecutor?.shutdownNow() }
            if (cameraManager != null && torchId != null) {
                runCatching { cameraManager.setTorchMode(torchId, false) }
            }
        }
    }

    ToolBody(padding) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "屏幕、CPU、GPU 等负载组合",
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { helpOpen = true }, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = "耗电测试说明",
                    tint = colors.onSurfaceVariantSummary,
                )
            }
        }

        val level = battery?.level ?: 0
        val rate = if (running && elapsedMs >= 60_000L && startLevel > 0) {
            (startLevel - level) / (elapsedMs / 3_600_000.0)
        } else {
            null
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.defaultColors(
                color = colors.primary.copy(alpha = 0.10f),
                contentColor = colors.onSurface,
            ),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (battery == null) "--" else "$level%",
                    style = displayStyle(44.sp),
                    color = colors.primary,
                )
                Text(
                    when {
                        running -> "测试进行中，离开当前页面会自动停止"
                        endReason != null -> endReason.orEmpty()
                        else -> "未开始，离开当前页面会自动停止"
                    },
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary,
                )
                LinearProgressIndicator(
                    progress = level / 100f,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "已运行 ${formatDrainElapsed(elapsedMs)}",
                            style = MiuixTheme.textStyles.footnote2,
                            color = colors.onSurfaceVariantSummary,
                        )
                        Text(
                            "温度 ${String.format(Locale.US, "%.1f", battery?.temperatureC ?: 0f)}℃",
                            style = MiuixTheme.textStyles.footnote2,
                            color = if ((battery?.temperatureC ?: 0f) >= 45f) colors.error
                            else colors.onSurfaceVariantSummary,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            if (rate == null) "耗电速度：运行 1 分钟后估算"
                            else "耗电速度：${String.format(Locale.US, "%.1f", rate)}%/小时",
                            style = MiuixTheme.textStyles.footnote2,
                            color = colors.onSurfaceVariantSummary,
                        )
                        if (startLevel > 0) {
                            Text(
                                "起始电量 $startLevel%",
                                style = MiuixTheme.textStyles.footnote2,
                                color = colors.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
                if ((battery?.temperatureC ?: 0f) >= 45f) {
                    Text(
                        "设备温度较高，建议停止测试并让手机散热。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = colors.error,
                    )
                }
            }
        }

        StressVisualCard(
            active = running && gpuStress,
            level = gpuLevel,
            samples = samples,
            targetBattery = targetBattery,
        )

        SectionLabel("耗电模式")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DrainMode.entries.forEach { option ->
                SelectChip(
                    selected = mode == option,
                    onClick = { if (!running) applyMode(option) },
                    label = option.label,
                    enabled = !running,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                DrainToggleRow(
                    "屏幕最高亮度",
                    "把当前窗口亮度拉到最高，并保持屏幕常亮",
                    screenMax,
                    { screenMax = it },
                    !running,
                )
                DrainToggleRow(
                    "CPU 持续计算",
                    "按下面的 CPU 强度持续跑浮点运算",
                    cpuStress,
                    { cpuStress = it },
                    !running,
                )
                DrainToggleRow(
                    "GPU 动画渲染",
                    "持续绘制高频动画，给 GPU 施加负载",
                    gpuStress,
                    { gpuStress = it },
                    !running,
                )
                DrainToggleRow(
                    "持续震动",
                    "循环驱动振动马达",
                    vibrate,
                    { vibrate = it },
                    !running,
                )
                DrainToggleRow(
                    "打开闪光灯",
                    "保持手电筒常亮，部分机型会明显发热",
                    flashlight,
                    { flashlight = it },
                    !running,
                )
                DrainToggleRow(
                    "相机采集负载",
                    "持续打开后置相机并读取分析帧",
                    cameraLoad,
                    { cameraLoad = it },
                    !running,
                )
                DrainToggleRow(
                    "静音音频输出",
                    "用 AudioTrack 循环播放静音 PCM",
                    silentAudio,
                    { silentAudio = it },
                    !running,
                )
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text(
                        "CPU 强度：$cpuLevel · ${levelLabel(cpuLevel)}",
                        style = MiuixTheme.textStyles.body2,
                    )
                    Slider(
                        value = cpuLevel.toFloat(),
                        onValueChange = { cpuLevel = it.roundToInt().coerceIn(1, 5) },
                        valueRange = 1f..5f,
                        enabled = !running,
                    )
                }
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text(
                        "GPU 强度：$gpuLevel · ${levelLabel(gpuLevel)}",
                        style = MiuixTheme.textStyles.body2,
                    )
                    Slider(
                        value = gpuLevel.toFloat(),
                        onValueChange = { gpuLevel = it.roundToInt().coerceIn(1, 5) },
                        valueRange = 1f..5f,
                        enabled = !running,
                    )
                }
            }
        }

        SectionLabel("停止条件")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("目标电量：$targetBattery%", style = MiuixTheme.textStyles.body2)
                Slider(
                    value = targetBattery.toFloat(),
                    onValueChange = { targetBattery = it.roundToInt().coerceIn(1, 50) },
                    valueRange = 1f..50f,
                    enabled = !running,
                )
                Text("最长运行：$maxMinutes 分钟", style = MiuixTheme.textStyles.body2)
                Slider(
                    value = maxMinutes.toFloat(),
                    onValueChange = { maxMinutes = ((it / 5f).roundToInt() * 5).coerceIn(5, 120) },
                    valueRange = 5f..120f,
                    enabled = !running,
                )
                HintText("电量到达目标或运行满最长时间后自动停止；充电、离开页面也会停止。")
            }
        }

        if ((flashlight || cameraLoad) && !cameraGranted) {
            MessageCard(
                title = "需要相机权限",
                message = "开始测试时会请求相机权限；拒绝后会自动关闭闪光灯和相机负载。",
                container = colors.secondaryContainer,
                content = colors.onSecondaryContainer,
            )
        }
        error?.let {
            MessageCard(
                title = "提示",
                message = it,
                container = colors.errorContainer,
                content = colors.onErrorContainer,
            )
        }
        endReason?.let {
            MessageCard(
                title = "测试结束",
                message = buildString {
                    append(it)
                    if (startLevel > 0) {
                        append("\n起始电量 $startLevel%，结束电量 ${battery?.level ?: 0}%，")
                        append("运行 ${formatDrainElapsed(elapsedMs)}。")
                    }
                },
                container = colors.secondaryContainer,
                content = colors.onSecondaryContainer,
            )
        }

        PrimaryButton(
            onClick = { if (running) stopDrain("已手动停止测试。") else startDrain() },
            modifier = Modifier.fillMaxWidth(),
            enabled = running || battery != null,
        ) {
            Text(if (running) "停止测试" else "开始耗电")
        }
        HintText(
            "耗电测试会明显发热并快速消耗电量，建议在通风处短时间使用；" +
                "AMOLED 屏幕长时间最高亮度可能留下残影。离开页面后所有负载和窗口亮度会自动恢复。",
        )
    }

    AppDialog(
        show = helpOpen,
        title = "耗电测试说明",
        onDismiss = { helpOpen = false },
        confirmText = "知道了",
        dismissText = null,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "通过组合屏幕、CPU、GPU、振动、闪光灯、相机和音频负载，观察电池下降速度和温度。",
                style = MiuixTheme.textStyles.footnote1,
            )
            Text(
                "测试只在当前页面运行，返回或离开页面会自动停止并恢复亮度、相机和手电筒。",
                style = MiuixTheme.textStyles.footnote1,
            )
            Text(
                "标准/极限模式会快速升温；如果温度超过 45℃ 或出现异常，请立即停止。",
                style = MiuixTheme.textStyles.footnote1,
            )
        }
    }
}

@Composable
private fun DrainToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MiuixTheme.textStyles.body2)
            Text(
                subtitle,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
private fun StressVisualCard(
    active: Boolean,
    level: Int,
    samples: List<DrainSample>,
    targetBattery: Int,
) {
    val colors = MiuixTheme.colorScheme
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active, level) {
        if (!active) return@LaunchedEffect
        val start = System.nanoTime()
        while (isActive) {
            withFrameNanos {
                phase = ((System.nanoTime() - start) / 1_000_000_000.0).toFloat()
            }
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = colors.surfaceContainer),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(128.dp),
        ) {
            if (active) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawRect(colors.primary.copy(alpha = 0.06f))
                    val count = 40 * level.coerceIn(1, 5)
                    repeat(count) { index ->
                        val speed = 0.35f + (index % 7) * 0.06f
                        val angle = phase * speed + index * 0.41f
                        val radius = min(size.width, size.height) *
                            (0.08f + 0.38f * ((index * 37 % 100) / 100f))
                        val center = Offset(
                            x = size.width / 2f + cos(angle) * radius,
                            y = size.height / 2f + sin(angle * 1.27f) * radius * 0.72f,
                        )
                        drawCircle(
                            color = if (index % 3 == 0) {
                                colors.primary.copy(alpha = 0.42f)
                            } else {
                                colors.onSurfaceVariantSummary.copy(alpha = 0.22f)
                            },
                            radius = (2f + (index % 5)).coerceAtLeast(1f),
                            center = center,
                        )
                    }
                }
            } else {
                BatteryChart(
                    samples = samples,
                    targetBattery = targetBattery,
                    modifier = Modifier.fillMaxSize().padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun BatteryChart(
    samples: List<DrainSample>,
    targetBattery: Int,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    Box(modifier = modifier) {
        if (samples.size < 2) {
            Text(
                "开始后这里会显示电量曲线",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            val primary = colors.primary
            val targetColor = colors.error.copy(alpha = 0.45f)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val targetY = size.height * (1f - targetBattery / 100f)
                drawLine(
                    color = targetColor,
                    start = Offset(0f, targetY),
                    end = Offset(size.width, targetY),
                    strokeWidth = 1.dp.toPx(),
                )
                val path = Path()
                val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
                samples.forEachIndexed { index, sample ->
                    val x = stepX * index
                    val y = size.height * (1f - sample.level / 100f)
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = primary, style = Stroke(width = 2.dp.toPx()))
            }
        }
    }
}
