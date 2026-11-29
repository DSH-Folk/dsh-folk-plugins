package io.github.dshfolk.desktoppet

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/** 聊天记录里的一条。 */
internal data class PetChatMessage(val fromUser: Boolean, val text: String)

/**
 * 桌宠的运行时状态：气泡、粒子、聊天、AI 台词池。
 *
 * ## 为什么单独一个类，而不是全塞进 DesktopPet 的 remember
 *
 * 这些状态有**生命周期**（气泡几秒后消失、粒子 1.15s 后清空、台词池要跨
 * 多次点击累积），而且要和协程绑定。写在 Composable 里的话，每次重组都会
 * 重新申请一批 remember 槽位，清理逻辑只能散在 LaunchedEffect 里；
 * 抽出来之后，"什么时候说话、什么时候收粒子"只有一处定义。
 *
 * ## 台词池 1:1 复刻原版的 nextLine / fillPool（client.js:505-536）
 *
 * - 每次点击**立刻**从池里取一句（池里有就秒回，不联网）；
 * - 取走后**后台静默补货**（池里少于 2 句才补，且同一场景同时只有一个请求）；
 * - 池空 / 模型不可用时**回退预设词库** —— 所以桌宠永远不会因为接口挂了而哑掉。
 *
 * 这与"每次点击都同步等 AI"有本质区别：后者会让抚摸之后先卡 1~3 秒才有反应。
 *
 * 三个 lambda（presetOnly / nameProvider / aiClient）都是**每次用时才求值**：
 * 用户在设置里改台词来源、改名、换接口之后，不需要重建 PetRuntime ——
 * 重建会连台词池与聊天记录一起清空，那正是"改了个设置，聊天记录没了"的来源。
 *
 * @param presetOnly 只用预设词库（对应原版的 presetMode：开了就完全不调模型）
 * @param aiClient 取一个 AI 客户端；返回 null 表示"当前没配好"，此时一律走预设
 */
