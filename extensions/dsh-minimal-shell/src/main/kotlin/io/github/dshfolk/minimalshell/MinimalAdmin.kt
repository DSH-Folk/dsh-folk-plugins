package io.github.dshfolk.minimalshell

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.bmax.apatch.dsh.ext.seam.AdminSeam
import me.bmax.apatch.dsh.ext.seam.ExtAdminItem
import me.bmax.apatch.dsh.ext.seam.PluginAdminItem
import me.bmax.apatch.dsh.ext.seam.ScriptAdminItem
import me.bmax.apatch.dsh.ext.seam.ScriptUpdateResult
import me.bmax.apatch.dsh.ext.seam.SeamRegistry
import me.bmax.apatch.dsh.ext.seam.SettingsKeys
import me.bmax.apatch.dsh.ext.seam.SettingsType

/**
 * 管理能力的唯一入口：把 [AdminSeam] 的「可空」翻译成一个**显式的可用性状态**。
 *
 * ## 为什么不在界面里到处判 null
 *
 * 极简壳有四个管理页（扩展 / 脚本 / 插件 / 设置），每页每个动作都要先确认宿主提供了
 * AdminSeam。写成 `seam?.listExtensions() ?: emptyList()` 会带来一个更糟的后果：
 * 3.4.0 宿主（没有 admin）上，扩展页会显示「共 0 个」—— 那是**谎报**，用户会以为自己的
 * 扩展全丢了。所以这里把「不可用」变成一个**独立分支**，界面必须显式画出
 * 「管理功能暂不可用，需要宿主 3.5.0」。
 *
 * ## 为什么每个方法都切 IO
 *
 * 契约里写死了：`listExtensions` 要扫目录，`checkExtensionUpdates` 要发网络请求。
 * 这些在主线程上跑就是 ANR。所以这里统一 `withContext(Dispatchers.IO)`，
 * 调用方（Composable）只管 `launch`，不需要记得切线程 —— 忘一次就是一次 ANR。
 *
 * ## 为什么写操作之后一律**重读**而不是乐观改本地副本
 *
 * 「待重启」判据、启用状态、安装后的版本号，全部由宿主算（契约第一节：判据只有一份）。
 * 本地乐观改一个副本就等于在扩展里复刻了那份判据 —— 复刻出来的东西和宿主对不上时，
 * 用户看到的就是「壳里说已启用、宿主页说待重启」。
 */
object MinimalAdmin {

    /** 管理能力的可用性。界面按它决定画列表还是画降级说明。 */
    sealed interface Availability {
        /** 宿主提供了 AdminSeam，功能完整。 */
        data class Ready(val seam: AdminSeam) : Availability

        /**
         * 宿主没提供。
         *
         * [hostVersion] 用于把提示写具体（`3.4.0` 上看到「需要 3.5.0」比只看到
         * 「暂不可用」有用得多）。拿不到版本时是 `unknown`。
         */
        data class Unavailable(val hostVersion: String) : Availability
    }

    /**
     * 取当前可用性。
     *
     * 注意 `SeamRegistry.admin()` 与 `host.seam.admin` 走的是**同一条**路径
     * （后者内部就是前者），这里用注册表版是因为它不依赖 Composable 上下文，
     * 管理页在 LaunchedEffect 里也能取。
     */
    fun availability(hostVersion: String = hostVersionOrUnknown()): Availability {
        val seam = runCatching { SeamRegistry.admin() }.getOrNull()
        return if (seam != null) Availability.Ready(seam) else Availability.Unavailable(hostVersion)
    }

    private fun hostVersionOrUnknown(): String =
        runCatching { SeamRegistry.capability().hostVersion() }.getOrDefault("unknown")

    /** 降级文案。**只有这一个出处**，四个管理页与悬浮按钮都引用它。 */
    fun unavailableHint(hostVersion: String): String =
        "管理功能暂不可用，需要宿主 3.5.0" +
            if (hostVersion.isBlank() || hostVersion == "unknown") "" else "（当前 $hostVersion）"

    // ── 扩展 ──

    suspend fun listExtensions(seam: AdminSeam): Result<List<ExtAdminItem>> = io {
        seam.listExtensions()
    }

    /** @return 是否需要重启（**宿主算好的答案**，不要自己再判一次）。 */
    suspend fun setExtensionEnabled(seam: AdminSeam, id: String, enabled: Boolean): Result<Boolean> = io {
        seam.setExtensionEnabled(id, enabled)
    }

    suspend fun uninstallExtension(seam: AdminSeam, id: String): Result<Boolean> = io {
        seam.uninstallExtension(id)
    }

    suspend fun checkExtensionUpdates(seam: AdminSeam): Result<Map<String, String>> = io {
        seam.checkExtensionUpdates()
    }

    suspend fun installExtension(seam: AdminSeam, id: String): Result<String> = io {
        seam.installExtension(id)
    }

    /** 重启应用。**不**包 Result：它会结束进程，失败也无从返回。 */
    fun restartApp(seam: AdminSeam) {
        runCatching { seam.restartApp() }
    }

    // ── 用户脚本 ──

