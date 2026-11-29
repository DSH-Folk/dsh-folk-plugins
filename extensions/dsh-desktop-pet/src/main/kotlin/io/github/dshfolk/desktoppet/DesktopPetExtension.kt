package io.github.dshfolk.desktoppet

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import me.bmax.apatch.dsh.ext.DshExtension
import me.bmax.apatch.dsh.ext.DshExtensionHost
import me.bmax.apatch.dsh.ext.ExtensionUiRegistry

/**
 * 桌宠扩展。
 *
 * ## 三档显示位置
 *
 * | 档位 | 实现 | 权限 | 可见范围 |
 * |---|---|---|---|
 * | [PetDisplay.WEBUI] | Slot.WEBUI_OVERLAY | 无 | 仅 dsh 网页内 |
 * | [PetDisplay.HOST] | Slot.HOME_CARD 所在的宿主层 | 无 | 宿主 App 内 |
 * | [PetDisplay.OVERLAY] | UiSeam.showGlobalOverlay | 悬浮窗权限 | 任何应用之上 |
 *
 * 前两档都是往宿主窗口里插内容，不需要权限，但离开 App 就看不见；
 * 第三档是独立系统窗口，能盖在别的应用上，代价是要用户去系统设置里授权。
 *
 * **为什么三档都要有**：只做全局悬浮窗的话，不愿意给权限的用户就完全用不了；
 * 只做前两档的话，"桌宠"这个名字就名不副实（离开 App 就没了）。
 *
 * ## 全局悬浮窗的生命周期
 *
 * 由宿主托管（UiSeam.showGlobalOverlay → GlobalOverlayHost）。扩展被停用、
 * 卸载、或安全模式熔断时，宿主自动摘掉窗口 —— 所以这里**不需要**在 onUnload 里
 * 手动清理，也不该自己起 Service（那会多出一条常驻通知）。
 */
/** 桌宠能出现的位置（与 [PetDisplay] 对应，但语义是"这个槽位代表哪种位置"）。 */
enum class PetSlot { WEBUI, HOST }

/**
 * 换图的公共入口：拉起系统图片选择器，选完处理并落盘。
 *
 * 做成一个 remember 出来的 lambda 而不是各调用点各写一遍 —— 桌宠有三个显示位置
 * （两个槽位 + 悬浮窗），三份重复代码迟早会有两份忘了处理失败分支。
 */
@Composable
fun rememberPetImagePicker(host: DshExtensionHost): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult   // 用户取消
        val store = PetConfigHolder.store() ?: return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val ok = PetImageStore.importFrom(context, uri, store.petImageFile())
            withContext(Dispatchers.Main) {
                if (ok) {
                    PetConfigHolder.bumpImageRevision()
                } else {
                    host.log("换图失败：图片无法解码（可能是格式不支持或文件已损坏）")
                }
            }
        }
    }
    return { runCatching { launcher.launch("image/*") } }
}

/**
 * 按当前配置构造 AI 客户端；没配好就返回 null（调用方一律回退预设词库）。
 *
 * 每次调用都新建：PetAiClient 只持有四个不可变字段，复用没有收益，而缓存
 * 会让"用户刚改了 Base URL / Key"这种情况继续用旧值。
 */
internal fun buildAiClient(host: DshExtensionHost, config: PetConfig): PetAiClient? {
    if (config.speechMode != PetSpeechMode.AI) return null
    val key = PetConfigHolder.store()?.apiKey.orEmpty()
    if (key.isBlank() || config.aiBaseUrl.isBlank() || config.aiModel.isBlank()) return null
    return PetAiClient(
        baseUrl = config.aiBaseUrl,
        apiKey = key,
        model = config.aiModel,
        systemPrompt = config.aiSystemPrompt,
    )
}

class DesktopPetExtension : DshExtension {

