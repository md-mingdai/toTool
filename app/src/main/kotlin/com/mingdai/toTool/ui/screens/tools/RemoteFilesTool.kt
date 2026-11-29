package com.mingdai.toTool.ui.screens.tools

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Upload
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mingdai.toTool.remotefiles.RemoteClient
import com.mingdai.toTool.remotefiles.RemoteClients
import com.mingdai.toTool.remotefiles.RemoteEntry
import com.mingdai.toTool.remotefiles.RemoteHost
import com.mingdai.toTool.remotefiles.RemoteHostStore
import com.mingdai.toTool.remotefiles.RemoteProtocol
import com.mingdai.toTool.remotefiles.RemoteTransfer
import com.mingdai.toTool.remotefiles.RemoteTransferManager
import com.mingdai.toTool.remotefiles.RemoteUploadRequest
import com.mingdai.toTool.remotefiles.TransferDirection
import com.mingdai.toTool.remotefiles.TransferStatus
import com.mingdai.toTool.remotefiles.friendlyRemoteError
import com.mingdai.toTool.remotefiles.remotePathParent
import com.mingdai.toTool.remotefiles.remotePathJoin
import com.mingdai.toTool.ui.components.AppDialog
import com.mingdai.toTool.ui.components.HintText
import com.mingdai.toTool.ui.components.MessageCard
import com.mingdai.toTool.ui.components.PrimaryButton
import com.mingdai.toTool.ui.components.SecondaryButton
import com.mingdai.toTool.ui.components.SectionLabel
import com.mingdai.toTool.ui.components.SelectChip
import com.mingdai.toTool.ui.components.ToolBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class RemoteTab(val label: String) {
    HOSTS("主机"),
    FILES("文件"),
    TRANSFERS("传输"),
}

private fun formatRemoteBytes(bytes: Long): String = when {
    bytes < 0 -> "未知"
    bytes < 1024 -> "$bytes B"
    bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
}

private fun remoteTime(epochMs: Long): String =
    if (epochMs <= 0L) "" else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))

