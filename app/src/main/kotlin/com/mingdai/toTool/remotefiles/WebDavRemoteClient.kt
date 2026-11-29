package com.mingdai.toTool.remotefiles

import android.util.Base64
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

internal class WebDavRemoteClient(host: RemoteHost) : RemoteClient {
    private val origin: String
    override val initialPath: String
    private val auth: String?
    @Volatile
    private var activeConnection: HttpURLConnection? = null

    init {
        val raw = host.host.trim().removeSuffix("/")
        val basePath: String
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            val uri = URI(raw)
            val port = if (uri.port > 0) ":${uri.port}" else ""
            origin = "${uri.scheme}://${uri.host}$port"
            basePath = uri.path.orEmpty()
        } else {
            val scheme = if (host.useTls) "https" else "http"
            val port = if (host.port > 0) ":${host.port}" else ""
            origin = "$scheme://$raw$port"
            basePath = ""
        }
        val root = when {
            host.rootPath.isBlank() || host.rootPath == "/" -> basePath
            basePath.isBlank() -> host.rootPath
            else -> basePath.trimEnd('/') + "/" + host.rootPath.trim('/')
        }
        initialPath = normalizeRemotePath(root.ifBlank { "/" })
        auth = if (host.username.isNotBlank() || host.password.isNotBlank()) {
            "Basic " + Base64.encodeToString(
                "${host.username}:${host.password}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP,
            )
        } else {
            null
        }
    }

    override fun list(path: String): List<RemoteEntry> {
        val target = normalizeRemotePath(path)
        val connection = open("PROPFIND", target)
        try {
            connection.setRequestProperty("Depth", "1")
            connection.setRequestProperty("Content-Type", "application/xml; charset=utf-8")
            connection.doOutput = true
            connection.outputStream.use { it.write(PROPFIND_BODY.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("WebDAV 列目录失败：HTTP $code ${connection.responseMessage.orEmpty()}")
            }
            val requestUri = URI(origin + encodePath(target))
            val entries = mutableListOf<RemoteEntry>()
            connection.inputStream.use { input ->
                val parser = XmlPullParserFactory.newInstance().newPullParser()
                parser.setInput(input, null)
                var href: String? = null
                var directory = false
                var size = 0L
                var modified = 0L
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    val name = parser.name?.substringAfter(':')?.lowercase()
                    if (event == XmlPullParser.START_TAG) {
                        when (name) {
                            "response" -> {
                                href = null
                                directory = false
                                size = 0L
                                modified = 0L
                            }
                            "collection" -> directory = true
                            "getcontentlength" -> size = parser.nextText().trim().toLongOrNull() ?: 0L
                            "getlastmodified" -> modified = parseHttpDate(parser.nextText().trim())
                        }
                        if (name == "href") href = parser.nextText().trim()
                    } else if (event == XmlPullParser.END_TAG && name == "response") {
                        val rawHref = href
                        if (!rawHref.isNullOrBlank()) {
                            val resolved = runCatching {
                                val uri = requestUri.resolve(rawHref)
                                uri.path.orEmpty()
                            }.getOrDefault(rawHref)
                            val entryPath = normalizeRemotePath(resolved)
                            if (entryPath != target && entryPath != "$target/") {
                                val entryName = entryPath.substringAfterLast('/').ifBlank { entryPath }
                                if (entryName.isNotBlank() && entryName != "/") {
                                    entries += RemoteEntry(
                                        name = entryName,
                                        path = entryPath,
                                        isDirectory = directory || rawHref.endsWith("/"),
                                        size = if (directory) 0L else size,
                                        modifiedAt = modified,
                                    )
                                }
                            }
                        }
                    }
                    event = parser.next()
                }
            }
            return entries.sortedWith(
                compareByDescending<RemoteEntry> { it.isDirectory }.thenBy { it.name.lowercase() },
            )
        } finally {
            activeConnection = null
            runCatching { connection.disconnect() }
        }
    }

    override fun download(
        remotePath: String,
        sink: OutputStream,
        onProgress: (Long) -> Unit,
        canceled: () -> Boolean,
    ) {
        val connection = open("GET", normalizeRemotePath(remotePath))
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("WebDAV 下载失败：HTTP $code ${connection.responseMessage.orEmpty()}")
            }
            connection.inputStream.use { input ->
                copyRemoteStream(input, sink, canceled, onProgress)
            }
        } finally {
            activeConnection = null
            runCatching { connection.disconnect() }
        }
    }

    override fun upload(
        source: InputStream,
        size: Long?,
        remotePath: String,
        onProgress: (Long) -> Unit,
        canceled: () -> Boolean,
    ) {
        val connection = open("PUT", normalizeRemotePath(remotePath))
        try {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            if (size != null && size >= 0) {
                connection.setFixedLengthStreamingMode(size)
            } else {
                connection.setChunkedStreamingMode(64 * 1024)
            }
            connection.outputStream.use { output ->
                copyRemoteStream(source, output, canceled, onProgress)
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("WebDAV 上传失败：HTTP $code ${connection.responseMessage.orEmpty()}")
            }
        } finally {
            activeConnection = null
            runCatching { connection.disconnect() }
        }
    }

    override fun close() {
        runCatching { activeConnection?.disconnect() }
        activeConnection = null
    }

    private fun open(method: String, path: String): HttpURLConnection {
        val connection = URL(origin + encodePath(normalizeRemotePath(path)))
            .openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "toTool")
        auth?.let { connection.setRequestProperty("Authorization", it) }
        activeConnection = connection
        return connection
    }

    private fun encodePath(path: String): String {
        val normalized = normalizeRemotePath(path)
        return normalized.split('/').joinToString("/") { segment ->
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }.ifEmpty { "/" }
    }

    private fun parseHttpDate(value: String): Long = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(value)?.time ?: 0L
    }.getOrDefault(0L)

    companion object {
        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:"><d:prop>
            <d:resourcetype/><d:getcontentlength/><d:getlastmodified/>
            </d:prop></d:propfind>"""
    }
}
