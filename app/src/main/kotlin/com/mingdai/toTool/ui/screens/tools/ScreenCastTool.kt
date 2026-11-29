package com.mingdai.toTool.ui.screens.tools

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.mingdai.toTool.permission.HighPermissionManager
import com.mingdai.toTool.screencast.ScreenCastController
import com.mingdai.toTool.screencast.ScreenCastService
import com.mingdai.toTool.shizuku.ShizukuAccess
import com.mingdai.toTool.shizuku.ShizukuState
import com.mingdai.toTool.ui.components.HintText
import com.mingdai.toTool.ui.components.MessageCard
import com.mingdai.toTool.ui.components.PrimaryButton
import com.mingdai.toTool.ui.components.SecondaryButton
import com.mingdai.toTool.ui.components.SectionLabel
import com.mingdai.toTool.ui.components.SelectChip
import com.mingdai.toTool.ui.components.ToolBody
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class CastStrategy(val label: String) {
    BASIC("基础"),
    ADVANCED("高级"),
}

private fun castLocalIpv4(): String? = runCatching {
    Collections.list(NetworkInterface.getNetworkInterfaces())
        .filter { it.isUp && !it.isLoopback }
        .flatMap { Collections.list(it.inetAddresses).filterIsInstance<Inet4Address>() }
        .firstOrNull { !it.isLinkLocalAddress }
        ?.hostAddress
}.getOrNull()

