package com.mingdai.toTool.teleprompter

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class TeleprompterScript(
    val id: String,
    val title: String,
    val body: String,
    val tags: List<String>,
    val favorite: Boolean,
    val updatedAt: Long,
)

/** 提词器稿件保存在应用私有目录，卸载前一直保留。 */
object TeleprompterStore {
    private const val FILE_NAME = "teleprompter_scripts.json"

    fun load(context: Context): List<TeleprompterScript> {
        val file = file(context)
        if (!file.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id").ifBlank { continue }
                    val title = item.optString("title").trim()
                    val body = item.optString("body")
                    if (title.isEmpty() && body.isEmpty()) continue
                    val tags = item.optJSONArray("tags")?.let { tagArray ->
                        buildList {
                            for (tagIndex in 0 until tagArray.length()) {
                                val tag = tagArray.optString(tagIndex).trim()
                                if (tag.isNotEmpty()) add(tag)
                            }
                        }
                    }.orEmpty()
                    add(
                        TeleprompterScript(
                            id = id,
                            title = title.ifEmpty { "未命名稿件" },
                            body = body,
                            tags = tags,
                            favorite = item.optBoolean("favorite", false),
                            updatedAt = item.optLong("updatedAt", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, scripts: List<TeleprompterScript>) {
        val file = file(context)
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "$FILE_NAME.tmp")
        val array = JSONArray()
        scripts.forEach { script ->
            array.put(
                JSONObject()
                    .put("id", script.id)
                    .put("title", script.title)
                    .put("body", script.body)
                    .put("tags", JSONArray(script.tags))
                    .put("favorite", script.favorite)
                    .put("updatedAt", script.updatedAt),
            )
        }
        temp.writeText(array.toString())
        if (!temp.renameTo(file)) {
            file.writeText(array.toString())
            temp.delete()
        }
    }

    fun defaultTitle(context: Context): String {
        val existing = load(context).map { it.title }.toSet()
        var index = 1
        while (true) {
            val candidate = "未命名稿件 $index"
            if (candidate !in existing) return candidate
            index++
        }
    }

    fun normalizeTags(text: String): List<String> =
        text.split(',', '，', ' ', '\n', '\t')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun snippet(body: String, limit: Int = 90): String {
        val flat = body.replace(Regex("\\s+"), " ").trim()
        return if (flat.length <= limit) flat else flat.take(limit).trimEnd() + "…"
    }

    fun formatUpdatedAt(epochMillis: Long): String {
        if (epochMillis <= 0L) return ""
        val now = System.currentTimeMillis()
        val delta = now - epochMillis
        return when {
            delta < 60_000L -> "刚刚"
            delta < 3_600_000L -> "${delta / 60_000L} 分钟前"
            delta < 86_400_000L -> "${delta / 3_600_000L} 小时前"
            else -> java.text.SimpleDateFormat("MM-dd", Locale.getDefault())
                .format(java.util.Date(epochMillis))
        }
    }

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)
}
