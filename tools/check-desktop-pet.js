#!/usr/bin/env node
/**
 * 桌宠（dsh-desktop-pet）的门禁。
 *
 * ## 为什么需要它
 *
 * 这个扩展 v2.1.0 的全部工作就是"把 8 组动画的参数改成和原版一致"。而这类
 * 改动**没有一种编译器能检查**：把 idle 的 3200 写成 2600、把 happy 的第 4 个
 * 关键帧删掉、把 ease-out 写成 ease-in-out —— 全都编译通过、扩展加载成功、
 * 动画照播，只是"看着不对"。用户没法报障（"它动起来感觉不一样"不是 bug 报告），
 * 也没人会在 CI 里看出来。
 *
 * 所以这里把「参数是否仍是原版那套」变成一条会在 CI 变红的检查。
 *
 * ## 三条自我约束（对应契约第四节的铁律）
 *
 * 1. **不重写实现**：只读真实 Kotlin 源码做断言，不在 JS 侧另写一份动画逻辑再
 *    "验证"它 —— 那种测试验的是自己。
 * 2. **反向断言先剥注释**：本仓 KDoc 极详尽，而且刻意引用了旧写法作为反例
 *    （"3.4.0 用 FlowRow 自动换行"）。用原文判断会把说明文字当违规代码。
 * 3. **查调用点而不是符号定义**：setHappy 在 DesktopPet.kt 里定义一次、调用两次，
 *    用 indexOf 找定义的话，把两处调用删掉断言照样通过。
 */
'use strict';

const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.resolve(__dirname, '..');
const PET = path.join(ROOT, 'extensions/dsh-desktop-pet');
const SRC = path.join(PET, 'src/main/kotlin/io/github/dshfolk/desktoppet');

let total = 0;
let failed = 0;
function ok(cond, msg) {
  total++;
  if (cond) console.log('  OK   ' + msg);
  else { failed++; console.log('  FAIL ' + msg); }
}

function mustRead(file) {
  if (!fs.existsSync(file)) {
    console.log('  FAIL 找不到源文件：' + file);
    process.exit(1);
  }
  return fs.readFileSync(file, 'utf8');
}

/**
 * 剥掉注释后的源码。
 *
 * **所有"代码里有没有 X"的断言都必须用它。** 理由见文件头第 2 条。
 * 先剥块注释再剥行注释；KDoc 里引用的旧写法因此不会被当成违规代码。
 */
function codeOnly(src) {
  return src
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/^[ \t]*\/\/.*$/gm, '');
}

const ANIM = mustRead(path.join(SRC, 'PetAnimation.kt'));
const PET_UI = mustRead(path.join(SRC, 'DesktopPet.kt'));
const BUBBLE = mustRead(path.join(SRC, 'PetBubble.kt'));
const CHAT = mustRead(path.join(SRC, 'PetChat.kt'));
const RUNTIME = mustRead(path.join(SRC, 'PetRuntime.kt'));
const MANIFEST = JSON.parse(mustRead(path.join(PET, 'manifest.json')));
const INDEX = JSON.parse(mustRead(path.join(ROOT, 'index.json')));

const ANIM_C = codeOnly(ANIM);
const PET_C = codeOnly(PET_UI);
const BUBBLE_C = codeOnly(BUBBLE);
const CHAT_C = codeOnly(CHAT);
const RUNTIME_C = codeOnly(RUNTIME);

console.log('\n[1] 8 组动画的枚举：时长 / 循环 / 缓动');
const ENUMS = [
  ['IDLE', '3200', 'true', 'EASE_IN_OUT'],
  ['SLEEP', '3600', 'true', 'EASE_IN_OUT'],
  ['HAPPY', '900', 'false', 'EASE_OUT'],
  ['POP', '180', 'false', 'EASE_OUT'],
  ['POP2', '180', 'false', 'EASE_OUT'],
  ['ZZZ', '2400', 'true', 'EASE_IN_OUT'],
  ['RISE', '1100', 'false', 'EASE_OUT'],
  ['SP', '700', 'true', 'LINEAR'],
];
for (const item of ENUMS) {
  const re = new RegExp('\\b' + item[0] + '\\s*\\(\\s*' + item[1] + '\\s*,\\s*' + item[2] + '\\s*,\\s*PetEasing\\.' + item[3] + '\\s*\\)');
  ok(re.test(ANIM_C), item[0] + ' = (' + item[1] + 'ms, loop=' + item[2] + ', ' + item[3] + ')');
}

