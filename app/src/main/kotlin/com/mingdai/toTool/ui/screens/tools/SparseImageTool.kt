package com.mingdai.toTool.ui.screens.tools

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Storage
import com.mingdai.toTool.media.AndroidSparseImage
import com.mingdai.toTool.media.ConvertCanceledException
import com.mingdai.toTool.media.ConvertException
import com.mingdai.toTool.media.baseNameOf
import com.mingdai.toTool.media.copyUriToTemp
import com.mingdai.toTool.media.friendlyError
import com.mingdai.toTool.media.humanSize
import com.mingdai.toTool.media.publishToDownloads
import com.mingdai.toTool.media.queryFileName
import com.mingdai.toTool.media.queryFileSize
import com.mingdai.toTool.ui.components.KeepScreenOn
import com.mingdai.toTool.ui.components.LabeledPickerCard
import com.mingdai.toTool.ui.components.MessageCard
import com.mingdai.toTool.ui.components.PrimaryButton
import com.mingdai.toTool.ui.components.ResultBox
import com.mingdai.toTool.ui.components.SecondaryButton
import com.mingdai.toTool.ui.components.SelectChip
import com.mingdai.toTool.ui.components.ToolBody
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class SparseMode(val label: String) {
    TO_SPARSE("生成稀疏镜像"),
    TO_RAW("还原普通镜像"),
}

/**
 * 稀疏文件生成器：把 raw 镜像转换成 Android 稀疏镜像（.simg，只保存非零块），
 * 或把稀疏镜像还原成普通镜像。适合处理分区备份导出的大文件。
 */
