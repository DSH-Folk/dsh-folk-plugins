package io.github.dshfolk.desktoppet

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * 桌宠的可视部分。
 *
 * ## 三种显示位置共用同一个 Composable
 *
 * WEBUI / HOST / OVERLAY 的区别只在**宿主把它放在哪个容器里**，宠物本身的画法完全一样。
 * 做成三个组件会让"改一处忘另外两处"变成必然。
 *
 * ## 交互 1:1 对齐原版
 *
 * | 动作 | 原版行为（client.js 行号） | 这里 |
 * |---|---|---|
 * | 点本体（醒着） | 在**下方**弹动作栏 + 说 greet（754-762） | 同 |
 * | 点本体（睡着） | 唤醒 + 说 wake（743-745） | 同 |
 * | 抚摸 | setHappy + burst('pat') + 说 pat（538） | 同 |
 * | 喂食 | setHappy + burst('feed') + 说 feed（539） | 同 |
 * | 睡觉 / 起床 | 切模式 + 说 sleep/wake（540-544） | 同 |
 * | 聊天 | 打开点宠直聊弹窗（552） | 同 |
 * | 改名 | 存名字 + 说"我以后就叫…啦～"（545-551） | 同 |
 * | 拖动 | 位移超过 6px 才算拖动，否则算点击（719-753） | 见下 |
 *
 * ## 拖动与点击怎么共存
 *
 * [detectDragGestures] 只在超过触摸 slop 后才消费事件，所以轻点仍然会落到
 * [Modifier.clickable] 上；两者叠在同一个 Box 上不会互相吃掉。这正是原版
 * "moved 超过 6px 才算拖"的等价物。
 *
 * ## 拖动不写回配置
 *
 * 位置只在会话内有效。写回配置的话，用户不小心拖一下就会永久改变位置，
 * 而"回到默认位置"又得另做一个按钮。
 */
