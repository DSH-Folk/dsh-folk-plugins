package io.github.dshfolk.minimalshell

import android.content.Context
import me.bmax.apatch.dsh.ext.DshExtensionHost
import me.bmax.apatch.dsh.ext.ExtensionLayout
import me.bmax.apatch.dsh.ext.ExtensionManifest
import me.bmax.apatch.dsh.ext.ExtensionUiRegistry
import org.json.JSONObject
import java.io.File

/**
 * 管理中心三个「管理页」的数据层：扩展 / 用户脚本 / 插件。
 *
 * ## 为什么只有读，没有写
 *
 * 极简壳编译时只依赖 `:ext-api`（见 build.gradle.kts 的 compileOnly）。而「启停一个扩展」
 * 「启停一个用户脚本」「装/卸一个插件」这三件事的实现分别在：
 *
 *  - `ExtensionEngine` / `ExtensionRegistry` —— 在 **:app** 与 **:core-kernel** 里；
 *  - `Userscripts.setEnabled` —— 在 **:ext-userscripts** 里；
 *  - `DshPluginRepo` —— 在 **:app** 里（要跑 pnpm，走容器）。
 *
 * 这三个模块都不在扩展的编译类路径上，所以壳**调不到**它们的方法。能绕过去的办法有两个，
 * 都不可接受：
 *
 *  1. **反射**：`Class.forName("me.bmax.apatch.dsh.ext.ExtensionEngine")`。proguard 确实
 *     keep 了 `dsh.ext.**`（见宿主 proguard-rules.pro），所以 release 里能跑 —— 但那是
 *     靠宿主的 keep 规则**顺带**成立，不是契约。宿主哪天把 ExtensionEngine 挪出这个包，
 *     扩展就在真机上静默失效，而本地没有编译器、CI 只编扩展不跑真机，谁都发现不了。
 *  2. **直接写宿主的 SharedPreferences**（`dsh_ext_state` / `dshfolk`）。看起来只是写个键，
 *     但会绕过宿主的记账逻辑 —— 扩展的启用状态还要维护 `bootLoadedIds` 快照与
 *     `sessionMutated` 标记（见 ExtensionEngine.needsRestart 的 KDoc），漏掉任何一项，
 *     卡片上就会出现一个永远不兑现的「待重启」。
 *
 * 所以这里**只读**：把真实数据摊开给用户看（谁装了、什么版本、占没占外壳、开了几个脚本），
 * 需要改动的地方给一个明确出口，跳到宿主对应页面去做 —— 那边是唯一真源，改完回来刷新即可。
 *
 * 宁可少一个开关，也不要一个改不动的假开关：后者比没有更糟。
 *
 * ## 读的是哪些数据
 *
 * 全部来自 **:ext-api 的公开契约** + 磁盘上本来就属于用户的文件：
 *
 *  - 扩展列表：`ExtensionLayout.root()` + `ExtensionManifest.read()`（都是 ext-api 的）；
 *  - 用户脚本：`filesDir/userscripts/` 下的 `.user.js`（脚本正文是用户自己的文件）；
 *  - 插件：容器 profile 的 `package.json`（`fs.rootfsDir` 由 ext-api 的 ExtensionFs 给出）。
 *
 * 启用状态是唯一要读宿主 prefs 的地方，见 [hostEnabledExtensions] 的说明。
 */
object MinimalManage {

    // ── 扩展 ────────────────────────────────────────────────────────────

    /** 一条扩展的只读投影。字段全部来自 manifest 与界面注册表，没有猜的。 */
    data class ExtItem(
        val id: String,
        val name: String,
        val version: String,
        val description: String,
        val caps: List<String>,
        val hasCode: Boolean,
        val enabled: Boolean,
        /** 它当前是否占着「外壳」这个独占面（见 ExtensionUiRegistry.ownedSurfaces）。 */
        val ownsShell: Boolean,
        /** 它当前是否占着某个整屏。 */
        val ownsScreen: Boolean,
    )