@Composable
fun ScreenCastTool(padding: PaddingValues) {
    val context = LocalContext.current
    val state by ScreenCastController.state.collectAsState()
    val projectionManager = remember {
        context.getSystemService(MediaProjectionManager::class.java)
    }
    var strategy by rememberSaveable { mutableStateOf(CastStrategy.BASIC) }
    val advanced = strategy == CastStrategy.ADVANCED
    var starting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingStart by remember { mutableStateOf(false) }
    var recordGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var highPermission by remember { mutableStateOf(HighPermissionManager.status(context)) }
    var shizukuReady by remember {
        mutableStateOf(ShizukuAccess.state(context) == ShizukuState.READY)
    }
    var notificationGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val localIp = remember { castLocalIpv4() }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notificationGranted = granted }

    LaunchedEffect(Unit) {
        if (!notificationGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        while (true) {
            val snapshot = withContext(Dispatchers.IO) {
                HighPermissionManager.status(context) to
                    (ShizukuAccess.state(context) == ShizukuState.READY)
            }
            highPermission = snapshot.first
            shizukuReady = snapshot.second
            delay(1500)
        }
    }

    LaunchedEffect(state.running, state.advanced) {
        if (state.running) {
            strategy = if (state.advanced) CastStrategy.ADVANCED else CastStrategy.BASIC
        }
    }

    LaunchedEffect(state.running, state.error) {
        if (state.running || state.error != null) starting = false
    }
    LaunchedEffect(starting) {
        if (starting) {
            delay(12_000)
            if (!state.running) starting = false
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        recordGranted = granted
        if (!granted) {
            pendingStart = false
            starting = false
            error = "未授予录音权限，无法启动高级捕获；可以切换到基础模式只投画面。"
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK || data == null) {
            starting = false
            error = "没有获得屏幕录制授权。"
            return@rememberLauncherForActivityResult
        }
        val intent = Intent(context, ScreenCastService::class.java)
            .setAction(ScreenCastController.ACTION_START)
            .putExtra(ScreenCastController.EXTRA_RESULT_CODE, result.resultCode)
            .putExtra(ScreenCastController.EXTRA_RESULT_DATA, data)
            .putExtra(ScreenCastController.EXTRA_AUDIO, advanced)
        runCatching { ContextCompat.startForegroundService(context, intent) }
            .onFailure {
                starting = false
                error = "无法启动投屏服务：${it.message ?: it.javaClass.simpleName}"
            }
            .onSuccess { error = null }
    }

    LaunchedEffect(pendingStart, recordGranted) {
        if (pendingStart && recordGranted) {
            pendingStart = false
            projectionManager?.let { manager ->
                projectionLauncher.launch(manager.createScreenCaptureIntent())
            }
        }
    }

    fun startCast() {
        if (state.running || starting) return
        val manager = projectionManager
        if (manager == null) {
            error = "当前系统不支持 MediaProjection。"
            return
        }
        if (advanced) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                error = "高级捕获需要 Android 10 或更高版本。"
                return
            }
            if (!highPermission.ready) {
                error = "高级捕获需要在设置中配置 Shizuku 或 Root 高级权限。"
                return
            }
            if (!recordGranted) {
                starting = true
                pendingStart = true
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                return
            }
        }
        error = null
        starting = true
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    ToolBody(padding) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "把手机屏幕映射到局域网网页",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Filled.Cast,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    if (state.running) "正在投屏" else "未开始",
                    style = MiuixTheme.textStyles.title2,
                    color = if (state.running) MiuixTheme.colorScheme.primary
                    else MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    if (state.running) "服务在后台继续运行，可从通知栏停止。"
                    else "开始后可在电脑浏览器打开下面的地址。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (state.running) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (state.advanced) "高级" else "基础",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            "端口 ${state.port ?: "—"}",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        if (state.width > 0 && state.height > 0) {
                            Text(
                                "${state.width}×${state.height}",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Text(
                            if (state.audio) "含音频" else "仅画面",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            "客户端 ${state.clients}",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    val url = state.port?.let { "http://${localIp ?: "手机局域网IP"}:$it/" }
                    if (url != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                url,
                                style = MiuixTheme.textStyles.body1,
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            SecondaryButton(
                                onClick = {
                                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                                    clipboard?.setPrimaryClip(ClipData.newPlainText("投屏地址", url))
                                    Toast.makeText(context, "地址已复制", Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("复制")
                            }
                        }
                    }
                }
            }
        }

        SectionLabel("捕获策略")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CastStrategy.entries.forEach { option ->
                        SelectChip(
                            selected = strategy == option,
                            onClick = { strategy = option },
                            label = option.label,
                            enabled = !state.running,
                        )
                    }
                }
                Text(
                    if (advanced) {
                        "系统投屏权限捕获画面，并通过 Shizuku / Root shell 转发系统音频；需要高级权限和录音权限。"
                    } else {
                        "只使用系统投屏权限捕获画面，不转发音频，不需要 Shizuku / Root。"
                    },
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (advanced) {
                    Text(
                        when {
                            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> "需要 Android 10 或更高版本。"
                            !highPermission.ready -> "需要先在设置中配置 Shizuku 或 Root 高级权限。"
                            shizukuReady -> "高级权限：Shizuku · REMOTE_SUBMIX 已就绪"
                            else -> "高级权限：${highPermission.title} · 使用 AudioPlaybackCapture"
                        },
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (highPermission.ready) MiuixTheme.colorScheme.primary
                        else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    if (state.running) {
                        Text(
                            "当前音频：${
                                when {
                                    state.audio && state.audioBackend.isNotBlank() -> state.audioBackend
                                    state.audio -> "已开启"
                                    state.audioBackend.isNotBlank() -> state.audioBackend
                                    else -> "未开启"
                                }
                            }",
                            style = MiuixTheme.textStyles.footnote2,
                            color = if (state.audio) MiuixTheme.colorScheme.primary
                            else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    state.audioError?.let { message ->
                        Text(
                            "音频失败：$message",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.error,
                        )
                    }
                }
            }
        }

        error?.let {
            MessageCard(
                title = "提示",
                message = it,
                container = MiuixTheme.colorScheme.errorContainer,
                content = MiuixTheme.colorScheme.onErrorContainer,
            )
        }
        state.error?.let {
            MessageCard(
                title = "投屏失败",
                message = it,
                container = MiuixTheme.colorScheme.errorContainer,
                content = MiuixTheme.colorScheme.onErrorContainer,
            )
        }

        PrimaryButton(
            onClick = {
                if (state.running) {
                    ScreenCastController.stop(context)
                } else {
                    startCast()
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = state.running || !starting,
        ) {
            Icon(Icons.Filled.Cast, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(
                when {
                    state.running -> "停止投屏"
                    starting -> "正在启动…"
                    else -> "开始投屏"
                },
            )
        }
        HintText(
            "端口从 1027 开始，占用时自动向上扫描到 1127。网页没有身份校验，" +
                "任何能访问该端口的设备都能看到屏幕内容；请只在可信局域网使用。",
        )
        HintText("浏览器画面为 MJPEG，不需要安装插件；投屏服务使用前台服务，退出工具页不会停止。")
    }
}
