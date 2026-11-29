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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import me.bmax.apatch.dsh.ext.DshExtensionHost
import me.bmax.apatch.dsh.ext.ShellHost
import me.bmax.apatch.dsh.ext.seam.RuntimeState

/**
 * 极简启动屏（对齐 SillyDroid bootstrapOverlay）。
 *
 * ## 三种状态，三块完全不同的界面
 *
 * 这是 v2.1 最重要的改动。原来只有一块「启动中」的界面，另外两种情况都很差：
 *
 * | 状态 | v2.0 | v2.1 |
 * |---|---|---|
 * | 未安装 | 一行灰字「请先在设置里安装运行时」 | **安装引导**：说清要下什么、多大、点一下就开始 |
 * | 已安装未运行 | 启动屏 + 进度条 + 秒表 | 同左（这块本来就是对的） |
 * | 已就绪 | 仍是启动屏（进度条 + 秒表 + 日志） | **就绪面板**：端口 + 进入对话，没有进度条 |
 *
 * 第三行是体验上最刺眼的一条：启动完之后界面**看起来还是启动屏**，用户从对话页按返回
 * 又看到它，像卡住了。现在就绪后换的是另一块界面 —— 按返回落在这里，不会落回启动屏。
 *
 * ## 自动启动与自动进 WebUI
 *
 * 两个"自动"都必须防重复：
 * - **自动启动**只在「已安装、未运行、这次还没试过」时调一次。不加判断的话，每次重组
 *   （日志来一行就触发）都会再调 start()，去抢启动锁。
 * - **自动进 WebUI** 用 autoOpened 标记。用户从 WebUI 按返回键回来时服务仍 running，
 *   不记标记会立刻又把他弹回去，形成死循环。
 *
 * 注意自动启动**不负责安装**：未安装时绝不自动开下载（那是 100MB+ 的流量与磁盘），
 * 必须由用户点一下「安装 DSH」。这也是 #11 要给一块明确 CTA 的原因。
 */
