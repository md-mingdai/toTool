package com.mingdai.toTool.ui.screens.tools

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.mingdai.toTool.teleprompter.TeleprompterOverlayService
import com.mingdai.toTool.teleprompter.TeleprompterScript
import com.mingdai.toTool.teleprompter.TeleprompterStore
import com.mingdai.toTool.ui.components.AppDialog
import com.mingdai.toTool.ui.components.HintText
import com.mingdai.toTool.ui.components.MessageCard
import com.mingdai.toTool.ui.components.PrimaryButton
import com.mingdai.toTool.ui.components.SecondaryButton
import com.mingdai.toTool.ui.components.SectionLabel
import com.mingdai.toTool.ui.components.SelectChip
import com.mingdai.toTool.ui.components.ToolBody
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class TeleprompterTab(val label: String) {
    RECENT("最近"),
    ALL("全部"),
    FAVORITES("收藏"),
}

private enum class TeleprompterView {
    LIBRARY,
    EDITOR,
    PLAYER,
}

private const val MAX_IMPORT_BYTES = 4 * 1024 * 1024

@Composable
fun TeleprompterTool(padding: PaddingValues) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scripts by remember { mutableStateOf(TeleprompterStore.load(context)) }
    var view by remember { mutableStateOf(TeleprompterView.LIBRARY) }
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(TeleprompterTab.RECENT) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    var editingId by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var tagsText by remember { mutableStateOf("") }
    var favorite by remember { mutableStateOf(false) }

    var currentId by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableIntStateOf(4) }
    var fontSp by remember { mutableIntStateOf(24) }
    var mirror by remember { mutableStateOf(false) }
    var deleteId by remember { mutableStateOf<String?>(null) }

    fun persist(next: List<TeleprompterScript>) {
        scripts = next
        runCatching { TeleprompterStore.save(context, next) }
            .onFailure { error = "保存稿件失败：${it.message ?: it.javaClass.simpleName}" }
    }

    fun openEditor(script: TeleprompterScript?) {
        editingId = script?.id
        title = script?.title ?: TeleprompterStore.defaultTitle(context)
        body = script?.body.orEmpty()
        tagsText = script?.tags?.joinToString("，").orEmpty()
        favorite = script?.favorite ?: false
        error = null
        view = TeleprompterView.EDITOR
    }

    fun saveEditor() {
        if (body.isBlank()) {
            error = "正文不能为空。"
            return
        }
        val cleanTitle = title.trim().ifBlank { "未命名稿件" }
        val tags = TeleprompterStore.normalizeTags(tagsText)
        val id = editingId ?: UUID.randomUUID().toString()
        val script = TeleprompterScript(
            id = id,
            title = cleanTitle,
            body = body,
            tags = tags,
            favorite = favorite,
            updatedAt = System.currentTimeMillis(),
        )
        val next = if (editingId == null) {
            scripts + script
        } else {
            scripts.map { if (it.id == id) script else it }
        }
        persist(next)
        view = TeleprompterView.LIBRARY
        notice = "已保存「$cleanTitle」"
    }

    fun startPlayer(script: TeleprompterScript) {
        currentId = script.id
        playing = true
        view = TeleprompterView.PLAYER
    }

    fun startFloating(script: TeleprompterScript) {
        if (!Settings.canDrawOverlays(context)) {
            error = "请先授予「显示在其他应用上层」权限。"
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ),
                )
            }
            return
        }
        val intent = Intent(context, TeleprompterOverlayService::class.java)
            .setAction(TeleprompterOverlayService.ACTION_START)
            .putExtra(TeleprompterOverlayService.EXTRA_TITLE, script.title)
            .putExtra(TeleprompterOverlayService.EXTRA_BODY, script.body)
            .putExtra(TeleprompterOverlayService.EXTRA_SPEED, speed)
            .putExtra(TeleprompterOverlayService.EXTRA_FONT, fontSp)
        runCatching { ContextCompat.startForegroundService(context, intent) }
            .onFailure { error = "无法启动悬浮提词：${it.message ?: it.javaClass.simpleName}" }
            .onSuccess {
                error = null
                notice = "悬浮提词已开启，可切换到其他应用。"
                Toast.makeText(context, "悬浮提词已开启", Toast.LENGTH_SHORT).show()
            }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error("无法读取文件")
                    val bytes = input.use { stream ->
                        val buffer = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = stream.read(chunk)
                            if (read < 0) break
                            total += read
                            if (total > MAX_IMPORT_BYTES) error("文件超过 4 MiB")
                            buffer.write(chunk, 0, read)
                        }
                        buffer.toByteArray()
                    }
                    val name = context.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    } ?: "导入稿件"
                    val text = bytes.toString(Charsets.UTF_8)
                    name.substringBeforeLast('.', name) to text
                }
            }
            loaded.onSuccess { (name, text) ->
                editingId = null
                title = name.ifBlank { "导入稿件" }
                body = text
                tagsText = ""
                favorite = false
                error = null
                view = TeleprompterView.EDITOR
            }.onFailure {
                error = "导入失败：${it.message ?: it.javaClass.simpleName}"
            }
        }
    }

    val filtered = remember(scripts, query, tab) {
        val q = query.trim()
        val base = when (tab) {
            TeleprompterTab.RECENT -> scripts.sortedByDescending { it.updatedAt }
            TeleprompterTab.ALL -> scripts.sortedBy { it.title.lowercase() }
            TeleprompterTab.FAVORITES -> scripts.filter { it.favorite }
                .sortedByDescending { it.updatedAt }
        }
        if (q.isEmpty()) base else base.filter { script ->
            script.title.contains(q, ignoreCase = true) ||
                script.body.contains(q, ignoreCase = true) ||
                script.tags.any { it.contains(q, ignoreCase = true) }
        }
    }

    ToolBody(padding) {
        when (view) {
            TeleprompterView.EDITOR -> {
                TeleprompterEditor(
                    title = title,
                    body = body,
                    tagsText = tagsText,
                    favorite = favorite,
                    error = error,
                    editing = editingId != null,
                    onTitle = { title = it },
                    onBody = { body = it },
                    onTags = { tagsText = it },
                    onFavorite = { favorite = it },
                    onBack = {
                        error = null
                        view = TeleprompterView.LIBRARY
                    },
                    onSave = { saveEditor() },
                    onDelete = editingId?.let { id -> { deleteId = id } },
                )
            }
            TeleprompterView.PLAYER -> {
                val script = scripts.firstOrNull { it.id == currentId }
                if (script == null) {
                    HintText("稿件不存在或已被删除。")
                    SecondaryButton(
                        onClick = { view = TeleprompterView.LIBRARY },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("返回稿件列表") }
                } else {
                    TeleprompterPlayer(
                        script = script,
                        playing = playing,
                        speed = speed,
                        fontSp = fontSp,
                        mirror = mirror,
                        onPlaying = { playing = it },
                        onSpeed = { speed = it },
                        onFont = { fontSp = it },
                        onMirror = { mirror = it },
                        onBack = {
                            playing = false
                            view = TeleprompterView.LIBRARY
                        },
                        onEdit = {
                            playing = false
                            openEditor(script)
                        },
                        onFloating = { startFloating(script) },
                        onFavorite = {
                            persist(
                                scripts.map {
                                    if (it.id == script.id) it.copy(favorite = !it.favorite) else it
                                },
                            )
                        },
                    )
                }
            }
            TeleprompterView.LIBRARY -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "${scripts.size} 份稿件",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    IconButton(
                        onClick = { importLauncher.launch("text/*") },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FolderOpen,
                            contentDescription = "导入文件",
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索标题、正文或标签",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TeleprompterTab.entries.forEach { option ->
                        SelectChip(
                            selected = tab == option,
                            onClick = { tab = option },
                            label = option.label,
                        )
                    }
                }

                if (filtered.isEmpty()) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                if (scripts.isEmpty()) "还没有稿件" else "没有匹配的稿件",
                                style = MiuixTheme.textStyles.body1,
                            )
                            HintText(
                                if (scripts.isEmpty()) "新建或导入一份稿件开始提词。"
                                else "换个关键词或切换标签看看。",
                            )
                        }
                    }
                } else {
                    filtered.forEach { script ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { startPlayer(script) },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        script.title,
                                        style = MiuixTheme.textStyles.body1,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (script.body.isNotBlank()) {
                                        Text(
                                            TeleprompterStore.snippet(script.body),
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    val meta = buildString {
                                        if (script.tags.isNotEmpty()) append(script.tags.joinToString(" · "))
                                        if (script.updatedAt > 0L) {
                                            if (isNotEmpty()) append(" · ")
                                            append(TeleprompterStore.formatUpdatedAt(script.updatedAt))
                                        }
                                    }
                                    if (meta.isNotEmpty()) {
                                        Text(
                                            meta,
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        persist(
                                            scripts.map {
                                                if (it.id == script.id) it.copy(favorite = !it.favorite)
                                                else it
                                            },
                                        )
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        imageVector = if (script.favorite) Icons.Filled.Star
                                        else Icons.Filled.StarBorder,
                                        contentDescription = if (script.favorite) "取消收藏" else "收藏",
                                        tint = if (script.favorite) {
                                            com.mingdai.toTool.ui.components.FavoriteStarColor
                                        } else {
                                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        },
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { openEditor(script) },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription = "编辑",
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryButton(
                        onClick = { importLauncher.launch("text/*") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.size(5.dp))
                        Text("导入文件")
                    }
                    PrimaryButton(
                        onClick = { openEditor(null) },
                        modifier = Modifier.weight(1.4f),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.size(5.dp))
                        Text("新建稿件")
                    }
                }
                notice?.let {
                    MessageCard(
                        title = null,
                        message = it,
                        container = MiuixTheme.colorScheme.secondaryContainer,
                        content = MiuixTheme.colorScheme.onSecondaryContainer,
                    )
                }
                error?.let {
                    MessageCard(
                        title = "提示",
                        message = it,
                        container = MiuixTheme.colorScheme.errorContainer,
                        content = MiuixTheme.colorScheme.onErrorContainer,
                    )
                }
                HintText("稿件保存在本机，卸载应用前不会丢失；悬浮窗需要「显示在其他应用上层」权限。")
            }
        }
    }

    val deleting = scripts.firstOrNull { it.id == deleteId }
    AppDialog(
        show = deleteId != null,
        title = "删除稿件",
        summary = deleting?.title,
        onDismiss = { deleteId = null },
        confirmText = "删除",
        onConfirm = {
            val id = deleteId
            deleteId = null
            if (id != null) {
                persist(scripts.filterNot { it.id == id })
                if (currentId == id) view = TeleprompterView.LIBRARY
                if (editingId == id) view = TeleprompterView.LIBRARY
            }
        },
    )
}

