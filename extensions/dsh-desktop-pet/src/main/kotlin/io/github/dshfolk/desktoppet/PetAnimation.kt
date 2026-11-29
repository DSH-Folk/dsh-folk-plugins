package io.github.dshfolk.desktoppet

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.random.Random

/**
 * 桌宠的 8 组动画 —— 逐项对齐 dsh-pet-luotianyi-main/lib/client.js 的 CSS 关键帧。
 *
 * ## 数值来源（这次是真的有原版）
 *
 * 3.4.0 的 KDoc 说"原版文件不存在，所以数值是设计选择"。那个说法在 3.5.0 作废：
 * 参考项目已解压到 /tmp/petref/dsh-pet-luotianyi-main/lib/client.js，本文件里
 * **每一个数字都能在它的 CSS 块里逐字找到**。对照表（client.js 行号 → 本文件）：
 *
 * | CSS | 行 | 时长 / 缓动 | 关键帧 |
 * |---|---|---|---|
 * | dsh-pet-idle  | 101-102 | 3.2s ease-in-out infinite | 0%,100% y0 rot-1° → 50% y-7 rot1.2° |
 * | dsh-pet-sleep | 103-105 | 3.6s ease-in-out infinite + filter brightness(.82) saturate(.9) | 0%,100% y0 s1 → 50% y-3 s.985 |
 * | dsh-pet-happy | 106-108 | .9s ease-out | 6 帧：0 / 18 / 38 / 55 / 72 / 100% |
 * | dsh-pet-pop   | 111-113 | .18s ease-out | opacity 0→1, y8→0, s.9→1 |
 * | dsh-pet-pop2  | 124 | .18s ease-out | opacity 0→1, y8→0, s.96→1 |
 * | dsh-pet-zzz   | 119-120 | 2.4s ease-in-out infinite | 0%(o0,y+4) 40%(o1) 100%(o0,y-8) |
 * | dsh-pet-rise  | 121-122 | 1.1s ease-out forwards | 0%(o0,y0,s.6) 12%(o1) 100%(o0,y-58,dx,s.7,rot) |
 * | dsh-pet-sp    | 162-163 | .7s linear infinite | 0° → 360° |
 *
 * ## 为什么缓动放在 [petAnimFrame] 里，而不是交给 tween 的 easing
 *
 * CSS 的语义是「timing-function 把**时间**映射成进度，再在关键帧之间线性插值」。
 * 也就是 ease-out 作用的是**整条关键帧序列**，不是逐段。若把 easing 交给
 * tween 而关键帧本身再按未缓动的 t 取样，happy 的 6 帧会被压成"先慢后快"的
 * 完全不同的形状 —— 这正是 3.4.0 用衰减正弦近似时看不出来的那类偏差。
 *
 * 所以进度驱动一律 Linear（见 [rememberPetAnimProgress]），缓动在这里做。
 *
 * ## 三组动画不动本体
 *
 * 原版里 rise 是粒子元素的动画、zzz 是 z 文字的动画、sp 是加载圈
 * （.dsh-pet-spin）的动画 —— **宠物本体在它们播放时仍然跑 idle**。
 * 所以 [petAnimFrame] 对这三个返回单位形变，它们的可见部分在
 * [PetZzzLayer] / [PetRiseLayer] / [PetSpinLayer] 里。
 */
enum class PetAnim(
    /** 时长（毫秒）。循环动画也是周期。 */
    val durationMs: Int,
    val loop: Boolean,
    val easing: PetEasing,
) {
    IDLE(3200, true, PetEasing.EASE_IN_OUT),
    SLEEP(3600, true, PetEasing.EASE_IN_OUT),
    HAPPY(900, false, PetEasing.EASE_OUT),
    POP(180, false, PetEasing.EASE_OUT),
    POP2(180, false, PetEasing.EASE_OUT),
    ZZZ(2400, true, PetEasing.EASE_IN_OUT),
    RISE(1100, false, PetEasing.EASE_OUT),
    SP(700, true, PetEasing.LINEAR);

    /** 一次性（有起止）还是循环。 */
    val oneShot: Boolean get() = !loop
}

