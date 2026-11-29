package io.github.dshfolk.minimalshell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 管理中心的共用小组件（v2.2 从 MinimalManager.kt 抽出来）。
 *
 * ## 为什么要单独一个文件
 *
 * 四个管理页拆到了 MinimalAdminPages.kt，而它们要用同一套 Group / Tag / Chip。
 * 留在 MinimalManager.kt 里就得把这些函数从 private 改成 internal —— 那等于
 * 「同一个文件里的私有实现」变成了跨文件的半公开 API，还不如显式放在一个 UI kit 里，
 * 至少读代码的人一眼能看出哪些是共享件。
 *
 * ## 为什么这些组件不跟随宿主的 MaterialTheme
 *
 * 极简壳的整个意义是「跟宿主长得不一样」（见 MinimalTheme.kt 的 KDoc）。
 * 用 MaterialTheme 的默认组件会让壳在用户换主题时跟着变，定位就没了。
 * 所以颜色一律走 [MinimalPalette]，只有开关（Switch）用系统的 —— 那个的交互
 * 语义（点击热区、无障碍标签）不该由我们重造。
 */

/** 一组卡片：标题 + 内容。组间间距由调用方给。 */
@Composable
internal fun Group(
    title: String,
    palette: MinimalPalette,
    subtitle: String = "",
    content: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.buttonBackground)
            .border(1.dp, palette.buttonStroke, RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Text(
            title,
            color = palette.title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                color = palette.secondary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
internal fun Label(text: String, palette: MinimalPalette) {
    Text(
        text,
        color = palette.body,
        fontSize = 12.sp,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

/** 小标签：启用/停用、待重启、生效/未声明。 */
@Composable
internal fun Tag(text: String, palette: MinimalPalette, accent: Boolean, warn: Boolean = false) {
    val bg = when {
        warn -> palette.panelSurface
        accent -> palette.logSurface
        else -> palette.background
    }
    val fg = when {
        warn -> palette.title
        accent -> palette.logContent
        else -> palette.secondary
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, palette.buttonStroke, RoundedCornerShape(8.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(text, color = fg, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
internal fun ToggleRow(
    title: String,
    detail: String,
    checked: Boolean,
    palette: MinimalPalette,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) palette.title else palette.secondary, fontSize = 13.sp)
            if (detail.isNotBlank()) {
                Text(detail, color = palette.secondary, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
internal fun Chip(
    label: String,
    selected: Boolean,
    palette: MinimalPalette,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) palette.logSurface else palette.background)
            .border(
                1.dp,
                if (selected) palette.panelStroke else palette.buttonStroke,
                RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(label, color = if (selected) palette.title else palette.body, fontSize = 12.sp)
    }
}

@Composable
internal fun InfoRow(label: String, value: String, palette: MinimalPalette) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, color = palette.secondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(
            value,
            color = palette.title,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 一条操作结果提示。
 *
 * 空文本时**不占位**（返回 Unit 前先 return）：画一条空行会让每张卡片底下多出一段
 * 莫名其妙的白，而用户看不出那里本来会有东西。
 */
@Composable
internal fun NoticeLine(notice: AdminNotice, palette: MinimalPalette) {
    if (notice.text.isBlank()) return
    Spacer(Modifier.height(8.dp))
    Text(
        notice.text,
        color = if (notice.error) palette.title else palette.logContent,
        fontSize = 11.sp,
        lineHeight = 15.sp,
    )
}

/** 一行横向排开的小按钮区。放不下就换行（FlowRow 不可用：依赖没声明）。 */
@Composable
internal fun ActionRow(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/** 列表为空时的说明。**不要说「暂无数据」** —— 那句话不解释为什么。 */
@Composable
internal fun EmptyHint(text: String, palette: MinimalPalette) {
    Text(text, color = palette.secondary, fontSize = 12.sp, lineHeight = 16.sp)
}