@Composable
private fun TeleprompterEditor(
    title: String,
    body: String,
    tagsText: String,
    favorite: Boolean,
    error: String?,
    editing: Boolean,
    onTitle: (String) -> Unit,
    onBody: (String) -> Unit,
    onTags: (String) -> Unit,
    onFavorite: (Boolean) -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SecondaryButton(onClick = onBack, modifier = Modifier.weight(1f)) { Text("返回") }
        PrimaryButton(onClick = onSave, modifier = Modifier.weight(1f)) {
            Text(if (editing) "保存修改" else "保存稿件")
        }
    }
    TextField(
        value = title,
        onValueChange = onTitle,
        label = "标题",
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    TextField(
        value = tagsText,
        onValueChange = onTags,
        label = "标签（用逗号分隔）",
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    TextField(
        value = body,
        onValueChange = onBody,
        label = "正文",
        minLines = 10,
        maxLines = 18,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("收藏", style = MiuixTheme.textStyles.body2)
            Text(
                "收藏的稿件会出现在「收藏」标签页",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Switch(checked = favorite, onCheckedChange = onFavorite)
    }
    if (onDelete != null) {
        SecondaryButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.size(5.dp))
            Text("删除这份稿件")
        }
    }
    error?.let {
        MessageCard(
            title = "提示",
            message = it,
            container = MiuixTheme.colorScheme.errorContainer,
            content = MiuixTheme.colorScheme.onErrorContainer,
        )
    }
}