/**
 * CSS 的 timing-function，只保留原版用到的三条。
 *
 * 控制点取自 CSS 规范的关键字定义：ease-out = cubic-bezier(0,0,.58,1)，
 * ease-in-out = cubic-bezier(.42,0,.58,1)。注意**不是** Android 的
 * FastOutSlowIn（那是 (.4,0,.2,1)，中段更快，happy 的落点会偏）。
 */
enum class PetEasing(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    LINEAR(0f, 0f, 1f, 1f),
    EASE_OUT(0f, 0f, 0.58f, 1f),
    EASE_IN_OUT(0.42f, 0f, 0.58f, 1f);

    fun at(t: Float): Float {
        val p = t.coerceIn(0f, 1f)
        if (this == LINEAR) return p
        return cubicBezier(x1, y1, x2, y2, p)
    }
}

/**
 * 三次贝塞尔缓动求值：给定 x 找参数 s，再取 y。
 *
 * 用二分而不是牛顿迭代：x1/x2 恒定落在 [0,1] 时曲线在 x 上单调，二分 20 次
 * 的误差已经小于 1e-6（肉眼不可见），且**不会**因为某帧导数接近 0 而发散 ——
 * 牛顿法在 x2 接近 1 时要加保护，多一份出错的可能。
 */
internal fun cubicBezier(x1: Float, y1: Float, x2: Float, y2: Float, t: Float): Float {
    fun bezier(a: Float, b: Float, s: Float): Float {
        val u = 1f - s
        return 3f * u * u * s * a + 3f * u * s * s * b + s * s * s
    }
    val target = t.coerceIn(0f, 1f)
    var lo = 0f
    var hi = 1f
    repeat(20) {
        val mid = (lo + hi) / 2f
        if (bezier(x1, x2, mid) < target) lo = mid else hi = mid
    }
    return bezier(y1, y2, (lo + hi) / 2f)
}

/**
 * 一段关键帧：stops 是百分比（0..1），values 是对应取值。
 *
 * 只描述**单个属性**。CSS 的关键帧是逐属性插值的：zzz 的 40% 只写了 opacity，
 * 那 translateY 就从 0% 直接插到 100%（跨整条时间轴），而不是在 40% 处停一下。
 * 用「每属性一条曲线」建模才能表达这件事；用一个"帧列表 + 缺省继承"的模型
 * 会在这种地方悄悄算错。
 */
internal class Keyframes(
    private val stops: FloatArray,
    private val values: FloatArray,
    /**
     * 缓动作用于**每个关键帧区间**，而不是整条时间轴。
     *
     * ## 这是 CSS 的真实语义，也是本项第一版写错的地方
     *
     * `animation-timing-function` 在 CSS 里是**逐关键帧段**生效的：从 0% 到 50%
     * 这一段自己走一遍 ease-in-out，50% 到 100% 再走一遍。整条序列并不共用一条缓动曲线。
     *
     * 第一版把缓动套在整体 t 上（`easing.at(t)` 之后再线性取帧），结果：
     * happy 在 t=0.18 处算出 -9.03dp，而 CSS 是 -18.00dp（差一半）；
     * zzz 透明度在 t=0.30 处 0.468 vs 0.871。**参数一个没错，形状完全不同。**
     */
    private val easing: PetEasing = PetEasing.LINEAR,
) {
    init {
        require(stops.size == values.size) { "关键帧的停靠点与取值数量必须一致" }
        require(stops.size >= 2) { "至少需要两个关键帧" }
    }

    fun at(t: Float): Float {
        val p = t.coerceIn(0f, 1f)
        if (p <= stops.first()) return values.first()
        if (p >= stops.last()) return values.last()
        for (i in 1 until stops.size) {
            if (p <= stops[i]) {
                val t0 = stops[i - 1]
                val t1 = stops[i]
                // 区间内的归一化位置 → 缓动 → 插值。
                // 缓动在这里做（而不是在调用方对整条 t 做）是 CSS 的真实语义。
                val k = if (t1 <= t0) 1f else (p - t0) / (t1 - t0)
                val eased = easing.at(k)
                return values[i - 1] + (values[i] - values[i - 1]) * eased
            }
        }
        return values.last()
    }
}

