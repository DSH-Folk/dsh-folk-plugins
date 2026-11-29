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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.bmax.apatch.dsh.ext.DshExtensionHost
import me.bmax.apatch.dsh.ext.ExtensionShellTabs
import me.bmax.apatch.dsh.ext.ShellHost

/**
 * 极简壳自己的管理中心（v2.1：分组精简布局 + 三个自实现管理页）。
 *
 * ## v2.1 改了什么
 *
 * v2.0 的「扩展 / 终端」两个 Tab 只是一句说明 + 一个「打开宿主页」的按钮 —— 那等于承认
 * 壳里没有管理能力。这一版把它们换成**壳内自实现**的列表，数据是真的（见 [MinimalManage]），
 * 只有「改扩展启停」这件事仍指向宿主页面。
 *
 * ## 为什么扩展的「改」不自己做
 *
 * 见 [MinimalManage] 文件头：启停扩展要维护宿主的启动快照与 sessionMutated 标记，而
 * `ExtensionEngine` 在 `:app` 里、扩展编译期看不见。硬写 prefs 会造出一个「永远显示待重启」
 * 的假开关 —— 比没有开关更糟。用户脚本的启停没有那套记账，所以那边给了真开关。
 *
 * ## 分组而不是一长条
 *
 * 每个 Tab 内部再分组（启动行为 / 外观 / 关于…），组间用 12dp 间距 + 组标题分开。一长条
 * 滚动列表在手机上找东西要来回滑；分组先把「我在找哪一类」缩到一屏内。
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
    onOpenHostTab: (String) -> Unit,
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
                ManagerTab.START -> StartTab(host, palette, shellHost, onOpenHostTab)
                ManagerTab.EXT -> ExtTab(host, palette, onOpenHostTab)
                ManagerTab.SCRIPTS -> ScriptsTab(host, palette, onOpenHostTab)
                ManagerTab.PLUGINS -> PluginsTab(host, palette, onOpenHostTab)
                ManagerTab.CONFIG -> ConfigTab(host, palette, shellHost)
            }
        }
    }
}

// ── 启动：服务状态 + 常用操作 ────────────────────────────────────────────

@Composable
private fun StartTab(
    host: DshExtensionHost,
    palette: MinimalPalette,
    shellHost: ShellHost,
    onOpenHostTab: (String) -> Unit,
) {
    val summary = shellHost.runtimeSummary()
    val state = host.seam.runtime.state()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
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

        Group("操作", palette) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

        Group("其它页面", palette) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("终端", palette, primary = false) { onOpenHostTab(ExtensionShellTabs.TERMINAL) }
                PillButton("完整设置", palette, primary = false) { onOpenHostTab(ExtensionShellTabs.SETTINGS) }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

// ── 扩展：自实现列表 + 更新检查 ──────────────────────────────────────────

@Composable
private fun ExtTab(
    host: DshExtensionHost,
    palette: MinimalPalette,
    onOpenHostTab: (String) -> Unit,
) {
    var items by remember { mutableStateOf<List<MinimalManage.ExtItem>>(emptyList()) }
    var updates by remember { mutableStateOf<List<MinimalManage.ExtUpdate>>(emptyList()) }
    var checking by remember { mutableStateOf(false) }
    var checkMsg by remember { mutableStateOf("") }
    // rememberCoroutineScope：跟着这个 composable 的生命周期取消。
    // 不能每次点击都 MainScope() —— 那是一个永不取消的独立作用域，页面销毁后还在写 state。
    val scope = rememberCoroutineScope()

    // 每次进 Tab 重扫磁盘：用户可能刚从宿主扩展页装/卸了一个。
    LaunchedEffect(Unit) {
        items = withContext(Dispatchers.IO) {
            runCatching { MinimalManage.extensions(host) }.getOrDefault(emptyList())
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Group("扩展管理", palette) {
                Text(
                    "共 " + items.size + " 个，启用 " + items.count { it.enabled } + " 个。",
                    color = palette.body,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(if (checking) "检查中…" else "检查更新", palette, primary = false) {
                        if (checking) return@PillButton
                        checking = true
                        checkMsg = ""
                        scope.launch {
                            // 网络 + 读盘：必须切 IO，主线程上会 ANR。
                            val r = withContext(Dispatchers.IO) {
                                MinimalManage.checkExtensionUpdates(host)
                            }
                            checking = false
                            r.onSuccess { list ->
                                updates = list
                                checkMsg = if (list.isEmpty()) "全部已是最新" else "有 " + list.size + " 个可更新"
                            }.onFailure {
                                // 失败**不能**说成「已是最新」—— 那是谎报（见 checkExtensionUpdates）
                                updates = emptyList()
                                checkMsg = "检查失败：" + (it.message ?: it.javaClass.simpleName)
                            }
                        }
                    }
                    PillButton("宿主扩展页", palette, primary = false) {
                        onOpenHostTab(ExtensionShellTabs.PLUGINS)
                    }
                }
                if (checkMsg.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(checkMsg, color = palette.secondary, fontSize = 11.sp)
                }
                for (u in updates) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "· " + u.name + "  " + u.installed + " → " + u.remote,
                        color = palette.logContent,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (items.isEmpty()) {
            item {
                Group("还没有扩展", palette) {
                    Text("去宿主扩展页装一个。", color = palette.secondary, fontSize = 12.sp)
                }
            }
        }

        items(items, key = { it.id }) { e ->
            Group(e.name, palette) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "v" + e.version,
                        color = palette.secondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.width(8.dp))
                    Tag(if (e.enabled) "已启用" else "已停用", palette, accent = e.enabled)
                    // 「待重启」壳里**不判**：判据要读宿主的进程级启动快照（ExtensionEngine），
                    // 扩展够不着。壳不猜 —— 猜错会让用户为一个没生效的改动白重启一次。
                    if (e.ownsShell) {
                        Spacer(Modifier.width(6.dp))
                        Tag("接管外壳", palette, accent = true)
                    }
                    if (e.ownsScreen) {
                        Spacer(Modifier.width(6.dp))
                        Tag("接管整屏", palette, accent = true)
                    }
                }
                if (e.description.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        e.description,
                        color = palette.body,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (e.caps.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        e.caps.joinToString(" · "),
                        color = palette.secondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        item {
            Spacer(Modifier.height(8.dp))
            Text(
                "启停请到宿主扩展页：那里的判据要读进程级启动快照，壳里另做一套会与它打架。",
                color = palette.secondary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ── 脚本：自实现列表 + 开关（唯一可写的一项） ─────────────────────────────

@Composable
private fun ScriptsTab(
    host: DshExtensionHost,
    palette: MinimalPalette,
    onOpenHostTab: (String) -> Unit,
) {
    var items by remember { mutableStateOf<List<MinimalManage.ScriptItem>>(emptyList()) }
    // reload 只用来触发重扫：开关写盘之后必须读回真值，而不是乐观地改本地副本。
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        items = withContext(Dispatchers.IO) {
            runCatching { MinimalManage.scripts(host) }.getOrDefault(emptyList())
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "用户脚本 · " + items.count { it.enabled } + "/" + items.size + " 启用",
                color = palette.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            PillButton("宿主页", palette, primary = false) { onOpenHostTab(ExtensionShellTabs.PLUGINS) }
        }
        Spacer(Modifier.height(10.dp))

        if (items.isEmpty()) {
            Text("还没有安装用户脚本。", color = palette.secondary, fontSize = 12.sp)
            Spacer(Modifier.height(24.dp))
            return@Column
        }

        LazyColumn(Modifier.fillMaxSize()) {
            items(items, key = { it.id }) { s ->
                Group(s.title, palette) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (s.version.isNotBlank()) {
                            Text(
                                "v" + s.version,
                                color = palette.secondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            sizeText(s.bytes),
                            color = palette.secondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        Spacer(Modifier.weight(1f))
                        // 开关写的是与宿主**同一个键**，语义完全等价（见 MinimalManage.setScriptEnabled）
                        Switch(
                            checked = s.enabled,
                            onCheckedChange = { on ->
                                MinimalManage.setScriptEnabled(host, s.id, on)
                                reload++
                            },
                        )
                    }
                    if (s.matches.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            s.matches.take(3).joinToString("\n"),
                            color = palette.secondary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

private fun sizeText(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> (bytes / (1024L * 1024L)).toString() + " MB"
    bytes >= 1024L -> (bytes / 1024L).toString() + " KB"
    else -> bytes.toString() + " B"
}

// ── 插件：容器内 DSH 插件（只读） ────────────────────────────────────────

@Composable
private fun PluginsTab(
    host: DshExtensionHost,
    palette: MinimalPalette,
    onOpenHostTab: (String) -> Unit,
) {
    var items by remember { mutableStateOf<List<MinimalManage.PluginItem>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        items = withContext(Dispatchers.IO) {
            runCatching { MinimalManage.plugins(host) }.getOrDefault(emptyList())
        }
        loaded = true
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "DSH 插件 · " + items.count { it.isBundle } + " 生效",
                color = palette.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            PillButton("宿主页", palette, primary = false) { onOpenHostTab(ExtensionShellTabs.PLUGINS) }
        }
        Spacer(Modifier.height(10.dp))

        when {
            !loaded -> Text("读取中…", color = palette.secondary, fontSize = 12.sp)
            items.isEmpty() -> Text(
                "读不到插件清单。运行时没装、或容器里还没建 profile 时就是这样。",
                color = palette.secondary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(items, key = { it.name }) { p ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                p.name,
                                color = palette.title,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (p.version.isNotBlank()) {
                                Text(p.version, color = palette.secondary, fontSize = 10.sp)
                            }
                        }
                        // 装了 ≠ 生效：只有进了 dsh.profile.bundles 的才会被 dsh 加载。
                        // 这个区分必须显示，否则用户会以为「列表里有 = 正在用」。
                        Tag(if (p.isBundle) "生效" else "未声明", palette, accent = p.isBundle)
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

// ── 设置：分组精简配置页 ──────────────────────────────────────────────────

@Composable
private fun ConfigTab(
    host: DshExtensionHost,
    palette: MinimalPalette,
    shellHost: ShellHost,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        MinimalConfigContent(palette)
        Group("关于", palette) {
            InfoRow("扩展版本", MinimalShellExtension.VERSION, palette)
            InfoRow(
                "运行时",
                runCatching { host.seam.runtime.state() }.getOrNull()
                    ?.let { if (it.installed) "已安装" else "未安装" } ?: "—",
                palette,
            )
            Spacer(Modifier.height(10.dp))
            PillButton("切回宿主默认界面", palette, primary = false) {
                runCatching { shellHost.resetToDefaultShell() }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * 配置内容本体（**不**含滚动与顶栏），供两处复用：
 *  1. 壳内「设置」Tab；
 *  2. 宿主扩展卡片上「配置」打开的整页（见 MinimalShellExtension 的 registerConfigPage）。
 *
 * 复用的是**同一个 composable**，所以两边永远长得一样、读的是同一份
 * [MinimalConfigHolder] —— 这正是 registerConfigPage 的 KDoc 强调的那点：不能出现
 * 「从卡片进来和从扩展自己进来是两个东西」。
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
        ToggleRow("就绪后自动进入对话", "服务起来后自动打开网页。从网页返回不会再次弹出。", config.autoOpenWebUi, palette) {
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
    }
}

/**
 * 宿主「配置」入口打开的整页内容（见 MinimalShellExtension.registerConfigPage）。
 *
 * 自己套一层 verticalScroll 是**必须**的：整页容器（宿主 ExtensionPageScreen）是一个
 * 裸 Box，不给滚动；而 registerConfigPanel 那条弹层路径**不能**自带滚动（会与宿主外框
 * 嵌套同向滚动直接抛异常）。所以滚动放在这个"整页专用"的包装里，而不是放进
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
        Spacer(Modifier.height(24.dp))
    }
}

// ── 小组件 ──

/** 一组卡片：标题 + 内容。组间间距由调用方给。 */
@Composable
private fun Group(title: String, palette: MinimalPalette, content: @Composable () -> Unit) {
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
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun Label(text: String, palette: MinimalPalette) {
    Text(
        text,
        color = palette.body,
        fontSize = 12.sp,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

/** 小标签：启用/停用、接管外壳、生效/未声明。 */
@Composable
private fun Tag(text: String, palette: MinimalPalette, accent: Boolean) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (accent) palette.logSurface else palette.background)
            .border(1.dp, palette.buttonStroke, RoundedCornerShape(8.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            text,
            color = if (accent) palette.logContent else palette.secondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    detail: String,
    checked: Boolean,
    palette: MinimalPalette,
    onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = palette.title, fontSize = 13.sp)
            Text(detail, color = palette.secondary, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, palette: MinimalPalette, onClick: () -> Unit) {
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
private fun InfoRow(label: String, value: String, palette: MinimalPalette) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, color = palette.secondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(value, color = palette.title, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
    }
}
