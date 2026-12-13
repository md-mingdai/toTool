package com.mingdai.toTool.downloader

import android.content.Context
import android.os.SystemClock
import com.mingdai.toTool.background.BackgroundTask
import com.mingdai.toTool.background.BackgroundTaskRegistry
import com.mingdai.toTool.media.humanSize
import com.mingdai.toTool.media.publishToDownloads
import com.mingdai.toTool.media.sanitizeFileName
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** 下载阶段：界面按这个状态切换按钮和进度。 */
enum class DownloadPhase { IDLE, PROBING, RUNNING, PAUSED, SAVING, DONE, FAILED }

/** 多线程下载器对外暴露的完整状态。 */
data class DownloadState(
    val phase: DownloadPhase = DownloadPhase.IDLE,
    val url: String = "",
    val fileName: String = "",
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val threads: Int = 8,
    val rangeSupported: Boolean = true,
    val resultPath: String? = null,
    val error: String? = null,
    val notice: String? = null,
) {
    val active: Boolean
        get() = phase == DownloadPhase.PROBING || phase == DownloadPhase.RUNNING ||
            phase == DownloadPhase.SAVING

    /** 未知大小（服务器没给 Content-Length）时返回 null，界面显示不确定进度。 */
    val progress: Float?
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
        } else {
            null
        }

    val etaSeconds: Long?
        get() {
            if (totalBytes <= 0L || speedBytesPerSec <= 0L) return null
            val remaining = (totalBytes - downloadedBytes).coerceAtLeast(0L)
            return remaining / speedBytesPerSec
        }

    val speedText: String
        get() = if (speedBytesPerSec > 0L) humanSize(speedBytesPerSec).replace(" ", "") + "/s" else "—"

    val sizeText: String
        get() = if (totalBytes > 0L) {
            "${humanSize(downloadedBytes)} / ${humanSize(totalBytes)}"
        } else {
            humanSize(downloadedBytes)
        }
}

private data class PreparedDownload(
    val url: String,
    val totalBytes: Long,
    val ranges: Boolean,
    val fileName: String,
)

/** 一个分段；[offset] 是下次要写的绝对位置，暂停/恢复时保留进度。 */
private class Segment(val start: Long, val endExclusive: Long) {
    @Volatile
    var offset: Long = start
}

/**
 * 应用级多线程下载控制器：任务跑在 [BackgroundTaskRegistry.scope] 里，
 * 离开工具页也会继续；暂停后保留分段进度，继续时从断点续传。
 * 同一时间只支持一个下载任务。
 */
object DownloaderController {
    const val DEFAULT_THREADS = 8
    private const val MAX_THREADS = 16
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_BYTES = 256 * 1024
    private const val MIN_SEGMENT_BYTES = 512L * 1024
    private const val HEADROOM_BYTES = 64L * 1024 * 1024
    private const val TASK_ID = "multithread_download"

    private val _state = MutableStateFlow(DownloadState())
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    private val pauseFlag = AtomicBoolean(false)
    private val cancelFlag = AtomicBoolean(false)
    private val connections = CopyOnWriteArrayList<HttpURLConnection>()
    private val downloaded = AtomicLong(0L)
    private var job: Job? = null
    private var prepared: PreparedDownload? = null
    private var segments: MutableList<Segment> = mutableListOf()
    private var partFile: File? = null

    fun start(context: Context, url: String, threads: Int, fileName: String) {
        val app = context.applicationContext
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val current = _state.value
        if (current.phase == DownloadPhase.PROBING || current.phase == DownloadPhase.RUNNING ||
            current.phase == DownloadPhase.SAVING
        ) {
            return
        }
        if (job?.isActive == true) return

        val threadCount = threads.coerceIn(1, MAX_THREADS)
        val resumable = (current.phase == DownloadPhase.PAUSED || current.phase == DownloadPhase.FAILED) &&
            current.url == cleanUrl &&
            current.threads == threadCount &&
            prepared != null &&
            partFile?.exists() == true

        pauseFlag.set(false)
        cancelFlag.set(false)
        if (resumable) {
            _state.update {
                it.copy(
                    phase = DownloadPhase.RUNNING,
                    speedBytesPerSec = 0L,
                    error = null,
                    notice = null,
                    resultPath = null,
                )
            }
            registerTask(app)
            job = BackgroundTaskRegistry.scope.launch { runBody(app) }
        } else {
            resetForNewTask(cleanUrl, threadCount, fileName)
            job = BackgroundTaskRegistry.scope.launch { runFresh(app) }
        }
    }

