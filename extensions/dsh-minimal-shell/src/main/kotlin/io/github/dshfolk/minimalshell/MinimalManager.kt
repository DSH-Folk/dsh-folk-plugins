package io.github.dshfolk.minimalshell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.bmax.apatch.dsh.ext.DshExtensionHost
import me.bmax.apatch.dsh.ext.ShellHost

/**
 * 极简壳自己的管理中心（v2.2：四个管理页全部自实现，#7）。
 *
 * ## v2.2 删掉了什么
 *
 * 3.4.0 里这个文件有四个「跳宿主页」的出口：
 *
 * | 位置 | 3.4.0 | 2.2 |
 * |---|---|---|
 * | 启动 Tab「其它页面」 | 两颗按钮「终端」「完整设置」→ `shellHost.navigate` | 删除 |
 * | 扩展 Tab | 「宿主扩展页」按钮 | 删除，改壳内启停/更新/卸载 |
 * | 脚本 Tab | 「宿主页」按钮 | 删除，改壳内启停/更新/卸载 |
 * | 插件 Tab | 「宿主页」按钮 | 删除，改壳内更新/卸载 |
 *
 * 四个出口的共同问题是它们把「管理」这件事推回给了宿主 —— 而壳的定位是**替代**宿主 UI。
 * 3.4.0 当时的理由（`ExtensionEngine` 在 :app 里，扩展编译期看不见）是真的，
 * 但结论（只能跳转）在 3.5.0 不成立了：宿主提供了 [AdminSeam]。
 *
 * ## 为什么仍然保留 `onOpenTab`
 *
 * 那是**壳内**的页签切换（启动 / 扩展 / 脚本 / 插件 / 设置），不是跳宿主页面。
 * 名字故意与旧的 `onOpenHostTab` 区分开 —— 旧的参数在 v2.2 已不存在，
 * 想加回来的人会先撞上「参数名对不上」，然后读到这段注释。
 *
 * ## 分组而不是一长条
 *
 * 每个 Tab 内部再分组（运行时 / 操作 / 关于…），组间用 12dp 间距 + 组标题分开。
 * 一长条滚动列表在手机上找东西要来回滑；分组先把「我在找哪一类」缩到一屏内。
 */
private enum class ManagerTab(val label: String) {
    START("启动"),
    EXT("扩展"),
    SCRIPTS("脚本"),
    PLUGINS("插件"),
    CONFIG("设置"),
}

@Composable
fun MinimalManager(
    shellHost: ShellHost,
    host: DshExtensionHost,
    palette: MinimalPalette,
    onBack: () -> Unit,
) {
    var tab by remember { mutableStateOf(ManagerTab.START) }

    Column(
        Modifier
            .fillMaxSize()
            .background(palette.background)
            .windowInsetsPadding(WindowInsets.systemBars),
    ) {
        // 顶栏：返回 + 标题
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text("←", color = palette.body, fontSize = 16.sp)
            }
            Spacer(Modifier.width(4.dp))
            Text("管理", color = palette.title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }

        // Tab 条：五格等分。等宽字体标签，与启动屏的极客调性一致。
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            for (t in ManagerTab.entries) {
                val selected = tab == t
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) palette.buttonBackground else palette.background)
                        .border(
                            1.dp,
                            if (selected) palette.panelStroke else palette.buttonStroke,
                            RoundedCornerShape(12.dp),
                        )
                        .clickable { tab = t }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = t.label,
                        color = if (selected) palette.title else palette.secondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Box(Modifier.fillMaxSize()) {
            when (tab) {
                ManagerTab.START -> StartTab(host, palette, shellHost)
                ManagerTab.EXT -> ExtensionsPage(palette)
                ManagerTab.SCRIPTS -> ScriptsPage(palette)
                ManagerTab.PLUGINS -> PluginsPage(palette)
                ManagerTab.CONFIG -> SettingsPage(palette, shellHost)
            }
        }
    }
}

// ── 启动：服务状态 + 常用操作 ────────────────────────────────────────────

/**
 * 启动页。
 *
 * v2.1 这里有一组「其它页面」按钮（终端 / 完整设置），点下去是 `shellHost.navigate(...)` ——
 * 那是**跳宿主页面**。v2.2 删掉了：完整设置已经在壳内的「设置」Tab 里自实现，
 * 终端则不该由管理中心代劳（壳首页/悬浮按钮已经能回宿主页，而这里多一个入口
 * 只会让「壳到底替代了宿主什么」变模糊）。
 */
@Composable
private fun StartTab(
    host: DshExtensionHost,
    palette: MinimalPalette,
    shellHost: ShellHost,
) {
    val summary = shellHost.runtimeSummary()
    val state = host.seam.runtime.state()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
    ) {
        Group("运行时", palette) {
            InfoRow("版本", summary.version.ifBlank { "—" }, palette)
            InfoRow("端口", if (summary.port > 0) summary.port.toString() else "—", palette)
            InfoRow(
                "状态",
                when {
                    state.running -> "运行中"
                    state.installing -> "安装中"
                    state.installed -> "已安装 · 未运行"
                    else -> "未安装"
                },
                palette,
            )
        }

        Spacer(Modifier.height(12.dp))

        Group("操作", palette) {
            ActionRow {
                PillButton("启动", palette, primary = true) {
                    runCatching { host.seam.runtime.start(host.appContext) }
                }
                PillButton("重启", palette, primary = false) {
                    runCatching { host.seam.runtime.hold(host.appContext) }
                    runCatching { host.seam.runtime.start(host.appContext) }
                }
                PillButton("进入对话", palette, primary = false) {
                    runCatching { shellHost.openWebUi() }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}
