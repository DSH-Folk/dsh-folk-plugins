package io.github.dshfolk.desktoppet

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * 气泡：1:1 复刻原版 .dsh-pet-bubble 与 .dsh-pet-bubble:after。
 *
 * ## 原版的尺寸（client.js:111-113）
 *
 * - 白底 #fff / 文字 #333 / 圆角 14px / 内边距 8px 12px / 字号 13px / 行高 1.5
 * - max-width 236px，阴影 0 4px 18px rgba(0,0,0,.22)
 * - 入场动画 dsh-pet-pop（0.18s ease-out）：opacity 0→1、y 8→0、scale .9→1
 * - 尖角：.dsh-pet-bubble:after 用 8px 透明边框 + border-top-color:#fff 做的
 *   底部居中三角 —— 宽 16px、高 8px，指向下方
 *
 * ## 尖角为什么用 Canvas 画而不是再套一个 Box
 *
 * CSS 的三角是"边框技巧"，本质是一个实心等腰三角形。Compose 里没有边框三角，
 * 用 Path 画最直接，也不受字号影响（Box + rotate 的写法在不同 density 下会歪）。
 *
 * @param tailCenterFraction 尖角相对气泡宽度的位置（0..1）。原版固定 50%，
 *   这里留出参数是为了气泡被贴边推走时仍能把尖角指向桌宠。
 */
@Composable
internal fun PetBubble(
    text: String,
    modifier: Modifier = Modifier,
    tailCenterFraction: Float = 0.5f,
) {
    // 每条新气泡重播一次入场动画：key 用文本，同一句话再说一遍也会重播。
    val progress = rememberPopupProgress(text)
    val f = petAnimFrame(PetAnim.POP, progress)

    Column(
        modifier.graphicsLayer {
            alpha = f.alphaMul
            scaleX = f.scaleX
            scaleY = f.scaleY
            translationY = f.offsetYDp.dp.toPx()
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .shadow(8.dp, RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White)
                .widthIn(max = 236.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = text,
                color = Color(0xFF333333),
                fontSize = 13.sp,
                // 原版 line-height:1.5
                lineHeight = 19.5.sp,
            )
        }

        // 尖角：16dp 宽 × 8dp 高的实心三角形，颜色与气泡底一致。
        Canvas(Modifier.size(16.dp, 8.dp)) {
            val path = Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width / 2f, size.height)
                close()
            }
            // tailCenterFraction 控制三角形的横向落点：整体平移使尖端落在期望位置。
            // 用 translate 而不是给 drawPath 传坐标 —— DrawScope.drawPath 没有 topLeft 参数。
            val desiredCenter = size.width * tailCenterFraction.coerceIn(0f, 1f)
            val dx = desiredCenter - size.width / 2f
            translate(left = dx, top = 0f) {
                drawPath(path, color = Color.White)
            }
        }
    }
}

/**
 * 动作栏：原版 .dsh-pet-pill。
 *
 * ## 与原版一致的三条（client.js:114-118）
 *
 * 1. **一行不换行**（flex-wrap:nowrap）。3.4.0 用 FlowRow 自动换行来防出屏，
 *    代价是动作条会变成两行，与原版不是一个东西；
 * 2. 白色胶囊底 + 圆角 999 + 内边距 4 + 间距 2 + 阴影 0 4px 18px rgba(0,0,0,.22)；
 * 3. 每颗按钮：底 #f1f3f6、字 #333、圆角 999、内边距 6px 9px、字号 12px；
 *    关闭按钮透明底、#888。
 *
 * ## 贴边怎么防出屏
 *
 * 原版用 barShift() 算一个横向补偿量（相对桌宠居中、左右各留 8px），我们照抄
 * 算法（见 [petBarShift]），位移由 [shiftPx] 传进来。极端情况（字号放到最大、
 * 动作条比容器还宽）下位移救不了，这时 [horizontalScroll] 接管：
 * 宽度被约束住之后内容可以横向滚动，至少不会把最左边的按钮画到屏幕外。
 */
@Composable
internal fun PetActionBar(
    actions: List<PetAction>,
    onClose: () -> Unit,
    shiftPx: Float,
    onWidthChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    Box(
        modifier
            .offset { IntOffset(shiftPx.roundToInt(), 0) }
            // onSizeChanged 必须放在 padding **之前**：修饰符从外到内，放后面测到的是
            // 减掉 4dp 内边距之后的内容宽，贴边计算会少算 8dp（左右各 4dp），
            // 动作条右侧就会顶出安全边距。
            .onSizeChanged { onWidthChanged(it.width) }
            .shadow(8.dp, RoundedCornerShape(50))
            .clip(RoundedCornerShape(50))
            .background(Color.White)
            .padding(4.dp),
    ) {
        Row(
            Modifier.horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.forEach { a ->
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFFF1F3F6))
                        .clickable(onClick = a.onClick)
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                ) {
                    Text(a.label, color = Color(0xFF333333), fontSize = 12.sp, maxLines = 1)
                }
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onClose)
                    .padding(horizontal = 7.dp, vertical = 6.dp),
            ) {
                Text("×", color = Color(0xFF888888), fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

/** 动作栏里的一颗按钮。 */
internal data class PetAction(val label: String, val onClick: () -> Unit)