    override fun onLoad(host: DshExtensionHost) {
        PetConfigHolder.attach(host)

        // WebUI 内浮动：宿主给网页留的覆盖槽位。
        // INSERT_AFTER 而不是 REPLACE —— 这个槽位可能还有别的扩展在用。
        ExtensionUiRegistry.registerSlot(
            host.id,
            ExtensionUiRegistry.Slot.WEBUI_OVERLAY,
            ExtensionUiRegistry.SlotOp.INSERT_AFTER,
        ) { modifier ->
            PetSlotContent(host, PetSlot.WEBUI, modifier)
        }

        // 宿主界面内：插到应用内叠加层。与 WEBUI 槽位互不冲突 —— 两者都注册着，
        // 但 [PetSlotContent] 会按当前配置决定画不画，所以不会同时出现两只。
        ExtensionUiRegistry.registerSlot(
            host.id,
            ExtensionUiRegistry.Slot.HOME_CARD,
            ExtensionUiRegistry.SlotOp.INSERT_AFTER,
        ) { modifier ->
            PetSlotContent(host, PetSlot.HOST, modifier)
        }

        ExtensionUiRegistry.registerConfigPanel(host.id, "桌宠") {
            PetConfigPanel(
                onDisplayChanged = {
                    // 用户切了显示档位：立刻按新档位挂/摘悬浮窗，
                    // 不必等他退出设置页再重进。
                    syncGlobalOverlay(host)
                },
                // 名字的存取归 PetNameHolder（它需要 host 拿 prefs），面板只管显示与输入。
                currentName = PetNameHolder.current(host),
                onRename = { name ->
                    PetNameHolder.set(host, name)
                    // 改完立刻让悬浮窗上的称呼跟着变 —— 否则用户输入完看不到任何反馈，
                    // 会以为没生效（与动作条那条「必须把新名字说出来」同一个道理）。
                    syncGlobalOverlay(host)
                },
            )
        }

        // 全局悬浮窗：按当前配置决定要不要挂。
        syncGlobalOverlay(host)

        host.log("桌宠已加载")
    }

    /**
     * 卸载时的清理。
     *
     * 全局悬浮窗**不在这里摘** —— 宿主在 ExtensionEngine.unload 里按 ownerId
     * 统一摘（GlobalOverlayHost.hideAllOf）。这里再摘一次是多余的，而且不可靠：
     * 安全模式熔断时扩展的 onUnload 根本不会被调用（它压根没加载）。
     */
    override fun onUnload() {
    }

    /**
     * 按配置挂载/摘除全局悬浮窗。
     *
     * 在 onLoad 与配置面板保存后各调一次。做成幂等的：重复调用不会叠窗
     * （show 内部先 hide 同 owner）。
     */
    fun syncGlobalOverlay(host: DshExtensionHost) {
        val config = PetConfigHolder.read()
        val ui = host.seam.ui
        if (config.display != PetDisplay.OVERLAY) {
            runCatching { ui.hideGlobalOverlay(host.id) }
            return
        }
        if (!ui.hasOverlayPermission()) {
            // 没权限时不挂，也不弹窗打扰 —— 用户在配置面板里能看到引导按钮。
            // 这里静默是刻意的：启动时弹一个"请授权"对只想用网页内的用户是骚扰。
            host.log("桌宠：选择了全局悬浮窗但未授权，暂不显示")
            return
        }
        runCatching {
            ui.showGlobalOverlay(host.id) { modifier ->
                GlobalPetContent(host, modifier)
            }
        }
    }
}

/**
 * 全局悬浮窗里的内容。
 *
 * 与槽位内容的区别：悬浮窗是独立窗口，**没有**宿主的主题上下文，所以要自己
 * 处理尺寸（不能 fillMaxSize —— 那会撑满整个屏幕并挡住所有点击）。
 */
@Composable
private fun GlobalPetContent(host: DshExtensionHost, modifier: Modifier) {
    // 用可观察状态读配置：用户在面板里改了透明度/尺寸/台词来源后会立刻重组。
    val config = PetConfigHolder.read()
    val lexicon = remember { loadLexicon(host) }
    // 与槽位内容同一套：名字必须是可观察状态，否则点「改名」后称呼不会变。
    var name by remember(host) { mutableStateOf(PetNameHolder.current(host)) }
    val pickImage = rememberPetImagePicker(host)

    // 悬浮窗只包住桌宠本身：Box 不 fillMaxSize，让 WRAP_CONTENT 生效。
    Box(modifier) {
        DesktopPet(
            config = config,
            lexicon = lexicon,
            petName = name,
            aiClient = { buildAiClient(host, config) },
            onChangeImage = pickImage,
            onChangeName = {
                val next = PetNameHolder.cycle(host)
                name = next
                next
            },
            modifier = Modifier,
        )
    }
}

