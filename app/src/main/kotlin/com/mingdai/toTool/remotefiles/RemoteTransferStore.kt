package com.mingdai.toTool.remotefiles

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 上传/下载记录持久化；应用重启后把遗留的 RUNNING 记录标记为失败。 */
internal object RemoteTransferStore {
    private const val FILE_NAME = "remote_transfers.json"
    private const val MAX_RECORDS = 300

    @Synchronized
    fun load(context: Context): List<RemoteTransfer> {
        val file = file(context)
        if (!file.isFile) return emptyList()
        val now = System.currentTimeMillis()
        var repaired = false
        val result = runCatching {
            val array = JSONArray(file.readText())
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val protocol = runCatching {
                        RemoteProtocol.valueOf(item.optString("protocol", RemoteProtocol.FTP.name))
                    }.getOrDefault(RemoteProtocol.FTP)
                    val direction = runCatching {
                        TransferDirection.valueOf(item.optString("direction", TransferDirection.DOWNLOAD.name))
                    }.getOrDefault(TransferDirection.DOWNLOAD)
                    var status = runCatching {
                        TransferStatus.valueOf(item.optString("status", TransferStatus.SUCCESS.name))
                    }.getOrDefault(TransferStatus.FAILED)
                    val error = item.optString("error").takeIf { it.isNotBlank() }
                    var endedAt = if (item.isNull("endedAt")) null else item.optLong("endedAt")
                    if (status == TransferStatus.RUNNING) {
                        status = TransferStatus.FAILED
                        endedAt = now
                        repaired = true
                    }
                    add(
                        RemoteTransfer(
                            id = item.optString("id").ifBlank { "transfer-$index" },
                            hostId = item.optString("hostId"),
                            hostLabel = item.optString("hostLabel"),
                            protocol = protocol,
                            direction = direction,
                            remotePath = item.optString("remotePath"),
                            localName = item.optString("localName"),
                            bytesDone = item.optLong("bytesDone", 0L),
                            bytesTotal = item.optLong("bytesTotal", -1L),
                            status = status,
                            startedAt = item.optLong("startedAt", 0L),
                            endedAt = endedAt,
                            localLocation = item.optString("localLocation").takeIf { it.isNotBlank() },
                            error = if (status == TransferStatus.FAILED && error == null && repaired) {
                                "应用重启或进程结束，传输已中断。"
                            } else {
                                error
                            },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList()).take(MAX_RECORDS)
        if (repaired) save(context, result)
        return result
    }

    @Synchronized
    fun save(context: Context, transfers: List<RemoteTransfer>) {
        val array = JSONArray()
        transfers.take(MAX_RECORDS).forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("hostId", item.hostId)
                    put("hostLabel", item.hostLabel)
                    put("protocol", item.protocol.name)
                    put("direction", item.direction.name)
                    put("remotePath", item.remotePath)
                    put("localName", item.localName)
                    put("bytesDone", item.bytesDone)
                    put("bytesTotal", item.bytesTotal)
                    put("status", item.status.name)
                    put("startedAt", item.startedAt)
                    put("endedAt", item.endedAt ?: JSONObject.NULL)
                    put("localLocation", item.localLocation ?: JSONObject.NULL)
                    put("error", item.error ?: JSONObject.NULL)
                },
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

    @Synchronized
    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)
}