    /** 暂停：断开连接让阻塞的 read 立刻返回，分段进度保留。 */
    fun pause() {
        if (_state.value.phase != DownloadPhase.RUNNING) return
        pauseFlag.set(true)
        disconnectAll()
        BackgroundTaskRegistry.remove(TASK_ID)
    }

    /** 取消并删除未完成的临时文件。 */
    fun cancel() {
        val phase = _state.value.phase
        if (phase == DownloadPhase.PROBING || phase == DownloadPhase.RUNNING || phase == DownloadPhase.SAVING) {
            cancelFlag.set(true)
            disconnectAll()
            BackgroundTaskRegistry.remove(TASK_ID)
        } else {
            finishCanceled()
        }
    }

    private fun resetForNewTask(url: String, threads: Int, fileName: String) {
        partFile?.delete()
        prepared = null
        segments = mutableListOf()
        downloaded.set(0L)
        _state.value = DownloadState(
            phase = DownloadPhase.PROBING,
            url = url,
            threads = threads,
            fileName = fileName.trim(),
        )
    }

    private suspend fun runFresh(context: Context) {
        val url = _state.value.url
        try {
            val info = withContext(Dispatchers.IO) { probeDownload(url) }
            val name = sanitizeFileName(
                _state.value.fileName.trim().takeIf { it.isNotBlank() } ?: info.fileName,
                "download",
            )
            val file = withContext(Dispatchers.IO) {
                partFileFor(context, url).also { runCatching { it.delete() } }
            }
            val segs = if (info.ranges && info.totalBytes > 0L) {
                splitSegments(info.totalBytes, _state.value.threads)
            } else {
                mutableListOf()
            }
            prepared = info.copy(fileName = name)
            partFile = file
            segments = segs
            downloaded.set(0L)
            _state.update {
                it.copy(
                    phase = DownloadPhase.RUNNING,
                    fileName = name,
                    totalBytes = info.totalBytes,
                    rangeSupported = info.ranges,
                    downloadedBytes = 0L,
                )
            }
            if (info.totalBytes > 0L) {
                val needed = info.totalBytes * 2 + HEADROOM_BYTES
                val usable = file.parentFile?.usableSpace ?: 0L
                if (usable in 1 until needed) {
                    throw IOException(
                        "存储空间不足：下载并保存约需 ${humanSize(needed)}，当前只剩 ${humanSize(usable)}。",
                    )
                }
            }
            registerTask(context)
            runBody(context)
        } catch (e: CancellationException) {
            handleCancellation()
        } catch (e: Exception) {
            fail(e)
        }
    }

    private suspend fun runBody(context: Context) {
        val info = prepared ?: return
        val target = partFile ?: return
        _state.update { it.copy(phase = DownloadPhase.RUNNING, speedBytesPerSec = 0L) }
        val watch = BackgroundTaskRegistry.scope.launch {
            var lastBytes = downloaded.get()
            var lastAt = SystemClock.elapsedRealtime()
            while (true) {
                delay(500)
                val nowBytes = downloaded.get()
                val nowAt = SystemClock.elapsedRealtime()
                val elapsed = (nowAt - lastAt).coerceAtLeast(1L)
                val speed = ((nowBytes - lastBytes) * 1000L / elapsed).coerceAtLeast(0L)
                lastBytes = nowBytes
                lastAt = nowAt
                _state.update { it.copy(downloadedBytes = nowBytes, speedBytesPerSec = speed) }
                BackgroundTaskRegistry.update(
                    TASK_ID,
                    "下载中 ${humanSize(nowBytes)} / ${if (info.totalBytes > 0) humanSize(info.totalBytes) else "未知"} · ${humanSize(speed)}/s",
                    _state.value.progress,
                )
            }
        }
        try {
            if (info.ranges && info.totalBytes > 0L) {
                downloadRanges(info, target, segments)
            } else {
                downloadStream(info, target, info.totalBytes)
            }
            if (pauseFlag.get()) {
                _state.update {
                    it.copy(
                        phase = DownloadPhase.PAUSED,
                        speedBytesPerSec = 0L,
                        downloadedBytes = downloaded.get(),
                    )
                }
                return
            }
            if (cancelFlag.get()) throw CancellationException("canceled")
            if (info.ranges && info.totalBytes > 0L) {
                val actual = target.length()
                if (actual != info.totalBytes) {
                    throw IOException("下载不完整：文件大小 $actual / ${info.totalBytes} 字节。")
                }
            }
            val result = publish(context, info, target)
            _state.update {
                it.copy(
                    phase = DownloadPhase.DONE,
                    downloadedBytes = max(downloaded.get(), info.totalBytes),
                    totalBytes = max(info.totalBytes, downloaded.get()),
                    speedBytesPerSec = 0L,
                    resultPath = result,
                )
            }
        } catch (e: CancellationException) {
            handleCancellation()
        } catch (e: Exception) {
            if (cancelFlag.get()) {
                handleCancellation()
            } else if (pauseFlag.get()) {
                _state.update { it.copy(phase = DownloadPhase.PAUSED, speedBytesPerSec = 0L) }
            } else {
                fail(e)
            }
        } finally {
            watch.cancel()
            if (_state.value.phase == DownloadPhase.DONE) {
                BackgroundTaskRegistry.remove(TASK_ID, completed = true)
            } else {
                BackgroundTaskRegistry.remove(TASK_ID)
            }
        }
    }

