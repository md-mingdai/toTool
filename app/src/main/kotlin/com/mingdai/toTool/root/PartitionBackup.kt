package com.mingdai.toTool.root

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import com.mingdai.toTool.background.BackgroundTask
import com.mingdai.toTool.background.BackgroundTaskRegistry
import com.mingdai.toTool.permission.HighPermissionManager
import com.mingdai.toTool.permission.HighPermissionRun
import com.mingdai.toTool.permission.HighPermissionStrategy
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 分区（或虚拟的 GPT 项）。[gptDisk] 非空表示这是磁盘 GPT 表，[path] 是块设备而不是分区。 */
data class PartitionEntry(
    val name: String,
    val path: String,
    val size: Long,
    val imageName: String,
    val gptDisk: String? = null,
) {
    val isGpt: Boolean get() = gptDisk != null

    /** 选择状态用的稳定键。 */
    val key: String get() = gptDisk?.let { "gpt:$it" } ?: "partition:$path"
}

data class BackupProgress(val done: Int, val total: Int, val label: String)

data class BackupResult(val dir: String, val files: List<String>)

class BackupCanceledException : Exception("已取消")

/**
 * 分区备份：枚举 /dev/block/by-name，用 root 下的 dd 把分区（以及 GPT 分区表、基带数据、ocdt）
 * 导出到 下载/toTool/分区备份/<时间戳>/。输出文件属于 root，权限改成 0644 方便用户读取。
 */
object PartitionBackup {
    /** 常见的基带相关分区（高通 / 联发科）；设备上不存在的会自动忽略。 */
    val BASEBAND_NAMES = listOf(
        // 高通
        "modem",
        "modemst1",
        "modemst2",
        "fsg",
        "fsc",
        "bluetooth",
        "mdm1m9kefs1",
        "mdm1m9kefs2",
        "mdm1m9kefs3",
        "mdm1m9kefs4",
        "mdm1m9kefs5",
        "mdm1m9kefsc",
        // 联发科
        "nvram",
        "nvdata",
        "protect1",
        "protect2",
        "md1img",
        "md1dsp",
        "md1arm7",
    )

    const val OCDT_NAME = "ocdt"

    /** GPT 主表 34 个扇区，备份表 33 个扇区。 */
    private const val GPT_HEADER_SECTORS = 34L
    private const val GPT_BACKUP_SECTORS = 33L
    private val DISK_REGEX = Regex("^(/dev/block/(?:sd[a-z]+|mmcblk\\d+|nvme\\d+n\\d+|ublk\\d+))")

    private val LIST_SCRIPT = """
        for p in /dev/block/by-name/*; do
          [ -e "${'$'}p" ] || continue
          n=${'$'}{p##*/}
          t=${'$'}(readlink -f "${'$'}p" 2>/dev/null)
          s=${'$'}(blockdev --getsize64 "${'$'}p" 2>/dev/null)
          case "${'$'}s" in
            ''|0) s=${'$'}(( ${'$'}(cat "/sys/class/block/${'$'}{t##*/}/size" 2>/dev/null || echo 0) * 512 )) ;;
          esac
          echo "TTPART|${'$'}n|${'$'}s|${'$'}t"
        done
    """.trimIndent()

    fun requiresRoot(): Boolean = true

    fun rootReady(context: Context): Boolean =
        HighPermissionManager.strategy(context) == HighPermissionStrategy.ROOT &&
            HighPermissionManager.rootAvailable()

    /** 读取分区列表；同时为每个底层磁盘生成一个虚拟的「分区表 GPT」项。 */
    suspend fun listPartitions(context: Context): List<PartitionEntry> = withContext(Dispatchers.IO) {
        requireRoot(context)
        val lines = ArrayList<String>()
        val code = runScript(context, LIST_SCRIPT, HighPermissionRun()) { line ->
            if (line.startsWith("TTPART|")) lines.add(line)
        }
        if (code != 0) throw IOException("读取分区列表失败（退出码 $code）")
        val partitions = lines.mapNotNull { parseLine(it) }
        if (partitions.isEmpty()) {
            throw IOException("没有读到任何分区。请确认设备已 Root，且 /dev/block/by-name 存在。")
        }
        val gptEntries = partitions
            .mapNotNull { entry -> entry.path.takeIf { !it.startsWith("/dev/block/by-name") } }
            .mapNotNull { resolved -> DISK_REGEX.find(resolved)?.groupValues?.getOrNull(1) }
            .distinct()
            .sorted()
            .map { disk ->
                val diskName = disk.substringAfterLast('/')
                PartitionEntry(
                    name = "分区表 GPT（$diskName）",
                    path = disk,
                    size = (GPT_HEADER_SECTORS + GPT_BACKUP_SECTORS) * 512L,
                    imageName = "gpt_$diskName",
                    gptDisk = disk,
                )
            }
        (partitions.sortedBy { it.name } + gptEntries)
    }