@Composable
fun DesktopPet(
    config: PetConfig,
    lexicon: PetLexicon,
    petName: String,
    /** 取 AI 客户端；返回 null 表示没配好（此时一律走预设词库）。 */
    aiClient: () -> PetAiClient?,
    /** 动作栏点「换图」。 */
    onChangeImage: () -> Unit,
    /** 动作栏点「改名」：返回换上的新名字。 */
    onChangeName: () -> String,
    /** 外部来源的一句话（例如"容器起来了。"）。与词库气泡互不覆盖。 */
    noticeBubble: String? = null,
    modifier: Modifier = Modifier,
) {
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var actionsOpen by remember { mutableStateOf(false) }
    var sleeping by remember { mutableStateOf(false) }

    // 一次性动画的触发计数。用「名字 + 计数」而不是「名字」：
    // 连续两次抚摸都是 HAPPY，若只记名字，第二次不会重启动画
    // （key 没变 → LaunchedEffect 不重跑），用户会以为第二下没反应。
    var animName by remember { mutableStateOf(PetAnim.IDLE) }
    var animNonce by remember { mutableIntStateOf(0) }
    var burstNonce by remember { mutableIntStateOf(0) }

    val scope = rememberCoroutineScope()
    // nameProvider 走 rememberUpdatedState：改名之后池子里补货的提示词要跟着换称呼，
    // 而 PetRuntime 本身不该因为改名被重建（那会清空台词池与聊天记录）。
    val currentName by rememberUpdatedState(petName)
    val currentMode by rememberUpdatedState(config.speechMode)
    val currentAi by rememberUpdatedState(aiClient)
    // 只按 lexicon 建一次：配置变化（台词来源、接口地址）走 lambda 现取，
    // 否则改一下设置就把台词池和聊天记录清空了。
    val runtime = remember(lexicon) {
        PetRuntime(
            lexicon = lexicon,
            scope = scope,
            presetOnly = { currentMode == PetSpeechMode.PRESET },
            nameProvider = { currentName },
            aiClient = { currentAi() },
        )
    }

    fun play(anim: PetAnim) {
        animName = anim
        animNonce++
    }

    /**
     * 高兴一下：播 HAPPY，结束后回到"该有的常态"（睡着 → SLEEP，否则 IDLE）。
     *
     * 原版是 setHappy() 记住 preMode、900ms 后还原（479-484）；这里由
     * HAPPY 的 oneShot 结束回退统一处理（见下面的 LaunchedEffect），
     * 所以不需要额外计时器 —— 时长的唯一来源是 PetAnim.HAPPY.durationMs。
     */
    fun setHappy() {
        play(PetAnim.HAPPY)
    }

    fun doPat() {
        actionsOpen = false
        setHappy()
        runtime.burst(PetRiseKind.PAT)
        burstNonce++
        runtime.say(PetScene.PAT, 2400)
    }

    fun doFeed() {
        actionsOpen = false
        setHappy()
        runtime.burst(PetRiseKind.FEED)
        burstNonce++
        runtime.say(PetScene.FEED, 2400)
    }

    fun toggleSleep() {
        actionsOpen = false
        if (sleeping) {
            sleeping = false
            play(PetAnim.IDLE)
            runtime.say(PetScene.WAKE, 2400)
        } else {
            sleeping = true
            play(PetAnim.SLEEP)
            runtime.say(PetScene.SLEEP, 2400)
        }
    }

    // 换图/恢复默认成功后说一句（原版在抠图成功回调里 showBubble(LINES.photo)）。
    // 判据用 imageRevision 而不是回调返回值：换图是异步的（解码 + 落盘在 IO 线程），
    // 点击那一刻还不知道成不成；revision 只在真正成功后才自增。
    val imageRevision = PetConfigHolder.imageRevision
    var seenRevision by remember { mutableIntStateOf(imageRevision) }
    LaunchedEffect(imageRevision) {
        if (imageRevision != seenRevision) {
            seenRevision = imageRevision
            runtime.say(PetScene.PHOTO, 2600)
        }
    }

    val anim = animName
    val progress = rememberPetAnimProgress(anim, animNonce)
    // 一次性动画播完回到"该有的常态"。
    //
    // 循环动画（IDLE / SLEEP）不进这个 LaunchedEffect：它们没有终点，
    // 回退逻辑套上去会让 SLEEP 只闪一帧就被改回 IDLE —— 刚睡着就醒了。
    LaunchedEffect(animNonce) {
        if (!anim.oneShot) return@LaunchedEffect
        delay(anim.durationMs.toLong() + 40)
        animName = if (sleeping) PetAnim.SLEEP else PetAnim.IDLE
    }

    val frame = petAnimFrame(anim, progress)
    val effectiveAlpha = (config.opacity * frame.alphaMul).coerceIn(0f, 1f)
    // PetSize.dp 本身就是 Int（64/96/140），别再 .value —— 那是 Dp 的属性。
    val petSizeDp = config.size.dp
    val petDp = petSizeDp.dp

    // 睡着的滤镜：原版 filter: brightness(.82) saturate(.9) 折成一条 ColorMatrix。
    val sleepFilter: ColorFilter? = remember(frame.brightness, frame.saturation) {
        if (frame.brightness == 1f && frame.saturation == 1f) null
        else ColorFilter.colorMatrix(ColorMatrix(sleepColorMatrix(frame.brightness, frame.saturation)))
    }

    val zzzProgress = rememberPetAnimProgress(PetAnim.ZZZ, 0)
    val riseProgress = rememberPetAnimProgress(PetAnim.RISE, burstNonce)
    val spinProgress = rememberPetAnimProgress(PetAnim.SP, 0)

    // 动作栏贴边：需要容器宽度、桌宠左缘、动作栏实测宽度。
    val density = LocalDensity.current
    var containerWidthPx by remember { mutableIntStateOf(0) }
    var barWidthPx by remember { mutableIntStateOf(0) }
    val padDp = 16.dp
    val padPx = with(density) { padDp.toPx() }
    val petPx = with(density) { petDp.toPx() }
    val marginPx = with(density) { 8.dp.toPx() }

    Box(modifier.fillMaxSize().onSizeChanged { containerWidthPx = it.width }) {
        Column(
            Modifier
                .offset { IntOffset(dragOffset.x.roundToInt(), dragOffset.y.roundToInt()) }
                .align(Alignment.BottomEnd)
                .padding(padDp),
            horizontalAlignment = Alignment.End,
        ) {
            // 点宠直聊：在**本体上方**、右对齐（原版 bottom:104%; right:-8px）。
            //
            // 必须放在本体之前（Column 里靠前的在上方）。聊天面板打开时气泡让位 ——
            // 原版也是互斥的：chatOpen 时 bubble 不渲染，否则两个浮层会叠在一起。
            if (runtime.chatOpen) {
                Box(Modifier.padding(bottom = 8.dp)) {
                    PetChatPanel(
                        name = petName,
                        messages = runtime.chatMessages,
                        busy = runtime.chatBusy,
                        onSend = { runtime.sendChat(it) },
                        onClose = { runtime.closeChat() },
                    )
                }
            }

            // 气泡：在本体上方（原版 bottom:104%）。聊天面板打开时让位。
            //
            // noticeBubble 优先于词库气泡：它是宿主状态变化（容器起停）的直接反馈，
            // 而词库气泡只是陪聊。反过来会让"容器停了"被一句"我一直在这儿"顶掉。
            if (!runtime.chatOpen) {
                val bubbleText = noticeBubble ?: runtime.bubble
                bubbleText?.let { text ->
                    // 原版气泡是相对本体**水平居中**的（left:50% + translateX(-50%)）。
                    // 用 wrapContentWidth(unbounded) 才能让比本体更宽的气泡仍然居中：
                    // 直接放在 Column 里会被 end 对齐、跑到本体左侧去。
                    Box(
                        Modifier
                            .width(petDp)
                            .wrapContentWidth(Alignment.CenterHorizontally, unbounded = true)
                            .padding(bottom = 6.dp),
                    ) {
                        PetBubble(text = text)
                    }
                }
            }

            // 本体与三个叠加层是**兄弟**，不是嵌套。
            //
            // ## 为什么必须拆开
            //
            // 原版的结构是：
            //
            //     #root
            //       .dsh-pet-bubble        ← pop 动画
            //       .dsh-pet-zzz           ← zzz 动画
            //       .dsh-pet-particle ×5   ← rise 动画
            //       .dsh-pet-box
            //         .dsh-pet-img         ← idle / sleep / happy / drag 动画
            //
            // 也就是说 happy 的挤压**只作用在图片上**：飘 z、粒子、气泡都不跟着
            // 变形。嵌套进同一个被缩放的 Box 的话，抚摸一下连粒子都会被压扁 ——
            // 3.4.0 就是这么叠的，只是当时看不出来。
            //
            // 位置仍然共用同一个 Box 的坐标系：外层 size(petDp) 给它们统一的参照，
            // 内层图片才带变换。
            Box(Modifier.size(petDp)) {
                // ── 本体（唯一带 idle/sleep/happy 变换的层）──
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            // 原版 transform-origin: 50% 100% —— 缩放与旋转都绕底部中心，
                            // 所以弹跳时"脚"踩在原地，而不是整体上下漂。
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            scaleX = frame.scaleX
                            scaleY = frame.scaleY
                            rotationZ = frame.rotationDeg
                            translationX = frame.offsetXDp.dp.toPx()
                            translationY = frame.offsetYDp.dp.toPx()
                            alpha = effectiveAlpha
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                dragOffset += dragAmount
                            }
                        }
                        .clickable {
                            if (sleeping) {
                                // 唤醒：这是"从睡着回到醒着"的唯一入口，必须走 WAKE 场景
                                // 而不是 GREET —— 用户刚把它叫醒，说"你好"很奇怪。
                                sleeping = false
                                play(PetAnim.IDLE)
                                runtime.say(PetScene.WAKE, 2400)
                            } else {
                                actionsOpen = !actionsOpen
                                // 原版打开动作栏时会说一句 greet（client.js:761）。
                                if (actionsOpen) runtime.say(PetScene.GREET, 2600)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    PetImageOrDefault(config = config, colorFilter = sleepFilter)
                }

                // ── 叠加层：不受本体变换影响 ──
                if (sleeping) PetZzzLayer(progress = zzzProgress, petSizeDp = petSizeDp)
                if (runtime.activeBurst.isNotEmpty()) {
                    PetRiseLayer(
                        particles = runtime.activeBurst,
                        progress = riseProgress,
                        petSizeDp = petSizeDp,
                    )
                }
                if (runtime.chatBusy) PetSpinLayer(progress = spinProgress, petSizeDp = petSizeDp)
            }

            // 动作栏：在**下方**（原版 top:100%; margin-top:14px），一行不换行。
            if (actionsOpen && !runtime.chatOpen) {
                val petLeftPx = containerWidthPx - padPx - petPx + dragOffset.x
                val shift = petBarShift(
                    petLeftPx = petLeftPx,
                    petWidthPx = petPx,
                    barWidthPx = barWidthPx.toFloat(),
                    containerWidthPx = containerWidthPx.toFloat(),
                    marginPx = marginPx,
                )
                Box(Modifier.padding(top = 14.dp)) {
                    PetActionBar(
                        actions = listOf(
                            PetAction("抚摸") { doPat() },
                            PetAction("喂食") { doFeed() },
                            PetAction(if (sleeping) "起床" else "睡觉") { toggleSleep() },
                            PetAction("换图") {
                                actionsOpen = false
                                onChangeImage()
                            },
                            PetAction("聊天") {
                                actionsOpen = false
                                runtime.openChat()
                            },
                            PetAction("改名") {
                                actionsOpen = false
                                val next = onChangeName()
                                runtime.showBubble("我以后就叫「" + next + "」啦～", 2600)
                            },
                        ),
                        onClose = { actionsOpen = false },
                        shiftPx = shift,
                        onWidthChanged = { barWidthPx = it },
                    )
                }
            }

        }
    }
}

/**
 * 画桌宠形象：优先用户自定义图，没有就用内嵌默认形象。
 *
 * @param colorFilter 睡着时的降饱和/变暗滤镜；null 表示原色。
 */
@Composable
private fun PetImageOrDefault(config: PetConfig, colorFilter: ColorFilter?) {
    val store = PetConfigHolder.store()
    val file = store?.petImageFile()
    // imageRevision 作为 remember 的键：换图/恢复默认后自增，强制重新读文件。
    // 不带上它的话，文件内容变了但键（路径+长度）没变时不会重载。
    val revision = PetConfigHolder.imageRevision

    val custom = remember(file?.absolutePath, file?.length(), revision) {
        file?.takeIf { it.isFile }?.let { f ->
            runCatching { android.graphics.BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
        }
    }

    // 自定义图坏了（格式不支持、文件截断）就退回默认形象 —— 不显示空白。
    val bitmap = custom ?: DefaultPetImage.bitmap

    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "桌宠",
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter,
            modifier = Modifier.fillMaxSize(),
        )
    }
    // 连默认图都解不出来时什么都不画（理论上不可能，除非 dex 里的 Base64 被截断）。
    // 不画占位圆：那会掩盖真正的问题。
}
