package com.mingdai.toTool.remotefiles

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.mingdai.toTool.background.BackgroundTask
import com.mingdai.toTool.background.BackgroundTaskRegistry
import com.mingdai.toTool.media.publishToDownloads
import java.io.File
import java.io.IOException
import java.net.URLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class RemoteUploadRequest(
    val host: RemoteHost,
    val remoteDir: String,
    val uri: Uri,
    val name: String,
    val size: Long?,
)

internal object RemoteTransferManager {
    private const val TOOL_ID = "dev_remote_files"
    private val _transfers = MutableStateFlow<List<RemoteTransfer>>(emptyList())
    val transfers: StateFlow<List<RemoteTransfer>> = _transfers.asStateFlow()

    private data class Handle(
        val taskId: String,
        val canceled: AtomicBoolean = AtomicBoolean(false),
        @Volatile var client: RemoteClient? = null,
    )

    private val handles = ConcurrentHashMap<String, Handle>()
    private var appContext: Context? = null
    private val loadLock = Any()
    private var loaded = false

    fun ensureLoaded(context: Context) {
        val app = context.applicationContext
        appContext = app
        synchronized(loadLock) {
            if (loaded) return
            loaded = true
            _transfers.value = RemoteTransferStore.load(app)
        }
    }

    fun startUpload(context: Context, request: RemoteUploadRequest) {
        val app = context.applicationContext
        ensureLoaded(app)
        val safeName = safeFileName(request.name)
        start(app, request.host, TransferDirection.UPLOAD, remotePathJoin(request.remoteDir, safeName), safeName, request.size ?: -1L) { handle ->
            val input = app.contentResolver.openInputStream(request.uri)
                ?: throw IOException("无法读取本地文件")
            input.use { stream ->
                requireClient(handle, request.host).upload(
                    source = stream,
                    size = request.size,
                    remotePath = remotePathJoin(request.remoteDir, safeName),
                    onProgress = { bytes -> updateProgress(app, handle, bytes) },
                    canceled = { handle.canceled.get() },
                )
            }
            null
        }
    }

    fun startDownload(context: Context, host: RemoteHost, remotePath: String, name: String, size: Long) {
        val app = context.applicationContext
        ensureLoaded(app)
        val safeName = safeFileName(name.ifBlank { remotePathName(remotePath) })
        start(app, host, TransferDirection.DOWNLOAD, remotePath, safeName, size) { handle ->
            val staging = File(app.cacheDir, "remote_dl_${handle.taskId}").apply { mkdirs() }
            val temp = File(staging, safeName)
            try {
                temp.outputStream().use { output ->
                    requireClient(handle, host).download(
                        remotePath = remotePath,
                        sink = output,
                        onProgress = { bytes -> updateProgress(app, handle, bytes) },
                        canceled = { handle.canceled.get() },
                    )
                }
                val published = publishToDownloads(
                    app,
                    temp,
                    URLConnection.guessContentTypeFromName(safeName) ?: "application/octet-stream",
                    handle.canceled,
                ) { }
                val location = published.path ?: run {
                    val fallbackDir = app.getExternalFilesDir("remote-files") ?: app.filesDir
                    fallbackDir.mkdirs()
                    val destination = File(fallbackDir, safeName)
                    temp.copyTo(destination, overwrite = true)
                    destination.absolutePath
                }
                location
            } finally {
                temp.delete()
                staging.delete()
            }
        }
    }

    fun cancel(context: Context, id: String) {
        ensureLoaded(context)
        val handle = handles[id] ?: return
        handle.canceled.set(true)
        runCatching { handle.client?.close() }
        BackgroundTaskRegistry.remove(handle.taskId)
        updateRecord(context.applicationContext, id) {
            it.copy(
                status = TransferStatus.CANCELED,
                endedAt = System.currentTimeMillis(),
                error = "已取消",
            )
        }
    }

    fun clearCompleted(context: Context) {
        ensureLoaded(context)
        val active = _transfers.value.filter { it.active }
        _transfers.value = active
        RemoteTransferStore.save(context.applicationContext, active)
    }

