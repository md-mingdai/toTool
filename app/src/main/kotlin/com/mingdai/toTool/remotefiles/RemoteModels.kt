package com.mingdai.toTool.remotefiles

import java.util.UUID

enum class RemoteProtocol(val label: String, val defaultPort: Int) {
    FTP("FTP", 21),
    SFTP("SFTP", 22),
    WEBDAV("WebDAV", 443),
    SMB("SMB", 445),
}

data class RemoteHost(
    val id: String,
    val label: String,
    val protocol: RemoteProtocol,
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val rootPath: String,
    val useTls: Boolean,
    val domain: String,
)

data class RemoteEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val modifiedAt: Long,
)

enum class TransferDirection(val label: String) {
    UPLOAD("上传"),
    DOWNLOAD("下载"),
}

enum class TransferStatus(val label: String) {
    RUNNING("进行中"),
    SUCCESS("成功"),
    FAILED("失败"),
    CANCELED("已取消"),
}

data class RemoteTransfer(
    val id: String,
    val hostId: String,
    val hostLabel: String,
    val protocol: RemoteProtocol,
    val direction: TransferDirection,
    val remotePath: String,
    val localName: String,
    val bytesDone: Long,
    val bytesTotal: Long,
    val status: TransferStatus,
    val startedAt: Long,
    val endedAt: Long?,
    val localLocation: String?,
    val error: String?,
) {
    val active: Boolean get() = status == TransferStatus.RUNNING
}

internal fun newTransferId(): String = UUID.randomUUID().toString()

internal fun normalizeRemotePath(path: String): String {
    val trimmed = path.trim()
    if (trimmed.isEmpty()) return "/"
    val leading = if (trimmed.startsWith("/")) "" else "/"
    return leading + trimmed.trim('/').replace(Regex("/{2,}"), "/")
}

internal fun remotePathJoin(base: String, name: String): String {
    val normalized = normalizeRemotePath(base)
    val prefix = if (normalized == "/") "" else normalized
    return normalizeRemotePath("$prefix/${name.trim('/')}")
}

internal fun remotePathParent(path: String): String {
    val normalized = normalizeRemotePath(path)
    if (normalized == "/") return "/"
    val index = normalized.lastIndexOf('/')
    return if (index <= 0) "/" else normalized.substring(0, index)
}

internal fun remotePathName(path: String): String =
    normalizeRemotePath(path).substringAfterLast('/').ifBlank { "/" }

internal fun friendlyRemoteError(error: Throwable): String {
    val raw = generateSequence(error) { it.cause }
        .mapNotNull { it.message?.takeIf { m -> m.isNotBlank() } }
        .firstOrNull()
        ?: error.javaClass.simpleName
    val lower = raw.lowercase()
    return when {
        "auth" in lower || "login" in lower || "permission denied" in lower ||
            "access denied" in lower || "401" in raw || "403" in raw ->
            "认证失败：请检查用户名、密码和访问权限。"
        "unknown host" in lower || "no route" in lower || "connection refused" in lower ||
            "failed to connect" in lower || "connect" in lower && "timed out" in lower ->
            "无法连接服务器：请检查地址、端口和网络。"
        "timeout" in lower || "timed out" in lower -> "连接或传输超时。"
        "no space" in lower || "enospc" in lower -> "本地或远程存储空间不足。"
        "not found" in lower || "404" in raw -> "远程路径不存在。"
        "ssl" in lower || "tls" in lower || "certificate" in lower ->
            "TLS/证书校验失败：请检查服务器证书或关闭 TLS。"
        else -> raw.take(500)
    }
}
