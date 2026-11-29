#!/usr/bin/env node
/*
 * 极简启动壳（dsh-minimal-shell）源码门禁 —— v3.5.0 #7 / #9。
 *
 * ## 这个脚本为什么存在
 *
 * v2.2 的任务是「把 3.4.0 里所有『跳宿主页』的残留换成自实现」。那种改动最容易
 * 假装做完：删掉一颗按钮的同时补一句 KDoc「已改为自实现」，编译绿、界面看着也在，
 * 而实际调用点根本没接上。3.4.0 的 check-userscripts 就是这么翻车的 ——
 * 它在 JS 侧另写了一份 Kotlin 逻辑的模拟，实现改成「永远返回全部」门禁照样全绿。
 *
 * 所以这里守三条：
 *
 * 1. 查真实调用点，不查符号定义存在。判据一律是「某个名字在剥掉注释之后还出现在源码里」，
 *    并且对「包装层写好了但页面没调」的情况单独设断言。
 * 2. 所有断言都在 exit 之前，最后才汇总。
 * 3. 反向断言先剥注释。KDoc 里引用被删掉的旧代码是**正确的文档写法**，用原文判会假红。
 *
 * ## 它不做什么
 *
 * 不编译、不跑真机。它抓的是「声明了但没接线」「接线了但还留着旧出口」这一类，
 * 抓不到类型错误与 API 签名不匹配 —— 那要靠 CI 的 gradle。
 */
'use strict';

const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const EXT = path.join(ROOT, 'extensions', 'dsh-minimal-shell');
const SRC = path.join(EXT, 'src', 'main', 'kotlin', 'io', 'github', 'dshfolk', 'minimalshell');

// 用字符码而不是字面量：这个文件本身要经过多层文本传递，反斜杠转义最容易在这里被吃掉，
// 而吃掉之后的表现是 SyntaxError 或者「剥注释永远剥不干净」—— 都是静默的坏。
const NL = String.fromCharCode(10);
const BS = String.fromCharCode(92);
const SQ = String.fromCharCode(39);
const DQ = String.fromCharCode(34);

const failures = [];
const passes = [];
function ok(name) { passes.push(name); }
function bad(name, detail) { failures.push(detail ? name + ' — ' + detail : name); }

function readOrFail(p, label) {
  try {
    return fs.readFileSync(p, 'utf8');
  } catch (e) {
    bad('读取 ' + label, p + '：' + e.message);
    return null;
  }
}

/**
 * 剥掉注释，保留字符串字面量的内容（因为要查的正是 UI 文案）。
 *
 * 为什么不能简单地把 // 到行尾全删：字符串里的 https:// 会被当成行注释吃掉后半截，
 * 于是那条赋值在门禁眼里变成残句。这里用状态机逐字符走，字符串内的 // 不算注释。
 *
 * 注释一律替换成一个空格而不是删掉：删掉会把 a /x/ b 拼成 ab，
 * 让「不该出现 X」的匹配出现跨词的假结果。
 */