@Composable
fun SparseImageTool(padding: androidx.compose.foundation.layout.PaddingValues) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val canceled = remember { AtomicBoolean(false) }
    var mode by remember { mutableStateOf(SparseMode.TO_SPARSE) }
    var sourceUri by remember { mutableStateOf<Uri?>(null) }
    var sourceName by remember { mutableStateOf<String?>(null) }
    var sourceSize by remember { mutableStateOf(-1L) }
    var isSparse by remember { mutableStateOf(false) }
    var probed by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var stage by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun resetOutputs() {
        result = null
        notice = null
        error = null
        progress = null
    }

    fun switchMode(next: SparseMode) {
        if (running || next == mode) return
        mode = next
        resetOutputs()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        sourceUri = uri
        sourceName = queryFileName(context, uri)
        sourceSize = queryFileSize(context, uri)
        resetOutputs()
        isSparse = false
        probed = false
    }

    LaunchedEffect(sourceUri) {
        val uri = sourceUri ?: return@LaunchedEffect
        isSparse = withContext(Dispatchers.IO) {
            runCatching {
                val header = ByteArray(4)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    var read = 0
                    while (read < 4) {
                        val n = input.read(header, read, 4 - read)
                        if (n < 0) break
                        read += n
                    }
                    read == 4 && AndroidSparseImage.looksSparse(header)
                } ?: false
            }.getOrDefault(false)
        }
        probed = true
    }

    KeepScreenOn(running)
    DisposableEffect(Unit) { onDispose { canceled.set(true) } }

    fun start() {
        val uri = sourceUri ?: return
        if (running) return
        canceled.set(false)
        running = true
        resetOutputs()
        stage = if (mode == SparseMode.TO_SPARSE) "正在生成稀疏镜像…" else "正在还原普通镜像…"
        scope.launch {
            var tempIn: File? = null
            var tempOut: File? = null
            try {
                val outcome = withContext(Dispatchers.IO) {
                    val workDir = (context.externalCacheDir ?: context.cacheDir).apply { mkdirs() }
                    val input = copyUriToTemp(
                        context = context,
                        uri = uri,
                        dir = workDir,
                        totalBytes = sourceSize,
                        canceled = canceled,
                        prefix = "sparse_in_",
                        onProgress = { p ->
                            stage = "读取文件…"
                            progress = p?.let { it * 0.1f }
                        },
                    )
                    tempIn = input
                    if (mode == SparseMode.TO_SPARSE) {
                        val output = File(workDir, "sparse_out_${System.nanoTime()}.simg")
                        tempOut = output
                        stage = "重新打包为稀疏镜像…"
                        val (sparseBytes, rawBytes) = AndroidSparseImage.toSparse(
                            input,
                            output,
                            canceled,
                        ) { p ->
                            progress = p?.let { 0.1f + it * 0.8f }
                        }
                        stage = "保存到下载目录…"
                        val named = File(workDir, "${baseNameOf(sourceName ?: "image")}.simg")
                        if (!output.renameTo(named)) {
                            output.copyTo(named, overwrite = true)
                            output.delete()
                        }
                        tempOut = named
                        val published = publishToDownloads(
                            context,
                            named,
                            "application/octet-stream",
                            canceled,
                        ) { }
                        tempOut = null
                        val path = published.path
                            ?: throw ConvertException(published.error ?: "保存失败")
                        path to "已生成稀疏镜像：${humanSize(rawBytes)} → ${humanSize(sparseBytes)}"
                    } else {
                        if (!AndroidSparseImage.looksSparse(input)) {
                            throw ConvertException("选中的不是 Android 稀疏镜像（magic 不匹配）。")
                        }
                        val output = File(workDir, "sparse_out_${System.nanoTime()}.img")
                        tempOut = output
                        stage = "还原为普通镜像…"
                        val rawBytes = AndroidSparseImage.toRaw(input, output, canceled) { p ->
                            progress = p?.let { 0.1f + it * 0.8f }
                        }
                        stage = "保存到下载目录…"
                        val named = File(workDir, "${baseNameOf(sourceName ?: "image")}.img")
                        if (!output.renameTo(named)) {
                            output.copyTo(named, overwrite = true)
                            output.delete()
                        }
                        tempOut = named
                        val published = publishToDownloads(
                            context,
                            named,
                            "application/octet-stream",
                            canceled,
                        ) { }
                        tempOut = null
                        val path = published.path
                            ?: throw ConvertException(published.error ?: "保存失败")
                        path to "已还原为普通镜像（按 4 KB 块对齐，共 ${humanSize(rawBytes)}）"
                    }
                }
                result = outcome.first
                notice = outcome.second
                progress = 1f
            } catch (e: ConvertCanceledException) {
                notice = "已取消"
            } catch (e: Exception) {
                error = friendlyError(e)
            } finally {
                tempIn?.delete()
                tempOut?.delete()
                canceled.set(false)
                progress = null
                running = false
                stage = ""
            }
        }
    }

    ToolBody(padding) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SparseMode.entries.forEach { option ->
                SelectChip(
                    selected = mode == option,
                    onClick = { switchMode(option) },
                    label = option.label,
                    enabled = !running,
                )
            }
        }
        LabeledPickerCard(
            title = if (mode == SparseMode.TO_SPARSE) "普通镜像" else "稀疏镜像",
            value = sourceName ?: if (mode == SparseMode.TO_SPARSE) "选择 raw / img / bin 文件…" else "选择 .simg 文件…",
            supporting = buildString {
                if (sourceSize >= 0L) append(humanSize(sourceSize))
                if (sourceName != null) {
                    if (isNotEmpty()) append(" · ")
                    append(if (isSparse) "检测为稀疏镜像" else "检测为普通镜像")
                }
            }.ifBlank { null },
            icon = if (mode == SparseMode.TO_SPARSE) Icons.Filled.Storage else Icons.Filled.Memory,
            onClick = { picker.launch("*/*") },
            enabled = !running,
            modifier = Modifier.fillMaxWidth(),
        )

        if (sourceName != null && mode == SparseMode.TO_SPARSE && isSparse) {
            MessageCard(
                title = "已经是稀疏镜像",
                message = "这个文件看起来已经是 Android 稀疏镜像，直接转换会得到无意义的结果；请切换到「还原普通镜像」。",
                container = MiuixTheme.colorScheme.errorContainer,
                content = MiuixTheme.colorScheme.onErrorContainer,
            )
        }
        if (sourceName != null && mode == SparseMode.TO_RAW && !isSparse) {
            MessageCard(
                title = "不是稀疏镜像",
                message = "没有找到稀疏镜像头（magic 0xED26FF3A）。如果你要备份普通镜像，请切换到「生成稀疏镜像」。",
                container = MiuixTheme.colorScheme.errorContainer,
                content = MiuixTheme.colorScheme.onErrorContainer,
            )
        }

        if (running) {
            LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
            Text(
                stage.ifBlank { "正在处理…" },
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            SecondaryButton(
                onClick = { canceled.set(true) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("取消") }
        }

        result?.let { ResultBox(text = it, label = "已保存到") }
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
                title = "稀疏镜像",
                message = it,
                container = MiuixTheme.colorScheme.errorContainer,
                content = MiuixTheme.colorScheme.onErrorContainer,
            )
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("关于稀疏镜像", style = MiuixTheme.textStyles.body2)
                Text(
                    "Android 稀疏镜像（.simg）把全零块记为跳过，体积通常比 raw 镜像小很多；" +
                        "生成/还原都按 4096 字节块处理，设计为直接用于 fastboot flash 的镜像。" +
                        "普通图片或压缩包不能转换。",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        PrimaryButton(
            onClick = { start() },
            enabled = !running && sourceUri != null &&
                !(mode == SparseMode.TO_SPARSE && probed && isSparse) &&
                !(mode == SparseMode.TO_RAW && probed && !isSparse),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (running) "处理中…" else if (mode == SparseMode.TO_SPARSE) "生成稀疏镜像" else "还原普通镜像")
        }
    }
}