@Composable
fun MinimalHome(
    shellHost: ShellHost,
    host: DshExtensionHost,
    config: MinimalConfig,
    palette: MinimalPalette,
    onOpenManager: () -> Unit,
) {
    val runtime = host.seam.runtime
    var state by remember { mutableStateOf(runtime.state()) }
    var elapsed by remember { mutableIntStateOf(0) }
    var logOpen by remember { mutableStateOf(false) }

    val lines = remember { mutableStateListOf<String>() }
    val clipboard = LocalClipboardManager.current

    // 接管外壳后宿主首页没机会执行 —— attach 原本在那里调。
    // 不 attach 的话 state 读到的是一份未绑定快照：installed 恒 false。
    LaunchedEffect(Unit) {
        runCatching { runtime.attach(host.appContext) }
        state = runtime.state()
    }

    DisposableEffect(Unit) {
        val unsubscribe = runtime.observe { s -> state = s }
        onDispose { unsubscribe() }
    }

    // 日志：先铺底再订阅（中途切回来不会从半截开始）。
    DisposableEffect(Unit) {
        lines.clear()
        runCatching { lines.addAll(runtime.recentLogs(120)) }
        val unsubscribe = runtime.observeLogs { line ->
            if (lines.size > 400) lines.removeRange(0, lines.size - 400)
            lines.add(line)
        }
        onDispose { unsubscribe() }
    }

    // 秒表：只在「已安装但没就绪」时走。未安装时不动 —— 否则显示「未安装 · 14s」，
    // 像在等一个永远不会来的东西。
    LaunchedEffect(state.installed, state.running) {
        elapsed = 0
        if (!state.installed || state.running) return@LaunchedEffect
        while (!state.running && elapsed < 600) {
            delay(1000)
            elapsed++
        }
    }

    var autoStartTried by remember { mutableStateOf(false) }
    LaunchedEffect(state.installed, state.running, config.autoStart) {
        if (!config.autoStart || autoStartTried) return@LaunchedEffect
        if (!state.installed || state.running || state.installing) return@LaunchedEffect
        autoStartTried = true
        runCatching { runtime.start(host.appContext) }
            .onFailure { host.log("自动启动失败：" + (it.message ?: it.javaClass.simpleName)) }
    }

    var autoOpened by remember { mutableStateOf(false) }
    LaunchedEffect(state.running, config.autoOpenWebUi) {
        if (!config.autoOpenWebUi) return@LaunchedEffect
        if (!state.running) {
            autoOpened = false
            return@LaunchedEffect
        }
        if (autoOpened) return@LaunchedEffect
        autoOpened = true
        runCatching { shellHost.openWebUi() }
    }

    val accent = config.accent.color(androidx.compose.foundation.isSystemInDarkTheme())

    Box(Modifier.fillMaxSize().background(palette.background)) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(horizontal = 20.dp),
        ) {
            SillyTopBar(palette = palette, onSettings = onOpenManager)

            Column(
                Modifier.weight(1f).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                when {
                    // ① 就绪：换一整块界面，**不再**是启动屏（#3）
                    state.running -> ReadyHero(
                        state = state,
                        palette = palette,
                        accent = accent,
                        onEnter = { runCatching { shellHost.openWebUi() } },
                        onRestart = {
                            runCatching { runtime.hold(host.appContext) }
                            runCatching { runtime.start(host.appContext) }
                        },
                    )

                    // ② 未安装：明确的安装引导（#11）
                    !state.installed -> InstallHero(
                        state = state,
                        palette = palette,
                        accent = accent,
                        onInstall = {
                            // start() 会经 HarnessService → DshRuntime.bootstrap()，
                            // 而未安装时 bootstrap 的第一件事就是下载安装 —— 所以这一个
                            // 入口同时覆盖「装」与「装完启动」，用户不用分两步点。
                            runCatching { runtime.start(host.appContext) }
                                .onFailure { host.log("安装启动失败：" + (it.message ?: it.javaClass.simpleName)) }
                        },
                        onOpenManager = onOpenManager,
                    )

                    // ③ 已安装、启动中：原来的启动屏（这块本来就是对的）
                    else -> SillyStatusCore(
                        state = state,
                        elapsed = elapsed,
                        palette = palette,
                        accent = accent,
                    )
                }

                // 日志窗：启动中与安装中才显示。
                // 就绪后不显示 —— 那时它只是噪音，用户要的是「进去」。
                if (config.showLogs && (state.installing || (!state.running && state.installed))) {
                    Spacer(Modifier.height(20.dp))
                    SillyLogWindow(
                        lines = lines,
                        palette = palette,
                        accent = accent,
                        fontSize = config.logTextSize,
                    )
                }

                // 底部操作区**只在非就绪态**出现。
                //
                // 就绪时 ReadyHero 已经给了「进入对话」（主）与「重启服务」（次），
                // 这里再画一遍就会同屏出现两颗一模一样的「重启服务」—— 用户会以为
                // 一个是重启、另一个是别的什么。
                if (!state.running) {
                    Spacer(Modifier.height(16.dp))
                    HomeActions(
                        state = state,
                        palette = palette,
                        onInstall = {
                            runCatching { runtime.start(host.appContext) }
                                .onFailure { host.log("安装失败：" + (it.message ?: it.javaClass.simpleName)) }
                        },
                        onStart = { runCatching { runtime.start(host.appContext) } },
                    )
                }
            }
        }

        // 悬浮日志气泡（右下角）。只在日志面板关闭时显示。
        if (!logOpen) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.systemBars)
                    .padding(end = 18.dp, bottom = 18.dp)
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(palette.panelBackground)
                    .border(1.dp, palette.panelStroke, CircleShape)
                    .clickable { logOpen = true },
                contentAlignment = Alignment.Center,
            ) {
                Text("≡", color = palette.logContent, fontSize = 20.sp)
            }
        }

        if (logOpen) {
            SillyLogPanel(
                lines = lines,
                palette = palette,
                accent = accent,
                onClose = { logOpen = false },
                onCopy = {
                    clipboard.setText(AnnotatedString(lines.joinToString("\n")))
                },
                onScrollToBottom = { },
            )
        }
    }
}

