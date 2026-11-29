package com.mingdai.toTool.remotefiles

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet

internal class SmbRemoteClient(host: RemoteHost) : RemoteClient {
    private val client = SMBClient()
    private val connection: Connection
    private val session: Session
    private val share: DiskShare
    private val basePath: String
    override val initialPath: String

    init {
        val parts = host.rootPath.trim().trim('/').split('/').filter { it.isNotBlank() }
        if (parts.isEmpty()) {
            throw IOException("SMB 根路径需要填写共享名，例如 public 或 share/subdir")
        }
        val shareName = parts.first()
        basePath = parts.drop(1).joinToString("/")
        initialPath = normalizeRemotePath(if (basePath.isBlank()) "/" else "/$basePath")
        connection = client.connect(host.host, host.port)
        val auth = AuthenticationContext(
            host.username,
            host.password.toCharArray(),
            host.domain.takeIf { it.isNotBlank() },
        )
        session = connection.authenticate(auth)
        share = session.connectShare(shareName) as? DiskShare
            ?: throw IOException("无法打开 SMB 共享：$shareName")
    }

    override fun list(path: String): List<RemoteEntry> {
        val target = normalizeRemotePath(path)
        val relative = relativePath(target)
        val entries = if (relative.isEmpty()) share.list("") else share.list(relative)
        return entries.asSequence()
            .filter { it.fileName != "." && it.fileName != ".." }
            .map { info -> toEntry(target, info) }
            .sortedWith(compareByDescending<RemoteEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            .toList()
    }

    override fun download(
        remotePath: String,
        sink: OutputStream,
        onProgress: (Long) -> Unit,
        canceled: () -> Boolean,
    ) {
        val target = relativePath(normalizeRemotePath(remotePath))
        share.openFile(
            target,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        ).use { file ->
            file.inputStream.use { input ->
                copyRemoteStream(input, sink, canceled, onProgress)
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
        val target = relativePath(normalizeRemotePath(remotePath))
        share.openFile(
            target,
            EnumSet.of(AccessMask.GENERIC_WRITE),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OVERWRITE_IF,
            null,
        ).use { file ->
            file.outputStream.use { output ->
                copyRemoteStream(source, output, canceled, onProgress)
            }
        }
    }

    override fun close() {
        runCatching { share.close() }
        runCatching { session.close() }
        runCatching { connection.close() }
        runCatching { client.close() }
    }

    private fun toEntry(parent: String, info: FileIdBothDirectoryInformation): RemoteEntry {
        val directory = info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
        return RemoteEntry(
            name = info.fileName,
            path = remotePathJoin(parent, info.fileName),
            isDirectory = directory,
            size = if (directory) 0L else info.endOfFile,
            modifiedAt = info.lastWriteTime.toEpochMillis(),
        )
    }

    private fun relativePath(path: String): String {
        var relative = normalizeRemotePath(path).trim('/')
        if (basePath.isNotEmpty()) {
            if (relative == basePath) {
                relative = ""
            } else if (relative.startsWith("$basePath/")) {
                relative = relative.removePrefix("$basePath/")
            }
        }
        return relative.replace('/', '\\')
    }
}
