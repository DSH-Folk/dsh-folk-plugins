package io.github.dshfolk.minimalshell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 壳自己的显示偏好（v2.2 从 MinimalManager.kt 移出来）。
 *
 * ## 为什么单独一个文件
 *
 * 这两块（[MinimalConfigContent] 与 [MinimalConfigPage]）有**两个**使用方：
 *  1. 壳内「设置」Tab（MinimalAdminPages.SettingsPage 末尾）；
 *  2. 宿主扩展卡片上「配置」打开的整页（MinimalShellExtension.registerConfigPage）。
 *
 * 3.4.0 时它们住在 MinimalManager.kt 里 —— 那时管理中心是这个文件唯一的读者。
 * v2.2 设置页也读它，于是 MinimalManager 与 MinimalAdminPages 之间产生了
 * 「一个文件的公开函数被另一个文件用」的隐含耦合。搬到独立文件后依赖方向变成
 * 「两个页面 → 一个配置件」，不再有页面之间互相引用。
 *
 * ## 与宿主设置的分界
 *
 * 这里全部是**壳自己的**显示偏好（自动启动、自动进对话、日志字号、强调色），
 * 存 [MinimalConfigHolder]，与宿主无关；宿主那 8 项设置走 `AdminSeam.settings`，
 * 在 SettingsPage 里。两者**绝不**互相写 —— 一份值只有一个写者。
 */
@Composable
fun MinimalConfigContent(palette: MinimalPalette) {
    var config by remember { mutableStateOf(MinimalConfigHolder.read()) }

    fun persist(next: MinimalConfig) {
        config = next
        MinimalConfigHolder.write(next)
    }

    Group("启动行为", palette) {
        ToggleRow("点开自动启动容器", "进启动屏时，已装且未运行就自动拉起。", config.autoStart, palette) {
            persist(config.copy(autoStart = it))
        }
        ToggleRow(
            "就绪后自动进入对话",
            "服务起来后自动打开网页。从网页返回不会再次弹出。",
            config.autoOpenWebUi,
            palette,
        ) {
            persist(config.copy(autoOpenWebUi = it))
        }
        ToggleRow("显示实时日志", "启动屏中央滚动显示容器输出。", config.showLogs, palette) {
            persist(config.copy(showLogs = it))
        }
    }

    Spacer(Modifier.height(12.dp))

    Group("外观", palette) {
        Label("日志强调色", palette)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentChoice.entries.forEach { c ->
                Chip(
                    label = when (c) {
                        AccentChoice.GREEN -> "终端绿"
                        AccentChoice.AMBER -> "琥珀"
                        AccentChoice.NEUTRAL -> "冷灰白"
                    },
                    selected = config.accent == c,
                    palette = palette,
                ) { persist(config.copy(accent = c)) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Label("日志字号", palette)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("小", "中", "大").forEachIndexed { i, label ->
                Chip(label, config.logTextSize == i, palette) {
                    persist(config.copy(logTextSize = i))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Label("悬浮按钮", palette)
        ToggleRow(
            "显示侧边悬浮返回/管理按钮",
            "挂在宿主界面的最上层，进了网页也能一键回来。可拖动，松手自动贴边。",
            config.showFloatingNav,
            palette,
        ) {
            persist(config.copy(showFloatingNav = it))
        }
    }
}

/**
 * 宿主「配置」入口打开的整页内容（见 MinimalShellExtension.registerConfigPage）。
 *
 * 自己套一层 verticalScroll 是**必须**的：整页容器（宿主 ExtensionPageScreen）是一个
 * 裸 Box，不给滚动；而 registerConfigPanel 那条弹层路径**不能**自带滚动（会与宿主外框
 * 嵌套同向滚动直接抛异常）。所以滚动放在这个「整页专用」的包装里，而不是放进
 * [MinimalConfigContent] 本体 —— 后者要被两处共用。
 */
@Composable
fun MinimalConfigPage(palette: MinimalPalette) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        MinimalConfigContent(palette)
        Spacer(Modifier.height(12.dp))
        Text(
            text = "完整的宿主设置（端口 / 运行时 / 下载源 / 浏览器 / 备份 / 主题）在极简壳 → 管理 → 设置里。",
            color = palette.secondary,
            fontSize = 10.sp,
            lineHeight = 14.sp,
        )
        Spacer(Modifier.height(24.dp))
    }
}
