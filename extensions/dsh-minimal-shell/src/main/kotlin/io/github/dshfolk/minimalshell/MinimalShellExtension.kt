package io.github.dshfolk.minimalshell

import androidx.compose.foundation.layout.Box
import me.bmax.apatch.dsh.ext.DshExtension
import me.bmax.apatch.dsh.ext.DshExtensionHost
import me.bmax.apatch.dsh.ext.ExtensionUiRegistry

/**
 * 极简启动壳。
 *
 * ## 它要解决的问题
 *
 * 宿主默认外壳是四个 Tab（首页 / 终端 / 插件 / 设置）。对「只想跟 dsh 对话」的人来说，
 * 那套结构每一步都是多余的：打开 App → 看首页卡片 → 点启动 → 等 → 再点进对话。
 *
 * 这个扩展把外壳换成一块极简启动屏：点开自动拉起容器，实时滚动显示启动日志，
 * 就绪后自动进入对话。设置 / 终端 / 插件仍然可达（右上角齿轮 → 管理中心），
 * 只是不再占着主界面。
 *
 * ## 为什么日志要实时滚动
 *
 * 容器启动要十几秒到几十秒。这段时间如果只显示一个转圈，用户无法判断「是在正常推进
 * 还是卡住了」，于是会杀掉重来。滚动日志让人看见它确实在动 —— 这比任何进度条都有说服力。
 *
 * 日志来自 [me.bmax.apatch.dsh.ext.seam.RuntimeSeam.observeLogs]，进页面时先用
 * recentLogs 铺底，再订阅增量，于是中途切回来也不会从半截开始。
 *
 * ## v2.2 注册了三样东西
 *
 * 1. [ExtensionUiRegistry.registerShell] —— 外壳本身（#9 的直接作为主页面）；
 * 2. [ExtensionUiRegistry.registerSlot]（`HOME_CARD`）—— 侧边悬浮返回/管理按钮，
 *    这是**唯一**跨页面常驻的位置（外壳只在主界面生效，进 WebUI 后不组合）；
 * 3. [ExtensionUiRegistry.registerConfigPage] —— 整页配置（宿主扩展卡片上的「配置」）。
 *
 * 三样都通过 `:ext-api` 的公开注册表注册，宿主侧**没有**任何为这个壳加的硬编码。
 */
class MinimalShellExtension : DshExtension {

    override fun onLoad(host: DshExtensionHost) {
        // 先绑定配置存储：外壳与配置面板都会读它，晚绑定会读到默认值。
        MinimalConfigHolder.attach(host)

        ExtensionUiRegistry.registerShell(host.id) { shellHost, hostContent ->
            MinimalShellScreen(shellHost, host, hostContent)
        }

        // 侧边悬浮返回 / 管理按钮（#9）。
        //
        // ## 为什么走槽位而不是画在外壳里
        //
        // 外壳（registerShell）只在宿主**主界面**组合：用户点「进入对话」之后跳的是
        // DshWebUiActivity，那是另一个 Activity、另一棵组合树，外壳根本不参与。
        // 而 #9 要的按钮恰恰要在「进了对话」之后还能一键回来。
        //
        // HOME_CARD 是宿主画在界面最上层的常驻浮层（MainActivity.ExtensionOverlaySlot），
        // 跨页面、跨子页都在。宿主那边**没有**为这个按钮改一行代码 —— 它只是用了
        // 一个早就存在的通用槽位。
        //
        // ## 为什么用 INSERT_AFTER
        //
        // 这个槽位只认 INSERT_*（宿主对 REPLACE/REMOVE/WRAP 明确忽略，见
        // MainActivity.ExtensionOverlaySlot 的 KDoc）。用 INSERT_AFTER 是为了与
        // 桌宠那种「压在内容上」的扩展区分开：后注册的画在上层，而按钮需要能被点到。
        ExtensionUiRegistry.registerSlot(
            host.id,
            ExtensionUiRegistry.Slot.HOME_CARD,
            ExtensionUiRegistry.SlotOp.INSERT_AFTER,
        ) { modifier ->
            // 配置里关掉时整块不画（而不是画一个透明的空 Box —— 那仍然会参与
            // 命中测试，把下面的点击吃掉）。
            if (MinimalConfigHolder.read().showFloatingNav) {
                Box(modifier) {
                    MinimalFloatingNav(minimalPalette())
                }
            }
        }

        // 配置页走 registerConfigPage（整页），而不是 v2.0 的 registerConfigPanel（底部弹层）。
        //
        // 这个壳的配置项已经长到「启动行为 / 外观」两组还有服务操作与运行时信息。
        // 弹层的高度上限 + 不能有自己的顶栏 + 滚动与宿主手势打架，三样都在拖后腿 ——
        // 而 ExtensionUiRegistry.ConfigPanel.fullPage 这个开关就是为这种情况加的。
        //
        // 换过去还白拿到一个能力：registerConfigPage 会同时把内容注册成一个通用页面
        // （id = configPageId(id)），所以壳自己也能 navigate 过去，而宿主点扩展卡片上的
        // 「配置」走的也是同一条路由 —— 两边渲染的是**同一个 composable**。
        //
        // 注意：整页路径下宿主给的是裸 Box，滚动得自己加 —— 所以滚动放在
        // MinimalConfigPage 这个整页专用包装里，而共用的 MinimalConfigContent 本体不带
        // 滚动。两处都用同一个本体，界面因此不会分叉。
        ExtensionUiRegistry.registerConfigPage(host.id, "极简启动壳") {
            MinimalConfigPage(minimalPalette())
        }

        host.log("极简启动壳已加载 v" + VERSION)
    }

    /**
     * 卸载时什么都不用做。
     *
     * registerShell / registerSlot / registerConfigPage 的注册项由宿主在卸载时按
     * extensionId 统一收回（见 ExtensionUiRegistry.unregisterAll），这里再手动清一遍是多余的，
     * 而且容易漏掉某个注册点 —— 漏掉的那个会让扩展「卸载了但界面还占着」。
     *
     * [MinimalShellNav] 的复位也不在这里：它由 MinimalShellScreen 的 DisposableEffect
     * 负责（外壳一脱离组合树就归零）。放在这里反而会漏掉「用户点切回宿主默认界面」那条路 ——
     * 那条路不经过 onUnload，只是撤销注册。
     */
    override fun onUnload() {
    }

    companion object {
        /**
         * 扩展版本。与 manifest.json 的 version **必须一致** —— 这里只用于界面显示
         * （设置页「关于」那一行），版本的真源是 manifest（CI 从它读 tag 与包名）。
         * 两边对不上时以 manifest 为准；这条注释就是提醒改一处要改两处。
         */
        const val VERSION = "2.2.0"
    }
}
