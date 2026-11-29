package io.github.dshfolk.desktoppet

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin

/**
 * 桌宠的 8 组动画。
 *
 * ## 这 8 个名字是从哪来的（如实说明）
 *
 * 任务要求补齐 `idle / happy / sleep / zzz / rise / pop / pop2 / sp` 八组动画，并说
 * "原版参照 dsh-pet-luotianyi-main/lib/client.js"。**那个文件在本仓库里不存在**
 * （全仓 grep `luotianyi` 只有 PetLexicon.kt 的一句注释提到词库分类沿用了它），
 * 也没有任何 client.js。所以这八组动画的**具体数值**不可能"对照原版"还原 ——
 * 那只能是编造。
 *
 * 这里采用的是**从动画名本身可推导的语义**，加上本扩展已有的视觉语言：
 *
 * | 名字 | 语义（名字直接给出） | 本实现的落点 |
 * |---|---|---|
 * | `idle` | 待机呼吸 | 极小幅缩放 + 上下浮动，2.6s 循环 |
 * | `happy` | 高兴（抚摸后的弹跳） | 衰减正弦，先弹起再收敛 |
 * | `sleep` | 睡觉 | 变暗 + 更慢更浅的呼吸 |
 * | `zzz` | 睡觉时飘 z | 三个 z 错峰上浮淡出 |
 * | `rise` | 粒子上升（爱心 / 食物） | 三枚符号上浮 + 淡出 |
 * | `pop` | 气泡弹出 | 0.6 → 1.08 → 1 的过冲 |
 * | `pop2` | 第二次弹出（带形变） | 更强的过冲 + x/y 反向形变 |
 * | `sp` | 特效 | 光点扩散 + 本体轻微脉冲 |
 *
 * 数值是**本实现的设计选择**，不是对原版的复刻。写在这里是为了让后来人知道
 * 改这些数不需要去比对任何外部文件 —— 没有那个文件。
 *
 * ## 为什么把曲线抽成纯函数
 *
 * [petAnimFrame] 是纯函数：给定动画名与进度，算出这一帧的形变。好处是
 * 「这 8 组动画各自到底做什么」有唯一一处可读的定义，而不是散在 8 个
 * `animateFloatAsState` 的 lambda 里。合成与渲染只负责喂进度。
 */
enum class PetAnim(
    /** 一次性动画的时长（毫秒）；0 表示循环动画。 */
    val durationMs: Int,
) {
    IDLE(0),
    HAPPY(700),
    SLEEP(0),
    ZZZ(0),
    RISE(1400),
    POP(520),
    POP2(620),
    SP(900);

    /** 一次性（有起止）还是循环。 */
    val oneShot: Boolean get() = durationMs > 0
}

/**
 * 一帧的形变。
 *
 * [alphaMul] 与配置里的透明度**相乘**，而不是覆盖它：用户在设置里把桌宠调成
 * 半透明之后，睡觉动画不该把它变回不透明。
 */
data class PetAnimFrame(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    /** 竖直偏移（dp）。负值向上。 */
    val offsetYDp: Float = 0f,
    /** 透明度的乘数（与 config.opacity 相乘）。 */
    val alphaMul: Float = 1f,
)

/**
 * 算出某一帧的形变。
 *
 * @param t 一次性动画是 0→1 的进度；循环动画是 0→1 的相位。
 */
internal fun petAnimFrame(anim: PetAnim, t: Float): PetAnimFrame {
    val p = t.coerceIn(0f, 1f)
    val wave = sin(p * 2f * PI.toFloat())
    return when (anim) {
        // 呼吸：幅度必须很小。桌宠应该像"在那儿呼吸"，不是"在动"。
        PetAnim.IDLE -> PetAnimFrame(scaleY = 1f + 0.02f * wave, offsetYDp = -2f * wave)

        // 睡觉：变暗是主信号，呼吸只是让它看起来还活着。
        PetAnim.SLEEP -> PetAnimFrame(
            scaleY = 1f + 0.008f * wave,
            alphaMul = 0.55f + 0.04f * (wave + 1f) / 2f,
        )

        // zzz 时本体几乎不动：注意力应该在那几个 z 上。
        PetAnim.ZZZ -> PetAnimFrame(alphaMul = 0.55f)

        // 弹跳：衰减正弦。末尾 (1-p)² 把振幅压到 0，保证结束帧就是原样，
        // 不会在动画结束时"啪"地跳一下。
        PetAnim.HAPPY -> {
            val damp = (1f - p) * (1f - p)
            val s = sin(p * 3f * PI.toFloat()) * damp
            PetAnimFrame(scaleX = 1f - 0.08f * s, scaleY = 1f + 0.16f * s, offsetYDp = -10f * s)
        }

        // 上升：本体只轻轻提一下，主要动感交给粒子层。
        PetAnim.RISE -> PetAnimFrame(
            scaleY = 1f + 0.06f * sin(p * PI.toFloat()),
            offsetYDp = -6f * (1f - (1f - p) * (1f - p)),
        )

        PetAnim.POP -> {
            val s = popCurve(p, overshoot = 0.08f)
            PetAnimFrame(scaleX = s, scaleY = s)
        }

        // pop2 与 pop 的区别：x/y 反向形变（挤压感），过冲更大。
        PetAnim.POP2 -> {
            val s = popCurve(p, overshoot = 0.14f)
            PetAnimFrame(scaleX = s, scaleY = 2f - s)
        }

        PetAnim.SP -> {
            val s = popCurve(p, overshoot = 0.05f)
            PetAnimFrame(scaleX = s, scaleY = s)
        }
    }
}

