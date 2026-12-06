package com.mingdai.toTool.storage

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mingdai.toTool.R
import com.mingdai.toTool.background.BackgroundTaskService
import com.mingdai.toTool.data.Prefs
import com.mingdai.toTool.gacha.GachaLinkService
import com.mingdai.toTool.media.humanSize
import com.mingdai.toTool.screencast.ScreenCastService
import com.mingdai.toTool.system.OrientationOverlayService
import com.mingdai.toTool.teleprompter.TeleprompterOverlayService
import com.mingdai.toTool.ui.components.AppDialog
import com.mingdai.toTool.ui.components.MessageCard
import com.mingdai.toTool.ui.components.PrimaryButton
import com.mingdai.toTool.ui.components.SecondaryButton
import com.mingdai.toTool.ui.components.ToolBody
import com.mingdai.toTool.ui.theme.ToolyTheme
import com.mingdai.toTool.weaknet.WeakNetVpnService
import java.io.File
import java.nio.file.Files
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class StorageSnapshot(
    val appFiles: Long,
    val cache: Long,
    val databases: Long,
    val preferences: Long,
    val packageBytes: Long,
    val codeCache: Long,
    val other: Long,
    val usable: Long,
    val totalSpace: Long,
) {
    val total: Long
        get() = appFiles + cache + databases + preferences + packageBytes + codeCache + other
}

class ManageSpaceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = Prefs(this)
        setContent {
            ToolyTheme(
                mode = prefs.themeMode(),
                customHue = prefs.customHue(),
                customSaturation = prefs.customSaturation(),
                customValue = prefs.customValue(),
            ) {
                ManageSpaceScreen(onClose = { finish() })
            }
        }
    }
}

