package io.github.dshfolk.minimalshell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import me.bmax.apatch.dsh.ext.seam.AdminSeam
import me.bmax.apatch.dsh.ext.seam.ExtAdminItem
import me.bmax.apatch.dsh.ext.seam.PluginAdminItem
import me.bmax.apatch.dsh.ext.seam.ScriptAdminItem
import me.bmax.apatch.dsh.ext.seam.ScriptUpdateResult
import me.bmax.apatch.dsh.ext.seam.SettingsKeys
import me.bmax.apatch.dsh.ext.seam.SettingsType

/**
 * 三个管理页 + 完整设置页（v2.2 全部自实现，#7）。
 *
 * ## 与 3.4.0 的根本差别
 *
 * 3.4.0 的扩展页只有「共 N 个」的只读列表，末尾一句「启停请到宿主扩展页」；脚本页与插件页
 * 各有一颗「宿主页」按钮。那三处**都是跳转**，等于承认壳里没有管理能力 —— 而壳的定位
 * 恰恰是「完全替代宿主 UI」。
 *
 * 现在四个页面的每一个动作都在壳内完成，数据与判据全部经 [AdminSeam] 从宿主取
 * （判据只有一份，见契约第一节）。这个文件里**没有**任何跳宿主页面的入口。
 *
 * ## 为什么每个写操作之后都重新拉一次列表
 *
 * 「待重启」是宿主算的（`ExtensionEngine.needsRestart`），启用状态也是宿主的。
 * 本地乐观改一个副本就等于复刻判据，复刻出来的必然和宿主对不上。所以顺序永远是
 * 「写 → 重读 → 画」，宁可多一次 IO 也不让两个页面互相打脸。
 *
 * ## 为什么 busy 是页面级单槽
 *
 * 见 [AdminBusy]：多个独立布尔会互相打架。这里每个页面一个 busy，同一时刻只跑一个动作，
 * 按钮统一禁用 —— 用户不会点出两个并发安装。
 */

// ── 降级：宿主没给 AdminSeam ─────────────────────────────────────────────

/**
 * 「管理功能暂不可用」。
 *
 * 这一块**不能**退化成「空列表」：空列表会被读成「你没有装扩展」，那是谎报。
 * 也不能只写「暂不可用」—— 要写清需要什么版本，用户才知道该升级宿主而不是重启。
 */
@Composable
private fun AdminUnavailable(hostVersion: String, palette: MinimalPalette, what: String) {
    Group(what + " · 不可用", palette) {
        Text(
            MinimalAdmin.unavailableHint(hostVersion),
            color = palette.body,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "极简壳 2.2 起改为在壳内直接管理，不再跳宿主页面；这需要宿主通过 AdminSeam " +
                "提供列举与改写能力。旧宿主上本页只读且为空，不会伪造数据。",
            color = palette.secondary,
            fontSize = 11.sp,
            lineHeight = 15.sp,
        )
    }
}

/** 首次读盘中的占位。与「不可用」区分开：那两种状态的颜色与文案都不一样。 */
@Composable
private fun LoadingPane(palette: MinimalPalette) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        EmptyHint("读取中…", palette)
    }
}

// ── 扩展管理 ────────────────────────────────────────────────────────────