console.log('\n[2] 缓动必须是 CSS 的 cubic-bezier，不能用 Compose 的近似');
ok(/EASE_OUT\s*\(\s*0f\s*,\s*0f\s*,\s*0\.58f\s*,\s*1f\s*\)/.test(ANIM_C), 'EASE_OUT 控制点 = (0,0,.58,1)');
ok(/EASE_IN_OUT\s*\(\s*0\.42f\s*,\s*0f\s*,\s*0\.58f\s*,\s*1f\s*\)/.test(ANIM_C), 'EASE_IN_OUT 控制点 = (.42,0,.58,1)');
// 正向：两条驱动路径（infiniteRepeatable 与 animateTo）都必须显式 Linear。
// 反向：不允许出现"没指定 easing 的 tween(anim.durationMs)" —— 那会退回默认的
// FastOutSlowIn，与 petAnimFrame 里的缓动叠成两层。
//
// 这条反向断言是变异测试逼出来的：只写正向时，把**其中一处**的 easing 删掉，
// 另一处仍然匹配，门禁照样全绿（实测漏抓）。
const linearDrives = (ANIM_C.match(/tween\(\s*anim\.durationMs\s*,\s*easing\s*=\s*LinearEasing\s*\)/g) || []).length;
ok(linearDrives === 2, '两条进度驱动都显式用 LinearEasing（实际 ' + linearDrives + ' 处）');
ok(!/tween\(\s*anim\.durationMs\s*\)/.test(ANIM_C), '没有"未指定 easing 的 tween(anim.durationMs)"（那会退回默认缓动）');

console.log('\n[3] 每组关键帧的数值');
ok(/IDLE_Y\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*0f\s*,\s*-7f\s*,\s*0f\s*\)/.test(ANIM_C), 'idle 位移 0 / -7 / 0');
ok(/IDLE_ROT\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*-1f\s*,\s*1\.2f\s*,\s*-1f\s*\)/.test(ANIM_C), 'idle 旋转 -1 / +1.2 / -1');
ok(/SLEEP_Y\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*0f\s*,\s*-3f\s*,\s*0f\s*\)/.test(ANIM_C), 'sleep 位移 0 / -3 / 0');
ok(/SLEEP_S\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*1f\s*,\s*0\.985f\s*,\s*1f\s*\)/.test(ANIM_C), 'sleep 缩放 1 / .985 / 1');
ok(/brightness\s*=\s*0\.82f/.test(ANIM_C), 'sleep 滤镜 brightness(.82)');
ok(/saturation\s*=\s*0\.9f/.test(ANIM_C), 'sleep 滤镜 saturate(.9)');