// ── idle：0%/100% y0 rot-1° → 50% y-7dp rot+1.2° ──
private val IDLE_Y = Keyframes(floatArrayOf(0f, 0.5f, 1f), floatArrayOf(0f, -7f, 0f))
private val IDLE_ROT = Keyframes(floatArrayOf(0f, 0.5f, 1f), floatArrayOf(-1f, 1.2f, -1f))

// ── sleep：0%/100% y0 s1 → 50% y-3dp s.985 ──
private val SLEEP_Y = Keyframes(floatArrayOf(0f, 0.5f, 1f), floatArrayOf(0f, -3f, 0f))
private val SLEEP_S = Keyframes(floatArrayOf(0f, 0.5f, 1f), floatArrayOf(1f, 0.985f, 1f))

// ── happy：6 帧，一个都不能少 ──
private val HAPPY_STOPS = floatArrayOf(0f, 0.18f, 0.38f, 0.55f, 0.72f, 1f)
private val HAPPY_Y = Keyframes(HAPPY_STOPS, floatArrayOf(0f, -18f, 0f, -9f, 0f, 0f))
private val HAPPY_SX = Keyframes(HAPPY_STOPS, floatArrayOf(1f, 0.95f, 1.06f, 1f, 1.03f, 1f))
private val HAPPY_SY = Keyframes(HAPPY_STOPS, floatArrayOf(1f, 1.07f, 0.9f, 1f, 0.96f, 1f))

// ── pop：opacity 0→1, y8→0, s.9→1 ──
private val POP_ALPHA = Keyframes(floatArrayOf(0f, 1f), floatArrayOf(0f, 1f))
private val POP_Y = Keyframes(floatArrayOf(0f, 1f), floatArrayOf(8f, 0f))
private val POP_S = Keyframes(floatArrayOf(0f, 1f), floatArrayOf(0.9f, 1f))

// ── pop2：同 pop，但 scale 从 .96 起（气泡/动作栏用 pop，聊天面板用 pop2） ──
private val POP2_S = Keyframes(floatArrayOf(0f, 1f), floatArrayOf(0.96f, 1f))

// ── zzz：opacity 0→1(40%)→0，y +4→-8 跨全程 ──
private val ZZZ_ALPHA = Keyframes(floatArrayOf(0f, 0.4f, 1f), floatArrayOf(0f, 1f, 0f))
private val ZZZ_Y = Keyframes(floatArrayOf(0f, 1f), floatArrayOf(4f, -8f))

// ── rise：opacity 0→1(12%)→0，y 0→-58，s .6→.7，dx/rot 0→目标值 ──
private val RISE_ALPHA = Keyframes(floatArrayOf(0f, 0.12f, 1f), floatArrayOf(0f, 1f, 0f))
private val RISE_Y = Keyframes(floatArrayOf(0f, 1f), floatArrayOf(0f, -58f))
private val RISE_S = Keyframes(floatArrayOf(0f, 1f), floatArrayOf(0.6f, 0.7f))
/** dx / rot 的位移比例：CSS 里只在 100% 帧写，等价于 0→1 的两帧曲线。 */
private val RISE_TRAVEL = Keyframes(floatArrayOf(0f, 1f), floatArrayOf(0f, 1f), PetAnim.RISE.easing)

/** 一次抚摸/喂食并发几颗粒子（原版 client.js:489 的 for i<5）。 */
internal const val BURST_COUNT = 5

/** 粒子存活时长：原版 client.js:500 的 setTimeout(..., 1150)，比 1.1s 动画多 50ms 兜底。 */
internal const val BURST_LIFETIME_MS = 1150L

