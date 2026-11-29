package io.github.dshfolk.minimalshell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.bmax.apatch.dsh.ext.ExtensionShellTabs
import me.bmax.apatch.dsh.ext.ShellHost

/**
 * 极简壳的跨组合树导航状态（v2.2）。
 *
 * ## 为什么必须有一个进程级 holder
 *
 * #9 要求「侧边悬浮返回/管理按钮**纯粹由扩展通过 `ui.slot` 实现**」。槽位内容由宿主在
 * **另一棵组合树**里渲染（MainActivity 的 HOME_CARD 浮层），它只拿到一个 Modifier ——
 * 既没有 ShellHost，也读不到 MinimalShellScreen 的局部 state。
 *
 * 所以两边共用的三样东西（当前页 / 管理页是否打开 / 外壳是否真的在生效）放在这里：
 * 外壳写、悬浮按钮读写。用 Compose 的快照状态而不是普通字段 —— 普通字段改了不会触发
 * 另一棵树重组，按钮会一直显示上一次的图标（点了没反应那种最难查的故障）。
 *
 * ## visible 为什么由外壳自己置位
 *
 * 宿主渲染 HOME_CARD 浮层是**无条件**的：只要扩展注册过槽位，不管外壳此刻有没有生效
 * 都会画。用户「切回宿主默认界面」之后外壳不再组合，浮层却还在 —— 于是屏幕上留着一个
 * 不属于任何界面的按钮。所以 visible 由 MinimalShellScreen 的 DisposableEffect 置位，
 * 外壳一撤就归 false。
 */
object MinimalShellNav {

    /** 外壳是否正在生效（由 MinimalShellScreen 的 DisposableEffect 维护）。 */
    var visible by mutableStateOf(false)
        private set

    /** 管理中心是否打开。悬浮按钮与外壳共用这一个开关。 */
    var managerOpen by mutableStateOf(false)
        private set

    /** 宿主当前所在主页面（HOME / TERMINAL / PLUGINS / SETTINGS）。 */
    var currentTab by mutableStateOf(ExtensionShellTabs.HOME)
        private set

    private var ownerId: String? = null
    private var shellHost: ShellHost? = null

    fun attach(id: String, host: ShellHost) {
        ownerId = id
        shellHost = host
        visible = true
    }

    fun detach(id: String) {
        // 只认自己的 id：宿主可能同时注册了别的外壳，别人的 dispose 不该把我们的状态清掉。
        if (ownerId != id) return
        ownerId = null
        shellHost = null
        visible = false
        managerOpen = false
    }

    fun setTab(tabId: String) {
        currentTab = tabId
    }

    fun openManager() {
        managerOpen = true
    }

    fun closeManager() {
        managerOpen = false
    }

    /**
     * 悬浮按钮此刻是不是「返回」语义（否则是「管理」）。
     *
     * 管理页打开 → 返回（关掉它）；在子页面 → 返回（回壳首页）；在壳首页 → 管理。
     */
    fun canGoBack(): Boolean = managerOpen || currentTab != ExtensionShellTabs.HOME

    /**
     * 执行一次返回。
     *
     * @return true = 这一下被消费掉了；false = 没有可返回的层级（调用方交给系统）。
     */
    fun back(): Boolean {
        if (managerOpen) {
            managerOpen = false
            return true
        }
        if (currentTab != ExtensionShellTabs.HOME) {
            // 走宿主句柄而不是自己改 currentTab：navigate 才会真的切宿主页面，
            // 只改我们的字段会让高亮和实际页面对不上。
            shellHost?.navigate(ExtensionShellTabs.HOME)
            return true
        }
        return false
    }
}