ok(/HAPPY_STOPS\s*=\s*floatArrayOf\(\s*0f\s*,\s*0\.18f\s*,\s*0\.38f\s*,\s*0\.55f\s*,\s*0\.72f\s*,\s*1f\s*\)/.test(ANIM_C), 'happy 停靠点 0/18/38/55/72/100%');
ok(/HAPPY_Y\s*=\s*Keyframes\(\s*HAPPY_STOPS\s*,\s*floatArrayOf\(\s*0f\s*,\s*-18f\s*,\s*0f\s*,\s*-9f\s*,\s*0f\s*,\s*0f\s*\)/.test(ANIM_C), 'happy 位移 0/-18/0/-9/0/0');
ok(/HAPPY_SX\s*=\s*Keyframes\(\s*HAPPY_STOPS\s*,\s*floatArrayOf\(\s*1f\s*,\s*0\.95f\s*,\s*1\.06f\s*,\s*1f\s*,\s*1\.03f\s*,\s*1f\s*\)/.test(ANIM_C), 'happy scaleX 1/.95/1.06/1/1.03/1');
ok(/HAPPY_SY\s*=\s*Keyframes\(\s*HAPPY_STOPS\s*,\s*floatArrayOf\(\s*1f\s*,\s*1\.07f\s*,\s*0\.9f\s*,\s*1f\s*,\s*0\.96f\s*,\s*1f\s*\)/.test(ANIM_C), 'happy scaleY 1/1.07/.9/1/.96/1');

ok(/POP_S\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*0\.9f\s*,\s*1f\s*\)/.test(ANIM_C), 'pop 缩放 .9 → 1');
ok(/POP2_S\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*0\.96f\s*,\s*1f\s*\)/.test(ANIM_C), 'pop2 缩放 .96 → 1');
ok(/POP_Y\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*8f\s*,\s*0f\s*\)/.test(ANIM_C), 'pop/pop2 位移 8 → 0');
ok(/POP_ALPHA\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*0f\s*,\s*1f\s*\)/.test(ANIM_C), 'pop/pop2 透明度 0 → 1');

ok(/ZZZ_ALPHA\s*=\s*Keyframes\(\s*floatArrayOf\(\s*0f\s*,\s*0\.4f\s*,\s*1f\s*\)\s*,\s*floatArrayOf\(\s*0f\s*,\s*1f\s*,\s*0f\s*\)/.test(ANIM_C), 'zzz 透明度 0 → 1(40%) → 0');
ok(/ZZZ_Y\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*4f\s*,\s*-8f\s*\)/.test(ANIM_C), 'zzz 位移 +4 → -8');

