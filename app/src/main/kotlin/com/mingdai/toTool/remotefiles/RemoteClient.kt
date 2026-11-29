package com.mingdai.toTool.remotefiles

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

internal class RemoteCanceledException : Exception("传输已取消")

internal interface RemoteClient : Closeable {
    val initialPath: String
    fun list(path: String): List<RemoteEntry>
    fun download(
        remotePath: String,
        sink: OutputStream,
        onProgress: (Long) -> Unit,
        canceled: () -> Boolean,
    )
    fun upload(
        source: InputStream,
        size: Long?,
        remotePath: String,
        onProgress: (Long) -> Unit,
        canceled: () -> Boolean,
    )
}

internal object RemoteClients {
    fun connect(host: RemoteHost): RemoteClient = when (host.protocol) {
        RemoteProtocol.FTP -> FtpRemoteClient(host)
        RemoteProtocol.SFTP -> SftpRemoteClient(host)
        RemoteProtocol.WEBDAV -> WebDavRemoteClient(host)
        RemoteProtocol.SMB -> SmbRemoteClient(host)
    }
}

internal fun copyRemoteStream(
    input: InputStream,
    output: OutputStream,
    canceled: () -> Boolean,
    onProgress: (Long) -> Unit,
): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    var lastReport = 0L
    while (true) {
        if (canceled()) throw RemoteCanceledException()
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        output.write(buffer, 0, read)
        total += read
        if (total - lastReport >= 256 * 1024L) {
            lastReport = total
            onProgress(total)
        }
    }
    onProgress(total)
    return total
}