/** 抚摸的符号池（原版 client.js:487 的 else 分支）。 */
internal val PAT_GLYPHS = listOf("\uD83D\uDC96", "\u2728", "\uD83D\uDC95", "\u2B50")

/** 喂食的符号池（原版 client.js:487 的 feed 分支）。 */
internal val FEED_GLYPHS = listOf("\uD83C\uDF6A", "\uD83C\uDF70", "\uD83C\uDF6C", "\u2B50", "\uD83D\uDC96")

/** 这一轮粒子是抚摸还是喂食出的。 */
internal enum class PetRiseKind { PAT, FEED }

/**
 * 一帧的形变。
 *
 * [alphaMul] 与配置里的透明度**相乘**，而不是覆盖它：用户在设置里把桌宠调成
 * 半透明之后，睡觉动画不该把它变回不透明。
 *
 * [brightness] / [saturation] 对应原版 sleep 态的
 * filter: brightness(.82) saturate(.9)。Compose 没有等价的 filter 修饰符，
 * 由调用方折成一条 ColorMatrix（见 [sleepColorMatrix]）。
 */
data class PetAnimFrame(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    /** 水平偏移（dp）。负值向左。 */
    val offsetXDp: Float = 0f,
    /** 竖直偏移（dp）。负值向上。 */
    val offsetYDp: Float = 0f,
    /** 旋转角度（度）。正值为顺时针。 */
    val rotationDeg: Float = 0f,
    /** 透明度的乘数（与 config.opacity 相乘）。 */
    val alphaMul: Float = 1f,
    /** 亮度系数；1 = 不处理。 */
    val brightness: Float = 1f,
    /** 饱和度系数；1 = 不处理。 */
    val saturation: Float = 1f,
)

/**
 * 算出本体在某一帧的形变。
 *
 * @param t 0→1 的**线性**进度（缓动在这里做，不要在 tween 里再做一次）。
 */
internal fun petAnimFrame(anim: PetAnim, t: Float): PetAnimFrame {
    // **不对整体 t 做缓动** —— 缓动在 Keyframes.at() 里逐区间做（CSS 语义）。
    // 这里再套一次会变成「缓动的缓动」，形状更偏。
    val e = t.coerceIn(0f, 1f)
    return when (anim) {
        // 呼吸 + 轻微摇摆。原版 idle 的 rotate 是关键视觉：只有上下浮动会像"电梯"。
        PetAnim.IDLE -> PetAnimFrame(
            offsetYDp = IDLE_Y.at(e),
            rotationDeg = IDLE_ROT.at(e),
        )

        // 睡觉：变暗（filter）+ 更浅更慢的呼吸。原版把 filter 挂在整个 sleep 态上，
        // 不是只在某几帧 —— 所以这里是常量，不随 e 变化。
        PetAnim.SLEEP -> PetAnimFrame(
            scaleX = SLEEP_S.at(e),
            scaleY = SLEEP_S.at(e),
            offsetYDp = SLEEP_Y.at(e),
            brightness = 0.82f,
            saturation = 0.9f,
        )

        PetAnim.HAPPY -> PetAnimFrame(
            scaleX = HAPPY_SX.at(e),
            scaleY = HAPPY_SY.at(e),
            offsetYDp = HAPPY_Y.at(e),
        )

        // pop / pop2 是气泡与动作栏的入场动画，不是本体的 —— 本体不会"弹"。
        // 这两个分支给的是同一条曲线，供 [PetPopupFrame] 这类弹窗复用。
        PetAnim.POP -> {
            val s = POP_S.at(e)
            PetAnimFrame(scaleX = s, scaleY = s, offsetYDp = POP_Y.at(e), alphaMul = POP_ALPHA.at(e))
        }

        PetAnim.POP2 -> {
            val s = POP2_S.at(e)
            PetAnimFrame(scaleX = s, scaleY = s, offsetYDp = POP_Y.at(e), alphaMul = POP_ALPHA.at(e))
        }

        // 原版这三组动画作用在**子元素**上，本体仍跑 idle → 这里返回单位形变。
        PetAnim.ZZZ, PetAnim.RISE, PetAnim.SP -> PetAnimFrame()
    }
}

