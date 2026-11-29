package io.github.dshfolk.desktoppet

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 * ## 拖动与坐标
 *
 * 拖动用 [Modifier.offset] 记相对位移，不写回配置 —— 每次会话内有效。写回配置的话，
 * 用户不小心拖一下就会永久改变位置，而"回到默认位置"又得另做一个按钮。
 *
 * ## 动作栏为什么要防出屏
 *
 * 动作栏是 8 颗按钮，一行约 340dp。桌宠默认贴在**右下角**、动作条 end 对齐，
 * 而手机可用宽度通常只有 360–410dp —— 桌宠被拖到左边、或用户开了大字号时，
 * 最左侧的按钮会被画到父边界之外。Compose 的 Row 不裁切也不报错，所以
 * 表现为"最左边那颗点不到"，很难联想到布局溢出。
 * 见 [PetActionBar]（用 FlowRow 自动换行，不依赖估算宽度）。
 */
@Composable
fun DesktopPet(
    config: PetConfig,
    bubble: String?,
    onInteract: (PetScene) -> Unit,
    modifier: Modifier = Modifier,
    /** 动作条点「换图」时调用（由调用方拉起系统图片选择器）。 */
    onChangeImage: () -> Unit = {},
    /** 动作条点「聊天」时调用（不传则用词库的 GREET）。 */
    onChat: () -> Unit = {},
    /** 动作条点「改名」时调用（不传则隐藏该项）。 */
    onRename: (() -> Unit)? = null,
) {
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var actionsOpen by remember { mutableStateOf(false) }
    var sleeping by remember { mutableStateOf(false) }

    // 一次性动画的触发计数。用「名字 + 计数」而不是「名字」：
    // 连续两次抚摸都是 HAPPY，若只记名字，第二次不会重启动画
    // （key 没变 → LaunchedEffect 不重跑），用户会以为第二下没反应。
    var animName by remember { mutableStateOf(PetAnim.IDLE) }
    var animNonce by remember { mutableStateOf(0) }
    // rise 用哪个符号：抚摸出爱心、喂食出食物。切换时保留，直到下一次互动。
    var riseGlyph by remember { mutableStateOf("♥") }

    fun play(anim: PetAnim) {
        animName = anim
        animNonce++
    }

    val anim = animName
    val progress = rememberPetAnimProgress(anim, animNonce)
    // 一次性动画播完回到"该有的常态"：睡着 → ZZZ（循环），否则 → IDLE（循环）。
    //
    // 循环动画（IDLE / SLEEP / ZZZ）不进这个 LaunchedEffect：它们没有终点，
    // 回退逻辑套上去会让 ZZZ 只闪一帧就被改回 IDLE —— 睡着之后 z 立刻消失。
    LaunchedEffect(animNonce) {
        if (!anim.oneShot) return@LaunchedEffect
        delay(anim.durationMs.toLong() + 40)
        animName = if (sleeping) PetAnim.ZZZ else PetAnim.IDLE
    }

    // 入睡分两拍：先 SLEEP（只是变暗、呼吸变慢，看不出"睡着"），
    // 停 1.2 秒再进 ZZZ（飘 z）—— 这样用户看到的是"它慢慢睡着了"，
    // 而不是"点一下突然冒出一堆 z"。唤醒时这个 effect 会因 sleeping=false 取消。
    LaunchedEffect(sleeping) {
        if (!sleeping) return@LaunchedEffect
        if (animName == PetAnim.SLEEP) {
            delay(1200)
            // 期间用户可能已经点醒它：那时 animName 已被改掉，不该再盖回 ZZZ。
            if (sleeping && animName == PetAnim.SLEEP) animName = PetAnim.ZZZ
        }
    }

    val frame = petAnimFrame(anim, progress)
    val effectiveAlpha = (config.opacity * frame.alphaMul).coerceIn(0f, 1f)
    val petDp = config.size.dp

    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .offset { IntOffset(dragOffset.x.roundToInt(), dragOffset.y.roundToInt()) }
                .align(Alignment.BottomEnd)
                .padding(16.dp),
            horizontalAlignment = Alignment.End,
        ) {
            // 气泡
            bubble?.let { text ->
                Box(
                    Modifier
                        .widthIn(max = 220.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xF21F2937))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(text, color = Color(0xFFF8FAFC), fontSize = 12.sp)
                }
            }

            // 宠物本体 + 粒子层叠在同一个 Box 里：粒子要相对本体定位，
            // 分成两个并列的兄弟节点就只能靠猜偏移。
            Box(
                Modifier
                    .size(petDp.dp)
                    .scale(frame.scaleX, frame.scaleY)
                    .offset(y = frame.offsetYDp.dp)
                    .alpha(effectiveAlpha)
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
                            play(PetAnim.POP)
                            onInteract(PetScene.WAKE)
                        } else {
                            actionsOpen = !actionsOpen
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                PetImageOrDefault(config = config)
                PetParticleLayer(
                    anim = anim,
                    progress = progress,
                    riseGlyph = riseGlyph,
                    petSizeDp = petDp,
                )
            }

            // 动作条：自动贴边，见 PetActionBar。
            if (actionsOpen && !sleeping) {
                PetActionBar(
                    onChangeImage = {
                        actionsOpen = false
                        play(PetAnim.POP2)
                        onChangeImage()
                    },
                    onRestoreImage = {
                        actionsOpen = false
                        PetConfigHolder.store()?.let { store ->
                            if (PetImageStore.restoreDefault(store.petImageFile())) {
                                PetConfigHolder.bumpImageRevision()
                                // 还原是一次"形象重置"，给一点特效反馈：否则用户看不出
                                // 到底变没变（如果他本来就用的默认形象，画面完全没变化）。
                                play(PetAnim.SP)
                            }
                        }
                    },
                    onChat = {
                        actionsOpen = false
                        play(PetAnim.POP)
                        onChat()
                    },
                    onRename = onRename?.let { fn ->
                        {
                            actionsOpen = false
                            fn()
                        }
                    },
                    onAction = { scene ->
                        actionsOpen = false
                        when (scene) {
                            PetScene.PAT -> {
                                riseGlyph = "♥"
                                play(PetAnim.HAPPY)
                            }
                            PetScene.FEED -> {
                                riseGlyph = "◆"
                                play(PetAnim.RISE)
                            }
                            PetScene.SLEEP -> {
                                sleeping = true
                                // 先 SLEEP（变暗呼吸），1.2 秒后由 LaunchedEffect(sleeping)
                                // 落到 ZZZ（飘 z）。分两拍是为了让"入睡"看起来是个过程。
                                play(PetAnim.SLEEP)
                            }
                            else -> play(PetAnim.POP)
                        }
                        onInteract(scene)
                    },
                    onClose = { actionsOpen = false },
                )
            }
        }
    }
}

