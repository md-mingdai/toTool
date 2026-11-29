package com.mingdai.toTool.remotefiles

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Duration
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply

internal class FtpRemoteClient(host: RemoteHost) : RemoteClient {
    private val ftp = FTPClient()

    override val initialPath: String = normalizeRemotePath(host.rootPath)

    init {
        ftp.connectTimeout = 15_000
        ftp.defaultTimeout = 15_000
        ftp.dataTimeout = Duration.ofSeconds(30)
        ftp.connect(host.host, host.port)
        if (!FTPReply.isPositiveCompletion(ftp.replyCode)) {
            throw IOException("FTP 连接失败：${ftp.replyString}")
        }
        if (!ftp.login(host.username, host.password)) {
            throw IOException("FTP 登录失败：${ftp.replyString}")
        }
        ftp.enterLocalPassiveMode()
        ftp.setFileType(FTP.BINARY_FILE_TYPE)
    }

    override fun list(path: String): List<RemoteEntry> {
        val target = normalizeRemotePath(path)
        val files = ftp.listFiles(if (target == "/") "" else target)
            ?: throw IOException("FTP 列目录失败：${ftp.replyString}")
        if (!FTPReply.isPositiveCompletion(ftp.replyCode)) {
            throw IOException("FTP 列目录失败：${ftp.replyString}")
        }
        return files.asSequence()
            .filter { it.name != "." && it.name != ".." }
            .map { file ->
                RemoteEntry(
                    name = file.name,
                    path = remotePathJoin(target, file.name),
                    isDirectory = file.isDirectory,
                    size = if (file.isDirectory) 0L else file.size,
                    modifiedAt = file.timestamp?.timeInMillis ?: 0L,
                )
            }
            .sortedWith(compareByDescending<RemoteEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            .toList()
    }

    override fun download(
        remotePath: String,
        sink: OutputStream,
        onProgress: (Long) -> Unit,
        canceled: () -> Boolean,
    ) {
        val input = ftp.retrieveFileStream(normalizeRemotePath(remotePath))
            ?: throw IOException("FTP 无法下载：${ftp.replyString}")
        try {
            input.use { copyRemoteStream(it, sink, canceled, onProgress) }
        } finally {
            if (!ftp.completePendingCommand()) {
                throw IOException("FTP 下载未完成：${ftp.replyString}")
            }
        }
    }

    override fun upload(
        source: InputStream,
        size: Long?,
        remotePath: String,
        onProgress: (Long) -> Unit,
        canceled: () -> Boolean,
    ) {
        val output = ftp.storeFileStream(normalizeRemotePath(remotePath))
            ?: throw IOException("FTP 无法上传：${ftp.replyString}")
        try {
            output.use { copyRemoteStream(source, it, canceled, onProgress) }
        } finally {
            if (!ftp.completePendingCommand()) {
                throw IOException("FTP 上传未完成：${ftp.replyString}")
            }
        }
    }

    override fun close() {
        runCatching { if (ftp.isConnected) ftp.logout() }
        runCatching { if (ftp.isConnected) ftp.disconnect() }
    }
}