    /** 选中项里属于某个预设组。 */
    fun presetMatches(all: List<PartitionEntry>, preset: Preset): List<PartitionEntry> =
        when (preset) {
            Preset.BASEBAND -> all.filter { entry -> isBaseband(entry.name) }
            Preset.GPT -> all.filter { it.isGpt || it.name in setOf("gpt", "primary_gpt", "backup_gpt") }
            Preset.OCDT -> all.filter { it.name == OCDT_NAME }
        }

    /** 精确名单之外的常见变体（双卡 modem_1、不同平台的 nvram / protect 等）也归入基带预设。 */
    private fun isBaseband(name: String): Boolean =
        name in BASEBAND_NAMES ||
            name.startsWith("modem") ||
            name.startsWith("mdm1m9kefs") ||
            name.startsWith("md1") ||
            name.startsWith("nvram") ||
            name.startsWith("nvdata") ||
            name.startsWith("protect")

    enum class Preset { BASEBAND, GPT, OCDT }

    /**
     * 依次导出选中项；每个分区一次 dd，GPT 项则导出主表和备份表。
     * 取消通过 [run] 停止并杀掉子进程。
     */
    suspend fun backup(
        context: Context,
        entries: List<PartitionEntry>,
        run: HighPermissionRun,
        onProgress: (BackupProgress) -> Unit,
    ): BackupResult = withContext(Dispatchers.IO) {
        requireRoot(context)
        if (entries.isEmpty()) throw IOException("没有选择要备份的分区。")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outDir = File(
            Environment.getExternalStorageDirectory(),
            "Download/toTool/分区备份/$stamp",
        )
        val dirPath = outDir.absolutePath
        val code = runScript(context, "mkdir -p ${quote(dirPath)}", run)
        if (code != 0) throw IOException("无法创建输出目录（退出码 $code）")
        if (run.stopped) throw BackupCanceledException()

        val written = ArrayList<String>()
        val manifest = ArrayList<String>()
        manifest.add("toTool 分区备份")
        manifest.add("设备: ${Build.MANUFACTURER} ${Build.MODEL}")
        manifest.add("时间: $stamp")
        manifest.add("目录: $dirPath")
        manifest.add("---")

        var index = 0
        for (entry in entries) {
            if (run.stopped) throw BackupCanceledException()
            index++
            val label = "正在备份 ${entry.name}（$index/${entries.size}）"
            onProgress(BackupProgress(index - 1, entries.size, label))
            if (entry.isGpt) {
                val disk = entry.gptDisk ?: continue
                val diskName = disk.substringAfterLast('/')
                val primary = File(outDir, "gpt_primary_$diskName.bin").absolutePath
                val backup = File(outDir, "gpt_backup_$diskName.bin").absolutePath
                dd(context, run, "dd if=${quote(disk)} of=${quote(primary)} bs=512 count=$GPT_HEADER_SECTORS")
                written.add(primary)
                manifest.add("${File(primary).name}  GPT 主表  ${GPT_HEADER_SECTORS * 512} 字节  源: $disk")
                if (run.stopped) throw BackupCanceledException()
                val sectors = diskSectors(context, run, disk)
                if (sectors > GPT_BACKUP_SECTORS) {
                    val skip = sectors - GPT_BACKUP_SECTORS
                    dd(
                        context,
                        run,
                        "dd if=${quote(disk)} of=${quote(backup)} bs=512 skip=$skip count=$GPT_BACKUP_SECTORS",
                    )
                    written.add(backup)
                    manifest.add("${File(backup).name}  GPT 备份表  ${GPT_BACKUP_SECTORS * 512} 字节  源: $disk")
                } else {
                    manifest.add("${File(backup).name}  跳过（无法读取磁盘扇区数）")
                }
            } else {
                val output = File(outDir, "${entry.imageName}.img").absolutePath
                dd(context, run, "dd if=${quote(entry.path)} of=${quote(output)} bs=1048576")
                val actual = fileSize(context, run, output)
                if (entry.size > 0 && actual > 0 && actual != entry.size) {
                    throw IOException(
                        "备份 ${entry.name} 不完整：期望 ${entry.size} 字节，实际 ${actual} 字节。请确认分区未被占用后重试。",
                    )
                }
                written.add(output)
                manifest.add(
                    "${File(output).name}  ${humanBytes(if (actual > 0) actual else entry.size)}  " +
                        "源: ${entry.path}",
                )
            }
        }
        if (run.stopped) throw BackupCanceledException()

        // 权限改成用户可读；再同步一次盘。
        val all = written.joinToString(" ") { quote(it) }
        if (all.isNotBlank()) {
            runScript(context, "chmod 0644 $all 2>/dev/null; sync", run)
        }
        val manifestPath = File(outDir, "manifest.txt").absolutePath
        val manifestCmd = buildString {
            append("printf '%s\\n' ")
            manifest.forEach { line -> append(quote(line.replace("'", " "))).append(' ') }
            append("> ").append(quote(manifestPath))
        }
        runScript(context, manifestCmd, run)
        written.add(manifestPath)
        onProgress(BackupProgress(entries.size, entries.size, "备份完成"))
        BackupResult(dirPath, written)
    }

