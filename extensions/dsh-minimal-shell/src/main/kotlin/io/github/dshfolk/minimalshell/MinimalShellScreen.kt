package io.github.dshfolk.minimalshell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.bmax.apatch.dsh.ext.DshExtensionHost
import me.bmax.apatch.dsh.ext.ExtensionShellTabs
import me.bmax.apatch.dsh.ext.ShellHost

/**
 * 极简外壳的根。
 *
 * ## 两类界面，一条分界线
 *
 * 外壳接管的是**导航**，不是全部页面。shellHost.currentTabStates() 告诉我们用户
 * 现在在哪一页：
 *
 * - home：渲染我们自己的极简启动屏；
 * - 其它：把宿主传进来的 hostContent 原样渲染，只在顶部加一条返回栏。
 *
 * 这条界线必须守住。把宿主页面也一起重画的话，用户会失去终端、扩展管理、设置
 * 等全部原生功能 —— 那等于用「极简」把 App 关进一个空房间。
 *
 * ## hostContent 是参数，不是回调
 *
 * ShellContent 的签名是 (ShellHost, @Composable (Modifier) -> Unit) -> Unit。
 * 第二个参数**就是**宿主当前页面的内容，调用它才会渲染出来。它被设计成
 * composable 而不是函数，是为了让我们能决定放在哪、给多大空间。
 *
 * ## v2.2 的改动（#9）
 *
 * 1. **直接作为主页面**：`currentTab == HOME` 时启动屏**整屏**渲染，宿主首页永远不会
 *    先闪一下（见下方 hostContent 常驻的说明 —— 那是 navController 的要求，不是视觉妥协：
 *    NavHost 必须在组合树里，但它被不透明浮层完全盖住）。
 * 2. **管理页状态提到 [MinimalShellNav]**：侧边悬浮按钮挂在**另一棵组合树**（宿主的
 *    HOME_CARD 浮层），它够不着这里的局部 state。提到 holder 之后，悬浮按钮和壳内
 *    顶栏齿轮打开的是**同一个**管理中心。
 * 3. **物理返回键**：宿主在 `activeShell != null` 分支里调的是
 *    `rememberTabBackHandler`，它只在「非首页」时拦截。也就是说用户在外壳首页按返回，
 *    事件交回系统 = finish() = 退回桌面 —— **不是**退回宿主默认首页，符合 #9 的要求。
 *    这里不额外注册 BackHandler：外壳自己的层级（管理页 / 子页）由悬浮按钮与顶栏负责，
 *    而再插一个 BackHandler 会与宿主那个抢事件（两个都启用时行为取决于注册顺序）。
 */
@Composable
fun MinimalShellScreen(
    shellHost: ShellHost,
    host: DshExtensionHost,
    hostContent: @Composable (Modifier) -> Unit,
) {
    val palette = minimalPalette()
    val currentTab by shellHost.currentTabStates().collectAsStateWithLifecycle()
    // 直接读 holder 的状态缓存：用户在配置里改完立刻生效，**不需要**靠切 Tab 触发重读。
    // （holder 的 cached 是 mutableStateOf，见 MinimalConfigHolder 的 KDoc —— v2.1 那时是
    //  普通字段，配上 remember(currentTab) 的快照，改完要切一次 Tab 才看得见。）
    val config = MinimalConfigHolder.read()

    // ## 为什么 hostContent 必须**始终**在组合树里
    //
    // hostContent 里是宿主的 DestinationsNavHost(navController)。它一旦没被组合，
    // navController.graph 就是未初始化的；而 shellHost.navigate() 内部要读
    // navController.graph.startDestinationId —— 瞬间抛 IllegalStateException。
    //
    // 真机表现：极简壳在首页点「设置」或「终端」直接闪退。
    //
    // 第一版写的是 if (HOME) MinimalHome else { ...; hostContent(...) }，
    // 于是 HOME 那一支里 hostContent 完全脱离了组合树 —— NavHost 从未组合，
    // graph 自然从未初始化。这不是「延迟一帧」的问题，是**永远**没初始化过。
    //
    // 现在：NavHost 永远挂在底层，极简启动屏作为不透明浮层盖在它上面。
    // 切到子页面时把浮层收起来，露出下面的宿主页面。

    // 把导航状态交给 holder（悬浮按钮要读它），外壳撤掉时归位。
    DisposableEffect(host.id, shellHost) {
        MinimalShellNav.attach(host.id, shellHost)
        onDispose { MinimalShellNav.detach(host.id) }
    }
    LaunchedEffect(currentTab) {
        MinimalShellNav.setTab(currentTab)
        // 用户从管理页点了宿主 tab（或按了宿主返回键）时，管理中心要跟着关掉 ——
        // 否则会出现「页面已经切走、管理页还盖在上面」。
        if (currentTab != ExtensionShellTabs.HOME) MinimalShellNav.closeManager()
    }

    val managerOpen = MinimalShellNav.managerOpen

    Box(Modifier.fillMaxSize().background(palette.background)) {
        // 底层：宿主页面树。**永远**在组合树里 —— NavHost 一旦不组合，
        // navController.graph 就永远初始化不了，点设置/终端会直接闪退。
        hostContent(Modifier.fillMaxSize())

        when {
            managerOpen -> {
                // 管理中心：盖住宿主页面，但宿主 NavHost 仍在下面活着。
                Box(Modifier.fillMaxSize().background(palette.background)) {
                    MinimalManager(
                        shellHost = shellHost,
                        host = host,
                        palette = palette,
                        onBack = { MinimalShellNav.closeManager() },
                    )
                }
            }

            currentTab == ExtensionShellTabs.HOME -> {
                // 启动屏浮层：用不透明底色盖住底层，视觉上就是「只有启动屏」。
                Box(Modifier.fillMaxSize().background(palette.background)) {
                    MinimalHome(
                        shellHost = shellHost,
                        host = host,
                        config = config,
                        palette = palette,
                        onOpenManager = { MinimalShellNav.openManager() },
                    )
                }
            }

            else -> {
                // 子页面：露出宿主页面，只加一条返回栏。
                Column(Modifier.fillMaxSize()) {
                    SubPageBar(
                        title = when (currentTab) {
                            ExtensionShellTabs.TERMINAL -> "终端"
                            ExtensionShellTabs.PLUGINS -> "扩展"
                            ExtensionShellTabs.SETTINGS -> "设置"
                            else -> currentTab
                        },
                        palette = palette,
                        onBack = { shellHost.navigate(ExtensionShellTabs.HOME) },
                    )
                }
            }
        }
    }
}

/** 宿主子页面顶部的返回栏。 */
@Composable
private fun SubPageBar(title: String, palette: MinimalPalette, onBack: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        TextButton(onClick = onBack) {
            Text("← 返回", color = palette.body, fontSize = 14.sp)
        }
        Text(
            text = title,
            color = palette.title,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}
