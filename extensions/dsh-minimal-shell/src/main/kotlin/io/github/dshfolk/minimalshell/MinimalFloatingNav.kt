package io.github.dshfolk.minimalshell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * 侧边悬浮返回 / 管理按钮（#9）。
 *
 * ## 为什么它是「槽位」而不是外壳的一部分
 *
 * 外壳（`registerShell`）只在宿主**主界面**生效：用户进 dsh 的 WebUI（那是另一个 Activity）
 * 时外壳根本不组合。而 #9 要的按钮要在「进了对话之后也能一键回来」—— 所以它必须挂在
 * [me.bmax.apatch.dsh.ext.ExtensionUiRegistry.Slot.HOME_CARD] 上：宿主把这块浮层画在
 * 界面最上层，跨页面常驻。
 *
 * 这也是任务书「纯粹由扩展通过 ui.slot 实现，严禁在主程序里硬编码」的落点 ——
 * 宿主那边只有一处**早就存在**的通用槽位渲染点，本版没有改宿主一行代码。
 *
 * ## 可拖动 + 自动贴边
 *
 * 位置用**比例**（0..1）而不是绝对像素：横竖屏、分屏、不同 DPI 下比例保持不变，
 * 而绝对像素会让按钮在旋转后跑到屏幕外。拖动结束时吸附到最近的左右边缘，
 * 纵向保持用户拖到的高度 —— 拇指能够到的位置因人而异，硬钉在中间反而不顺手。
 *
 * ## 贴边动画为什么手写
 *
 * 只需要一个「插值到目标」的缓动。用 `animateFloatAsState` 会引入
 * `androidx.compose.animation:animation-core` 这个依赖 —— 而本扩展的依赖清单里没有它
 * （只有 ui / foundation / material3）。它通常由 foundation 传递进来，但那属于「碰巧能编过」，
 * 不是契约。这个仓没有本地编译器，编译错误只能等 CI，所以这里宁可用
 * `withFrameNanos` 手写 12 行，也不赌一个传递依赖。
 *
 * ## 不会吃掉整页的点击
 *
 * 外层 Box 铺满（宿主给的 Modifier 就是 fillMaxSize），但它**没有任何 pointerInput**；
 * 手势只挂在 52dp 的圆按钮上。宿主 [me.bmax.apatch.dsh.ext.ExtensionUiRegistry] 的
 * HOME_CARD 渲染点也是按这个前提写的（浮层不该拦截触摸）。
 */
@Composable
fun MinimalFloatingNav(palette: MinimalPalette) {
    // 外壳没生效时不画：宿主渲染 HOME_CARD 浮层是无条件的，外壳撤掉后
    // 留着这个按钮就成了「不属于任何界面的浮空按钮」。
    if (!MinimalShellNav.visible) return

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars),
    ) {
        // 宿主若用无界约束测量（不该发生，但第三方容器什么都有可能），比例换算会得到
        // Infinity，offset 收到 Infinity.roundToInt() 就是 Int.MAX_VALUE —— 按钮直接飞走。
        //
        // 判据用 `constraints.hasBounded*` 而不是 `maxWidth.isFinite`：后者是
        // `androidx.compose.ui.unit` 里的**扩展属性**，少一行 import 就编不过，而这里
        // 没有本地编译器，只能等 CI。Constraints 的成员属性没有这个问题。
        if (!constraints.hasBoundedWidth || !constraints.hasBoundedHeight) {
            return@BoxWithConstraints
        }

        val density = LocalDensity.current
        val buttonPx = with(density) { BUTTON_SIZE.toPx() }
        val marginPx = with(density) { MARGIN.toPx() }
        val availW = (constraints.maxWidth - buttonPx - marginPx * 2f).coerceAtLeast(0f)
        val availH = (constraints.maxHeight - buttonPx - marginPx * 2f).coerceAtLeast(0f)

        // 初始：贴右边、屏幕高度 60% 处（拇指自然落点，也不挡常见的底栏）。
        var xFraction by remember { mutableFloatStateOf(1f) }
        var yFraction by remember { mutableFloatStateOf(0.6f) }
        var dragging by remember { mutableStateOf(false) }

        // 贴边动画：snapTick 是「请求序号」而不是目标值 —— 用目标值做 key 时，
        // 用户在同一侧来回拖会得到相同的目标值，LaunchedEffect 不重启，动画就不发生。
        var snapTick by remember { mutableIntStateOf(0) }
        var snapTarget by remember { mutableFloatStateOf(1f) }
        LaunchedEffect(snapTick) {
            if (snapTick == 0) return@LaunchedEffect
            val from = xFraction
            val to = snapTarget
            if (from == to) return@LaunchedEffect
            val startedAt = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val t = ((now - startedAt) / SNAP_NANOS).coerceIn(0f, 1f)
                // ease-out quad：起步快、收尾稳，与系统悬浮球的手感一致
                val eased = 1f - (1f - t) * (1f - t)
                xFraction = from + (to - from) * eased
                if (t >= 1f) break
            }
        }

        val xPx = marginPx + availW * xFraction
        val yPx = marginPx + availH * yFraction
        val back = MinimalShellNav.canGoBack()

        Box(
            Modifier
                .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
                .size(BUTTON_SIZE)
                .clip(CircleShape)
                .background(palette.panelBackground)
                .border(1.dp, palette.panelStroke, CircleShape)
                .clickable {
                    if (back) {
                        // 消费掉这一下：在子页面/管理页时它表示「返回一层」
                        MinimalShellNav.back()
                    } else {
                        MinimalShellNav.openManager()
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { dragging = true },
                        onDragEnd = {
                            dragging = false
                            // 松手即吸附到最近的边缘。判定用按钮**中心**而不是左边界：
                            // 用左边界的话，拖到屏幕中间偏右一点点就会跳回左边，反直觉。
                            snapTarget = if (xFraction >= 0.5f) 1f else 0f
                            snapTick++
                        },
                        onDragCancel = {
                            dragging = false
                            snapTarget = if (xFraction >= 0.5f) 1f else 0f
                            snapTick++
                        },
                    ) { change, amount ->
                        change.consume()
                        if (availW > 0f) {
                            xFraction = (xFraction + amount.x / availW).coerceIn(0f, 1f)
                        }
                        if (availH > 0f) {
                            yFraction = (yFraction + amount.y / availH).coerceIn(0f, 1f)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (back) "←" else "☰",
                    color = palette.title,
                    fontSize = 18.sp,
                )
                Text(
                    // 拖动时把「松手会贴哪边」透出来，否则用户不知道它为什么要动
                    text = if (dragging) "松手贴边" else if (back) "返回" else "管理",
                    color = palette.secondary,
                    fontSize = 8.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

/** 悬浮球直径（与 SillyDroid 的悬浮日志气泡 56dp 同档，52 是为了不压住右下角那颗）。 */
private val BUTTON_SIZE = 52.dp

/** 距屏幕边缘的留白。贴边时按钮不贴着物理边缘，避免在圆角屏上被裁掉一半。 */
private val MARGIN = 10.dp

/** 贴边动画时长（纳秒）。180ms 足够看清「它贴过去了」，再长就嫌拖沓。 */
private const val SNAP_NANOS = 180_000_000f