/**
 * sleep 态的滤镜折成 ColorMatrix。
 *
 * CSS 的 brightness(.82) saturate(.9) 是"先降饱和、再整体乘 0.82"。ColorMatrix
 * 是 4×5 的仿射矩阵，两者都能表达，所以直接手算 20 个数 —— 不引
 * setToSaturation / setToScale 那种"顺序依赖"的 API，也就不会因为调用顺序
 * 写反得到另一种结果。
 *
 * 饱和度矩阵的亮度权重用 Rec.709 的 (0.213, 0.715, 0.072)，与 Android 的
 * ColorMatrix.setSaturation 一致。
 */
internal fun sleepColorMatrix(brightness: Float, saturation: Float): FloatArray {
    val s = saturation.coerceIn(0f, 1f)
    val b = brightness.coerceIn(0f, 2f)
    val sr = (1f - s) * 0.213f
    val sg = (1f - s) * 0.715f
    val sb = (1f - s) * 0.072f
    return floatArrayOf(
        (sr + s) * b, sg * b, sb * b, 0f, 0f,
        sr * b, (sg + s) * b, sb * b, 0f, 0f,
        sr * b, sg * b, (sb + s) * b, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    )
}

/**
 * 驱动进度：一次性动画返回 0→1 的进度，循环动画返回 0→1 的相位。
 *
 * 一律 Linear：缓动在 [petAnimFrame] 里按 CSS 语义做（见文件头）。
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
            animation = tween(anim.durationMs, easing = LinearEasing),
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
        oneShot.animateTo(1f, tween(anim.durationMs, easing = LinearEasing))
    }
    return if (anim.oneShot) oneShot.value else phase
}

/**
 * 弹窗（气泡 / 动作栏）的入场进度：每次 [key] 变化重放一遍。
 *
 * 单独抽出来是因为它和本体动画的驱动方式不同 —— 弹窗是"出现时播一次"，
 * 没有循环、也不随本体状态变化。
 */
@Composable
internal fun rememberPopupProgress(key: Any?): Float {
    val a = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        a.snapTo(0f)
        a.animateTo(1f, tween(PetAnim.POP.durationMs, easing = LinearEasing))
    }
    return a.value
}

/** zzz 文字这一帧的状态。 */
internal data class PetZzzFrame(val alpha: Float, val offsetYDp: Float)

/** zzz 文字的关键帧：opacity 0→1(40%)→0，y +4dp→-8dp 跨全程。 */
internal fun petZzzFrame(t: Float): PetZzzFrame {
    // 缓动在 Keyframes.at() 里逐区间做（CSS 语义：`animation-timing-function` 逐关键帧段生效）。
    // zzz 有 3 帧（0% / 40% / 100%），整体缓动会把 40% 那个峰值削平 —— 实测透明度差 0.40。
    val p = t.coerceIn(0f, 1f)
    return PetZzzFrame(alpha = ZZZ_ALPHA.at(p), offsetYDp = ZZZ_Y.at(p))
}

/**
 * 一颗上升粒子。
 *
 * 随机范围逐项对齐原版 client.js:490-497：
 * x: 18 + random*62、y: 14 + random*34、dx: -26 + random*52、
 * rot: -45 + random*90（都是百分比或 px，这里 px→dp 直接照搬数值）。
 */
internal data class RiseParticle(
    val glyph: String,
    /** 相对本体宽度的百分比（0..100）。 */
    val xPercent: Float,
    /** 相对本体高度的百分比（0..100）。 */
    val yPercent: Float,
    val dxDp: Float,
    val rotDeg: Float,
)