/**
 * 槽位内容（WEBUI / HOST 两档共用）。
 *
 * 为什么共用：两档的区别只在宿主把它放在哪个槽位，宠物本身的画法一样。
 * 做成两个组件会让"改一处忘另一处"变成必然。
 */
@Composable
fun PetSlotContent(host: DshExtensionHost, slot: PetSlot, modifier: Modifier) {
    // 用可观察状态读配置：用户在面板里改档位/透明度/尺寸后会**立刻**重组，
    // 不需要重启。第一版用 remember { read() } 取快照，改完没反应。
    val config = PetConfigHolder.read()

    // 每个槽位只响应对应的档位。
    //
    // 不区分的话两个槽位会同时画（用户在 WebUI 里看到两只叠在一起的桌宠）。
    // 判断依据是"这个槽位代表哪种显示位置"，而不是"当前配置是哪个" ——
    // 后者会让两个槽位都认为自己该画。
    val matches = when (slot) {
        PetSlot.WEBUI -> config.display == PetDisplay.WEBUI
        PetSlot.HOST -> config.display == PetDisplay.HOST
    }
    if (!matches) return

    val lexicon = remember { loadLexicon(host) }
    // 名字用可观察的本地状态：动作条点「改名」后必须立刻重组，否则称呼要等
    // 下次进页面才变。PetNameHolder 只管持久化，不提供可观察性。
    var name by remember(host) { mutableStateOf(PetNameHolder.current(host)) }
    val runtime = host.seam.runtime
    val pickImage = rememberPetImagePicker(host)

    // 状态联动：容器启动/就绪时冒一句。
    // 用 RuntimeSeam.observe 而不是 EventSeam —— 后者在 3.0.10 之前从未 emit 过，
    // 而 observe 是纯本地的 StateFlow 订阅，不依赖宿主是否记得发事件。
    var runtimeBubble by remember { mutableStateOf<String?>(null) }
    DisposableEffect(config.reactToRuntime) {
        if (!config.reactToRuntime) return@DisposableEffect onDispose { }
        var lastRunning: Boolean? = null
        val unsubscribe = runtime.observe { s ->
            val prev = lastRunning
            lastRunning = s.running
            if (prev == null) return@observe
            if (prev != s.running) {
                runtimeBubble = if (s.running) "容器起来了。" else "容器停了。"
            }
        }
        onDispose { unsubscribe() }
    }

    // 宿主状态那句话 4 秒后自动消失（与原版 showBubble 的默认时长一致）。
    LaunchedEffect(runtimeBubble) {
        if (runtimeBubble != null) {
            delay(4000)
            runtimeBubble = null
        }
    }

    Box(modifier.fillMaxSize()) {
        DesktopPet(
            config = config,
            lexicon = lexicon,
            petName = name,
            aiClient = { buildAiClient(host, config) },
            onChangeImage = pickImage,
            onChangeName = {
                val next = PetNameHolder.cycle(host)
                name = next
                next
            },
            // 宿主状态联动的那句话走独立字段：它不属于词库场景，也不该占用 AI 台词池。
            // 两条来源塞进同一个字段会出现"容器启动的提示把抚摸的台词顶掉"这种竞态。
            noticeBubble = runtimeBubble,
            modifier = Modifier,
        )
    }
}

/** 读词库：用户导入过就用合并后的，否则用内置。 */
private fun loadLexicon(host: DshExtensionHost): PetLexicon {
    val store = PetConfigHolder.store() ?: return PetLexicon.DEFAULT
    val file = store.lexiconFile()
    if (!file.isFile) return PetLexicon.DEFAULT
    val text = runCatching { file.readText() }.getOrNull() ?: return PetLexicon.DEFAULT
    return PetLexicon.merge(PetLexicon.fromJson(text))
}
