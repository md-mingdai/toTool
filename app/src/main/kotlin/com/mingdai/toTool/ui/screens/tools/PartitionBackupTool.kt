package com.mingdai.toTool.ui.screens.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.os.Environment
import com.mingdai.toTool.media.humanSize
import com.mingdai.toTool.permission.HighPermissionManager
import com.mingdai.toTool.permission.HighPermissionStrategy
import com.mingdai.toTool.root.PartitionBackup
import com.mingdai.toTool.root.PartitionBackupController
import com.mingdai.toTool.root.PartitionEntry
import com.mingdai.toTool.ui.components.AppCheckbox
import com.mingdai.toTool.ui.components.KeepScreenOn
import com.mingdai.toTool.ui.components.MessageCard
import com.mingdai.toTool.ui.components.PrimaryButton
import com.mingdai.toTool.ui.components.ResultBox
import com.mingdai.toTool.ui.components.SecondaryButton
import com.mingdai.toTool.ui.components.SelectChip
import com.mingdai.toTool.ui.components.ToolBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val BIG_PARTITIONS = setOf("userdata", "super", "metadata")

/** 分区备份：Root + dd，内置基带 / 分区表 GPT / ocdt 预设。 */
@Composable
fun PartitionBackupTool(padding: PaddingValues) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backupState by PartitionBackupController.state.collectAsState()

    var strategy by remember { mutableStateOf(HighPermissionManager.strategy(context)) }
    var rootAvailable by remember { mutableStateOf(false) }
    var checkingRoot by remember { mutableStateOf(true) }
    var partitions by remember { mutableStateOf<List<PartitionEntry>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loading by remember { mutableStateOf(false) }
    var listError by remember { mutableStateOf<String?>(null) }

    fun loadPartitions() {
        if (loading || backupState.running) return
        loading = true
        listError = null
        scope.launch {
            try {
                val list = PartitionBackup.listPartitions(context)
                partitions = list
                selected = selected.intersect(list.map { it.key }.toSet())
            } catch (e: Exception) {
                listError = e.message ?: e.javaClass.simpleName
            } finally {
                loading = false
            }
        }
    }

    fun refreshRoot(load: Boolean = true) {
        checkingRoot = true
        scope.launch {
            val available = withContext(Dispatchers.IO) {
                runCatching { HighPermissionManager.rootAvailable() }.getOrDefault(false)
            }
            rootAvailable = available
            strategy = HighPermissionManager.strategy(context)
            checkingRoot = false
            if (load && strategy == HighPermissionStrategy.ROOT && available && partitions.isEmpty()) {
                loadPartitions()
            }
        }
    }

    fun switchToRoot() {
        HighPermissionManager.setStrategy(context, HighPermissionStrategy.ROOT)
        strategy = HighPermissionStrategy.ROOT
        refreshRoot()
    }

    fun toggleEntry(entry: PartitionEntry) {
        if (backupState.running) return
        selected = if (entry.key in selected) selected - entry.key else selected + entry.key
    }

    fun presetEntries(preset: PartitionBackup.Preset): List<PartitionEntry> =
        PartitionBackup.presetMatches(partitions, preset)

    fun togglePreset(preset: PartitionBackup.Preset) {
        if (backupState.running) return
        val keys = presetEntries(preset).map { it.key }.toSet()
        if (keys.isEmpty()) return
        selected = if (selected.containsAll(keys)) selected - keys else selected + keys
    }

    LaunchedEffect(Unit) { refreshRoot() }
    KeepScreenOn(backupState.running)

    val chosen = partitions.filter { it.key in selected }
    val chosenBytes = chosen.sumOf { it.size.coerceAtLeast(0L) }
    val hasBig = chosen.any { it.name in BIG_PARTITIONS }
    val freeBytes = remember(partitions) {
        runCatching { Environment.getExternalStorageDirectory().usableSpace }.getOrDefault(0L)
    }

    ToolBody(padding) {
        val colors = MiuixTheme.colorScheme
        when {
            strategy != HighPermissionStrategy.ROOT -> {
                MessageCard(
                    title = "需要 Root",
                    message = "分区备份通过 root 下的 dd 直接读取块设备，Shizuku 提供的 shell 权限不够。" +
                        "请把高级权限来源切换为 Root（需要设备已 Root）。",
                    container = colors.errorContainer,
                    content = colors.onErrorContainer,
                )
                PrimaryButton(onClick = { switchToRoot() }, modifier = Modifier.fillMaxWidth()) {
                    Text("切换为 Root")
                }
            }
            checkingRoot -> {
                LinearProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
                Text(
                    "正在检查 Root…",
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                )
            }
            !rootAvailable -> {
                MessageCard(
                    title = "未找到 su",
                    message = "请确认设备已 Root，并在 Root 管理器里允许 toTool 获得权限，然后重新检测。",
                    container = colors.errorContainer,
                    content = colors.onErrorContainer,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(onClick = { refreshRoot() }, modifier = Modifier.weight(1f)) {
                        Text("重新检测")
                    }
                    SecondaryButton(
                        onClick = { switchToRoot() },
                        modifier = Modifier.weight(1f),
                    ) { Text("切换为 Root") }
                }
            }
            loading -> {
                LinearProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
                Text(
                    "正在读取分区列表…",
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                )
            }
            listError != null -> {
                MessageCard(
                    title = "读取分区失败",
                    message = listError ?: "",
                    container = colors.errorContainer,
                    content = colors.onErrorContainer,
                )
                SecondaryButton(onClick = { loadPartitions() }, modifier = Modifier.fillMaxWidth()) {
                    Text("重试")
                }
            }
            else -> {
                Text(
                    "Root 已就绪",
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.primary,
                )
                if (partitions.isEmpty()) {
                    SecondaryButton(onClick = { loadPartitions() }, modifier = Modifier.fillMaxWidth()) {
                        Text("读取分区列表")
                    }
                } else {
                    Text(
                        "常用预设",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "基带数据" to PartitionBackup.Preset.BASEBAND,
                            "分区表 GPT" to PartitionBackup.Preset.GPT,
                            "OCDT" to PartitionBackup.Preset.OCDT,
                        ).forEach { (label, preset) ->
                            val keys = presetEntries(preset).map { it.key }.toSet()
                            SelectChip(
                                selected = keys.isNotEmpty() && selected.containsAll(keys),
                                onClick = { togglePreset(preset) },
                                label = if (keys.isEmpty()) "$label（未找到）" else label,
                                enabled = keys.isNotEmpty() && !backupState.running,
                            )
                        }
                    }
                    Text(
                        "共 ${partitions.size} 项，已选 ${chosen.size} 项" +
                            if (chosenBytes > 0L) " · 约 ${humanSize(chosenBytes)}" else "",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(0.dp),
                        ) {
                            partitions.forEach { entry ->
                                PartitionRow(
                                    entry = entry,
                                    checked = entry.key in selected,
                                    enabled = !backupState.running,
                                    onToggle = { toggleEntry(entry) },
                                )
                            }
                        }
                    }
                    if (hasBig) {
                        Text(
                            "注意：已选择 userdata / super / metadata 等大分区，备份会非常慢并占用大量空间。",
                            style = MiuixTheme.textStyles.footnote2,
                            color = colors.error,
                        )
                    }
                    if (chosenBytes > 0L && freeBytes in 1 until chosenBytes) {
                        Text(
                            "可用空间不足：备份约需 ${humanSize(chosenBytes)}，当前只剩 ${humanSize(freeBytes)}。",
                            style = MiuixTheme.textStyles.footnote2,
                            color = colors.error,
                        )
                    }
                }

                if (backupState.running) {
                    val progress = backupState.progress
                    LinearProgressIndicator(
                        progress = progress?.let {
                            if (it.total > 0) it.done.toFloat() / it.total else null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        progress?.label ?: "正在备份…",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                    SecondaryButton(
                        onClick = { PartitionBackupController.cancel() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("取消备份", color = colors.error) }
                } else {
                    PrimaryButton(
                        onClick = { PartitionBackupController.start(context, chosen) },
                        enabled = chosen.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (chosen.isEmpty()) "请选择要备份的分区" else "开始备份（${chosen.size} 项）") }
                    SecondaryButton(
                        onClick = { loadPartitions() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("刷新分区列表") }
                }
            }
        }

        backupState.error?.let {
            MessageCard(
                title = "备份失败",
                message = it,
                container = colors.errorContainer,
                content = colors.onErrorContainer,
            )
        }
        backupState.notice?.let {
            MessageCard(
                title = null,
                message = it,
                container = colors.secondaryContainer,
                content = colors.onSecondaryContainer,
            )
        }
        backupState.result?.let { result ->
            ResultBox(text = result.dir, label = "备份位置")
            Text(
                "共 ${result.files.size} 个文件（含 manifest.txt）。分区备份可直接用于 fastboot flash <分区名> <文件>；" +
                    "GPT 表供修复分区表时参考。",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
            )
        }

        Text(
            "用 dd 逐分区读取块设备，输出到 下载/toTool/分区备份/<时间戳>/。" +
                "基带预设包含 modem / modemst1 / modemst2 / fsg / fsc / bluetooth 等；" +
                "分区表预设导出底层磁盘的首尾 GPT；OCDT 仅备份 ocdt 分区。" +
                "备份期间不要拔掉存储或强制断电，建议先确认剩余空间足够。",
            style = MiuixTheme.textStyles.footnote2,
            color = colors.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun PartitionRow(
    entry: PartitionEntry,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppCheckbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                entry.name,
                style = MiuixTheme.textStyles.body2,
                color = if (enabled) MiuixTheme.colorScheme.onSurface
                else MiuixTheme.colorScheme.onSurfaceVariantActions,
                maxLines = 1,
            )
            val tag = when {
                entry.isGpt -> "GPT 主表 + 备份表"
                entry.name in BIG_PARTITIONS -> "大分区"
                else -> entry.path
            }
            Text(
                (if (entry.size > 0L) "${humanSize(entry.size)} · " else "") + tag,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
            )
        }
    }
}