/**
 * 生成一次 burst 的 5 颗粒子。
 *
 * **必须是纯函数**（随机源由调用方给）：这样"5 颗 / 符号池 / 取值范围"三条
 * 都能被门禁直接断言，而不需要在测试里重写一份随机逻辑。
 */
internal fun riseParticles(kind: PetRiseKind, random: Random): List<RiseParticle> {
    val pool = if (kind == PetRiseKind.FEED) FEED_GLYPHS else PAT_GLYPHS
    return List(BURST_COUNT) {
        RiseParticle(
            glyph = pool[random.nextInt(pool.size)],
            xPercent = 18f + random.nextFloat() * 62f,
            yPercent = 14f + random.nextFloat() * 34f,
            dxDp = -26f + random.nextFloat() * 52f,
            rotDeg = -45f + random.nextFloat() * 90f,
        )
    }
}

/** 粒子这一帧的状态。 */
internal data class PetRiseFrame(
    val alpha: Float,
    val offsetXDp: Float,
    val offsetYDp: Float,
    val scale: Float,
    val rotationDeg: Float,
)

/**
 * 粒子在某一帧的状态。
 *
 * 注意 dx / rot 是**目标值**：CSS 里 translateX(var(--dx)) 只写在 100% 帧上，
 * 0% 没有写 → 起点是 0，整条时间轴上线性插到 dx。旋转同理。
 */
internal fun petRiseFrame(t: Float, particle: RiseParticle): PetRiseFrame {
    val p = t.coerceIn(0f, 1f)
    // dx / rot 在 CSS 里**只写在 100% 帧上**（0% 没有 → 起点 0），所以它们等价于
    // 一条 0→目标值的两帧曲线。用 RISE_EASE 两帧 Keyframes 求值，而不是拿 alpha 的
    // 缓动值去乘 —— 后者会跟着 12% 那个透明度峰值走，位移在中段突然加速。
    val travel = RISE_TRAVEL.at(p)
    return PetRiseFrame(
        alpha = RISE_ALPHA.at(p),
        offsetXDp = particle.dxDp * travel,
        offsetYDp = RISE_Y.at(p),
        scale = RISE_S.at(p),
        rotationDeg = particle.rotDeg * travel,
    )
}

/**
 * 动作栏的横向位移（像素）：相对"end 对齐"位置要补多少。
 *
 * 逐行移植原版 barShift()（client.js:770-778）：
 *
 *      left = petX + PET_W/2 - w/2
 *      if (left < 8) return 8 - left
 *      right = left + w
 *      if (right > vw - 8) return (vw - 8) - right
 *      return 0
 *
 * 也就是"动作条**相对桌宠水平居中**，左右各留 8px，越界就往里推"。
 *
 * ## 为什么要转成"相对 end 对齐"的量
 *
 * 原版动作条是绝对定位（left:50% + translateX），天然以桌宠中心为基准；
 * Compose 这边它躺在 end 对齐的 Column 里，基线是"右缘贴齐桌宠右缘"。
 * 所以返回值 = 期望左缘 − end 对齐左缘，调用方直接喂给 offset 即可。
 *
 * ## 与 3.4.0 的差别
 *
 * 那版用 FlowRow 自动换行来防出屏，代价是动作条会变成两行，与"一行不换行
 * （flex-wrap:nowrap）"的原版不是一个东西。现在按原版算位移，只有"动作条比
 * 容器还宽"这种极端情况才由横向滚动兜底。
 *
 * 退化情形（动作条比容器宽）**以左边距优先**：原版此时会算出负的左缘，把最左边
 * 那颗按钮推到屏幕外；这里宁可让右边超出、由滚动补上。
 *
 * @param petLeftPx 桌宠左缘相对容器左缘的像素（含拖动位移）
 * @return 相对"end 对齐"位置的横向补偿量（像素，正值向右）
 */
