package com.mingdai.toTool.ui.screens.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mingdai.toTool.downloader.DownloadPhase
import com.mingdai.toTool.downloader.DownloaderController
import com.mingdai.toTool.ui.components.KeepScreenOn
import com.mingdai.toTool.ui.components.MessageCard
import com.mingdai.toTool.ui.components.PrimaryButton
import com.mingdai.toTool.ui.components.ResultBox
import com.mingdai.toTool.ui.components.SecondaryButton
import com.mingdai.toTool.ui.components.SelectChip
import com.mingdai.toTool.ui.components.ToolBody
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val THREAD_OPTIONS = listOf(1, 4, 8, 16)

/** 多线程下载器：HTTP/HTTPS、分段并发、暂停续传，任务在后台继续。 */
@Composable
fun DownloaderTool(padding: androidx.compose.foundation.layout.PaddingValues) {
    val context = LocalContext.current
    val state by DownloaderController.state.collectAsState()
    var url by rememberSaveable { mutableStateOf("") }
    var fileName by rememberSaveable { mutableStateOf("") }
    var threads by rememberSaveable { mutableStateOf(DownloaderController.DEFAULT_THREADS) }

    // 离开页面再回来时，把正在运行（或暂停）的任务信息填回输入框。
    LaunchedEffect(Unit) {
        if (url.isBlank() && state.url.isNotBlank()) url = state.url
        if (fileName.isBlank() && state.phase == DownloadPhase.PAUSED) fileName = state.fileName
    }
    KeepScreenOn(state.active)

    val editable = !state.active && state.phase != DownloadPhase.PAUSED
    val canStart = url.isNotBlank()

    ToolBody(padding) {
        Text(
            "下载链接",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        TextField(
            value = url,
            onValueChange = { url = it },
            label = "http:// 或 https:// 链接",
            singleLine = true,
            enabled = editable,
            modifier = Modifier.fillMaxWidth(),
        )
        TextField(
            value = fileName,
            onValueChange = { fileName = it },
            label = "文件名（可选，留空使用服务器文件名）",
            singleLine = true,
            enabled = editable,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "下载线程",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            THREAD_OPTIONS.forEach { option ->
                SelectChip(
                    selected = threads == option,
                    onClick = { threads = option },
                    label = "$option",
                    enabled = editable,
                )
            }
        }

        when (state.phase) {
            DownloadPhase.PROBING -> {
                LinearProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
                Text("正在解析链接…", style = MiuixTheme.textStyles.footnote1)
            }
            DownloadPhase.RUNNING, DownloadPhase.SAVING -> {
                DownloadCard(
                    title = if (state.phase == DownloadPhase.SAVING) {
                        "正在保存到 下载/toTool…"
                    } else {
                        "下载中"
                    },
                    state = state,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(
                        onClick = { DownloaderController.pause() },
                        enabled = state.phase == DownloadPhase.RUNNING,
                        modifier = Modifier.weight(1f),
                    ) { Text("暂停") }
                    SecondaryButton(
                        onClick = { DownloaderController.cancel() },
                        modifier = Modifier.weight(1f),
                    ) { Text("取消", color = MiuixTheme.colorScheme.error) }
                }
            }
            DownloadPhase.PAUSED -> {
                DownloadCard(title = "已暂停", state = state)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        onClick = { DownloaderController.start(context, state.url, state.threads, fileName) },
                        modifier = Modifier.weight(1.4f),
                    ) { Text("继续下载") }
                    SecondaryButton(
                        onClick = { DownloaderController.cancel() },
                        modifier = Modifier.weight(1f),
                    ) { Text("放弃", color = MiuixTheme.colorScheme.error) }
                }
            }
            DownloadPhase.DONE -> {
                ResultBox(text = state.resultPath ?: "", label = "已保存到")
                SecondaryButton(
                    onClick = { DownloaderController.start(context, url, threads, fileName) },
                    enabled = canStart,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("再次下载") }
            }
            else -> {
                PrimaryButton(
                    onClick = { DownloaderController.start(context, url, threads, fileName) },
                    enabled = canStart,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (state.phase == DownloadPhase.FAILED) "重试" else "开始下载")
                }
            }
        }

        state.error?.let {
            MessageCard(
                title = "下载失败",
                message = it,
                container = MiuixTheme.colorScheme.errorContainer,
                content = MiuixTheme.colorScheme.onErrorContainer,
            )
        }
        state.notice?.let {
            MessageCard(
                title = null,
                message = it,
                container = MiuixTheme.colorScheme.secondaryContainer,
                content = MiuixTheme.colorScheme.onSecondaryContainer,
            )
        }

        Text(
            "支持 HTTP / HTTPS，自动跟随跳转；服务器不支持 Range 时自动退化为单线程。" +
                "文件先下载到应用目录，完成后复制到系统「下载/toTool」，因此需要约两倍文件大小的剩余空间。" +
                "离开页面后任务会继续，可在后台任务抽屉里查看或停止。",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun DownloadCard(title: String, state: com.mingdai.toTool.downloader.DownloadState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(title, style = MiuixTheme.textStyles.body1, modifier = Modifier.weight(1f))
                Text(state.fileName, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            LinearProgressIndicator(progress = state.progress, modifier = Modifier.fillMaxWidth())
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    state.sizeText,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    state.progress?.let { "${(it * 100).toInt()}%" } ?: "大小未知",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.primary,
                )
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "速度 ${state.speedText}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    state.etaSeconds?.let { etaText(it) } ?: "",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Text(
                if (state.rangeSupported) {
                    "分段下载 · ${state.threads} 线程"
                } else {
                    "服务器不支持分段 · 单线程"
                },
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

private fun etaText(seconds: Long): String {
    if (seconds <= 0L) return "即将完成"
    val minutes = seconds / 60
    val rest = seconds % 60
    return if (minutes > 0) "剩余约 $minutes 分 $rest 秒" else "剩余约 $rest 秒"
}