    private suspend fun publish(context: Context, info: PreparedDownload, file: File): String {
        _state.update { it.copy(phase = DownloadPhase.SAVING, speedBytesPerSec = 0L) }
        // 临时文件是 hash.part；保存到下载目录前先改成真实文件名（同目录 rename 不复制数据）。
        val parent = file.parentFile ?: context.cacheDir
        val named = File(parent, info.fileName)
        runCatching { if (named.exists()) named.delete() }
        val renamed = runCatching { file.renameTo(named) }.getOrDefault(false)
        val source = if (renamed) named else file
        val result = withContext(Dispatchers.IO) {
            publishToDownloads(context, source, "application/octet-stream", cancelFlag) { }
        }
        if (cancelFlag.get()) throw CancellationException("canceled")
        val path = result.path
        if (path != null) {
            if (renamed) file.delete()
            partFile = null
            return path
        }
        // 保存失败时把文件改回 .part，保留分段进度以便重试。
        if (renamed) runCatching { named.renameTo(file) }
        // Android 9 / MediaStore 失败：退回到应用私有下载目录，至少文件能留下。
        val fallbackDir = (context.getExternalFilesDir("downloads") ?: context.filesDir)
            .apply { mkdirs() }
        val fallback = File(fallbackDir, info.fileName)
        if (!file.renameTo(fallback)) {
            file.copyTo(fallback, overwrite = true)
            file.delete()
        }
        _state.update { it.copy(notice = "无法写入系统下载目录：${result.error ?: "未知错误"}，已保存到应用目录。") }
        partFile = null
        return fallback.absolutePath
    }

    private fun handleCancellation() {
        if (pauseFlag.get() && !cancelFlag.get()) {
            _state.update { it.copy(phase = DownloadPhase.PAUSED, speedBytesPerSec = 0L) }
            return
        }
        finishCanceled()
    }

    private fun finishCanceled() {
        partFile?.delete()
        partFile = null
        prepared = null
        segments = mutableListOf()
        downloaded.set(0L)
        _state.value = DownloadState(notice = "已取消下载")
        BackgroundTaskRegistry.remove(TASK_ID)
    }

    private fun fail(e: Exception) {
        BackgroundTaskRegistry.remove(TASK_ID)
        _state.update {
            it.copy(
                phase = DownloadPhase.FAILED,
                speedBytesPerSec = 0L,
                error = e.message ?: e.javaClass.simpleName,
            )
        }
    }

    private fun disconnectAll() {
        connections.forEach { conn -> runCatching { conn.disconnect() } }
        connections.clear()
    }

    private fun registerTask(context: Context) {
        BackgroundTaskRegistry.add(
            context,
            BackgroundTask(
                id = TASK_ID,
                toolId = "dev_downloader",
                title = "下载 ${_state.value.fileName.ifBlank { "文件" }}",
                detail = "准备中…",
                keepAlive = true,
                cancel = { cancel() },
            ),
        )
    }

    private suspend fun downloadRanges(info: PreparedDownload, target: File, segs: List<Segment>) {
        coroutineScope {
            val channel = FileChannel.open(
                target.toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
            )
            try {
                segs.map { seg ->
                    launch(Dispatchers.IO) { downloadSegment(info, channel, seg) }
                }.joinAll()
            } finally {
                channel.close()
            }
        }
    }