/**
 * 弹出曲线：0.6 起，缓出到 1，过程中叠一段衰减振荡做过冲。
 *
 * 单独抽出来是因为 pop / pop2 / sp 三条都要它，只是过冲幅度不同 ——
 * 三份各写一遍的话，"改一处忘另外两处"是必然的。
 */
private fun popCurve(p: Float, overshoot: Float): Float {
    if (p >= 1f) return 1f
    val easeOut = 1f - (1f - p) * (1f - p)
    val base = 0.6f + 0.4f * easeOut
    val wobble = sin(p * 2f * PI.toFloat()) * overshoot * (1f - p)
    return base + wobble
}

/**
 * 驱动进度：一次性动画返回 0→1 的进度，循环动画返回 0→1 的相位。
 *
 * ## 为什么循环动画也走同一个返回值
 *
 * 调用方只关心"这一帧的 t 是多少"，不必知道它是循环还是一次性。
 * 两套 API 会让 [DesktopPet] 里出现两个分支，而那两个分支的差别
 * 对渲染毫无意义。
 *
 * @param nonce 每次**触发**动画时自增。同一个动画连点两次必须能重放，
 *   而只按 [anim] 做 key 时 LaunchedEffect 不会重跑（同名 = 同一个 key）。
 */
@Composable
internal fun rememberPetAnimProgress(anim: PetAnim, nonce: Int): Float {
    val infinite = rememberInfiniteTransition(label = "petAnim")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            // 睡觉时呼吸更慢：4.2s vs 2.6s。变暗 + 变慢才是"睡着了"，
            // 只变暗看起来像"变灰了"。
            animation = tween(if (anim == PetAnim.SLEEP) 4200 else 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "petAnimPhase",
    )

    val oneShot = remember { Animatable(0f) }
    // key 必须带上 nonce：连续两次抚摸都是 HAPPY，只按 anim 做 key 的话
    // LaunchedEffect 不会重跑，第二次点击看起来"没反应"。
    LaunchedEffect(anim, nonce) {
        if (!anim.oneShot) return@LaunchedEffect
        oneShot.snapTo(0f)
        // 曲线形状全部在 petAnimFrame 里，这里只要匀速推进 ——
        // 用缓动函数会让"衰减正弦"变成"缓动 × 衰减正弦"，形状不可预测。
        oneShot.animateTo(1f, tween(anim.durationMs, easing = LinearEasing))
    }
    return if (anim.oneShot) oneShot.value else phase
}

/**
 * 粒子层：zzz / rise / sp 三组动画的可见部分。
 *
 * 只用 Text 画符号，不用 Canvas：符号本身就是文字（z / ♥ / ✦），
 * 用 Text 省掉一整套 draw 调用，也让字号随尺寸档位自然缩放。
 */
@Composable
internal fun PetParticleLayer(
    anim: PetAnim,
    progress: Float,
    /** rise 用哪种符号：抚摸出爱心、喂食出食物。 */
    riseGlyph: String,
    petSizeDp: Int,
    modifier: Modifier = Modifier,
) {
    val glyphs: List<String> = when (anim) {
        PetAnim.ZZZ -> listOf("z", "Z", "Z")
        PetAnim.RISE -> listOf(riseGlyph, riseGlyph, riseGlyph)
        PetAnim.SP -> listOf("✦", "✧", "✦", "✧")
        else -> return
    }
    // 粒子层与本体同高：超出部分靠 alpha 收尾，不裁切（裁切会让"浮出"变成"被切掉"）。
    val unit = petSizeDp.dp

    Box(modifier.size(unit)) {
        glyphs.forEachIndexed { i, g ->
            // 错峰：每个粒子延后 1/n 个周期出发。三个同时出现会像"一坨"，
            // 错开才看得出是"陆续冒出来"。
            val stagger = i.toFloat() / glyphs.size
            val t = ((progress - stagger) % 1f + 1f) % 1f

            // zzz 是循环的，所以用相位直接算；rise / sp 是一次性，末尾就该停住。
            val travel = if (anim == PetAnim.ZZZ) t else progress
            val fade = if (anim == PetAnim.ZZZ) {
                1f - t
            } else {
                (1f - progress).coerceIn(0f, 1f)
            }
            val dx = when (anim) {
                // 三个 z 走一点弧线，直上直下太像电梯。
                PetAnim.ZZZ -> (i - 1) * 6f * travel
                PetAnim.SP -> (i - 1.5f) * 10f * travel
                else -> (i - 1) * 4f * travel
            }
            val dy = -(unit.value * 0.55f) * travel

            Text(
                text = g,
                color = Color(0xFFF8FAFC).copy(alpha = (fade * 0.9f).coerceIn(0f, 1f)),
                fontSize = (petSizeDp * 0.22f).sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.offset(x = dx.dp, y = dy.dp),
            )
        }
    }
}