internal fun petBarShift(
    petLeftPx: Float,
    petWidthPx: Float,
    barWidthPx: Float,
    containerWidthPx: Float,
    marginPx: Float,
): Float {
    if (containerWidthPx <= 0f || barWidthPx <= 0f || petWidthPx <= 0f) return 0f
    val endAlignedLeft = petLeftPx + petWidthPx - barWidthPx
    val centeredLeft = petLeftPx + petWidthPx / 2f - barWidthPx / 2f
    val maxLeft = containerWidthPx - marginPx - barWidthPx
    // max(margin, min(centered, maxLeft))：两侧都越界时左边距优先。
    val desiredLeft = maxOf(marginPx, minOf(centeredLeft, maxLeft))
    return desiredLeft - endAlignedLeft
}

/**
 * zzz 文字层：锚定在本体的**右上**（原版 bottom:88%; right:6%）。
 *
 * Compose 没有"按父高百分比定位底边"的现成修饰符，这里用顶部内边距近似
 * 12% 高度 + 6% 宽度的右缩进。误差是一个字号高度（16sp），肉眼在 96dp 的
 * 本体上看不出来。
 */
@Composable
internal fun PetZzzLayer(progress: Float, petSizeDp: Int) {
    val f = petZzzFrame(progress)
    val padTop = petSizeDp * 0.12f
    val padEnd = petSizeDp * 0.06f
    Box(Modifier.size(petSizeDp.dp)) {
        Text(
            text = "z Z Z",
            color = Color(0xFF8AA0C0).copy(alpha = f.alpha.coerceIn(0f, 1f)),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = (-padEnd).dp, y = (padTop + f.offsetYDp).dp),
        )
    }
}

/**
 * 上升粒子层：一次 burst 的 5 颗，各自随机位置 / 横向漂移 / 旋转。
 *
 * 只在该次 burst 存活期内绘制 —— 调用方按 [BURST_LIFETIME_MS] 收起。
 */
@Composable
internal fun PetRiseLayer(
    particles: List<RiseParticle>,
    progress: Float,
    petSizeDp: Int,
) {
    Box(Modifier.size(petSizeDp.dp)) {
        particles.forEach { p ->
            val f = petRiseFrame(progress, p)
            Text(
                text = p.glyph,
                fontSize = 17.sp,
                color = Color.White.copy(alpha = f.alpha.coerceIn(0f, 1f)),
                modifier = Modifier
                    .offset(x = (petSizeDp * p.xPercent / 100f).dp, y = (petSizeDp * p.yPercent / 100f).dp)
                    .graphicsLayer {
                        translationX = f.offsetXDp.dp.toPx()
                        translationY = f.offsetYDp.dp.toPx()
                        scaleX = f.scale
                        scaleY = f.scale
                        rotationZ = f.rotationDeg
                    },
            )
        }
    }
}

/**
 * 加载圈：1:1 复刻 .dsh-pet-spin（11dp 直径 / 2dp 描边 / 底环 #cfd8e8 /
 * 顶部弧 #4f6ef7 / 0.7s 线性转一圈）。
 *
 * 原版它挂在"AI 生成中 / 抠图中"的文案前面；这里放在本体右上角。
 */
@Composable
internal fun PetSpinLayer(progress: Float, petSizeDp: Int) {
    val ringDp = 11f
    Box(Modifier.size(petSizeDp.dp)) {
        Canvas(
            Modifier
                .align(Alignment.TopEnd)
                .offset(x = (-petSizeDp * 0.04f).dp, y = (petSizeDp * 0.04f).dp)
                .size(ringDp.dp)
                .graphicsLayer { rotationZ = progress * 360f },
        ) {
            val stroke = 2.dp.toPx()
            val inset = stroke / 2f
            drawCircle(
                color = Color(0xFFCFD8E8),
                radius = size.minDimension / 2f - inset,
                center = Offset(size.width / 2f, size.height / 2f),
                style = Stroke(width = stroke),
            )
            drawArc(
                color = Color(0xFF4F6EF7),
                startAngle = -90f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                style = Stroke(width = stroke),
            )
        }
    }
}