    suspend fun listScripts(seam: AdminSeam): Result<List<ScriptAdminItem>> = io {
        seam.listScripts()
    }

    suspend fun setScriptEnabled(seam: AdminSeam, id: String, enabled: Boolean): Result<Unit> = io {
        seam.setScriptEnabled(id, enabled)
    }

    suspend fun uninstallScript(seam: AdminSeam, id: String): Result<Unit> = io {
        seam.uninstallScript(id)
    }

    suspend fun updateScript(seam: AdminSeam, id: String): Result<ScriptUpdateResult> = io {
        seam.updateScript(id)
    }

    // ── 容器内插件 ──

    suspend fun listPlugins(seam: AdminSeam): Result<List<PluginAdminItem>> = io {
        seam.listPlugins()
    }

    suspend fun installPlugin(seam: AdminSeam, name: String, version: String? = null): Result<String> = io {
        seam.installPlugin(name, version)
    }

    suspend fun uninstallPlugin(seam: AdminSeam, name: String): Result<Boolean> = io {
        seam.uninstallPlugin(name)
    }

    // ── 设置 ──

    /**
     * 读一个设置项。
     *
     * 返回的 `Any?` 里 `null` 有两种含义（「没设过」与「键不认」），契约明确要求
     * 不要替调用方填默认值 —— 所以这里原样透传，由界面决定怎么显示。
     * 同时给出 [SettingsType] 让界面能做表单校验（类型不对的输入要在提交前拦住，
     * 因为 [me.bmax.apatch.dsh.ext.seam.SettingsSeam.set] 会抛 IllegalArgumentException）。
     */
    data class SettingValue(
        val key: String,
        val value: Any?,
        val type: SettingsType?,
    ) {
        fun asBool(fallback: Boolean = false): Boolean = value as? Boolean ?: fallback
        fun asInt(fallback: Int = 0): Int = value as? Int ?: fallback
        fun asString(fallback: String = ""): String = value as? String ?: fallback
    }

    fun readSetting(seam: AdminSeam, key: String): SettingValue = SettingValue(
        key = key,
        value = runCatching { seam.settings.get(key) }.getOrNull(),
        type = runCatching { seam.settings.typeOf(key) }.getOrNull(),
    )

    /**
     * 写一个设置项。
     *
     * 端口要在这里**先校验范围**：契约写了 1024..65535，而 `set` 只校验类型不校验范围。
     * 把 80 写进去的后果是容器起不来，而报错会出现在启动日志里、离这次操作很远 ——
     * 用户在设置页看不到任何反馈，只会觉得「改完就坏了」。
     */
    fun writeSetting(seam: AdminSeam, key: String, value: Any?): Result<Unit> = runCatching {
        if (key == SettingsKeys.PORT) {
            val port = value as? Int
                ?: throw IllegalArgumentException("端口必须是整数")
            if (port < PORT_MIN || port > PORT_MAX) {
                throw IllegalArgumentException("端口需在 " + PORT_MIN + ".." + PORT_MAX + " 之间")
            }
        }
        seam.settings.set(key, value)
    }

    const val PORT_MIN = 1024
    const val PORT_MAX = 65535

    /** 统一在这里切 IO，见文件头第二段。 */
    private suspend fun <T> io(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        runCatching { block() }
    }
}

/**
 * 管理页里「一次会被反复读到的写操作」的进度状态。
 *
 * 为什么不用一堆 `var xxxing by remember`：四个页面各自维护「正在检查 / 正在安装 / 正在卸载」，
 * 很快就变成六个布尔互相打架（两个动作同时跑、按钮同时禁用、错误消息互相覆盖）。
 * 一个对象一个状态，同一时刻只允许一个动作。
 */
data class AdminBusy(
    val action: String = "",
    val detail: String = "",
) {
    val active: Boolean get() = action.isNotEmpty()

    companion object {
        val Idle = AdminBusy()
    }
}

/** 一次操作的结果提示（成功/失败都走它，界面只画这一行）。 */
data class AdminNotice(val text: String, val error: Boolean = false) {
    companion object {
        val None = AdminNotice("")
        fun ok(text: String) = AdminNotice(text, error = false)
        fun fail(text: String) = AdminNotice(text, error = true)

        /** 把异常变成一句人能读的话。**不要**把堆栈画到界面上。 */
        fun ofFailure(t: Throwable): AdminNotice =
            fail(t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName)
    }
}

/**
 * 供界面用的小工具：把 `Result<T>` 摊成「值或提示」。
 *
 * 刻意**不用** `inline`：它没有 reified 参数，内联没有收益，而 `Result` 在 public
 * inline 函数的签名里是 Kotlin 的受限位置（编译器对 `Result` 与 inline 的组合有专门规则）。
 * 一个普通函数就够了，也不会在调用点生成多余字节码。
 */
fun <T> Result<T>.onEachOrNotice(onError: (AdminNotice) -> Unit, onOk: (T) -> Unit) {
    if (isSuccess) {
        val v = getOrNull()
        if (v != null) onOk(v)
    } else {
        onError(AdminNotice.ofFailure(exceptionOrNull() ?: IllegalStateException("未知错误")))
    }
}