@Composable
private fun TeleprompterPlayer(
    script: TeleprompterScript,
    playing: Boolean,
    speed: Int,
    fontSp: Int,
    mirror: Boolean,
    onPlaying: (Boolean) -> Unit,
    onSpeed: (Int) -> Unit,
    onFont: (Int) -> Unit,
    onMirror: (Boolean) -> Unit,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onFloating: () -> Unit,
    onFavorite: () -> Unit,
) {
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(playing, speed) {
        if (!playing) return@LaunchedEffect
        // speed 1..10 对应约 4..40 dp/秒，最慢档也保持可读的缓慢滚动。
        val pixelsPerSecond = speed * 4f * density.density
        var lastNanos = System.nanoTime()
        var accumulator = 0f
        while (true) {
            delay(16L)
            val nowNanos = System.nanoTime()
            val deltaSeconds = ((nowNanos - lastNanos) / 1_000_000_000.0).toFloat()
            lastNanos = nowNanos
            accumulator += pixelsPerSecond * deltaSeconds
            val max = scrollState.maxValue
            if (max > 0 && scrollState.value >= max) {
                onPlaying(false)
                break
            }
            val whole = accumulator.toInt()
            if (whole > 0) {
                accumulator -= whole
                val target = if (max > 0) {
                    (scrollState.value + whole).coerceAtMost(max)
                } else {
                    scrollState.value + whole
                }
                scrollState.scrollTo(target)
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SecondaryButton(onClick = onBack, modifier = Modifier.weight(0.9f)) { Text("返回") }
        PrimaryButton(onClick = onFloating, modifier = Modifier.weight(1.2f)) {
            Icon(Icons.Filled.PictureInPictureAlt, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.size(5.dp))
            Text("悬浮提词")
        }
        IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
            Icon(
                Icons.Filled.Edit,
                contentDescription = "编辑",
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        IconButton(onClick = onFavorite, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = if (script.favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = if (script.favorite) "取消收藏" else "收藏",
                tint = if (script.favorite) {
                    com.mingdai.toTool.ui.components.FavoriteStarColor
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
            )
        }
    }
    Text(
        script.title,
        style = MiuixTheme.textStyles.title2,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(420.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .graphicsLayer { scaleX = if (mirror) -1f else 1f }
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    script.body.ifBlank { "（正文为空）" },
                    style = MiuixTheme.textStyles.body1.copy(fontSize = fontSp.sp, lineHeight = (fontSp * 1.45f).sp),
                    color = MiuixTheme.colorScheme.onSurface,
                )
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PrimaryButton(
            onClick = { onPlaying(!playing) },
            modifier = Modifier.weight(1f),
        ) {
            Icon(
                imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(5.dp))
            Text(if (playing) "暂停" else "继续")
        }
        SecondaryButton(
            onClick = {
                onPlaying(false)
                scope.launch { scrollState.scrollTo(0) }
            },
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.size(5.dp))
            Text("回到开头")
        }
    }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Text("滚动速度：$speed", style = MiuixTheme.textStyles.body2)
        Slider(
            value = speed.toFloat(),
            onValueChange = { onSpeed(it.roundToInt().coerceIn(1, 10)) },
            valueRange = 1f..10f,
        )
        Text("字号：$fontSp", style = MiuixTheme.textStyles.body2)
        Slider(
            value = fontSp.toFloat(),
            onValueChange = { onFont(it.roundToInt().coerceIn(14, 48)) },
            valueRange = 14f..48f,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("镜像显示", style = MiuixTheme.textStyles.body2)
                Text(
                    "配合提词器反射玻璃使用",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Switch(checked = mirror, onCheckedChange = onMirror)
        }
    }
    HintText("滚动到末尾会自动暂停；悬浮窗可以在其他应用上方继续滚动。")
}
