package io.github.dshfolk.minimalshell

import me.bmax.apatch.dsh.ext.DshExtension
import me.bmax.apatch.dsh.ext.DshExtensionHost
import me.bmax.apatch.dsh.ext.ExtensionUiRegistry

/**
 * 极简启动壳。
 *
 * ## 它要解决的问题
 *
 * 宿主默认外壳是四个 Tab（首页 / 终端 / 插件 / 设置）。对"只想跟 dsh 对话"的人来说，
 * 那套结构每一步都是多余的：打开 App → 看首页卡片 → 点启动 → 等 → 再点进对话。
 *
 * 这个扩展把外壳换成一块极简启动屏：点开自动拉起容器，实时滚动显示启动日志，
 * 就绪后自动进入对话。设置 / 终端 / 插件仍然可达（右上角），只是不再占着主界面。
 *
 * ## 为什么日志要实时滚动
 *
 * 容器启动要十几秒到几十秒。这段时间如果只显示一个转圈，用户无法判断"是在正常推进
 * 还是卡住了"，于是会杀掉重来。滚动日志让人看见它确实在动 —— 这比任何进度条都有说服力。
 *
 * 日志来自 [me.bmax.apatch.dsh.ext.seam.RuntimeSeam.observeLogs]，进页面时先用
 * recentLogs 铺底，再订阅增量，于是中途切回来也不会从半截开始。
 */
class MinimalShellExtension : DshExtension {

    override fun onLoad(host: DshExtensionHost) {
        // 先绑定配置存储：外壳与配置面板都会读它，晚绑定会读到默认值。
        MinimalConfigHolder.attach(host)

        ExtensionUiRegistry.registerShell(host.id) { shellHost, hostContent ->
            MinimalShellScreen(shellHost, host, hostContent)
        }

        // 配置页走 registerConfigPage（整页），而不是 v2.0 的 registerConfigPanel（底部弹层）。
        //
        // ## 为什么换
        //
        // 这个壳的配置项已经从「三个开关」长到「启动行为 / 外观 / 关于」三组，还有服务操作
        // 与运行时信息。弹层的高度上限 + 不能有自己的顶栏 + 滚动与宿主手势打架，三样都在
        // 拖后腿 —— 而 ExtensionUiRegistry.ConfigPanel.fullPage 这个开关就是为这种情况加的。
        //
        // ## 换过去还白拿到一个能力
        //
        // registerConfigPage 会同时把内容注册成一个通用页面（id = configPageId(id)），
        // 所以壳自己也能 navigate 过去，而宿主点扩展卡片上的「配置」走的也是同一条路由 ——
        // 两边渲染的是**同一个 composable**，不会出现「从卡片进来和从壳进来长得不一样」。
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
     * registerShell / registerConfigPage 的注册项由宿主在卸载时按 extensionId
     * 统一收回（见 ExtensionUiRegistry.unregisterAll），这里再手动清一遍是多余的，
     * 而且容易漏掉某个注册点 —— 漏掉的那个会让扩展"卸载了但界面还占着"。
     */
    override fun onUnload() {
    }

    companion object {
        /**
         * 扩展版本。与 manifest.json 的 version **必须一致** —— 这里只用于界面显示
         * （设置页「关于」那一行），版本的真源是 manifest（CI 从它读 tag 与包名）。
         * 两边对不上时以 manifest 为准；这条注释就是提醒改一处要改两处。
         */
        const val VERSION = "2.1.0"
    }
}