internal class PetRuntime(
    private val lexicon: PetLexicon,
    private val scope: CoroutineScope,
    private val presetOnly: () -> Boolean,
    private val nameProvider: () -> String,
    private val aiClient: () -> PetAiClient?,
) {

    /** 当前气泡文本；null 表示不显示。 */
    var bubble by mutableStateOf<String?>(null)
        private set

    /**
     * 当前这一轮上升粒子（一次 burst 5 颗）；空表示不显示。
     *
     * 名字带 active 是为了和下面的 burst(kind) 区分开：同名属性 + 同名函数
     * 读起来要靠上下文猜 runtime.burst 指哪个。
     */
    var activeBurst by mutableStateOf<List<RiseParticle>>(emptyList())
        private set

    var chatOpen by mutableStateOf(false)
        private set

    var chatBusy by mutableStateOf(false)
        private set

    val chatMessages = mutableStateListOf<PetChatMessage>()

    private var bubbleJob: Job? = null
    private var burstJob: Job? = null

    /** 每个场景的待播台词（原版 linePool）。 */
    private val pools = HashMap<PetScene, ArrayDeque<String>>()

    /** 每个场景是否已有补货请求在飞（原版 lineBusy）。 */
    private val refilling = HashSet<PetScene>()

    // ── 气泡 ──

    /** 说一句：池里有就秒回，没有就取预设，同时后台补货。 */
    fun say(scene: PetScene, ms: Int = 2400) {
        showBubble(nextLine(scene), ms)
    }

    /** 直接说一段指定文本（改名、宿主状态联动用）。 */
    fun showBubble(text: String, ms: Int = 2600) {
        bubble = text
        bubbleJob?.cancel()
        bubbleJob = scope.launch {
            delay(ms.toLong())
            bubble = null
        }
    }

    fun dismissBubble() {
        bubbleJob?.cancel()
        bubble = null
    }

    // ── 粒子 ──

    /**
     * 放一轮粒子：固定 5 颗，存活 BURST_LIFETIME_MS。
     *
     * 原版是 setTimeout 清空；这里用协程 + Job 取消，连点两次时旧的那轮
     * 直接被新的一轮取代（原版也是覆盖式 setHearts）。
     */
    fun burst(kind: PetRiseKind) {
        activeBurst = riseParticles(kind, Random.Default)
        burstJob?.cancel()
        burstJob = scope.launch {
            delay(BURST_LIFETIME_MS)
            activeBurst = emptyList()
        }
    }

    // ── 聊天 ──

    fun openChat() {
        chatOpen = true
    }

    fun closeChat() {
        chatOpen = false
    }

    /**
     * 发一条消息给 AI，回复进聊天记录。
     *
     * 失败时把原因写进记录而不是静默丢弃 —— 用户看不到反应会以为按钮坏了。
     */
    fun sendChat(text: String) {
        val t = text.trim()
        if (t.isEmpty() || chatBusy) return
        chatMessages.add(PetChatMessage(fromUser = true, text = t))
        val client = aiClient()
        if (client == null) {
            chatMessages.add(PetChatMessage(fromUser = false, text = "我还没接上模型，先去设置里配一下接口吧。"))
            return
        }
        chatBusy = true
        scope.launch {
            val reply = when (val r = client.say(t)) {
                is PetAiClient.Result.Ok -> r.text
                is PetAiClient.Result.Fail -> "（没答上来：" + r.reason + "）"
            }
            chatMessages.add(PetChatMessage(fromUser = false, text = reply))
            chatBusy = false
        }
    }

    // ── 台词池 ──

    /**
     * 取下一句：池里有就出池并立刻补货，池空则取预设。
     *
     * 顺序很重要 —— 先取再补，否则第一次点击会因为"池空"而永远只说预设。
     */
    private fun nextLine(scene: PetScene): String {
        if (presetOnly()) return preset(scene)
        val pool = pools.getOrPut(scene) { ArrayDeque() }
        val pooled = pool.removeFirstOrNull()
        if (pooled != null) {
            refill(scene)
            return pooled
        }
        refill(scene)
        return preset(scene)
    }

    private fun preset(scene: PetScene): String =
        lexicon.pick(scene) ?: scene.label

    /**
     * 后台补货：池里已有 2 句就不补，同一场景只允许一个请求在飞。
     *
     * 这两条都来自原版（pool.length >= 2 与 lineBusy[trigger]）。
     * 去掉前者会让每次点击都发一次请求（费用翻倍），去掉后者会在连点时
     * 并发打穿接口。
     */
    private fun refill(scene: PetScene) {
        if (presetOnly()) return
        val pool = pools.getOrPut(scene) { ArrayDeque() }
        if (pool.size >= 2) return
        if (!refilling.add(scene)) return
        val client = aiClient()
        if (client == null) {
            refilling.remove(scene)
            return
        }
        scope.launch {
            try {
                val r = client.say(hintFor(scene, nameProvider()))
                if (r is PetAiClient.Result.Ok) {
                    val p = pools.getOrPut(scene) { ArrayDeque() }
                    if (!p.contains(r.text)) p.addLast(r.text)
                }
            } finally {
                refilling.remove(scene)
            }
        }
    }

    private companion object {
        /**
         * 给模型的场景提示。
         *
         * 原版是服务端按 trigger 拼的（/say 只收到 trigger 名字）；这边是
         * 客户端直连 OpenAI 兼容接口，所以提示词写在客户端 —— 内容按场景
         * 描述"刚发生了什么"，让模型知道该接什么话。
         */
        fun hintFor(scene: PetScene, name: String): String {
            val who = if (name.isBlank()) "桌宠" else name
            val what = when (scene) {
                PetScene.GREET -> "用户刚点开了你的动作栏"
                PetScene.PAT -> "用户刚摸了你一下"
                PetScene.FEED -> "用户刚喂了你一口吃的"
                PetScene.SLEEP -> "你准备睡了"
                PetScene.WAKE -> "用户刚把你叫醒"
                PetScene.IDLE -> "你安静地待着"
                PetScene.PHOTO -> "用户刚给你换了一张形象图"
            }
            return "你是叫「" + who + "」的桌宠。" + what + "，用一句话回应（不超过 30 字）。"
        }
    }
}