@Composable
internal fun ExtensionsPage(palette: MinimalPalette) {
    val scope = rememberCoroutineScope()
    var availability by remember { mutableStateOf<MinimalAdmin.Availability?>(null) }
    var items by remember { mutableStateOf<List<ExtAdminItem>>(emptyList()) }
    var updates by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var busy by remember { mutableStateOf(AdminBusy.Idle) }
    var notice by remember { mutableStateOf(AdminNotice.None) }
    // reload 只用来触发重扫（写完之后读回真值），不参与任何判据。
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        val a = MinimalAdmin.availability()
        availability = a
        if (a is MinimalAdmin.Availability.Ready) {
            MinimalAdmin.listExtensions(a.seam).onEachOrNotice(
                onError = { notice = it },
                onOk = { items = it },
            )
        }
    }

    // 三态：还没读到（读盘中）/ 宿主不支持 / 就绪。**不要**把前两态画成空列表 ——
    // 空列表会被读成「你没有装扩展」，那是谎报。
    val state = availability
    if (state == null) {
        LoadingPane(palette)
        return
    }
    if (state is MinimalAdmin.Availability.Unavailable) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            AdminUnavailable(state.hostVersion, palette, "扩展管理")
            Spacer(Modifier.height(24.dp))
        }
        return
    }
    val seam: AdminSeam = (state as MinimalAdmin.Availability.Ready).seam

    val pendingRestart = items.count { it.needsRestart }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Group(
                "扩展管理",
                palette,
                subtitle = "共 " + items.size + " 个，启用 " + items.count { it.enabled } + " 个" +
                    if (pendingRestart > 0) "，待重启 " + pendingRestart + " 个" else "",
            ) {
                ActionRow {
                    PillButton(if (busy.action == ACT_CHECK) "检查中…" else "检查更新", palette, false) {
                        if (busy.active) return@PillButton
                        busy = AdminBusy(ACT_CHECK)
                        notice = AdminNotice.None
                        scope.launch {
                            MinimalAdmin.checkExtensionUpdates(seam).onEachOrNotice(
                                onError = {
                                    // 失败**不能**说成「已是最新」—— 那是谎报（契约同款要求）
                                    updates = emptyMap()
                                    notice = it
                                },
                                onOk = {
                                    updates = it
                                    notice = if (it.isEmpty()) AdminNotice.ok("全部已是最新")
                                    else AdminNotice.ok("有 " + it.size + " 个可更新")
                                },
                            )
                            busy = AdminBusy.Idle
                        }
                    }
                    PillButton("刷新", palette, false) {
                        reload++
                    }
                }
                if (pendingRestart > 0) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "有 " + pendingRestart + " 个扩展的启停还没生效。重启应用后生效。",
                        color = palette.body,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    PillButton("立即重启", palette, true) {
                        MinimalAdmin.restartApp(seam)
                    }
                }
                NoticeLine(notice, palette)
            }
            Spacer(Modifier.height(12.dp))
        }

        if (items.isEmpty()) {
            item {
                Group("还没有扩展", palette) {
                    EmptyHint(
                        "本机没有任何已装扩展。扩展市场装一个之后这里会出现可启停的条目。",
                        palette,
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        items(items, key = { it.id }) { e ->
            ExtCard(
                item = e,
                remoteVersion = updates[e.id],
                busy = busy,
                palette = palette,
                onToggle = toggle@ { on ->
                    if (busy.active) return@toggle
                    busy = AdminBusy(ACT_TOGGLE, e.name)
                    notice = AdminNotice.None
                    scope.launch {
                        MinimalAdmin.setExtensionEnabled(seam, e.id, on).onEachOrNotice(
                            onError = { notice = it },
                            onOk = { needRestart ->
                                // 返回值就是宿主算好的答案，**不要**再判一次（契约第三节硬约定 3）
                                notice = if (needRestart) {
                                    AdminNotice.ok(
                                        (if (on) "已启用" else "已停用") + " " + e.name + "：需重启才生效",
                                    )
                                } else {
                                    AdminNotice.ok((if (on) "已启用" else "已停用") + " " + e.name)
                                }
                                reload++
                            },
                        )
                        busy = AdminBusy.Idle
                    }
                },
                onUpdate = update@ {
                    if (busy.active) return@update
                    busy = AdminBusy(ACT_UPDATE, e.name)
                    notice = AdminNotice.None
                    scope.launch {
                        MinimalAdmin.installExtension(seam, e.id).onEachOrNotice(
                            onError = { notice = it },
                            onOk = { v ->
                                notice = AdminNotice.ok(e.name + " 已更新到 v" + v + "，需重启生效")
                                updates = updates - e.id
                                reload++
                            },
                        )
                        busy = AdminBusy.Idle
                    }
                },
                onUninstall = uninstall@ {
                    if (busy.active) return@uninstall
                    busy = AdminBusy(ACT_UNINSTALL, e.name)
                    notice = AdminNotice.None
                    scope.launch {
                        MinimalAdmin.uninstallExtension(seam, e.id).onEachOrNotice(
                            onError = { notice = it },
                            onOk = { removed ->
                                notice = if (removed) AdminNotice.ok("已卸载 " + e.name)
                                else AdminNotice.ok(e.name + " 的目录已不存在，无需卸载")
                                reload++
                            },
                        )
                        busy = AdminBusy.Idle
                    }
                },
            )
            Spacer(Modifier.height(8.dp))
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

private const val ACT_CHECK = "检查更新"
private const val ACT_TOGGLE = "启停"
private const val ACT_UPDATE = "更新"
private const val ACT_UNINSTALL = "卸载"

@Composable
private fun ExtCard(
    item: ExtAdminItem,
    remoteVersion: String?,
    busy: AdminBusy,
    palette: MinimalPalette,
    onToggle: (Boolean) -> Unit,
    onUpdate: () -> Unit,
    onUninstall: () -> Unit,
) {
    Group(item.name, palette) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "v" + item.version,
                color = palette.secondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.width(8.dp))
            Tag(if (item.enabled) "已启用" else "已停用", palette, accent = item.enabled)
            if (item.needsRestart) {
                Spacer(Modifier.width(6.dp))
                // 判据来自宿主（ExtAdminItem.needsRestart），壳里**不判**。
                Tag("待重启", palette, accent = false, warn = true)
            }
            if (!item.hasCode) {
                Spacer(Modifier.width(6.dp))
                Tag("纯声明", palette, accent = false)
            }
            Spacer(Modifier.weight(1f))
            Switch(
                checked = item.enabled,
                onCheckedChange = onToggle,
                enabled = !busy.active,
            )
        }
        if (item.description.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                item.description,
                color = palette.body,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (item.declaredCaps.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                item.declaredCaps.joinToString(" · "),
                color = palette.secondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (remoteVersion != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.version + " → " + remoteVersion,
                    color = palette.logContent,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.width(10.dp))
                PillButton(
                    if (busy.action == ACT_UPDATE && busy.detail == item.name) "更新中…" else "更新",
                    palette,
                    true,
                ) { onUpdate() }
            }
        }
        Spacer(Modifier.height(8.dp))
        ActionRow {
            // 目录不存在 = 损坏条目（manifest 还在、目录被外部删了）。这种条目宿主也卸不掉，
            // 所以按钮仍然给 —— uninstallExtension 返回 false 时如实说「无需卸载」，不谎报成功。
            PillButton(
                if (busy.action == ACT_UNINSTALL && busy.detail == item.name) "卸载中…" else "卸载",
                palette,
                false,
            ) { onUninstall() }
        }
    }
}

// ── 用户脚本管理 ─────────────────────────────────────────────────────────

@Composable
internal fun ScriptsPage(palette: MinimalPalette) {
    val scope = rememberCoroutineScope()
    var availability by remember { mutableStateOf<MinimalAdmin.Availability?>(null) }
    var items by remember { mutableStateOf<List<ScriptAdminItem>>(emptyList()) }
    var busy by remember { mutableStateOf(AdminBusy.Idle) }
    var notice by remember { mutableStateOf(AdminNotice.None) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        val a = MinimalAdmin.availability()
        availability = a
        if (a is MinimalAdmin.Availability.Ready) {
            MinimalAdmin.listScripts(a.seam).onEachOrNotice(
                onError = { notice = it },
                onOk = { items = it },
            )
        }
    }

    val state = availability
    if (state == null) {
        LoadingPane(palette)
        return
    }
    if (state is MinimalAdmin.Availability.Unavailable) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            AdminUnavailable(state.hostVersion, palette, "用户脚本")
            Spacer(Modifier.height(24.dp))
        }
        return
    }
    val seam: AdminSeam = (state as MinimalAdmin.Availability.Ready).seam

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "用户脚本 · " + items.count { it.enabled } + "/" + items.size + " 启用",
                color = palette.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            PillButton("刷新", palette, false) { reload++ }
        }
        Spacer(Modifier.height(8.dp))
        NoticeLine(notice, palette)
        Spacer(Modifier.height(6.dp))

        if (items.isEmpty()) {
            EmptyHint(
                "还没有安装用户脚本。脚本装好之后这里可以直接启停、更新与卸载。",
                palette,
            )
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
                        if (s.runAt.isNotBlank()) {
                            Tag(s.runAt, palette, accent = false)
                            Spacer(Modifier.width(6.dp))
                        }
                        Spacer(Modifier.weight(1f))
                        Switch(
                            checked = s.enabled,
                            onCheckedChange = sw@ { on ->
                                if (busy.active) return@sw
                                busy = AdminBusy(ACT_TOGGLE, s.title)
                                scope.launch {
                                    MinimalAdmin.setScriptEnabled(seam, s.id, on).onEachOrNotice(
                                        onError = { notice = it },
                                        onOk = {
                                            notice = AdminNotice.ok(
                                                (if (on) "已启用 " else "已停用 ") + s.title,
                                            )
                                            reload++
                                        },
                                    )
                                    busy = AdminBusy.Idle
                                }
                            },
                            enabled = !busy.active,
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
                    // source 为 null 说明是从文件导入的、没有来源地址。这**不等于**不能更新：
                    // 脚本自身的 @updateURL/@downloadURL 优先（契约里 ScriptAdminItem.source 的说明）。
                    if (s.source.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "从文件导入，没有记录的来源地址；若脚本自带 @updateURL 仍可更新。",
                            color = palette.secondary,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    ActionRow {
                        PillButton(
                            if (busy.action == ACT_UPDATE && busy.detail == s.title) "更新中…" else "更新",
                            palette,
                            false,
                        ) {
                            if (busy.active) return@PillButton
                            busy = AdminBusy(ACT_UPDATE, s.title)
                            scope.launch {
                                MinimalAdmin.updateScript(seam, s.id).onEachOrNotice(
                                    onError = { notice = it },
                                    onOk = { r ->
                                        // 四种结果分开说：合成一个「失败」用户不知道下一步该做什么
                                        notice = when (r) {
                                            ScriptUpdateResult.UPDATED ->
                                                AdminNotice.ok(s.title + " 已更新")
                                            ScriptUpdateResult.UP_TO_DATE ->
                                                AdminNotice.ok(s.title + " 已是最新")
                                            ScriptUpdateResult.NO_SOURCE ->
                                                AdminNotice.fail(
                                                    s.title + " 没有更新来源（无 @updateURL 且无记录地址）",
                                                )
                                            ScriptUpdateResult.FETCH_FAILED ->
                                                AdminNotice.fail(s.title + " 拉取失败，检查网络后重试")
                                        }
                                        if (r == ScriptUpdateResult.UPDATED) reload++
                                    },
                                )
                                busy = AdminBusy.Idle
                            }
                        }
                        PillButton(
                            if (busy.action == ACT_UNINSTALL && busy.detail == s.title) "卸载中…" else "卸载",
                            palette,
                            false,
                        ) {
                            if (busy.active) return@PillButton
                            busy = AdminBusy(ACT_UNINSTALL, s.title)
                            scope.launch {
                                MinimalAdmin.uninstallScript(seam, s.id).onEachOrNotice(
                                    onError = { notice = it },
                                    onOk = {
                                        notice = AdminNotice.ok("已卸载 " + s.title)
                                        reload++
                                    },
                                )
                                busy = AdminBusy.Idle
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

// ── 容器内插件管理 ──────────────────────────────────────────────────────

@Composable
internal fun PluginsPage(palette: MinimalPalette) {
    val scope = rememberCoroutineScope()
    var availability by remember { mutableStateOf<MinimalAdmin.Availability?>(null) }
    var items by remember { mutableStateOf<List<PluginAdminItem>>(emptyList()) }
    var busy by remember { mutableStateOf(AdminBusy.Idle) }
    var notice by remember { mutableStateOf(AdminNotice.None) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        val a = MinimalAdmin.availability()
        availability = a
        if (a is MinimalAdmin.Availability.Ready) {
            MinimalAdmin.listPlugins(a.seam).onEachOrNotice(
                onError = { notice = it },
                onOk = { items = it },
            )
        }
    }

    val state = availability
    if (state == null) {
        LoadingPane(palette)
        return
    }
    if (state is MinimalAdmin.Availability.Unavailable) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            AdminUnavailable(state.hostVersion, palette, "插件管理")
            Spacer(Modifier.height(24.dp))
        }
        return
    }
    val seam: AdminSeam = (state as MinimalAdmin.Availability.Ready).seam

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "DSH 插件 · " + items.count { it.declared } + " 生效",
                color = palette.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            PillButton("刷新", palette, false) { reload++ }
        }
        Spacer(Modifier.height(8.dp))
        NoticeLine(notice, palette)
        Spacer(Modifier.height(6.dp))

        if (items.isEmpty()) {
            EmptyHint(
                "读不到插件清单。运行时没装、或容器里还没建 profile 时就是这样 —— " +
                    "先让服务跑起来再来。",
                palette,
            )
            Spacer(Modifier.height(24.dp))
            return@Column
        }

        LazyColumn(Modifier.fillMaxSize()) {
            items(items, key = { it.name }) { p ->
                Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                p.name,
                                color = palette.title,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = buildString {
                                if (p.version.isNotBlank()) append(p.version)
                                p.weeklyDownloads?.let {
                                    if (isNotEmpty()) append(" · ")
                                    append("周下载 ").append(it)
                                }
                                p.stars?.let {
                                    if (isNotEmpty()) append(" · ")
                                    append("★ ").append(it)
                                }
                            }
                            if (meta.isNotBlank()) {
                                Text(meta, color = palette.secondary, fontSize = 10.sp)
                            }
                        }
                        // 装了 ≠ 生效：只有进了 dsh.profile.bundles 的才会被 dsh 加载。
                        Tag(if (p.declared) "生效" else "未声明", palette, accent = p.declared)
                    }
                    Spacer(Modifier.height(6.dp))
                    ActionRow {
                        val latest = p.latestVersion
                        if (latest != null) {
                            PillButton(
                                if (busy.action == ACT_UPDATE && busy.detail == p.name) "更新中…"
                                else "更新到 " + latest,
                                palette,
                                true,
                            ) {
                                if (busy.active) return@PillButton
                                busy = AdminBusy(ACT_UPDATE, p.name)
                                scope.launch {
                                    MinimalAdmin.installPlugin(seam, p.name, latest).onEachOrNotice(
                                        onError = { notice = it },
                                        onOk = { v ->
                                            notice = AdminNotice.ok(p.name + " 已更新到 " + v)
                                            reload++
                                        },
                                    )
                                    busy = AdminBusy.Idle
                                }
                            }
                        }
                        PillButton(
                            if (busy.action == ACT_UNINSTALL && busy.detail == p.name) "卸载中…" else "卸载",
                            palette,
                            false,
                        ) {
                            if (busy.active) return@PillButton
                            busy = AdminBusy(ACT_UNINSTALL, p.name)
                            scope.launch {
                                MinimalAdmin.uninstallPlugin(seam, p.name).onEachOrNotice(
                                    onError = { notice = it },
                                    onOk = { ok ->
                                        notice = if (ok) AdminNotice.ok("已卸载 " + p.name)
                                        else AdminNotice.fail(p.name + " 卸载失败")
                                        reload++
                                    },
                                )
                                busy = AdminBusy.Idle
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

// ── 完整设置页 ──────────────────────────────────────────────────────────

/**
 * 完整设置页：端口 / 运行时 / 镜像源 / 浏览器模式 / WebView 调试 / 备份 / 外观。
 *
 * ## 每一项都是「读宿主真值 → 写回宿主」
 *
 * 值全部经 [me.bmax.apatch.dsh.ext.seam.SettingsSeam]，键全部来自 [SettingsKeys]，
 * 不硬编码字符串。**没有**一项是写进壳自己的 prefs —— 那会造出「壳里改了、宿主不知道」
 * 的第二份事实。
 *
 * ## 宿主没登记的键要如实说
 *
 * `typeOf(key) == null` 表示宿主没开放这一项（3.5.0 的 HostSettingsSeam 就没登记
 * `WEBVIEW_DEBUG`）。这时控件必须**禁用并说明**，而不是画一个能点、点了抛异常的开关 ——
 * 后者是「改不动的假开关」，比没有更糟。
 */
@Composable
internal fun SettingsPage(palette: MinimalPalette, shellHost: me.bmax.apatch.dsh.ext.ShellHost) {
    val scope = rememberCoroutineScope()
    var availability by remember { mutableStateOf<MinimalAdmin.Availability?>(null) }
    var notice by remember { mutableStateOf(AdminNotice.None) }
    var reload by remember { mutableIntStateOf(0) }

    // reload 在写成功后自增：宿主可能换了 admin 实例（进程级重建），重取一次最省事。
    LaunchedEffect(reload) { availability = MinimalAdmin.availability() }

    val state = availability
    if (state == null) {
        LoadingPane(palette)
        return
    }
    if (state is MinimalAdmin.Availability.Unavailable) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            AdminUnavailable(state.hostVersion, palette, "完整设置")
            Spacer(Modifier.height(12.dp))
            // 壳自己的显示偏好不依赖宿主，宿主没给 AdminSeam 时仍然可调 ——
            // 否则旧宿主上用户连「关掉悬浮按钮」都做不到。
            MinimalConfigContent(palette)
            Spacer(Modifier.height(24.dp))
        }
        return
    }
    val seam: AdminSeam = (state as MinimalAdmin.Availability.Ready).seam

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
    ) {
        NoticeLine(notice, palette)

        // ── 服务 ──
        PortSection(seam, palette, notice = { notice = it }, onWritten = { reload++ })

        Spacer(Modifier.height(12.dp))

        // ── 运行时与镜像源 ──
        RuntimeSection(seam, palette, notice = { notice = it }, onWritten = { reload++ })

        Spacer(Modifier.height(12.dp))

        // ── 浏览器与调试 ──
        BrowserSection(seam, palette, notice = { notice = it }, onWritten = { reload++ })

        Spacer(Modifier.height(12.dp))

        // ── 外观 ──
        AppearanceSection(seam, palette, notice = { notice = it }, onWritten = { reload++ })

        Spacer(Modifier.height(12.dp))

        // ── 备份 ──
        BackupSection(palette, notice = { notice = it })

        Spacer(Modifier.height(12.dp))

        // ── 壳自己的显示偏好（本地，不经宿主） ──
        MinimalConfigContent(palette)

        Spacer(Modifier.height(12.dp))
        Group("关于", palette) {
            InfoRow("扩展版本", MinimalShellExtension.VERSION, palette)
            InfoRow(
                "运行时",
                runCatching { shellHost.runtimeSummary() }.getOrNull()
                    ?.let { if (it.running) "运行中 · 端口 " + it.port else "未运行" } ?: "—",
                palette,
            )
            Spacer(Modifier.height(10.dp))
            PillButton("切回宿主默认界面", palette, false) {
                runCatching { shellHost.resetToDefaultShell() }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** 端口：写前校验范围（契约给了 1024..65535，而 set 只校验类型）。 */
@Composable
private fun PortSection(
    seam: AdminSeam,
    palette: MinimalPalette,
    notice: (AdminNotice) -> Unit,
    onWritten: () -> Unit,
) {
    val current = remember { MinimalAdmin.readSetting(seam, SettingsKeys.PORT) }
    var text by remember { mutableStateOf(current.asInt(0).takeIf { it > 0 }?.toString() ?: "") }

    Group("服务端口", palette, subtitle = "改完需要重启服务才生效。范围 " +
        MinimalAdmin.PORT_MIN + ".." + MinimalAdmin.PORT_MAX) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.filter { c -> c.isDigit() }.take(5) },
            singleLine = true,
            label = { Text("端口", fontSize = 12.sp) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        ActionRow {
            PillButton("保存", palette, true) {
                val port = text.toIntOrNull()
                MinimalAdmin.writeSetting(seam, SettingsKeys.PORT, port).fold(
                    onSuccess = {
                        notice(AdminNotice.ok("端口已写入 " + port))
                        onWritten()
                    },
                    onFailure = { notice(AdminNotice.ofFailure(it)) },
                )
            }
        }
    }
}

/** 运行时版本与镜像源。 */
@Composable
private fun RuntimeSection(
    seam: AdminSeam,
    palette: MinimalPalette,
    notice: (AdminNotice) -> Unit,
    onWritten: () -> Unit,
) {
    val ver = remember { MinimalAdmin.readSetting(seam, SettingsKeys.RUNTIME_VERSION) }
    val mirror = remember { MinimalAdmin.readSetting(seam, SettingsKeys.MIRRORS) }
    var verText by remember { mutableStateOf(ver.asString("")) }

    Group(
        "运行时",
        palette,
        subtitle = "版本留空 = 用内置默认。" + if (ver.type == null) "宿主未开放该键。" else "",
    ) {
        OutlinedTextField(
            value = verText,
            onValueChange = { verText = it },
            singleLine = true,
            enabled = ver.type != null,
            label = { Text("运行时版本", fontSize = 12.sp) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        ActionRow {
            PillButton("保存", palette, false) {
                MinimalAdmin.writeSetting(
                    seam,
                    SettingsKeys.RUNTIME_VERSION,
                    verText.trim(),
                ).fold(
                    onSuccess = {
                        notice(AdminNotice.ok("运行时版本已写入"))
                        onWritten()
                    },
                    onFailure = { notice(AdminNotice.ofFailure(it)) },
                )
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    Group(
        "下载源",
        palette,
        subtitle = "与宿主设置页共用同一个键。" + if (mirror.type == null) "宿主未开放该键。" else "",
    ) {
        // 线路 id 抄自宿主的 DshSource 常量（那边是唯一事实来源；这里只做展示用候选）。
        val sources = listOf(
            "auto" to "自动测速",
            "github" to "直连 GitHub",
            "ghproxy_main" to "gh-proxy 主站",
            "ghproxy_v4" to "gh-proxy v4",
            "ghproxy_cdn" to "gh-proxy CDN",
            "ghproxy_cf" to "gh-proxy CF",
            "ghproxy_axisnow" to "gh-proxy AxisNow",
        )
        val selected = mirror.asString("")
        Column {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((id, label) in sources.take(4)) {
                    Chip(label, selected == id, palette) chip@{
                        if (mirror.type == null) {
                            notice(AdminNotice.fail("宿主未开放下载源设置"))
                            return@chip
                        }
                        MinimalAdmin.writeSetting(seam, SettingsKeys.MIRRORS, id).fold(
                            onSuccess = {
                                notice(AdminNotice.ok("下载源已设为 " + label))
                                onWritten()
                            },
                            onFailure = { notice(AdminNotice.ofFailure(it)) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((id, label) in sources.drop(4)) {
                    Chip(label, selected == id, palette) chip@{
                        if (mirror.type == null) {
                            notice(AdminNotice.fail("宿主未开放下载源设置"))
                            return@chip
                        }
                        MinimalAdmin.writeSetting(seam, SettingsKeys.MIRRORS, id).fold(
                            onSuccess = {
                                notice(AdminNotice.ok("下载源已设为 " + label))
                                onWritten()
                            },
                            onFailure = { notice(AdminNotice.ofFailure(it)) },
                        )
                    }
                }
            }
        }
    }
}

/** 浏览器模式与 WebView 调试通道。 */
@Composable
private fun BrowserSection(
    seam: AdminSeam,
    palette: MinimalPalette,
    notice: (AdminNotice) -> Unit,
    onWritten: () -> Unit,
) {
    val browser = remember { MinimalAdmin.readSetting(seam, SettingsKeys.BROWSER_MODE) }
    val debug = remember { MinimalAdmin.readSetting(seam, SettingsKeys.WEBVIEW_DEBUG) }

    Group("浏览器", palette) {
        ToggleRow(
            "浏览器模式",
            "允许 WebView 在应用内加载外部站点。扩展若声明 host:browser-mode，这一项会被强制打开。",
            browser.asBool(false),
            palette,
            enabled = browser.type != null,
        ) { on ->
            MinimalAdmin.writeSetting(seam, SettingsKeys.BROWSER_MODE, on).fold(
                onSuccess = {
                    notice(AdminNotice.ok(if (on) "已开启浏览器模式" else "已关闭浏览器模式"))
                    onWritten()
                },
                onFailure = { notice(AdminNotice.ofFailure(it)) },
            )
        }

        // 调试通道由「已启用的扩展声明了 host:webview-debug」推导（宿主的 ExtensionCaps），
        // 不是用户开关。宿主 3.5.0 的 HostSettingsSeam 也没登记这个键（typeOf == null），
        // 所以这里**只读展示**，并说明它由什么决定 —— 画一个点不动的开关会让人以为坏了。
        ToggleRow(
            "WebView 调试通道",
            if (debug.type == null) {
                "由已启用扩展的 host:webview-debug 声明推导，宿主未开放直接写入。"
            } else {
                "改动后 CDP 桥随之启停。"
            },
            debug.asBool(false),
            palette,
            enabled = debug.type != null,
        ) { on ->
            MinimalAdmin.writeSetting(seam, SettingsKeys.WEBVIEW_DEBUG, on).fold(
                onSuccess = {
                    notice(AdminNotice.ok("调试通道已" + (if (on) "开启" else "关闭")))
                    onWritten()
                },
                onFailure = { notice(AdminNotice.ofFailure(it)) },
            )
        }
    }
}

/** 外观：主题模式（Int 0/1/2）与动态取色。 */
@Composable
private fun AppearanceSection(
    seam: AdminSeam,
    palette: MinimalPalette,
    notice: (AdminNotice) -> Unit,
    onWritten: () -> Unit,
) {
    val theme = remember { MinimalAdmin.readSetting(seam, SettingsKeys.THEME_MODE) }
    val dynamic = remember { MinimalAdmin.readSetting(seam, SettingsKeys.DYNAMIC_COLOR) }
    val mode = theme.asInt(-1)

    Group("外观", palette, subtitle = "与宿主设置页共用同一份值。") {
        Label("主题模式", palette)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "跟随系统", 1 to "浅色", 2 to "深色").forEach { (v, label) ->
                Chip(label, mode == v, palette) chip@{
                    if (theme.type != SettingsType.INT) {
                        notice(AdminNotice.fail("宿主未开放主题模式设置"))
                        return@chip
                    }
                    MinimalAdmin.writeSetting(seam, SettingsKeys.THEME_MODE, v).fold(
                        onSuccess = {
                            notice(AdminNotice.ok("主题已设为" + label))
                            onWritten()
                        },
                        onFailure = { notice(AdminNotice.ofFailure(it)) },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        ToggleRow(
            "动态取色",
            "从壁纸取主色（需要系统支持）。",
            dynamic.asBool(false),
            palette,
            enabled = dynamic.type != null,
        ) { on ->
            MinimalAdmin.writeSetting(seam, SettingsKeys.DYNAMIC_COLOR, on).fold(
                onSuccess = {
                    notice(AdminNotice.ok("动态取色已" + (if (on) "开启" else "关闭")))
                    onWritten()
                },
                onFailure = { notice(AdminNotice.ofFailure(it)) },
            )
        }
    }
}

/**
 * 备份与恢复。
 *
 * 走 [me.bmax.apatch.dsh.ext.seam.BackupSeam]（壳里本来就能拿到），不是 AdminSeam ——
 * 备份从来不是「管理页专用」能力。导出的归档路径要**显示出来**：扩展拿不到文件选择器，
 * 用户需要知道去哪儿取那个文件。
 */
@Composable
private fun BackupSection(
    palette: MinimalPalette,
    notice: (AdminNotice) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Group(
        "备份",
        palette,
        subtitle = "导出 DSH 侧配置为加密归档（不含会话记录）。密码为空时不导出。",
    ) {
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            singleLine = true,
            label = { Text("加密密码", fontSize = 12.sp) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        ActionRow {
            PillButton(if (busy) "导出中…" else "导出", palette, false) {
                if (busy) return@PillButton
                if (password.isEmpty()) {
                    notice(AdminNotice.fail("请先设置密码：空密码不加密，宿主会拒绝导出"))
                    return@PillButton
                }
                busy = true
                scope.launch {
                    // BackupSeam 是同步阻塞实现（见 HostBackupSeam 的 KDoc），必须切 IO
                    val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching {
                            me.bmax.apatch.dsh.ext.seam.SeamRegistry.backup()
                                .exportConfig(password)
                        }.getOrNull()
                    }
                    busy = false
                    notice(
                        if (file != null) {
                            AdminNotice.ok("已导出：" + file.absolutePath)
                        } else {
                            AdminNotice.fail("导出失败（密码为空、配置为空或写盘失败）")
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "恢复走宿主设置页：它带完整预检与冲突确认，壳里做同一件事会少一道确认。",
            color = palette.secondary,
            fontSize = 10.sp,
            lineHeight = 14.sp,
        )
    }
}