/**
 * 未安装时的引导（#11）。
 *
 * ## 为什么必须把它做成一整块，而不是底部一行小字
 *
 * v2.0 在这里只写「请先在设置里安装运行时」—— 那是一句**指路**，而用户要的是**动作**：
 * 设置在哪？装什么？多大？点哪个？三问都答不上，界面上又没有可点的东西，结果就是
 * 打开应用、看一眼、退出去。
 *
 * 所以这里把三件事一起给出来：**要发生什么**（下载运行时并启动）、**多大**（约 100MB+）、
 * **点哪个**（那颗主按钮）。主按钮只在没在装的时候出现，装的过程中换成进度。
 */
@Composable
private fun InstallHero(
    state: RuntimeState,
    palette: MinimalPalette,
    accent: Color,
    onInstall: () -> Unit,
    onOpenManager: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        // 安装中：给确定进度（有 progress 时）+ 当前阶段文案
        if (state.installing) {
            if (state.progress > 0f) {
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth(0.62f).height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = accent,
                    trackColor = palette.buttonStroke,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = (state.progress * 100).toInt().toString() + "%",
                    color = palette.secondary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(0.62f).height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = accent,
                    trackColor = palette.buttonStroke,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "准备中…",
                    color = palette.secondary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        } else {
            // 未安装、也没在装：一句话说清「为什么要点它」
            Text(
                text = "还没有安装 DSH 运行时",
                color = palette.secondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "DSH-Folk",
            color = palette.title,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (state.installing) {
                state.message.ifBlank { "正在下载并解压运行时，请保持应用在前台…" }
            } else {
                "首次使用需要下载运行时（约 100 MB 以上），装好后自动启动。"
            },
            color = palette.body,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(0.86f),
        )

        if (!state.installing) {
            Spacer(Modifier.height(18.dp))
            PillButton("安装 DSH", palette, primary = true, onClick = onInstall)
            Spacer(Modifier.height(10.dp))
            // 少数人需要先改下载源/通道，给一条小出口但不抢主按钮的注意力。
            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenManager)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text("下载源与其它选项", color = palette.secondary, fontSize = 11.sp)
            }
        }
    }
}

/**
 * 就绪后的面板（#3）。
 *
 * ## 为什么不能继续显示启动屏
 *
 * 启动屏的语义是「正在发生一件事，请等」。服务已经起来之后还挂着进度条与秒表，
 * 用户读到的信号是「还没好」。更糟的是从对话页按返回会落回它 —— 那个瞬间
 * 看起来就是「启动完又被打回去了」。
 *
 * 这块界面里**没有**进度条、没有秒表、没有「启动中」字样。按返回落在这里，
 * 一眼就能看出「已经好了，只是我没进去」。
 */
@Composable
private fun ReadyHero(
    state: RuntimeState,
    palette: MinimalPalette,
    accent: Color,
    onEnter: () -> Unit,
    onRestart: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "已就绪",
                color = accent,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "DSH-Folk",
            color = palette.title,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = state.message.ifBlank { "服务已就绪，可以开始对话了。" },
            color = palette.body,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(0.86f),
        )
        Spacer(Modifier.height(18.dp))
        PillButton("进入对话", palette, primary = true, onClick = onEnter)
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onRestart)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text("重启服务", color = palette.secondary, fontSize = 11.sp)
        }
    }
}

/**
 * 底部操作区：按状态给一个按钮。**只在非就绪态调用**（就绪态的操作在 [ReadyHero]）。
 *
 * 三种状态各一个按钮，不多给：
 *  - 安装中：不给按钮。再点一次 start 只会撞启动锁，什么都不给比给一个点了没反应的更好；
 *  - 未安装：主 CTA 在 [InstallHero] 里，这里只留「重试安装」给下载失败过的人；
 *  - 已安装未运行：这是唯一「重试」有意义的状态。
 */
@Composable
private fun HomeActions(
    state: RuntimeState,
    palette: MinimalPalette,
    onInstall: () -> Unit,
    onStart: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            state.installing -> Text(
                "安装中，请稍候…",
                color = palette.secondary,
                fontSize = 12.sp,
            )
            !state.installed -> PillButton("重试安装", palette, primary = false, onClick = onInstall)
            else -> PillButton("重试启动", palette, primary = true, onClick = onStart)
        }
    }
}