function stripComments(src) {
  let out = '';
  let i = 0;
  const n = src.length;
  while (i < n) {
    const c = src[i];
    const d = src[i + 1];
    if (c === '/' && d === '/') {
      while (i < n && src[i] !== NL) i++;
      out += ' ';
      continue;
    }
    if (c === '/' && d === '*') {
      i += 2;
      while (i < n && !(src[i] === '*' && src[i + 1] === '/')) i++;
      i += 2;
      out += ' ';
      continue;
    }
    if (c === DQ && src.slice(i, i + 3) === DQ + DQ + DQ) {
      i += 3;
      while (i < n && src.slice(i, i + 3) !== DQ + DQ + DQ) { out += src[i]; i++; }
      i += 3;
      continue;
    }
    if (c === DQ || c === SQ) {
      const quote = c;
      out += c;
      i++;
      while (i < n) {
        if (src[i] === BS) { out += src[i] + (src[i + 1] || ''); i += 2; continue; }
        out += src[i];
        if (src[i] === quote) { i++; break; }
        i++;
      }
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

function countOf(hay, needle) {
  if (!needle) return 0;
  let n = 0;
  let at = 0;
  while (true) {
    const k = hay.indexOf(needle, at);
    if (k < 0) return n;
    n++;
    at = k + needle.length;
  }
}

const KOTLIN_FILES = [
  'MinimalShellExtension.kt',
  'MinimalShellScreen.kt',
  'MinimalManager.kt',
  'MinimalAdminPages.kt',
  'MinimalAdmin.kt',
  'MinimalNav.kt',
  'MinimalFloatingNav.kt',
  'MinimalConfig.kt',
  'MinimalConfigUi.kt',
  'MinimalHome.kt',
  'MinimalTheme.kt',
  'MinimalUiKit.kt',
  'SillyComponents.kt',
];

const raw = {};
const code = {};
for (const f of KOTLIN_FILES) {
  const p = path.join(SRC, f);
  const t = readOrFail(p, f);
  if (t === null) continue;
  raw[f] = t;
  code[f] = stripComments(t);
}

const manifestText = readOrFail(path.join(EXT, 'manifest.json'), 'manifest.json');
const indexText = readOrFail(path.join(ROOT, 'index.json'), 'index.json');

// ── 门禁 1：跳宿主页的出口必须真的没了（#7） ─────────────────────────
{
  const manager = code['MinimalManager.kt'] || '';
  const screen = code['MinimalShellScreen.kt'] || '';

  if (countOf(manager, 'onOpenHostTab') === 0) ok('MinimalManager 不再有 onOpenHostTab 参数');
  else bad('MinimalManager 仍有 onOpenHostTab', 'count=' + countOf(manager, 'onOpenHostTab'));

  if (countOf(screen, 'onOpenHostTab') === 0) ok('MinimalShellScreen 不再传 onOpenHostTab');
  else bad('MinimalShellScreen 仍在传 onOpenHostTab', 'count=' + countOf(screen, 'onOpenHostTab'));

  const jumpLabels = ['宿主扩展页', '宿主页', '完整设置'];
  for (const label of jumpLabels) {
    const needle = 'PillButton(' + DQ + label + DQ;
    const hits = countOf(manager, needle) + countOf(screen, needle);
    if (hits === 0) ok('没有 PillButton(' + DQ + label + DQ + ') 跳转按钮');
    else bad('仍有跳转按钮 PillButton(' + DQ + label + DQ + ')', 'count=' + hits);
  }

  if (countOf(screen, 'onBack =') >= 1) ok('MinimalShellScreen 仍把 onBack 接给管理中心');
  else bad('MinimalShellScreen 没把 onBack 接给管理中心');
}

// ── 门禁 2：AdminSeam 的每个方法都必须有真实调用点（#7） ─────────────
{
  const admin = code['MinimalAdmin.kt'] || '';
  const pages = code['MinimalAdminPages.kt'] || '';

  const seamCalls = [
    'seam.listExtensions(',
    'seam.setExtensionEnabled(',
    'seam.uninstallExtension(',
    'seam.checkExtensionUpdates(',
    'seam.installExtension(',
    'seam.restartApp(',
    'seam.listScripts(',
    'seam.setScriptEnabled(',
    'seam.uninstallScript(',
    'seam.updateScript(',
    'seam.listPlugins(',
    'seam.installPlugin(',
    'seam.uninstallPlugin(',
    'seam.settings.get(',
    'seam.settings.set(',
  ];
  for (const c of seamCalls) {
    const n = countOf(admin, c);
    if (n >= 1) ok('MinimalAdmin 调用了 ' + c + ' ×' + n);
    else bad('MinimalAdmin 缺少调用 ' + c);
  }

  const wrapperUses = [
    'MinimalAdmin.listExtensions(',
    'MinimalAdmin.setExtensionEnabled(',
    'MinimalAdmin.uninstallExtension(',
    'MinimalAdmin.checkExtensionUpdates(',
    'MinimalAdmin.installExtension(',
    'MinimalAdmin.restartApp(',
    'MinimalAdmin.listScripts(',
    'MinimalAdmin.setScriptEnabled(',
    'MinimalAdmin.uninstallScript(',
    'MinimalAdmin.updateScript(',
    'MinimalAdmin.listPlugins(',
    'MinimalAdmin.installPlugin(',
    'MinimalAdmin.uninstallPlugin(',
    'MinimalAdmin.readSetting(',
    'MinimalAdmin.writeSetting(',
  ];
  for (const c of wrapperUses) {
    const n = countOf(pages, c);
    if (n >= 1) ok('管理页调用了 ' + c + ' ×' + n);
    else bad('管理页缺少调用 ' + c);
  }

  const hardcoded = ['dsh.port', 'dsh.runtimeVersion', 'dsh.mirror', 'dsh.browserMode',
    'dsh.webviewDebug', 'dsh.themeMode', 'dsh.dynamicColor'];
  for (const h of hardcoded) {
    const needle = DQ + h + DQ;
    const n = countOf(pages, needle) + countOf(admin, needle);
    if (n === 0) ok('没有硬编码设置键 ' + needle);
    else bad('硬编码设置键 ' + needle, 'count=' + n);
  }
  const keyUses = countOf(pages, 'SettingsKeys.');
  if (keyUses >= 6) ok('管理页使用 SettingsKeys 常量 ×' + keyUses);
  else bad('管理页使用 SettingsKeys 太少', 'count=' + keyUses);

  const hintDef = countOf(admin, 'fun unavailableHint(');
  const hintUse = countOf(pages, 'MinimalAdmin.unavailableHint(');
  if (hintDef === 1 && hintUse >= 1) ok('unavailableHint 有定义且被真实调用 ×' + hintUse);
  else bad('unavailableHint 定义/调用不匹配', 'def=' + hintDef + ' use=' + hintUse);

  // 版本号写在 unavailableHint 里（唯一的文案出处），所以查 admin 与 pages 的合集：
  // 断言的是「用户能看到的那句话里有 3.5.0」，不是「它必须写在某个特定文件」。
  if (countOf(admin, '3.5.0') + countOf(pages, '3.5.0') >= 1) {
    ok('降级文案点明需要宿主 3.5.0');
  } else {
    bad('降级文案没点明需要宿主 3.5.0');
  }

  // **每个**管理页都要画降级块，不是只画一处。
  // 变异测试漏过一次：三个页面把 AdminUnavailable 换成空 Spacer、只留设置页那处，
  // 上面那条断言照样通过 —— 因为文案常量本身还在。所以这里数调用次数。
  const unavailableCalls = countOf(pages, 'AdminUnavailable(');
  // 1 处是定义，4 处是四个页面的调用
  if (unavailableCalls >= 5) ok('四个管理页都画了降级块（AdminUnavailable ×' + unavailableCalls + '）');
  else bad('有管理页没画降级块', 'AdminUnavailable 出现 ' + unavailableCalls + ' 次（应 ≥5：1 定义 + 4 调用）');

  // 检查更新失败**不能**被说成「已是最新」（契约与宿主市场页同款要求）。
  // 判据是失败分支里的赋值形态：清空 updates 之后紧接着给错误提示。
  const failBranch = new RegExp('updates = emptyMap\\(\\)[ ]*' + NL + '[ ]*notice = it');
  if (failBranch.test(pages)) ok('检查更新失败走错误提示，不谎报「已是最新」');
  else bad('检查更新失败可能被当成「已是最新」');

  // 不许在壳里复刻「待重启」判据（契约第一节硬约定 1）。
  // 允许的是读 ExtAdminItem.needsRestart；禁止的是自己拿 enabled/loaded 推。
  const replicate = ['bootLoadedIds', 'sessionMutated', '.enabled != item.loaded', '.loaded != item.enabled'];
  for (const bad1 of replicate) {
    const n = countOf(pages, bad1) + countOf(admin, bad1);
    if (n === 0) ok('没有复刻待重启判据（' + bad1 + '）');
    else bad('复刻了待重启判据 ' + bad1, 'count=' + n);
  }
  const usesHostVerdict = countOf(pages, 'item.needsRestart');
  if (usesHostVerdict >= 1) ok('待重启标签读宿主结论 ExtAdminItem.needsRestart ×' + usesHostVerdict);
  else bad('待重启标签没读宿主结论');
}

// ── 门禁 3：不许绕过宿主自己写扩展/脚本状态（3.4.0 的血泪） ───────────
{
  const all = Object.values(code).join(NL);
  for (const forbidden of ['dsh_ext_state', 'enabled_ids', 'dsh_userscripts_enabled']) {
    const n = countOf(all, forbidden);
    if (n === 0) ok('没有直接写宿主 prefs 键 ' + forbidden);
    else bad('出现了绕过宿主的 prefs 键 ' + forbidden, 'count=' + n);
  }
  for (const forbidden of ['ExtensionEngine', 'ExtensionRegistry', 'Userscripts.setEnabled']) {
    const n = countOf(all, forbidden);
    if (n === 0) ok('没有触碰 ' + forbidden);
    else bad('出现了 ' + forbidden, 'count=' + n);
  }
}

// ── 门禁 4：悬浮按钮必须真的走 ui.slot 注册（#9） ────────────────────
{
  const ext = code['MinimalShellExtension.kt'] || '';
  const nav = code['MinimalFloatingNav.kt'] || '';
  const screen = code['MinimalShellScreen.kt'] || '';

  const regSlot = countOf(ext, 'ExtensionUiRegistry.registerSlot(');
  if (regSlot === 1) ok('MinimalShellExtension 调用了 registerSlot 一次');
  else bad('registerSlot 调用次数不是 1', 'count=' + regSlot);

  if (countOf(ext, 'ExtensionUiRegistry.Slot.HOME_CARD') >= 1) ok('槽位是 HOME_CARD');
  else bad('没注册到 HOME_CARD 槽位');

  if (countOf(ext, 'MinimalFloatingNav(') >= 1) ok('槽位内容调用了 MinimalFloatingNav');
  else bad('槽位内容没有调用 MinimalFloatingNav');

  if (countOf(nav, 'detectDragGestures(') === 1) ok('悬浮按钮注册了拖动手势');
  else bad('悬浮按钮没有拖动手势', 'count=' + countOf(nav, 'detectDragGestures('));

  if (countOf(nav, 'snapTarget') >= 2) ok('悬浮按钮有贴边吸附目标');
  else bad('悬浮按钮没有贴边吸附');

  const navRefs = countOf(nav, 'MinimalShellNav.');
  if (navRefs >= 3) ok('悬浮按钮读取 MinimalShellNav ×' + navRefs);
  else bad('悬浮按钮没有接 MinimalShellNav', 'count=' + navRefs);

  const attach = countOf(screen, 'MinimalShellNav.attach(');
  const detach = countOf(screen, 'MinimalShellNav.detach(');
  if (attach === 1 && detach === 1) ok('外壳在 DisposableEffect 里 attach/detach 导航状态');
  else bad('外壳没有正确 attach/detach 导航状态', 'attach=' + attach + ' detach=' + detach);

  if (countOf(screen, 'onDispose') >= 1) ok('外壳有 onDispose 复位');
  else bad('外壳没有 onDispose 复位');

  if (countOf(nav, 'constraints.hasBoundedWidth') >= 1) ok('悬浮按钮用有界约束换算位置');
  else bad('悬浮按钮没有做有界约束检查');

  // 按钮必须真的能点，而且点下去**要么返回、要么开管理页**。
  // 变异漏过一次：把 clickable 换掉之后门禁全绿 —— 因为上面那些断言只查了「注册了槽位」
  // 和「有拖动」，一个拖得动但点不动的球完全符合它们。
  if (countOf(nav, '.clickable {') >= 1) ok('悬浮按钮可点击');
  else bad('悬浮按钮不可点击');
  if (countOf(nav, 'MinimalShellNav.back()') >= 1 && countOf(nav, 'MinimalShellNav.openManager()') >= 1) {
    ok('悬浮按钮同时接了「返回」与「打开管理」');
  } else {
    bad('悬浮按钮没有同时接返回与管理入口');
  }
  // 手势不能挂在整层上：外层铺满（宿主给的 Modifier 就是 fillMaxSize），
  // 一旦它消费触摸，下面整个页面都点不动。
  if (countOf(nav, 'fillMaxSize()') <= 1) ok('只有一层铺满（手势不在整层上）');
  else bad('悬浮层有多处 fillMaxSize（可能吃掉整页点击）', 'count=' + countOf(nav, 'fillMaxSize()'));
}

// ── 门禁 4b：配置缓存必须是 Compose 状态（否则开关改了界面不动） ────
//
// 这一条来自一个真实故障类：MinimalConfigHolder 原来用普通字段缓存，配
// remember(currentTab) 的快照 —— 用户在设置里关掉悬浮按钮，按钮还挂在屏幕上，
// 因为宿主那棵浮层树没有理由重组。编译绿、门禁绿、真机上就是「开关没反应」。
{
  const cfg = code['MinimalConfig.kt'] || '';
  const screen = code['MinimalShellScreen.kt'] || '';
  if (countOf(cfg, 'private var cached by mutableStateOf') === 1) {
    ok('MinimalConfigHolder 的缓存是 Compose 状态');
  } else {
    bad('MinimalConfigHolder 的缓存不是 Compose 状态（改配置不会触发重组）');
  }
  if (countOf(screen, 'remember(currentTab) { MinimalConfigHolder.read() }') === 0) {
    ok('外壳不在组合期快照配置');
  } else {
    bad('外壳用 remember 快照了配置（改完要切 Tab 才生效）');
  }
  // 槽位 lambda 必须真的读配置（否则「关掉悬浮按钮」这个开关是死的）
  const ext = code['MinimalShellExtension.kt'] || '';
  if (countOf(ext, 'MinimalConfigHolder.read().showFloatingNav') === 1) {
    ok('槽位 lambda 读配置决定是否画悬浮按钮');
  } else {
    bad('槽位 lambda 没读 showFloatingNav（开关会是死的）');
  }
}

// ── 门禁 5：不许在扩展里自己注册 BackHandler（#9 的返回语义归宿主） ──
{
  const all = Object.values(code).join(NL);
  const n = countOf(all, 'BackHandler(');
  if (n === 0) ok('扩展没有自己注册 BackHandler');
  else bad('扩展注册了 BackHandler（会与宿主抢事件）', 'count=' + n);
}

// ── 门禁 6：版本与清单 ──────────────────────────────────────────────
{
  const ext = code['MinimalShellExtension.kt'] || '';
  let mf = null;
  try { mf = JSON.parse(manifestText || '{}'); } catch (e) { bad('manifest.json 不是合法 JSON', e.message); }

  if (mf) {
    if (mf.version === '2.2.0') ok('manifest version = 2.2.0');
    else bad('manifest version 不是 2.2.0', String(mf.version));

    if (mf.minAppVersion === '3.5.0') ok('minAppVersion = 3.5.0');
    else bad('minAppVersion 不是 3.5.0', String(mf.minAppVersion));

    const caps = Array.isArray(mf.declaredCaps) ? mf.declaredCaps : [];
    for (const c of ['ui.shell', 'ui.config', 'ui.slot']) {
      if (caps.includes(c)) ok('declaredCaps 含 ' + c);
      else bad('declaredCaps 缺 ' + c);
    }

    const m = /const[ ]+val[ ]+VERSION[ ]*=[ ]*"([^"]+)"/.exec(ext);
    if (m && m[1] === mf.version) ok('VERSION 常量与 manifest 一致（' + m[1] + '）');
    else bad('VERSION 常量与 manifest 不一致', m ? m[1] + ' vs ' + mf.version : 'VERSION 未找到');
  }

  if (indexText) {
    try {
      const idx = JSON.parse(indexText);
      const entry = (idx.extensions || []).find((e) => e.id === 'dsh-minimal-shell');
      if (!entry) {
        bad('index.json 里没有 dsh-minimal-shell 条目');
      } else {
        if (Array.isArray(entry.declaredCaps) && entry.declaredCaps.includes('ui.slot')) {
          ok('index.json 条目的 declaredCaps 含 ui.slot');
        } else {
          bad('index.json 条目的 declaredCaps 缺 ui.slot');
        }
        if (typeof entry.description === 'string' && entry.description.length > 0) {
          ok('index.json 条目有描述');
        } else {
          bad('index.json 条目描述为空');
        }
      }
    } catch (e) {
      bad('index.json 不是合法 JSON', e.message);
    }
  }
}

// ── 门禁 7：文件必须真的存在（防「删了文件忘了改引用」） ────────────
{
  const mustExist = ['MinimalNav.kt', 'MinimalFloatingNav.kt', 'MinimalAdmin.kt', 'MinimalAdminPages.kt'];
  for (const f of mustExist) {
    if (fs.existsSync(path.join(SRC, f))) ok('存在 ' + f);
    else bad('缺少 ' + f);
  }
  if (!fs.existsSync(path.join(SRC, 'MinimalManage.kt'))) ok('MinimalManage.kt 已删除');
  else bad('MinimalManage.kt 仍然存在（3.4.0 的只读投影层应已删除）');
}

// ── 汇总（在所有断言之后） ──────────────────────────────────────────
console.log('极简启动壳门禁：通过 ' + passes.length + ' 项');
for (const p of passes) console.log('  ✓ ' + p);

if (failures.length > 0) {
  console.log('');
  console.log('失败 ' + failures.length + ' 项：');
  for (const f of failures) console.log('  ✗ ' + f);
  process.exit(1);
}

console.log('全部通过。');
