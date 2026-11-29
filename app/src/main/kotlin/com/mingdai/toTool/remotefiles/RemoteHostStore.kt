package com.mingdai.toTool.remotefiles

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 已保存的远程主机；密码以 Keystore 加密后的形式写入 JSON。 */
internal object RemoteHostStore {
    private const val FILE_NAME = "remote_hosts.json"

    @Synchronized
    fun load(context: Context): List<RemoteHost> {
        val file = file(context)
        if (!file.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val protocol = runCatching {
                        RemoteProtocol.valueOf(item.optString("protocol", RemoteProtocol.FTP.name))
                    }.getOrDefault(RemoteProtocol.FTP)
                    val host = item.optString("host").trim()
                    if (host.isEmpty()) continue
                    add(
                        RemoteHost(
                            id = id,
                            label = item.optString("label").takeIf { it.isNotBlank() } ?: host,
                            protocol = protocol,
                            host = host,
                            port = item.optInt("port", protocol.defaultPort),
                            username = item.optString("username"),
                            password = RemoteSecretStore.decrypt(item.optString("password")),
                            rootPath = item.optString("rootPath", defaultRoot(protocol)),
                            useTls = item.optBoolean("useTls", protocol == RemoteProtocol.WEBDAV),
                            domain = item.optString("domain"),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun save(context: Context, hosts: List<RemoteHost>) {
        val array = JSONArray()
        hosts.forEach { host ->
            array.put(
                JSONObject()
                    .put("id", host.id)
                    .put("label", host.label)
                    .put("protocol", host.protocol.name)
                    .put("host", host.host)
                    .put("port", host.port)
                    .put("username", host.username)
                    .put("password", RemoteSecretStore.encrypt(host.password))
                    .put("rootPath", host.rootPath)
                    .put("useTls", host.useTls)
                    .put("domain", host.domain),
            )
        }
        val file = file(context)
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "$FILE_NAME.tmp")
        temp.writeText(array.toString())
        if (!temp.renameTo(file)) {
            file.writeText(array.toString())
            temp.delete()
        }
    }

    fun defaultRoot(protocol: RemoteProtocol): String = when (protocol) {
        RemoteProtocol.FTP, RemoteProtocol.SFTP, RemoteProtocol.WEBDAV -> "/"
        RemoteProtocol.SMB -> ""
    }

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)
}
