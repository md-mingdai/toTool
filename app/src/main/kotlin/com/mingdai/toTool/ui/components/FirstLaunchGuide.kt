package com.mingdai.toTool.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.mingdai.toTool.R
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class GuideStep(
    val title: String,
    val body: String,
)

private val GuideSteps = listOf(
    GuideStep(
        title = "欢迎使用 toTool",
        body = "82 个本地工具，覆盖日常、文本、计算、设备、图片、媒体与高级功能。所有处理都在本机完成，不收集数据，也不需要账号。",
    ),
    GuideStep(
        title = "快速找到工具",
        body = "首页按分类浏览，顶部可以直接搜索；点星标收藏常用工具。长按工具卡片还能收藏，或把工具添加到桌面。",
    ),
    GuideStep(
        title = "更多能力",
        body = "格式转换、Markdown 渲染、提词器、远程文件管理和浏览器投屏等工具都在这里。部分任务支持后台运行，可从通知栏或任务抽屉停止。",
    ),
    GuideStep(
        title = "关于高级权限",
        body = "Shizuku / Root 只用于需要系统权限的工具；不配置也能使用大部分功能。可在「设置 → 高级权限」中选择权限来源。",
    ),
)

/** 首次启动时显示一次的全屏引导；完成后由调用方写入 Prefs。 */
@Composable
fun FirstLaunchGuide(onFinish: () -> Unit) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    val step = GuideSteps[index]
    BackHandler(onBack = onFinish)
    // 桌面图标是自适应图标（XML），painterResource 只认 VectorDrawable 和位图，先栅格化再显示。
    val context = LocalContext.current
    val appIcon = remember(context) {
        runCatching {
            ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
                ?.toBitmap(192, 192)
                ?.asImageBitmap()
        }.getOrNull()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.58f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { },
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (appIcon != null) {
                        Image(
                            bitmap = appIcon,
                            contentDescription = null,
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(16.dp)),
                        )
                        Spacer(Modifier.size(12.dp))
                    }
                    Text(
                        "使用引导",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "${index + 1} / ${GuideSteps.size}",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.primary,
                    )
                }
                Text(step.title, style = MiuixTheme.textStyles.title2)
                Text(
                    step.body,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    repeat(GuideSteps.size) { dot ->
                        Box(
                            modifier = Modifier
                                .size(if (dot == index) 18.dp else 6.dp, 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (dot == index) MiuixTheme.colorScheme.primary
                                    else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.25f),
                                ),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (index > 0) {
                        SecondaryButton(
                            onClick = { index-- },
                            modifier = Modifier.weight(1f),
                        ) { Text("上一步") }
                    } else {
                        SecondaryButton(
                            onClick = onFinish,
                            modifier = Modifier.weight(1f),
                        ) { Text("跳过") }
                    }
                    PrimaryButton(
                        onClick = {
                            if (index == GuideSteps.lastIndex) onFinish() else index++
                        },
                        modifier = Modifier.weight(1.4f),
                    ) {
                        Text(if (index == GuideSteps.lastIndex) "开始使用" else "下一步")
                    }
                }
            }
        }
    }
}