@Composable
fun RemoteFilesTool(padding: PaddingValues) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(RemoteTab.HOSTS) }
    var hosts by remember { mutableStateOf(RemoteHostStore.load(context)) }
    var editingHost by remember { mutableStateOf<RemoteHost?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var deleteHost by remember { mutableStateOf<RemoteHost?>(null) }
    var connectedHost by remember { mutableStateOf<RemoteHost?>(null) }
    var client by remember { mutableStateOf<RemoteClient?>(null) }
    var currentPath by remember { mutableStateOf("/") }
    var entries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val transfers by RemoteTransferManager.transfers.collectAsState()

    LaunchedEffect(Unit) { RemoteTransferManager.ensureLoaded(context) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { client?.close() }
            client = null
        }
    }

    fun persist(next: List<RemoteHost>) {
        hosts = next
        runCatching { RemoteHostStore.save(context, next) }
    }

    fun closeConnection() {
        runCatching { client?.close() }
        client = null
        connectedHost = null
        entries = emptyList()
        currentPath = "/"
        error = null
    }

    suspend fun loadDirectory(target: String) {
        val active = client ?: return
        loading = true
        error = null
        val result = withContext(Dispatchers.IO) {
            runCatching { active.list(target) }
        }
        loading = false
        result.onSuccess {
            currentPath = target
            entries = it
        }.onFailure {
            error = friendlyRemoteError(it)
        }
    }

    fun connect(host: RemoteHost) {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { RemoteClients.connect(host) }
            }
            loading = false
            result.onSuccess { newClient ->
                runCatching { client?.close() }
                client = newClient
                connectedHost = host
                currentPath = newClient.initialPath
                tab = RemoteTab.FILES
                loadDirectory(newClient.initialPath)
            }.onFailure {
                error = friendlyRemoteError(it)
            }
        }
    }

    val uploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val host = connectedHost ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val (name, size) = RemoteTransferManager.queryLocalFile(context, uri)
        RemoteTransferManager.startUpload(
            context,
            RemoteUploadRequest(
                host = host,
                remoteDir = currentPath,
                uri = uri,
                name = name,
                size = size,
            ),
        )
        Toast.makeText(context, "已加入上传队列：$name", Toast.LENGTH_SHORT).show()
        tab = RemoteTab.TRANSFERS
    }

    ToolBody(padding) {
        SectionLabel("远程文件管理")
        Text(
            "连接 FTP / SFTP / WebDAV / SMB，浏览远程目录并上传或下载文件。",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RemoteTab.entries.forEach { option ->
                SelectChip(
                    selected = tab == option,
                    onClick = { tab = option },
                    label = option.label,
                )
            }
        }

        when (tab) {
            RemoteTab.HOSTS -> {
                SectionLabel("已保存主机")
                if (hosts.isEmpty()) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("还没有远程主机", style = MiuixTheme.textStyles.body1)
                            Text(
                                "添加 FTP、SFTP、WebDAV 或 SMB 主机后即可浏览远程文件。密码使用系统 Keystore 加密保存。",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                } else {
                    hosts.forEach { host ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { connect(host) },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        host.label,
                                        style = MiuixTheme.textStyles.body1,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${host.protocol.label} · ${host.host}:${host.port}" +
                                            if (host.rootPath.isNotBlank()) " · ${host.rootPath}" else "",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        editingHost = host
                                        showEditor = true
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Edit,
                                        contentDescription = "编辑主机",
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { deleteHost = host },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Delete,
                                        contentDescription = "删除主机",
                                        tint = MiuixTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                PrimaryButton(
                    onClick = {
                        editingHost = null
                        showEditor = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("添加远程主机")
                }
                if (loading) {
                    LinearProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
                }
                error?.let {
                    MessageCard(
                        title = "连接失败",
                        message = it,
                        container = MiuixTheme.colorScheme.errorContainer,
                        content = MiuixTheme.colorScheme.onErrorContainer,
                    )
                }
                HintText("主机信息保存在本机；FTP 使用被动模式，SFTP 首次连接不校验主机指纹，SMB 根路径需填写共享名。")
            }

            RemoteTab.FILES -> {
                val host = connectedHost
                if (host == null) {
                    Text(
                        "请先在「主机」标签页选择或添加一个远程主机。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    SecondaryButton(
                        onClick = { tab = RemoteTab.HOSTS },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("去选择主机") }
                } else {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        host.label,
                                        style = MiuixTheme.textStyles.body1,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        currentPath,
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = { connect(host) },
                                    enabled = !loading,
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Refresh,
                                        contentDescription = "刷新",
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { uploadPicker.launch(arrayOf("*/*")) },
                                    enabled = !loading,
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Upload,
                                        contentDescription = "上传",
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { closeConnection() },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "断开",
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (currentPath != client?.initialPath) {
                                    SecondaryButton(
                                        onClick = {
                                            val parent = remotePathParent(currentPath)
                                            val root = client?.initialPath ?: "/"
                                            if (parent.length >= root.length) {
                                                scope.launch { loadDirectory(parent) }
                                            }
                                        },
                                    ) { Text("上一级") }
                                }
                                SecondaryButton(
                                    onClick = { scope.launch { loadDirectory(currentPath) } },
                                    enabled = !loading,
                                ) { Text("刷新") }
                            }
                        }
                    }
                    if (loading) {
                        LinearProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
                    }
                    error?.let {
                        MessageCard(
                            title = "读取失败",
                            message = it,
                            container = MiuixTheme.colorScheme.errorContainer,
                            content = MiuixTheme.colorScheme.onErrorContainer,
                        )
                    }
                    if (!loading && error == null && entries.isEmpty()) {
                        Text(
                            "这个目录是空的。",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    if (entries.isNotEmpty()) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column {
                                entries.forEachIndexed { index, entry ->
                                    if (index > 0) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(1.dp)
                                                .background(MiuixTheme.colorScheme.secondaryContainer),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                if (entry.isDirectory) {
                                                    scope.launch { loadDirectory(entry.path) }
                                                }
                                            }
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = if (entry.isDirectory) Icons.Filled.FolderOpen
                                            else Icons.AutoMirrored.Filled.InsertDriveFile,
                                            contentDescription = null,
                                            tint = if (entry.isDirectory) MiuixTheme.colorScheme.primary
                                            else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                entry.name,
                                                style = MiuixTheme.textStyles.body2,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                if (entry.isDirectory) {
                                                    "文件夹"
                                                } else {
                                                    "${formatRemoteBytes(entry.size)} · ${remoteTime(entry.modifiedAt)}"
                                                },
                                                style = MiuixTheme.textStyles.footnote2,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            )
                                        }
                                        if (!entry.isDirectory) {
                                            IconButton(
                                                onClick = {
                                                    RemoteTransferManager.startDownload(
                                                        context,
                                                        host,
                                                        entry.path,
                                                        entry.name,
                                                        entry.size,
                                                    )
                                                    Toast.makeText(
                                                        context,
                                                        "已加入下载队列：${entry.name}",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                    tab = RemoteTab.TRANSFERS
                                                },
                                                modifier = Modifier.size(36.dp),
                                            ) {
                                                Icon(
                                                    Icons.Filled.Download,
                                                    contentDescription = "下载",
                                                    tint = MiuixTheme.colorScheme.primary,
                                                    modifier = Modifier.size(19.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    SecondaryButton(
                        onClick = { tab = RemoteTab.TRANSFERS },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("查看传输任务（${transfers.count { it.active }} 个进行中）") }
                }
            }

            RemoteTab.TRANSFERS -> {
                val sorted = transfers.sortedWith(
                    compareByDescending<RemoteTransfer> { it.active }.thenByDescending { it.startedAt },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier.weight(1f)) { SectionLabel("传输任务") }
                    SecondaryButton(
                        onClick = { RemoteTransferManager.clearCompleted(context) },
                        enabled = transfers.any { !it.active },
                    ) { Text("清理已结束") }
                }
                if (sorted.isEmpty()) {
                    Text(
                        "还没有传输记录。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                } else {
                    sorted.forEach { transfer ->
                        TransferCard(
                            transfer = transfer,
                            onCancel = { RemoteTransferManager.cancel(context, transfer.id) },
                        )
                    }
                }
                HintText("上传和下载在后台上传/下载任务存在时会保持前台服务；取消或全部完成后自动停止。")
            }
        }
    }

    if (showEditor) {
        RemoteHostEditorDialog(
            initial = editingHost,
            onDismiss = { showEditor = false },
            onSave = { host ->
                val next = if (editingHost == null) hosts + host
                else hosts.map { if (it.id == host.id) host else it }
                persist(next)
                showEditor = false
            },
        )
    }

    deleteHost?.let { target ->
        AppDialog(
            show = true,
            title = "删除远程主机",
            summary = target.label,
            onDismiss = { deleteHost = null },
            confirmText = "删除",
            onConfirm = {
                deleteHost = null
                persist(hosts.filterNot { it.id == target.id })
                if (connectedHost?.id == target.id) closeConnection()
            },
        )
    }
}

@Composable
private fun TransferCard(
    transfer: RemoteTransfer,
    onCancel: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (transfer.direction == TransferDirection.UPLOAD) Icons.Filled.Upload
                    else Icons.Filled.Download,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "${transfer.direction.label} · ${transfer.localName}",
                    style = MiuixTheme.textStyles.body2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (transfer.active) {
                    SecondaryButton(onClick = onCancel) { Text("取消") }
                } else {
                    Text(
                        transfer.status.label,
                        style = MiuixTheme.textStyles.footnote1,
                        color = when (transfer.status) {
                            TransferStatus.SUCCESS -> colors.primary
                            TransferStatus.FAILED -> colors.error
                            else -> colors.onSurfaceVariantSummary
                        },
                    )
                }
            }
            Text(
                "${transfer.hostLabel} · ${transfer.protocol.label} · ${transfer.remotePath}",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (transfer.active) {
                val progress = if (transfer.bytesTotal > 0) {
                    (transfer.bytesDone.toFloat() / transfer.bytesTotal).coerceIn(0f, 1f)
                } else {
                    null
                }
                LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
                Text(
                    "${formatRemoteBytes(transfer.bytesDone)}" +
                        if (transfer.bytesTotal > 0) " / ${formatRemoteBytes(transfer.bytesTotal)}" else "",
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                )
            } else {
                transfer.localLocation?.let {
                    Text(
                        "本地：$it",
                        style = MiuixTheme.textStyles.footnote2,
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                transfer.error?.let {
                    Text(it, style = MiuixTheme.textStyles.footnote2, color = colors.error)
                }
            }
        }
    }
}

@Composable
private fun RemoteHostEditorDialog(
    initial: RemoteHost?,
    onDismiss: () -> Unit,
    onSave: (RemoteHost) -> Unit,
) {
    var label by remember(initial) { mutableStateOf(initial?.label.orEmpty()) }
    var protocol by remember(initial) { mutableStateOf(initial?.protocol ?: RemoteProtocol.FTP) }
    var host by remember(initial) { mutableStateOf(initial?.host.orEmpty()) }
    var portText by remember(initial) {
        mutableStateOf((initial?.port ?: RemoteProtocol.FTP.defaultPort).toString())
    }
    var username by remember(initial) { mutableStateOf(initial?.username.orEmpty()) }
    var password by remember(initial) { mutableStateOf(initial?.password.orEmpty()) }
    var rootPath by remember(initial) { mutableStateOf(initial?.rootPath ?: "/") }
    var useTls by remember(initial) { mutableStateOf(initial?.useTls ?: false) }
    var domain by remember(initial) { mutableStateOf(initial?.domain.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    val colors = MiuixTheme.colorScheme

    fun applyProtocol(next: RemoteProtocol) {
        val oldDefault = protocol.defaultPort
        protocol = next
        if (portText.toIntOrNull() == oldDefault || portText.isBlank()) {
            portText = next.defaultPort.toString()
        }
        if (rootPath.isBlank() || rootPath == "/") rootPath = RemoteHostStore.defaultRoot(next)
        if (next == RemoteProtocol.WEBDAV && !useTls) useTls = true
    }

    AppDialog(
        show = true,
        title = if (initial == null) "添加远程主机" else "编辑远程主机",
        onDismiss = onDismiss,
        confirmText = "保存",
        onConfirm = {
            val port = portText.toIntOrNull()
            val cleanHost = host.trim().removeSuffix("/")
            when {
                cleanHost.isBlank() -> error = "请输入主机地址"
                port == null || port !in 1..65535 -> error = "端口需要在 1..65535 之间"
                protocol == RemoteProtocol.SMB && rootPath.trim().trim('/').isBlank() ->
                    error = "SMB 根路径至少需要填写共享名"
                else -> onSave(
                    RemoteHost(
                        id = initial?.id ?: UUID.randomUUID().toString(),
                        label = label.trim().ifBlank { cleanHost },
                        protocol = protocol,
                        host = cleanHost,
                        port = port,
                        username = username.trim(),
                        password = password,
                        rootPath = rootPath.trim().ifBlank { RemoteHostStore.defaultRoot(protocol) },
                        useTls = useTls,
                        domain = domain.trim(),
                    ),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextField(
                value = label,
                onValueChange = { label = it },
                label = "名称",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RemoteProtocol.entries.forEach { option ->
                    SelectChip(
                        selected = protocol == option,
                        onClick = { applyProtocol(option) },
                        label = option.label,
                    )
                }
            }
            TextField(
                value = host,
                onValueChange = { host = it },
                label = if (protocol == RemoteProtocol.WEBDAV) "主机 / WebDAV URL" else "主机 / IP",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                    label = "端口",
                    singleLine = true,
                    modifier = Modifier.weight(0.4f),
                )
                TextField(
                    value = username,
                    onValueChange = { username = it },
                    label = "用户名",
                    singleLine = true,
                    modifier = Modifier.weight(0.6f),
                )
            }
            TextField(
                value = password,
                onValueChange = { password = it },
                label = "密码",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            TextField(
                value = rootPath,
                onValueChange = { rootPath = it },
                label = when (protocol) {
                    RemoteProtocol.SMB -> "共享名/子目录，例如 public/docs"
                    RemoteProtocol.WEBDAV -> "起始路径，例如 /dav"
                    else -> "起始目录，例如 /"
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (protocol == RemoteProtocol.SMB) {
                TextField(
                    value = domain,
                    onValueChange = { domain = it },
                    label = "域（可选）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (protocol == RemoteProtocol.WEBDAV) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("SSL / TLS", style = MiuixTheme.textStyles.body2)
                        Text(
                            "https 连接；自签名证书可能校验失败",
                            style = MiuixTheme.textStyles.footnote2,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                    Switch(checked = useTls, onCheckedChange = { useTls = it })
                }
            }
            error?.let {
                Text(it, style = MiuixTheme.textStyles.footnote2, color = colors.error)
            }
            Text(
                "密码使用 Android Keystore 加密后保存；SFTP 首次连接不校验主机指纹，请只在可信网络使用。",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
            )
        }
    }
}