    /**
     * 已启用的扩展 id。
     *
     * 读的是宿主 `dsh_ext_state` / `enabled_ids` —— 这是 [me.bmax.apatch.dsh.ext.ExtensionRegistry]
     * 的落盘位置。**只读，绝不写**（理由见文件头）。
     *
     * 键不存在时返回空集而不是 null：宿主自己就是用 `getStringSet(KEY, emptySet())` 读的，
     * 「没写过」与「全停用」在它那边是同一件事，这里跟随同一语义，不另造一套判断。
     */
    private fun hostEnabledExtensions(ctx: Context): Set<String> =
        runCatching {
            ctx.getSharedPreferences("dsh_ext_state", Context.MODE_PRIVATE)
                .getStringSet("enabled_ids", emptySet())
                ?.toSet()
                .orEmpty()
        }.getOrDefault(emptySet())

    /**
     * 列出磁盘上的全部扩展。
     *
     * 扫的是 `files/extensions/<id>/manifest.json`，与宿主 [ExtensionRegistry.listInstalled]
     * 同一份磁盘事实（那个方法本身不在 ext-api 里，所以这里用 ext-api 的
     * [ExtensionLayout] + [ExtensionManifest] 自己扫一遍）。
     *
     * 清单坏掉的目录**照样列出来**（name 退化成目录名）：否则用户永远不知道有个坏目录
     * 占着位置，也没法去清 —— 与宿主的处理保持一致。
     */
    fun extensions(host: DshExtensionHost): List<ExtItem> {
        val ctx = host.appContext
        val enabled = hostEnabledExtensions(ctx)
        val dirs = runCatching { ExtensionLayout.root(ctx).listFiles() }.getOrNull() ?: return emptyList()
        return dirs.filter { it.isDirectory }
            .map { dir ->
                val mf = runCatching { ExtensionManifest.read(dir) }.getOrNull()
                val id = mf?.id ?: dir.name
                // ownedSurfaces 是 ext-api 的公开方法：它回答「这个扩展此刻占了什么」。
                // 外壳与整屏都是 last-wins，输的一方没有任何运行时信号 —— 把这句话摆到
                // 界面上，用户才知道「装了两个为什么只有一个生效」。
                val claims = runCatching { ExtensionUiRegistry.ownedSurfaces(id) }.getOrDefault(emptyList())
                ExtItem(
                    id = id,
                    name = mf?.name ?: (dir.name + "（清单损坏）"),
                    version = mf?.version ?: "?",
                    description = mf?.description.orEmpty(),
                    caps = mf?.declaredCaps.orEmpty(),
                    hasCode = mf?.hasCode ?: false,
                    enabled = id in enabled,
                    ownsShell = claims.any { it.kind == ExtensionUiRegistry.SurfaceKind.SHELL },
                    ownsScreen = claims.any { it.kind == ExtensionUiRegistry.SurfaceKind.SCREEN },
                )
            }
            .sortedWith(compareByDescending<ExtItem> { it.enabled }.thenBy { it.name.lowercase() })
    }

    // ── 用户脚本 ─────────────────────────────────────────────────────────

    data class ScriptItem(
        val id: String,
        val title: String,
        val version: String,
        val matches: List<String>,
        val enabled: Boolean,
        val bytes: Long,
    )

    /** 脚本目录：`filesDir/userscripts/<id>.user.js`（与 Userscripts 的约定一致）。 */
    private fun scriptsDir(ctx: Context): File = File(ctx.filesDir, "userscripts")

    /** 已启用的脚本 id（宿主 `dshfolk` / `dsh_userscripts_enabled`，只读）。 */
    private fun hostEnabledScripts(ctx: Context): Set<String> =
        runCatching {
            ctx.getSharedPreferences("dshfolk", Context.MODE_PRIVATE)
                .getStringSet("dsh_userscripts_enabled", emptySet())
                ?.toSet()
                .orEmpty()
        }.getOrDefault(emptySet())

    fun scripts(host: DshExtensionHost): List<ScriptItem> {
        val ctx = host.appContext
        val enabled = hostEnabledScripts(ctx)
        val files = runCatching { scriptsDir(ctx).listFiles() }.getOrNull() ?: return emptyList()
        return files
            .filter { it.isFile && it.name.endsWith(".user.js") }
            .sortedBy { it.name }
            .map { f ->
                val id = f.name.removeSuffix(".user.js")
                val text = runCatching { f.readText() }.getOrDefault("")
                val meta = parseMeta(text)
                ScriptItem(
                    id = id,
                    title = meta.first.ifBlank { id },
                    version = meta.second,
                    matches = meta.third,
                    enabled = id in enabled,
                    bytes = f.length(),
                )
            }
    }