    private fun start(
        app: Context,
        host: RemoteHost,
        direction: TransferDirection,
        remotePath: String,
        localName: String,
        total: Long,
        body: suspend (Handle) -> String?,
    ) {
        val id = newTransferId()
        val taskId = BackgroundTaskRegistry.newId("remote")
        val handle = Handle(taskId)
        handles[id] = handle
        val record = RemoteTransfer(
            id = id,
            hostId = host.id,
            hostLabel = host.label,
            protocol = host.protocol,
            direction = direction,
            remotePath = remotePath,
            localName = localName,
            bytesDone = 0L,
            bytesTotal = total,
            status = TransferStatus.RUNNING,
            startedAt = System.currentTimeMillis(),
            endedAt = null,
            localLocation = null,
            error = null,
        )
        _transfers.update { listOf(record) + it }
        RemoteTransferStore.save(app, _transfers.value)
        BackgroundTaskRegistry.add(
            app,
            BackgroundTask(
                id = taskId,
                toolId = TOOL_ID,
                title = "${direction.label} · $localName",
                detail = "${host.protocol.label} · $remotePath",
                keepAlive = true,
                cancel = { cancel(app, id) },
            ),
            keepAlive = true,
        )
        BackgroundTaskRegistry.scope.launch {
            var location: String? = null
            var failure: Throwable? = null
            try {
                location = withContext(Dispatchers.IO) { body(handle) }
                if (handle.canceled.get()) throw RemoteCanceledException()
            } catch (e: Throwable) {
                failure = e
            }
            val canceled = handle.canceled.get() || failure is RemoteCanceledException
            val success = failure == null && !canceled
            val status = when {
                canceled -> TransferStatus.CANCELED
                success -> TransferStatus.SUCCESS
                else -> TransferStatus.FAILED
            }
            val error = when {
                canceled -> "已取消"
                failure != null -> friendlyRemoteError(failure)
                else -> null
            }
            handles.remove(id)
            runCatching { handle.client?.close() }
            BackgroundTaskRegistry.remove(taskId)
            updateRecord(app, id) {
                it.copy(
                    status = status,
                    endedAt = System.currentTimeMillis(),
                    bytesDone = it.bytesDone,
                    localLocation = location,
                    error = error,
                )
            }
        }
    }

    private fun requireClient(handle: Handle, host: RemoteHost): RemoteClient {
        handle.client?.let { return it }
        if (handle.canceled.get()) throw RemoteCanceledException()
        val client = RemoteClients.connect(host)
        if (handle.canceled.get()) {
            runCatching { client.close() }
            throw RemoteCanceledException()
        }
        handle.client = client
        return client
    }

    private fun updateProgress(app: Context, handle: Handle, bytes: Long) {
        val id = _transfers.value.firstOrNull { it.status == TransferStatus.RUNNING && handles[it.id] === handle }?.id
            ?: handles.entries.firstOrNull { it.value === handle }?.key
            ?: return
        _transfers.update { list ->
            list.map {
                if (it.id == id) it.copy(bytesDone = bytes) else it
            }
        }
        val total = _transfers.value.firstOrNull { it.id == id }?.bytesTotal ?: -1L
        val progress = if (total > 0L) (bytes.toFloat() / total).coerceIn(0f, 0.99f) else null
        BackgroundTaskRegistry.update(handle.taskId, "传输中 · ${bytesLabel(bytes)}", progress)
    }

    private fun updateRecord(app: Context, id: String, transform: (RemoteTransfer) -> RemoteTransfer) {
        _transfers.update { list -> list.map { if (it.id == id) transform(it) else it } }
        RemoteTransferStore.save(app, _transfers.value)
    }

    private fun bytesLabel(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }

    private fun safeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "remote-file" }

    fun queryLocalFile(context: Context, uri: Uri): Pair<String, Long?> {
        var name: String? = null
        var size: Long? = null
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        }
        return (name ?: uri.lastPathSegment ?: "upload.bin") to size
    }
}