@Composable
private fun ManageSpaceScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<StorageSnapshot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }

    fun refresh() {
        if (busy) return
        busy = true
        error = null
        notice = null
        scope.launch {
            snapshot = try {
                scanStorage(context)
            } catch (e: Exception) {
                error = "统计存储空间失败：${e.message ?: e.javaClass.simpleName}"
                null
            }
            busy = false
        }
    }

    fun clearCache() {
        if (busy) return
        busy = true
        error = null
        notice = null
        scope.launch {
            val before = snapshot?.cache ?: 0L
            try {
                withContext(Dispatchers.IO) { clearCacheDirs(context) }
            } catch (e: Exception) {
                error = "清理缓存失败：${e.message ?: e.javaClass.simpleName}"
            }
            snapshot = try {
                scanStorage(context)
            } catch (e: Exception) {
                if (error == null) {
                    error = "重新统计存储空间失败：${e.message ?: e.javaClass.simpleName}"
                }
                null
            }
            val after = snapshot?.cache ?: 0L
            if (error == null) {
                notice = "已清理 ${humanSize((before - after).coerceAtLeast(0L))} 缓存。"
            }
            busy = false
        }
    }

    /**
     * 清除应用的全部数据（等同于系统「清除数据」）：设置、数据库、脚本、历史、缓存和外部私有目录。
     * 清完立刻结束进程——SharedPreferences / 数据库还挂在内存里，不结束进程就会被重新写回。
     */
    fun clearAllData() {
        if (busy) return
        busy = true
        error = null
        notice = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { wipeAllData(context) }
            } catch (e: Exception) {
                error = "清除数据失败：${e.message ?: e.javaClass.simpleName}"
                busy = false
                return@launch
            }
            Toast.makeText(context, "已清除全部数据", Toast.LENGTH_SHORT).show()
            (context as? Activity)?.finishAffinity()
            Handler(Looper.getMainLooper()).postDelayed({
                Process.killProcess(Process.myPid())
                exitProcess(0)
            }, 400)
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = stringResource(R.string.manage_space_title),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                            tint = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                },
            )
        },
    ) { padding ->
        ToolBody(padding) {
            val current = snapshot
            if (busy && current == null) {
                LinearProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
                Text(
                    "正在统计应用存储空间…",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (current != null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "应用占用",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(humanSize(current.total), style = MiuixTheme.textStyles.title2)
                        Text(
                            "设备可用 ${humanSize(current.usable)} / 共 ${humanSize(current.totalSpace)}",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        StorageRow("应用文件", current.appFiles)
                        StorageRow("缓存", current.cache, "可安全清理")
                        StorageRow("数据库", current.databases)
                        StorageRow("偏好设置", current.preferences)
                        StorageRow("安装包", current.packageBytes)
                        if (current.codeCache > 0L) {
                            StorageRow("代码缓存", current.codeCache)
                        }
                        if (current.other > 0L) {
                            StorageRow("其它数据", current.other)
                        }
                    }
                }
                Text(
                    "清理缓存只会删除缓存目录中的临时文件，不会删除应用文件、数据库或设置。",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (busy && current != null) {
                LinearProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
            }
            notice?.let {
                MessageCard(
                    title = null,
                    message = it,
                    container = MiuixTheme.colorScheme.secondaryContainer,
                    content = MiuixTheme.colorScheme.onSecondaryContainer,
                )
            }
            error?.let {
                MessageCard(
                    title = "存储空间",
                    message = it,
                    container = MiuixTheme.colorScheme.errorContainer,
                    content = MiuixTheme.colorScheme.onErrorContainer,
                )
            }
            PrimaryButton(
                onClick = { confirmClear = true },
                enabled = !busy && (current?.cache ?: 0L) > 0L,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("清理缓存") }
            SecondaryButton(
                onClick = { refresh() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("刷新") }
            Text(
                "清除全部数据会删除偏好设置、数据库、脚本、历史记录、缓存和外部私有目录中的文件，" +
                    "效果等同于系统的「清除数据」。Downloads / Pictures 里已导出的文件不受影响；" +
                    "清除后应用会立即关闭，设置、收藏和首次启动引导都会重置。",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            SecondaryButton(
                onClick = { confirmClearAll = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("清除全部数据", color = MiuixTheme.colorScheme.error) }
        }
    }

    AppDialog(
        show = confirmClear,
        title = "清理缓存？",
        summary = "只会删除缓存目录中的临时文件，不会删除应用文件、数据库或设置。",
        onDismiss = { confirmClear = false },
        confirmText = "清理",
        onConfirm = {
            confirmClear = false
            clearCache()
        },
    )
    AppDialog(
        show = confirmClearAll,
        title = "清除全部数据？",
        summary = "将删除应用的全部设置、数据库、脚本、历史记录、缓存和外部私有目录，然后关闭应用。" +
            "此操作不可恢复；已导出到 Downloads / Pictures 的文件不受影响。",
        onDismiss = { confirmClearAll = false },
        confirmText = "清除",
        onConfirm = {
            confirmClearAll = false
            clearAllData()
        },
    )
}

@Composable
private fun StorageRow(label: String, bytes: Long, caption: String? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MiuixTheme.textStyles.body1)
            if (caption != null) {
                Text(
                    caption,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        Text(humanSize(bytes), style = MiuixTheme.textStyles.body2)
    }
}

private suspend fun scanStorage(context: Context): StorageSnapshot = withContext(Dispatchers.IO) {
    val dataDir = File(context.applicationInfo.dataDir)
    val appFiles = directorySize(context.filesDir) + directorySize(context.getExternalFilesDir(null))
    val cache = directorySize(context.cacheDir) + directorySize(context.externalCacheDir)
    val databases = directorySize(File(dataDir, "databases"))
    val preferences = directorySize(File(dataDir, "shared_prefs"))
    val other = directorySize(context.noBackupFilesDir)
    val packageBytes = (
        listOf(context.applicationInfo.sourceDir) +
            (context.applicationInfo.splitSourceDirs?.toList() ?: emptyList())
        ).sumOf { File(it).length() }
    val codeCache = directorySize(context.codeCacheDir)
    val probe = context.filesDir
    StorageSnapshot(
        appFiles = appFiles,
        cache = cache,
        databases = databases,
        preferences = preferences,
        packageBytes = packageBytes,
        codeCache = codeCache,
        other = other,
        usable = probe.usableSpace,
        totalSpace = probe.totalSpace,
    )
}

private fun directorySize(file: File?): Long {
    if (file == null || !file.exists()) return 0L
    if (file.isFile) return file.length()
    return file.listFiles()?.sumOf { directorySize(it) } ?: 0L
}

private fun clearCacheDirs(context: Context) {
    listOfNotNull(context.cacheDir, context.externalCacheDir).forEach { dir ->
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }
}

/**
 * 清空应用私有数据：先停掉工具启动的服务，再删除内部 dataDir 下的所有可写目录
 * （files / databases / shared_prefs / cache / code_cache / no_backup / WebView 数据等），
 * 以及外部私有目录 Android/data/<包名> 和 Android/media/<包名>。
 * 调用方必须在之后结束进程，否则内存里的 SharedPreferences、数据库会把文件写回来。
 */
private fun wipeAllData(context: Context) {
    listOf(
        BackgroundTaskService::class.java,
        ScreenCastService::class.java,
        OrientationOverlayService::class.java,
        TeleprompterOverlayService::class.java,
        GachaLinkService::class.java,
        WeakNetVpnService::class.java,
    ).forEach { service ->
        runCatching { context.stopService(Intent(context, service)) }
    }

    // lib 是指向已安装原生库的软链接，删不得；其它软链接也不跟随，避免误删目标。
    val dataDir = File(context.applicationInfo.dataDir)
    dataDir.listFiles()?.forEach { child ->
        if (child.name == "lib") return@forEach
        runCatching {
            if (!Files.isSymbolicLink(child.toPath())) child.deleteRecursively()
        }
    }

    runCatching { context.getExternalFilesDir(null)?.parentFile?.deleteRecursively() }
    context.externalMediaDirs?.forEach { dir ->
        runCatching {
            if (!Files.isSymbolicLink(dir.toPath())) dir.deleteRecursively()
        }
    }
}