    private fun requireRoot(context: Context) {
        val strategy = HighPermissionManager.strategy(context)
        if (strategy != HighPermissionStrategy.ROOT) {
            throw IOException("分区备份需要 Root。请到「设置 → 高级权限」把权限来源切换为 Root。")
        }
        if (!HighPermissionManager.rootAvailable()) {
            throw IOException("未找到 su，请确认设备已 Root 且授权管理器可用。")
        }
    }

    private fun parseLine(line: String): PartitionEntry? {
        val parts = line.split('|')
        if (parts.size < 4) return null
        val name = parts[1].trim()
        if (name.isBlank()) return null
        val size = parts[2].trim().toLongOrNull() ?: 0L
        val resolved = parts[3].trim().ifBlank { "/dev/block/by-name/$name" }
        return PartitionEntry(
            name = name,
            path = resolved,
            size = size,
            imageName = name,
        )
    }

    private fun dd(context: Context, run: HighPermissionRun, command: String) {
        val error = StringBuilder()
        val code = runScript(context, command, run) { line ->
            if (error.length < 400) error.append(line).append('\n')
        }
        if (run.stopped) throw BackupCanceledException()
        if (code != 0) {
            val detail = error.toString().trim().lines().lastOrNull { it.isNotBlank() }
            throw IOException("dd 执行失败（退出码 $code）${detail?.let { "：$it" } ?: ""}")
        }
    }

    private fun fileSize(context: Context, run: HighPermissionRun, path: String): Long {
        var value = 0L
        runScript(context, "stat -c %s ${quote(path)}", run) { line ->
            line.trim().toLongOrNull()?.let { value = it }
        }
        return value
    }

    private fun diskSectors(context: Context, run: HighPermissionRun, disk: String): Long {
        var value = 0L
        val name = disk.substringAfterLast('/')
        val script =
            "blockdev --getsz ${quote(disk)} 2>/dev/null || cat /sys/class/block/$name/size 2>/dev/null"
        runScript(context, script, run) { line ->
            line.trim().toLongOrNull()?.let { value = it }
        }
        return value
    }

    private fun runScript(
        context: Context,
        script: String,
        run: HighPermissionRun,
        onLine: (String) -> Unit = {},
    ): Int = HighPermissionManager.execute(
        context = context,
        script = script,
        run = run,
    ) { _, line -> onLine(line) }

    private fun humanBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}

/** 分区备份运行状态；任务在应用作用域跑，离开页面也会继续。 */
data class PartitionBackupState(
    val running: Boolean = false,
    val progress: BackupProgress? = null,
    val result: BackupResult? = null,
    val error: String? = null,
    val notice: String? = null,
)

object PartitionBackupController {
    private const val TASK_ID = "partition_backup"
    private val _state = MutableStateFlow(PartitionBackupState())
    val state: StateFlow<PartitionBackupState> = _state.asStateFlow()
    private var run: HighPermissionRun? = null

    fun start(context: Context, entries: List<PartitionEntry>) {
        if (_state.value.running) return
        val app = context.applicationContext
        val permissionRun = HighPermissionRun()
        run = permissionRun
        _state.value = PartitionBackupState(running = true)
        BackgroundTaskRegistry.add(
            app,
            BackgroundTask(
                id = TASK_ID,
                toolId = "dev_partition_backup",
                title = "分区备份",
                detail = "准备中…",
                keepAlive = true,
                cancel = { cancel() },
            ),
        )
        BackgroundTaskRegistry.scope.launch {
            try {
                val result = PartitionBackup.backup(app, entries, permissionRun) { progress ->
                    _state.update { it.copy(progress = progress) }
                    BackgroundTaskRegistry.update(
                        TASK_ID,
                        "${progress.label} · ${progress.done}/${progress.total}",
                        if (progress.total > 0) progress.done.toFloat() / progress.total else null,
                    )
                }
                MediaScannerConnection.scanFile(app, result.files.toTypedArray(), null, null)
                _state.update { it.copy(running = false, progress = null, result = result) }
                BackgroundTaskRegistry.remove(TASK_ID, completed = true)
            } catch (e: BackupCanceledException) {
                _state.update {
                    it.copy(
                        running = false,
                        progress = null,
                        notice = "已取消备份；已导出的文件保留在输出目录。",
                    )
                }
                BackgroundTaskRegistry.remove(TASK_ID)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        running = false,
                        progress = null,
                        error = e.message ?: e.javaClass.simpleName,
                    )
                }
                BackgroundTaskRegistry.remove(TASK_ID)
            } finally {
                run = null
            }
        }
    }

    fun cancel() {
        run?.stop()
    }

    fun clearMessages() {
        _state.update { it.copy(error = null, notice = null) }
    }
}