/**
 * 画桌宠形象：优先用户自定义图，没有就用内嵌默认形象。
 *
 * ## 为什么不再画"占位圆 + 表情"
 *
 * 那是第一版的临时占位。桌宠的第一印象就是那张脸，一个绿圆加个表情看起来像
 * 没做完 —— 而扩展装好后用户看到的正是它。现在内嵌了完整立绘，
 * 任何情况下都不该再出现占位图形。
 */
@Composable
private fun PetImageOrDefault(config: PetConfig) {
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
            modifier = Modifier.fillMaxSize(),
        )
    }
    // 连默认图都解不出来时什么都不画（理论上不可能，除非 dex 里的 Base64 被截断）。
    // 不画占位圆：那会掩盖真正的问题。
}

/**
 * 下方横向动作条：抚摸 / 喂食 / 睡觉 / 换图 / 聊天 / 改名 / 还原 / 关闭。
 *
 * ## 贴边防出屏
 *
 * 桌宠默认贴在**右下角**，动作条 end 对齐。8 颗按钮一行约 340dp，而手机可用宽度
 * 通常只有 360–410dp —— 一旦桌宠被拖到左边、或用户开了大字号，Row 就会把最左侧的
 * 按钮画到父边界之外。Row **不会**裁切也不会报错，所以表现为"最左边那颗点不到"，
 * 很难联想到这里。
 *
 * 这里用 [FlowRow]：可用宽度用完时自动换行，宽度永远不超过父容器。选它而不是
 * "估算总宽 + 位移"，是因为估算在大字号 / 不同语言下必然有偏差，偏差方向错一点
 * 就又出屏了；FlowRow 按实测约束排版，没有这个误差。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PetActionBar(
    onChangeImage: () -> Unit,
    onRestoreImage: () -> Unit,
    onChat: () -> Unit,
    onRename: (() -> Unit)?,
    onAction: (PetScene) -> Unit,
    onClose: () -> Unit,
) {
    Box(Modifier.padding(top = 8.dp)) {
        // 用 FlowRow 而不是 Row：Row 在一行里放不下时会**溢出容器**（Compose 的
        // Row 不裁切、也不报错，超出部分直接画到父边界外面去）。桌宠贴在右下角、
        // 动作条 end 对齐，溢出方向是屏幕左侧 —— 用户看到的就是"最左边那颗按钮
        // 点不到/看不见"。FlowRow 在可用宽度用完时自动换行，宽度永远不超过
        // 父容器，这才是真正防出屏：不依赖任何估算值。
        //
        // 为什么不用"估算宽度 + 位移"那套：估算偏差会让它在某些字号/语言下
        // 仍然出屏，而 FlowRow 是按实测约束排的，不存在这个误差。
        FlowRow(
            Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xF21F2937))
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ActionChip("摸") { onAction(PetScene.PAT) }
            ActionChip("喂") { onAction(PetScene.FEED) }
            ActionChip("睡") { onAction(PetScene.SLEEP) }
            ActionChip("聊") { onChat() }
            ActionChip("换图") { onChangeImage() }
            if (onRename != null) ActionChip("改名") { onRename() }
            ActionChip("还原") { onRestoreImage() }
            ActionChip("×") { onClose() }
        }
    }
}

@Composable
private fun ActionChip(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(label, color = Color(0xFFF8FAFC), fontSize = 13.sp)
    }
}
