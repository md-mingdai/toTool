package com.mingdai.toTool.remotefiles

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpProgressMonitor
import java.io.InputStream
import java.io.OutputStream

internal class SftpRemoteClient(host: RemoteHost) : RemoteClient {
    private val session: Session
    private val channel: ChannelSftp

    override val initialPath: String = normalizeRemotePath(host.rootPath)

    init {
        val jsch = JSch()
        session = jsch.getSession(host.username, host.host, host.port).apply {
            setPassword(host.password)
            setConfig("StrictHostKeyChecking", "no")
            setConfig("PreferredAuthentications", "password,keyboard-interactive,publickey")
            timeout = 15_000
            connect(15_000)
        }
        channel = (session.openChannel("sftp") as ChannelSftp).apply {
            connect(15_000)
        }
    }

    override fun list(path: String): List<RemoteEntry> {
        val target = normalizeRemotePath(path)
        val entries = channel.ls(target)
        return entries.asSequence()
            .map { it as ChannelSftp.LsEntry }
            .filter { it.filename != "." && it.filename != ".." }
            .map { entry ->
                RemoteEntry(
                    name = entry.filename,
                    path = remotePathJoin(target, entry.filename),
                    isDirectory = entry.attrs.isDir,
                    size = if (entry.attrs.isDir) 0L else entry.attrs.size,
                    modifiedAt = entry.attrs.mTime.toLong() * 1000L,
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
        channel.get(normalizeRemotePath(remotePath)).use { input ->
            copyRemoteStream(input, sink, canceled, onProgress)
        }
    }

    override fun upload(
        source: InputStream,
        size: Long?,
        remotePath: String,
        onProgress: (Long) -> Unit,
        canceled: () -> Boolean,
    ) {
        channel.put(
            source,
            normalizeRemotePath(remotePath),
            object : SftpProgressMonitor {
                override fun init(op: Int, src: String?, dest: String?, max: Long) = Unit

                override fun count(count: Long): Boolean {
                    onProgress(count)
                    return !canceled()
                }

                override fun end() = Unit
            },
            ChannelSftp.OVERWRITE,
        )
    }

    override fun close() {
        runCatching { channel.disconnect() }
        runCatching { session.disconnect() }
    }
}