ok(/RISE_ALPHA\s*=\s*Keyframes\(\s*floatArrayOf\(\s*0f\s*,\s*0\.12f\s*,\s*1f\s*\)\s*,\s*floatArrayOf\(\s*0f\s*,\s*1f\s*,\s*0f\s*\)/.test(ANIM_C), 'rise 透明度 0 → 1(12%) → 0');
ok(/RISE_Y\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*0f\s*,\s*-58f\s*\)/.test(ANIM_C), 'rise 位移 0 → -58');
ok(/RISE_S\s*=\s*Keyframes\([\s\S]{0,60}?floatArrayOf\(\s*0\.6f\s*,\s*0\.7f\s*\)/.test(ANIM_C), 'rise 缩放 .6 → .7');

console.log('\n[4] zzz 的锚定位置与样式');
ok(/text\s*=\s*"z Z Z"/.test(ANIM_C), 'zzz 文本 "z Z Z"');
ok(/0xFF8AA0C0/.test(ANIM_C), 'zzz 颜色 #8aa0c0');
ok(/letterSpacing\s*=\s*2\.sp/.test(ANIM_C), 'zzz 字距 2sp');
ok(/fontSize\s*=\s*16\.sp/.test(ANIM_C), 'zzz 字号 16sp');
ok(/fontWeight\s*=\s*FontWeight\.Bold/.test(ANIM_C), 'zzz 粗体');
ok(/petSizeDp\s*\*\s*0\.12f/.test(ANIM_C), 'zzz 顶部内边距 ≈ 12%（对应 bottom:88%）');
ok(/petSizeDp\s*\*\s*0\.06f/.test(ANIM_C), 'zzz 右侧内缩 6%（对应 right:6%）');
ok(/Alignment\.TopEnd/.test(ANIM_C), 'zzz 锚在右上');

console.log('\n[5] rise 粒子：5 颗 + 符号池 + 随机范围');
ok(/BURST_COUNT\s*=\s*5/.test(ANIM_C), '一次 burst 5 颗');
ok(/BURST_LIFETIME_MS\s*=\s*1150L/.test(ANIM_C), '粒子存活 1150ms');
// 源码里写成 \uXXXX 转义（避免不同工具链对 emoji 字面量的处理差异），
// 所以断言匹配的是**转义文本**，不是渲染出来的字符。
ok(/PAT_GLYPHS\s*=\s*listOf\(\s*"\\uD83D\\uDC96"\s*,\s*"\\u2728"\s*,\s*"\\uD83D\\uDC95"\s*,\s*"\\u2B50"\s*\)/.test(ANIM_C), '抚摸符号池 = 💖 ✨ 💕 ⭐');
ok(/FEED_GLYPHS\s*=\s*listOf\(\s*"\\uD83C\\uDF6A"\s*,\s*"\\uD83C\\uDF70"\s*,\s*"\\uD83C\\uDF6C"\s*,\s*"\\u2B50"\s*,\s*"\\uD83D\\uDC96"\s*\)/.test(ANIM_C), '喂食符号池 = 🍪 🍰 🍬 ⭐ 💖');
ok(/xPercent\s*=\s*18f\s*\+\s*random\.nextFloat\(\)\s*\*\s*62f/.test(ANIM_C), '粒子 x = 18 + rand*62');
ok(/yPercent\s*=\s*14f\s*\+\s*random\.nextFloat\(\)\s*\*\s*34f/.test(ANIM_C), '粒子 y = 14 + rand*34');
ok(/dxDp\s*=\s*-26f\s*\+\s*random\.nextFloat\(\)\s*\*\s*52f/.test(ANIM_C), '粒子 dx = -26 + rand*52');
ok(/rotDeg\s*=\s*-45f\s*\+\s*random\.nextFloat\(\)\s*\*\s*90f/.test(ANIM_C), '粒子 rot = -45 + rand*90');

console.log('\n[6] 气泡：尺寸 / 尖角');
ok(/widthIn\(\s*max\s*=\s*236\.dp\s*\)/.test(BUBBLE_C), '气泡 max-width 236dp');
// shadow 与 clip 两处都要是 14dp：只查"文件里存在 RoundedCornerShape(14.dp)"的话，
// 把 clip 那处改成 8dp，shadow 那处仍能匹配（变异测试实测漏抓）。
{
  const r14 = (BUBBLE_C.match(/RoundedCornerShape\(\s*14\.dp\s*\)/g) || []).length;
  ok(r14 === 2, '气泡圆角 14dp（shadow + clip 两处，实际 ' + r14 + ' 处）');
}
ok(/padding\(\s*horizontal\s*=\s*12\.dp\s*,\s*vertical\s*=\s*8\.dp\s*\)/.test(BUBBLE_C), '气泡内边距 12/8');
ok(/fontSize\s*=\s*13\.sp/.test(BUBBLE_C), '气泡字号 13sp');
ok(/Color\(0xFF333333\)/.test(BUBBLE_C), '气泡文字色 #333');
ok(/size\(\s*16\.dp\s*,\s*8\.dp\s*\)/.test(BUBBLE_C), '尖角 16dp × 8dp（8px 透明边框的等价物）');
ok(/moveTo\(\s*0f\s*,\s*0f\s*\)[\s\S]{0,160}lineTo\(\s*size\.width\s*,\s*0f\s*\)[\s\S]{0,200}lineTo\(\s*size\.width\s*\/\s*2f\s*,\s*size\.height\s*\)/.test(BUBBLE_C), '尖角是朝下的等腰三角');
ok(/drawPath\(\s*path\s*,\s*color\s*=\s*Color\.White\s*\)/.test(BUBBLE_C), '尖角颜色与气泡底一致（白）');

console.log('\n[7] 动作栏：一行不换行 + 贴边 + 在原版位置（下方）');
ok(!/FlowRow/.test(BUBBLE_C), '动作栏不使用 FlowRow（原版是一行不换行）');
ok(!/FlowRow/.test(PET_C), '桌宠不再使用 FlowRow');
ok(/horizontalScroll\(\s*scroll\s*\)/.test(BUBBLE_C), '极端宽度下用横向滚动兜底');
// 实测宽必须包含内边距：修饰符从外到内，onSizeChanged 排在 padding 之后会少测 8dp，
// 贴边计算随之偏小，动作条右侧顶出安全边距。
{
  const onSize = BUBBLE_C.indexOf('onSizeChanged');
  const padAfter = BUBBLE_C.indexOf('.padding(4.dp)');
  ok(onSize > 0 && padAfter > onSize, '动作栏的 onSizeChanged 在 padding(4dp) 之前（测到的是胶囊总宽）');
}
ok(/RoundedCornerShape\(\s*50\s*\)/.test(BUBBLE_C), '胶囊圆角（对应 border-radius:999）');
ok(/Color\(0xFFF1F3F6\)/.test(BUBBLE_C), '按钮底色 #f1f3f6');
ok(/Color\(0xFF888888\)/.test(BUBBLE_C), '关闭按钮字色 #888');
ok(/padding\(\s*top\s*=\s*14\.dp\s*\)/.test(PET_C), '动作栏在下方 14dp（对应 margin-top:14px）');
// 聊天面板与气泡在原版都是 bottom:104% —— 在**本体上方**。写在 Column 里就必须排在
// 本体之前；排在后面会跑到下方，和"点宠直聊在头顶弹出来"的观感完全相反。
{
  const chatAt = PET_C.indexOf('PetChatPanel(');
  // 锚点必须是代码：codeOnly() 会剥掉注释，'// ── 本体' 在 CODE 里永远找不到（踩过）。
  const petBoxAt = PET_C.indexOf('transformOrigin = TransformOrigin(0.5f, 1f)');
  ok(chatAt > 0 && petBoxAt > 0 && chatAt < petBoxAt, '聊天面板排在本体之前（对应 bottom:104%：在本体上方）');
  const bubbleAt = PET_C.indexOf('PetBubble(text = text)');
  ok(bubbleAt > 0 && bubbleAt < petBoxAt, '气泡也排在本体之前（在上方）');
}
ok(/PetAction\(\s*"抚摸"\s*\)\s*\{\s*doPat\(\)\s*\}/.test(PET_C), '动作栏「抚摸」调用 doPat()');
ok(/PetAction\(\s*"喂食"\s*\)\s*\{\s*doFeed\(\)\s*\}/.test(PET_C), '动作栏「喂食」调用 doFeed()');
ok(/PetAction\(\s*if\s*\(sleeping\)\s*"起床"\s*else\s*"睡觉"\s*\)\s*\{\s*toggleSleep\(\)\s*\}/.test(PET_C), '动作栏「睡觉/起床」调用 toggleSleep()');
ok(/PetAction\(\s*"换图"\s*\)/.test(PET_C) && /onChangeImage\(\)/.test(PET_C), '动作栏「换图」调用 onChangeImage()');
ok(/PetAction\(\s*"聊天"\s*\)/.test(PET_C) && /runtime\.openChat\(\)/.test(PET_C), '动作栏「聊天」打开聊天弹窗');
ok(/PetAction\(\s*"改名"\s*\)/.test(PET_C) && /onChangeName\(\)/.test(PET_C), '动作栏「改名」调用 onChangeName()');

console.log('\n[7b] 层级：叠加层不受本体变换影响（原版是兄弟节点）');
// 原版 #root 下 .dsh-pet-img 是唯一带 idle/sleep/happy 变换的元素；zzz、particle
// 是它的兄弟。若把三者嵌进同一个 graphicsLayer(scaleX/scaleY) 的 Box，
// 抚摸一下连粒子都会被压扁。
{
  // 取 graphicsLayer 块之后的代码，确认三个叠加层不在它的子内容里。
  const glAt = PET_C.indexOf('transformOrigin = TransformOrigin(0.5f, 1f)');
  ok(glAt > 0, '本体有 transformOrigin = 底部中心（对应 transform-origin:50% 100%）');
  // 找到该 graphicsLayer 修饰符所属 Box 的结束位置：以"叠加层"注释为界。
  // 分界点用**代码**锚点，不能用注释 —— codeOnly() 会把行注释剥掉，
  // 用 '// ── 叠加层' 去找永远得到 -1（实测踩过一次）。
  // 本体 Box 的内容只有 PetImageOrDefault 一项，它后面紧跟的就是 Box 的收尾大括号。
  const bodyEnd = PET_C.search(/PetImageOrDefault\(config = config, colorFilter = sleepFilter\)\s*\}/);
  ok(bodyEnd > glAt, '本体 Box 里只有图片一项（叠加层是它的兄弟，不继承缩放）');
  const splitAt = bodyEnd;
  const bodyBlock = PET_C.slice(glAt, splitAt);
  ok(!/PetZzzLayer/.test(bodyBlock), 'zzz 不在带变换的本体块里');
  ok(!/PetRiseLayer/.test(bodyBlock), '粒子不在带变换的本体块里');
  ok(!/PetSpinLayer/.test(bodyBlock), '加载圈不在带变换的本体块里');
  const overlayBlock = PET_C.slice(splitAt, splitAt + 900);
  ok(/PetZzzLayer/.test(overlayBlock) && /PetRiseLayer/.test(overlayBlock) && /PetSpinLayer/.test(overlayBlock), '三个叠加层都在兄弟块里');
}