    /**
     * 从 `==UserScript==` 块里抠出 name / version / match。
     *
     * 只认 `// @key value` 这种行注释写法 —— 油猴的元数据块本来就是行注释，块注释里
     * 服务端与宿主都认不出来（见 Userscripts 的 KDoc）。认不出就留空，由调用方兜底：
     * 元数据缺失不该让一条脚本从列表里消失。
     *
     * `@name:zh-CN` 这类带地区的写法：优先取精确的 `@name`，没有就取第一个带地区的。
     */
    private fun parseMeta(text: String): Triple<String, String, List<String>> {
        var name = ""
        var localizedName = ""
        var version = ""
        val matches = ArrayList<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (!line.startsWith("//")) continue
            val body = line.removePrefix("//").trim()
            if (!body.startsWith("@")) continue
            val key = body.substringBefore(' ').substringBefore('\t').removePrefix("@")
            val value = body.substringAfter(' ', "").trim()
            if (value.isEmpty()) continue
            when {
                key == "name" -> if (name.isEmpty()) name = value
                key.startsWith("name:") -> if (localizedName.isEmpty()) localizedName = value
                key == "version" -> if (version.isEmpty()) version = value
                key == "match" || key == "include" -> matches.add(value)
            }
        }
        return Triple(name.ifBlank { localizedName }, version, matches)
    }

    /**
     * 开 / 关一个用户脚本。**这是本文件里唯一的写操作**，理由要说清。
     *
     * 扩展的启停不敢写（见文件头：要维护 bootLoadedIds 快照与 sessionMutated 标记），
     * 但用户脚本的启停**没有**那套记账：`Userscripts.setEnabled` 的全部实现就是
     * 「读出集合 → 加/减这个 id → 写回 `dshfolk` 的 `dsh_userscripts_enabled`」，
     * 没有任何派生状态。所以这里写同一个键，效果与调它完全一致 —— 不是绕过，是等价实现。
     *
     * 两处必须照抄宿主的语义，漏掉就是行为分叉：
     *  1. **内置条目的 id 带保留前缀**（`builtin:`），宿主拒绝关闭它们 —— 那是「界面补丁
     *     别跟着消失」的前提。这里同样直接拒绝，而不是靠界面不显示来兜。
     *  2. 键不存在时按空集处理（宿主就是 `getStringSet(KEY, emptySet())`）。
     */
    fun setScriptEnabled(host: DshExtensionHost, id: String, on: Boolean): Boolean {
        if (id.startsWith(BUILTIN_SCRIPT_PREFIX)) return false
        val ctx = host.appContext
        return runCatching {
            val prefs = ctx.getSharedPreferences("dshfolk", Context.MODE_PRIVATE)
            val next = HashSet(prefs.getStringSet("dsh_userscripts_enabled", emptySet()).orEmpty())
            if (on) next.add(id) else next.remove(id)
            prefs.edit().putStringSet("dsh_userscripts_enabled", next).apply()
            true
        }.getOrDefault(false)
    }

    /** 内置脚本的 id 前缀（宿主 WebScripts.BUILTIN_PREFIX，同一条约定）。 */
    private const val BUILTIN_SCRIPT_PREFIX = "builtin:"

    // ── 扩展更新检查 ──────────────────────────────────────────────────────

    /** 一条「有新版」。 */
    data class ExtUpdate(val id: String, val name: String, val installed: String, val remote: String)

    /**
     * 市场目录地址。与宿主 `ExtensionMarket.DEFAULT_INDEX_URL` 同一个文件 ——
     * 目录是**公开的静态 JSON**（GitHub raw），所以壳自己取一份是完全正当的：
     * 不需要 :app 的 ExtensionMarket，也就没有模块可见性问题。
     */
    private const val INDEX_URL =
        "https://raw.githubusercontent.com/DSH-Folk/dsh-folk-plugins/main/index.json"

    /**
     * 检查扩展更新：拉目录 + 与本机已装版本比。
     *
     * 阻塞（HTTP），调用方必须在 IO 线程上调 —— 与宿主市场页同一条规矩。
     *
     * ## 失败与「已是最新」必须分开
     *
     * 网络失败返回 `Result.failure`，**不是**空列表。把「查不到」画成「都是最新」
     * 是谎报：用户会据此以为自己在用最新版。这条判断宿主已经写过一次
     * （ExtensionMarket.checkUpdates 的 KDoc），这里照同样的语义。
     */
    fun checkExtensionUpdates(host: DshExtensionHost): Result<List<ExtUpdate>> = runCatching {
        val installed = extensions(host).associate { it.id to it.version }
        val text = httpGetText(INDEX_URL)
        val root = JSONObject(text)
        val arr = root.optJSONArray("extensions") ?: return@runCatching emptyList<ExtUpdate>()
        val out = ArrayList<ExtUpdate>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            val remote = o.optString("version", "").trim()
            if (id.isEmpty() || remote.isEmpty()) continue
            val local = installed[id] ?: continue
            // 只有**远端更高**才算可更新。用字符串不等会把「降级」也报成更新
            // （本机 2.0、目录里挂 1.9 时界面会劝用户「更新」到更旧的版本）。
            if (compareVersion(remote, local) > 0) {
                out.add(ExtUpdate(id, o.optString("name", id), local, remote))
            }
        }
        out
    }

    private fun httpGetText(url: String): String {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "DSH-Folk-MinimalShell (Android)")
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP " + code)
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /**
     * 版本比较（semver 风格，与宿主同一套判据）。
     *
     * 返回 >0 表示 [a] 更新。规则：
     *  - 先去掉前缀 `v`；
     *  - 按 `.` 分段比数字，段数不同时缺的按 0 算（`1.2` == `1.2.0`）；
     *  - **预发布版更低**：`2.1.0-beta.1 < 2.1.0`。这一条不能省 —— 少了它，
     *    装了正式版 2.1.0 的用户会被劝去「更新」到 2.1.0-beta.1。
     */
    fun compareVersion(a: String, b: String): Int {
        fun core(s: String) = s.trim().removePrefix("v").substringBefore('+')
        fun isPre(s: String) = core(s).contains('-')
        val ca = core(a)
        val cb = core(b)
        val pa = ca.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val pb = cb.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return if (x > y) 1 else -1
        }
        // 主版本相同：预发布版排在后（即更旧）
        val preA = isPre(a)
        val preB = isPre(b)
        if (preA == preB) return 0
        return if (preA) -1 else 1
    }

    // ── 插件（容器内） ────────────────────────────────────────────────────

    data class PluginItem(
        val name: String,
        val version: String,
        /** 是否在 `dsh.profile.bundles` 里 —— dsh 只加载这个列表（见 DshPluginRepo 的说明）。 */
        val isBundle: Boolean,
    )

    /** 容器 profile 的 package.json（`/root/.dsh/profiles/web/package.json` 的宿主路径）。 */
    private fun profilePkg(host: DshExtensionHost): File =
        File(host.fs.rootfsDir, "root/.dsh/profiles/web/package.json")

    /**
     * 列出容器里的 DSH 插件。
     *
     * 判据与宿主一致：`dependencies` 里的包名，加上它是否出现在
     * `dsh.profile.bundles` —— **装了不等于生效**，只有进了 bundles 才会被 dsh 加载
     * （装了但没声明的只是普通依赖）。这个区分必须显示出来，否则用户会以为
     * 「列表里有 = 正在用」。
     *
     * 读不到（运行时没装、profile 还没建）返回空列表而不是抛：首启时这是常态。
     */
    fun plugins(host: DshExtensionHost): List<PluginItem> {
        val text = runCatching { host.fs.readText(profilePkg(host)) }.getOrNull()
        if (text.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(text)
            val bundles = HashSet<String>()
            val dsh = root.optJSONObject("dsh")
            val profile = dsh?.optJSONObject("profile")
            val arr = profile?.optJSONArray("bundles")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val b = arr.optString(i, "").trim()
                    if (b.isNotEmpty()) bundles.add(b)
                }
            }
            val deps = root.optJSONObject("dependencies")
            val names = deps?.keys()?.asSequence()?.toList().orEmpty()
            names.map { n ->
                PluginItem(
                    name = n,
                    version = deps?.optString(n, "").orEmpty(),
                    isBundle = n in bundles,
                )
            }.sortedWith(compareByDescending<PluginItem> { it.isBundle }.thenBy { it.name })
        }.getOrDefault(emptyList())
    }
}
