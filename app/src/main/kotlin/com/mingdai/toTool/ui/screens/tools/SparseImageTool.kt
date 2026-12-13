package com.mingdai.toTool.ui.screens.tools

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import android.system.StructStat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mingdai.toTool.media.humanSize
import com.mingdai.toTool.media.queryFileName
import com.mingdai.toTool.media.sanitizeFileName
import com.mingdai.toTool.ui.components.MessageCard
import com.mingdai.toTool.ui.components.PrimaryButton
import com.mingdai.toTool.ui.components.ResultBox
import com.mingdai.toTool.ui.components.SelectChip
import com.mingdai.toTool.ui.components.ToolBody
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class SizeUnit(val label: String, val bytes: Long) {
    MB("MB", 1024L * 1024L),
    GB("GB", 1024L * 1024L * 1024L),
}

private const val MAX_HOLE_BYTES = 4L * 1024 * 1024 * 1024 * 1024 // 4 TiB

private data class HoleFileResult(
    val uri: Uri,
    val name: String,
    val path: String?,
    val apparentBytes: Long,
    val allocatedBytes: Long,
)

/**
 * 稀疏文件生成器：创建一个「表观大小」很大、实际数据块几乎为 0 的空洞文件。
 * 通过系统文件选择器确定保存位置，再用 ftruncate 扩展长度——不写入数据，
 * 在支持稀疏的本地文件系统（f2fs / ext4 等）上不会真正占用空间。
 */
@Composable
fun SparseImageTool(padding: PaddingValues) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("sparse_file.bin") }
    var sizeText by rememberSaveable { mutableStateOf("1") }
    var unit by rememberSaveable { mutableStateOf(SizeUnit.GB) }
    var busy by remember { mutableStateOf(false) }
    var pendingBytes by remember { mutableLongStateOf(0L) }
    var result by remember { mutableStateOf<HoleFileResult?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val sizeBytes = parseSize(sizeText, unit)
    val sizeValid = sizeBytes != null && sizeBytes >= 1L && sizeBytes <= MAX_HOLE_BYTES

    val creator = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val size = pendingBytes
        if (uri == null) {
            busy = false
            notice = "已取消创建"
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) { createHoleFile(context, uri, size) }
                result = outcome
                notice = if (outcome.allocatedBytes < outcome.apparentBytes / 2) {
                    "已创建空洞文件，实际只占用 ${humanSize(outcome.allocatedBytes)}。"
                } else {
                    "文件已创建，但目标提供方没有保留空洞，实际占用了 ${humanSize(outcome.allocatedBytes)}。"
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }

    fun start() {
        if (busy || !sizeValid) return
        val clean = sanitizeFileName(name.trim(), "sparse_file")
        val suggested = if (clean.contains('.')) clean else "$clean.bin"
        pendingBytes = sizeBytes ?: return
        busy = true
        error = null
        notice = null
        result = null
        creator.launch(suggested)
    }

    ToolBody(padding) {
        val colors = MiuixTheme.colorScheme
        TextField(
            value = name,
            onValueChange = { name = it.take(120) },
            label = "文件名",
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextField(
                value = sizeText,
                onValueChange = { next ->
                    // 只允许数字和一个小数点，最多 9 位。
                    val cleaned = next.filter { it.isDigit() || it == '.' }
                    val firstDot = cleaned.indexOf('.')
                    sizeText = if (firstDot < 0) cleaned.take(9) else {
                        cleaned.substring(0, firstDot + 1) +
                            cleaned.substring(firstDot + 1).replace(".", "").take(3)
                    }
                },
                label = "表观大小",
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.weight(1f),
            )
            SizeUnit.entries.forEach { option ->
                SelectChip(
                    selected = unit == option,
                    onClick = { unit = option },
                    label = option.label,
                    enabled = !busy,
                )
            }
        }
        Text(
            if (sizeValid) "将创建表观大小 ${humanSize(sizeBytes ?: 0L)} 的空洞文件"
            else "请输入 1 B – 4 TiB 之间的大小",
            style = MiuixTheme.textStyles.footnote1,
            color = if (sizeValid) colors.onSurfaceVariantSummary else colors.error,
        )

        if (busy) {
            LinearProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
            Text(
                "正在创建…",
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
            )
        }

        PrimaryButton(
            onClick = { start() },
            enabled = !busy && sizeValid,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "创建中…" else "选择位置并创建") }

        result?.let { outcome ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(outcome.name, style = MiuixTheme.textStyles.body1)
                    Text(
                        "表观大小 ${humanSize(outcome.apparentBytes)} · 实际占用 ${humanSize(outcome.allocatedBytes)}",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                    if (outcome.allocatedBytes >= outcome.apparentBytes / 2) {
                        Text(
                            "目标文件系统/提供方没有保留空洞，文件已实际占用空间。空洞文件只适用于本地 f2fs / ext4 等支持稀疏的存储。",
                            style = MiuixTheme.textStyles.footnote2,
                            color = colors.error,
                        )
                    }
                }
            }
            ResultBox(
                text = outcome.path ?: outcome.uri.toString(),
                label = "文件",
            )
        }
        notice?.let {
            MessageCard(
                title = null,
                message = it,
                container = colors.secondaryContainer,
                content = colors.onSecondaryContainer,
            )
        }
        error?.let {
            MessageCard(
                title = "创建失败",
                message = it,
                container = colors.errorContainer,
                content = colors.onErrorContainer,
            )
        }

        Text(
            "空洞文件（sparse file）用 ftruncate 扩展长度而不写入数据，表观大小很大、实际占用接近 0，" +
                "常用于测试磁盘、占位或验证稀疏文件行为。创建时由系统文件选择器决定保存位置；" +
                "保存到云盘、MTP / Windows 复制、压缩或上传时，空洞会被填成真实数据，可能瞬间占满空间。",
            style = MiuixTheme.textStyles.footnote2,
            color = colors.onSurfaceVariantSummary,
        )
    }
}

private fun parseSize(text: String, unit: SizeUnit): Long? {
    val value = text.toDoubleOrNull() ?: return null
    if (!value.isFinite() || value <= 0.0) return null
    val bytes = value * unit.bytes
    if (bytes > MAX_HOLE_BYTES.toDouble()) return null
    return bytes.toLong().coerceAtLeast(1L)
}

private fun createHoleFile(context: Context, uri: Uri, sizeBytes: Long): HoleFileResult {
    var stat: StructStat? = null
    val descriptor = context.contentResolver.openFileDescriptor(uri, "rw")
        ?: throw IOException("无法打开目标文件")
    descriptor.use { pfd ->
        val fd = pfd.fileDescriptor
        Os.ftruncate(fd, sizeBytes)
        runCatching { Os.fsync(fd) }
        stat = Os.fstat(fd)
    }
    val st = stat ?: throw IOException("无法读取文件状态")
    return HoleFileResult(
        uri = uri,
        name = runCatching { queryFileName(context, uri) }.getOrDefault("sparse_file"),
        path = readablePath(uri),
        apparentBytes = st.st_size,
        allocatedBytes = st.st_blocks * 512L,
    )
}

/** 尽量把 externalstorage 的 document URI 还原成用户能看懂的绝对路径。 */
private fun readablePath(uri: Uri): String? {
    if (uri.authority != "com.android.externalstorage.documents") return null
    val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
    val parts = id.split(":", limit = 2)
    val volume = parts[0]
    val relative = parts.getOrElse(1) { "" }
    return when (volume) {
        "primary" -> "/storage/emulated/0/$relative"
        else -> "/storage/$volume/$relative"
    }
}