console.log('\n[8] 交互：抚摸/喂食 = setHappy + burst + sayBubble');
ok(/fun doPat\(\)\s*\{[\s\S]*?setHappy\(\)[\s\S]*?runtime\.burst\(\s*PetRiseKind\.PAT\s*\)[\s\S]*?runtime\.say\(\s*PetScene\.PAT\s*,\s*2400\s*\)/.test(PET_C), 'doPat = setHappy + burst(PAT) + say(PAT, 2400)');
ok(/fun doFeed\(\)\s*\{[\s\S]*?setHappy\(\)[\s\S]*?runtime\.burst\(\s*PetRiseKind\.FEED\s*\)[\s\S]*?runtime\.say\(\s*PetScene\.FEED\s*,\s*2400\s*\)/.test(PET_C), 'doFeed = setHappy + burst(FEED) + say(FEED, 2400)');
ok(/actionsOpen\s*=\s*!actionsOpen/.test(PET_C), '点本体切换动作栏');
ok(/if\s*\(actionsOpen\)\s*runtime\.say\(\s*PetScene\.GREET\s*,\s*2600\s*\)/.test(PET_C), '打开动作栏时说 greet');
// 必须落在 **clickable 的点击分支**里，不能只是"文件里存在这句" ——
// toggleSleep() 里也有一处 say(WAKE)，只查存在性的话，把点击分支删掉照样绿
// （变异测试实测漏抓）。
ok(
  /clickable\s*\{[\s\S]{0,700}?if\s*\(sleeping\)\s*\{[\s\S]{0,300}?sleeping\s*=\s*false[\s\S]{0,200}?runtime\.say\(\s*PetScene\.WAKE\s*,\s*2400\s*\)/.test(PET_C),
  '点本体（睡着）→ 唤醒并说 wake（在 clickable 分支里）',
);

console.log('\n[9] AI 台词池：本地缓存秒回 + 后台补货 + 预设回退');
ok(/pool\.size\s*>=\s*2/.test(RUNTIME_C), '池里已有 2 句就不补货');
ok(/refilling\.add\(\s*scene\s*\)/.test(RUNTIME_C), '同一场景只允许一个补货请求在飞');
ok(/removeFirstOrNull\(\)/.test(RUNTIME_C), 'nextLine 先取池里的句子（秒回）');
ok(/refill\(\s*scene\s*\)[\s\S]{0,80}return\s+pooled/.test(RUNTIME_C), '取到池里的句子后立刻补货');
ok(/lexicon\.pick\(\s*scene\s*\)\s*\?:\s*scene\.label/.test(RUNTIME_C), '池空/模型不可用时回退预设词库');
ok(/if\s*\(\s*presetOnly\(\)\s*\)\s*return\s+preset\(/.test(RUNTIME_C), '预设模式完全不调模型');
// 粒子状态不能和 burst() 函数同名：Kotlin 允许，但读代码时 runtime.burst 指哪个要靠猜。
ok(/activeBurst\s+by\s+mutableStateOf/.test(RUNTIME_C), '粒子状态名 activeBurst（不与 burst() 函数同名）');
// 存活期到点必须真的清空：只查"文件里有 activeBurst = emptyList()"是不够的 ——
// 属性初始化那一行就是 emptyList()，删掉定时清空照样匹配（变异测试实测漏抓）。
ok(
  /delay\(\s*BURST_LIFETIME_MS\s*\)\s*\n\s*activeBurst\s*=\s*emptyList\(\)/.test(RUNTIME_C),
  '粒子存活期到点后清空（delay(BURST_LIFETIME_MS) 紧跟 activeBurst = emptyList()）',
);
ok(/particles\s*=\s*runtime\.activeBurst/.test(PET_C), '粒子层读的是 activeBurst（调用点已跟上重命名）');
ok(/chatOpen\s+by\s+mutableStateOf\(false\)/.test(RUNTIME_C), '聊天弹窗有独立开关');
ok(/fun sendChat\(/.test(RUNTIME_C) && /chatMessages\.add/.test(RUNTIME_C), 'sendChat 真的写进聊天记录');
ok(/PetAiClient\.Result\.Fail\s*->/.test(RUNTIME_C), 'AI 失败原因写进记录而不是静默丢弃');

console.log('\n[10] 聊天弹窗尺寸（原版 .dsh-pet-chat）');
ok(/width\(\s*248\.dp\s*\)/.test(CHAT_C), '聊天面板宽 248dp');
ok(/heightIn\(\s*max\s*=\s*170\.dp\s*\)/.test(CHAT_C), '正文区最大高 170dp');
ok(/Color\(0xFF4F6EF7\)/.test(CHAT_C), '用户气泡 #4f6ef7');
ok(/Color\(0xFFF1F3F6\)/.test(CHAT_C), 'AI 气泡 #f1f3f6');

console.log('\n[11] 版本号与市场清单');
ok(MANIFEST.version === '2.1.0', 'manifest 版本 2.1.0');
ok(MANIFEST.id === 'dsh-desktop-pet', 'manifest id 正确');
const entry = (INDEX.extensions || []).find((e) => e.id === 'dsh-desktop-pet');
ok(!!entry, 'index.json 里有 dsh-desktop-pet 条目');
if (entry) {
  // index.json 的 version/downloadUrl/sha256/sizeBytes 是**产物事实**，由 CI 的
  // 「回填 index.json」job 在 release 后写入，不是手填的。
  //
  // 所以这里允许两种合法状态：
  //  1. 与 manifest 一致（CI 已回填）—— 完整校验产物字段
  //  2. 落后于 manifest（刚抬版本、还没走 CI）—— 只要求它自洽，不要求指向新版本
  //
  // **不能要求「必须一致」**：那会让每次抬版本后的第一次 CI 必然红，
  // 而红的原因是流程正常、代码没问题 —— 那是最消耗信任的一类假红。
  const sameVersion = entry.version === MANIFEST.version;
  if (sameVersion) {
    ok(
      typeof entry.downloadUrl === 'string' &&
        entry.downloadUrl.indexOf('dsh-desktop-pet-' + MANIFEST.version + '.dshx') >= 0,
      'index.json 版本与 manifest 一致，且 downloadUrl 指向该版本产物',
    );
  } else {
    // 落后态：downloadUrl 必须指向**它自己声明的那个版本**，不能张冠李戴。
    ok(
      typeof entry.downloadUrl === 'string' &&
        entry.downloadUrl.indexOf('dsh-desktop-pet-' + entry.version + '.dshx') >= 0,
      'index.json 落后于 manifest（' + entry.version + ' < ' + MANIFEST.version +
        '），downloadUrl 与它自己声明的版本自洽',
    );
  }
  const placeholder = entry.sha256 === '' && entry.sizeBytes === 0;
  const filled = typeof entry.sha256 === 'string' && entry.sha256.length === 64 && entry.sizeBytes > 0;
  ok(placeholder || filled, 'sha256/sizeBytes 要么是空占位、要么是 64 位哈希 + 正数大小（不能是半填状态）');
}

// ─────────────────────────────────────────────────────────────────────────────
// 缓动模型：逐关键帧区间生效，不是整条时间轴
//
// 这是本项最大的缺陷，而上面 104 条断言**全部钉的是关键帧数值** ——
// 参数一个没错，形状却完全不同，门禁看不见。
//
// CSS 的 animation-timing-function 是**逐关键帧段**生效的（0%→50% 走一遍缓动，
// 50%→100% 再走一遍）。第一版把缓动套在整体 t 上，实测：
//   happy t=0.18 → -9.03dp（CSS: -18.00dp，差一半）
//   zzz   透明度 t=0.30 → 0.468（CSS: 0.871）
// ─────────────────────────────────────────────────────────────────────────────
console.log('\n── 缓动模型 ──');
{
  const A = ANIM; // 文件顶部已读过 PetAnimation.kt

  // Keyframes 必须接受 easing 参数
  ok(/internal class Keyframes\(/.test(A) && /private val easing: PetEasing/.test(A),
    'Keyframes 接受 easing 参数（缓动属于关键帧曲线，不属于调用方）');

  // at() 内部必须对区间比例做缓动
  // 不能用 indexOf('fun at(t: Float): Float') —— Easing 里也有同名方法，
  // indexOf 命中的是**第一个**（Easing 那个），于是断言看错了函数体。
  // 从 Keyframes 类的位置往后找。
  const kfAt = A.indexOf('internal class Keyframes(');
  const atAt = kfAt >= 0 ? A.indexOf('fun at(t: Float): Float', kfAt) : -1;
  const atBody = atAt >= 0 ? A.slice(atAt, atAt + 700) : '';
  ok(/val eased = easing\.at\(k\)/.test(atBody),
    'Keyframes.at() 对**区间比例 k** 做缓动（这是 CSS 的真实语义）');
  ok(/values\[i - 1\] \+ \(values\[i\] - values\[i - 1\]\) \* eased/.test(atBody),
    '插值用的是缓动后的比例（不是原始 k）');

  // petAnimFrame 不能再对整体 t 缓动 —— 那会变成「缓动的缓动」
  const pfAt = A.indexOf('internal fun petAnimFrame(');
  const pfBody = pfAt >= 0 ? A.slice(pfAt, pfAt + 400) : '';
  ok(!/anim\.easing\.at\(t/.test(pfBody),
    'petAnimFrame 不对整体 t 缓动（否则是缓动的缓动，形状更偏）');
  ok(/val e = t\.coerceIn\(0f, 1f\)/.test(pfBody), 'petAnimFrame 直接用线性 t');

  // zzz / rise 同样
  const zAt = A.indexOf('internal fun petZzzFrame(');
  const zBody = zAt >= 0 ? A.slice(zAt, zAt + 400) : '';
  ok(zBody.length > 0 && !/ZZZ\.easing\.at\(t/.test(zBody),
    'zzz 不对整体 t 缓动（它有 0/40%/100% 三帧，整体缓动会削平 40% 的峰值）');

  const rAt = A.indexOf('internal fun petRiseFrame(');
  const rBody = rAt >= 0 ? A.slice(rAt, rAt + 500) : '';
  ok(rBody.length > 0 && !/RISE\.easing\.at\(t/.test(rBody),
    'rise 不对整体 t 缓动（它有 0/12%/100% 三帧）');
  // dx / rot 必须走独立的位移曲线，不能拿 alpha 的缓动值去乘 ——
  // 那会跟着 12% 的透明度峰值走，位移在中段突然加速。
  ok(/RISE_TRAVEL\.at\(p\)/.test(rBody), 'rise 的 dx/rot 走独立位移曲线 RISE_TRAVEL');
  ok(!/particle\.dxDp \* e\b/.test(rBody), 'dx 没有拿整体缓动值去乘');
}

console.log('\n' + (failed === 0 ? '全部通过（' + total + ' 项）' : failed + ' / ' + total + ' 项失败'));
process.exit(failed === 0 ? 0 : 1);