    private fun downloadSegment(info: PreparedDownload, channel: FileChannel, seg: Segment) {
        var offset = seg.offset
        if (offset >= seg.endExclusive) return
        val conn = openConnection(info.url).apply {
            setRequestProperty("Range", "bytes=$offset-${seg.endExclusive - 1}")
        }
        connections.add(conn)
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("服务器返回 HTTP $code，分段下载失败。")
            }
            val buffer = ByteArray(BUFFER_BYTES)
            conn.inputStream.use { input ->
                while (offset < seg.endExclusive) {
                    if (cancelFlag.get()) throw CancellationException("canceled")
                    if (pauseFlag.get()) break
                    val want = min(buffer.size.toLong(), seg.endExclusive - offset).toInt()
                    val n = input.read(buffer, 0, want)
                    if (n < 0) break
                    writeFully(channel, buffer, n, offset)
                    offset += n
                    seg.offset = offset
                    downloaded.addAndGet(n.toLong())
                }
            }
            if (!pauseFlag.get() && !cancelFlag.get() && offset < seg.endExclusive) {
                throw IOException("连接提前结束，还差 ${humanSize(seg.endExclusive - offset)}。")
            }
        } finally {
            connections.remove(conn)
            conn.disconnect()
        }
    }

    private suspend fun downloadStream(info: PreparedDownload, target: File, total: Long) {
        val conn = openConnection(info.url)
        connections.add(conn)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("服务器返回 HTTP $code。")
            FileChannel.open(
                target.toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING,
            ).use { channel ->
                conn.inputStream.use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var pos = 0L
                    while (true) {
                        if (cancelFlag.get()) throw CancellationException("canceled")
                        if (pauseFlag.get()) break
                        val n = input.read(buffer)
                        if (n < 0) break
                        writeFully(channel, buffer, n, pos)
                        pos += n
                        downloaded.set(pos)
                    }
                }
            }
            if (total > 0L && !pauseFlag.get() && !cancelFlag.get() && downloaded.get() < total) {
                throw IOException("连接提前结束，已下载 ${humanSize(downloaded.get())} / ${humanSize(total)}。")
            }
        } finally {
            connections.remove(conn)
            conn.disconnect()
        }
    }

    private fun writeFully(channel: FileChannel, buffer: ByteArray, length: Int, position: Long) {
        val byteBuffer = ByteBuffer.wrap(buffer, 0, length)
        var pos = position
        while (byteBuffer.hasRemaining()) {
            val written = channel.write(byteBuffer, pos)
            if (written < 0) throw IOException("写入文件失败。")
            pos += written
        }
    }

    private fun probeDownload(rawUrl: String): PreparedDownload {
        val conn = openConnection(rawUrl).apply { setRequestProperty("Range", "bytes=0-0") }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("无法连接：HTTP $code")
            val finalUrl = conn.url?.toString() ?: rawUrl
            val ranged = code == HttpURLConnection.HTTP_PARTIAL
            val total = if (ranged) {
                parseTotalFromContentRange(conn.getHeaderField("Content-Range"))
            } else {
                conn.contentLengthLong
            }
            val headerName = fileNameFromDisposition(conn.getHeaderField("Content-Disposition"))
            val urlName = runCatching {
                URLDecoder.decode(URL(finalUrl).path.substringAfterLast('/'), "UTF-8")
            }.getOrNull().orEmpty()
            val name = sanitizeFileName(
                headerName ?: urlName.takeIf { it.isNotBlank() } ?: "download",
                "download",
            )
            return PreparedDownload(finalUrl, total, ranged && total > 0L, name)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseTotalFromContentRange(value: String?): Long {
        if (value == null) return -1L
        val match = Regex("bytes\\s+\\d+-\\d+/(\\d+)", RegexOption.IGNORE_CASE).find(value)
        return match?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
    }

    private fun fileNameFromDisposition(value: String?): String? {
        if (value.isNullOrBlank()) return null
        Regex("filename\\*\\s*=\\s*([^']*)''([^;]+)", RegexOption.IGNORE_CASE).find(value)?.let { m ->
            val charset = m.groupValues[1].ifBlank { "UTF-8" }
            val decoded = runCatching { URLDecoder.decode(m.groupValues[2].trim().trim('"'), charset) }
                .getOrNull()
            if (!decoded.isNullOrBlank()) return decoded
        }
        Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(value)?.let { m ->
            val raw = m.groupValues[1].trim()
            return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        }
        return null
    }

    private fun openConnection(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", USER_AGENT)
            // 必须要求不压缩，否则 Range 拿到的是 gzip 压缩流，分段拼接会坏掉。
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Connection", "close")
            useCaches = false
        }

    private fun splitSegments(total: Long, threads: Int): MutableList<Segment> {
        val count = min(threads, max(1, (total / MIN_SEGMENT_BYTES).toInt()))
        val base = total / count
        val remainder = total % count
        var position = 0L
        return MutableList(count) { index ->
            val length = base + if (index < remainder) 1L else 0L
            Segment(position, position + length).also { position += length }
        }
    }

    private fun partFileFor(context: Context, url: String): File {
        val root = context.getExternalFilesDir("downloads") ?: context.filesDir
        val dir = File(root, ".partial").apply { mkdirs() }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format(Locale.US, "%02x", it) }
            .take(32)
        return File(dir, "$digest.part")
    }

    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) toTool"
}
