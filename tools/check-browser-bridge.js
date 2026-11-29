#!/usr/bin/env node
/**
 * 浏览器桥（dsh-browser-bridge）的门禁。
 *
 * ## 为什么需要它
 *
 * 这个扩展的全部逻辑是一段写在 Kotlin 字符串里的 500+ 行 JS。
 * 在它之前，插件仓只有编译、没有任何检查 —— 而它已经因为「没有测试」静默坏过两次：
 *
 *  - 1.1.0：多取了一层响应对象，eval 永远返回 undefined。编译通过、扩展加载成功、
 *    命令能跑，但结果永远是空的。用户看到的是「dsh-browser eval 什么都不输出」。
 *  - 1.1.0：丢掉 WebSocket 续帧，大图截屏永远失败。小图正常，大图静默截出空文件。
 *
 * 两次都不是编译错误，也都不会让 CI 变红。所以这个文件的存在理由很具体：
 * 把「内嵌 JS 还能不能跑」变成一条会在 CI 变红的检查。
 *
 * ## 一条重要的自我约束
 *
 * 这个文件里不重写 JS 的逻辑。要验证行为，就用 node --check 真跑语法、
 * 或者用正则钉源码里的调用形态 —— 但绝不在这里复刻一份实现再「验证」它。
 * 主仓的 check-userscripts.js 曾经在 JS 侧另写了一份 Kotlin 逻辑的模拟，
 * 结果「把实现改成永远返回全部，门禁照样全绿」—— 测试在验自己。
 *
 * v1.4.0 加了一组**真跑**的检查（--runtime 段）：把内嵌 JS 原样抠出来、
 * 起一个假的 CDP 对端、真的执行 dsh-browser，看它连不连得上、带不带 token、
 * 对端发 FIN 时多久失败。这里唯一的替身是**宿主那一侧**（假服务器），
 * 被测的客户端是源码里那一份，一行都没有重写。
 *
 * ## 两种模式
 *
 *   node tools/check-browser-bridge.js             常规门禁
 *   node tools/check-browser-bridge.js --mutation  变异测试（故意改坏源码，看门禁抓不抓得到）
 *
 * 变异测试必须做：断言写了不等于断言有用。3.4.0 的教训是「6 个变异全漏」，
 * 原因是那条断言追加在 process.exit(1) 之后、从来没执行过 —— 所以本文件的
 * 所有断言都在 process.exit 之前求值。
 */
const fs = require("fs");
const path = require("path");
const os = require("os");
const http = require("http");
const { execFileSync, spawn } = require("child_process");

const ROOT = path.resolve(__dirname, "..");
const BRIDGE = path.join(ROOT, "extensions/dsh-browser-bridge/src/main/kotlin/me/bmax/apatch/ext/browserbridge/BrowserBridgeExtension.kt");
const MANIFEST = path.join(ROOT, "extensions/dsh-browser-bridge/manifest.json");
const MUTATION = process.argv.indexOf("--mutation") >= 0;

if (!fs.existsSync(BRIDGE)) {
  console.log("  FAIL 找不到浏览器桥源码：" + BRIDGE);
  process.exit(1);
}

/**
 * 剥掉注释后的源码。
 *
 * **所有「代码里有没有 X」的断言都必须用它，不能用原文。**
 *
 * 理由：这个文件的 KDoc 极其详尽，而且刻意引用了被修掉的旧代码作为反例
 * （例如「以前这里直接 resolve(msg.result || {})」、「为什么读 /proc/net/unix 而不是推算 pid」、
 * v1.4.0 的「查询参数会进日志 / shell history / ps 输出」）。
 * 用原文判断的话：
 *  - 反向断言会假红（把说明文字当违规代码，让人去删一段有用的注释）
 *  - 正向断言会假绿（代码删了、注释还在，照样匹配）
 * 后者更危险：变异测试里「去掉 msg.error 判断」「去掉 /proc/net/unix」「去掉 destroy」
 * 三条就是这么漏抓的。
 */
function codeOf(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, "");
}

// 模拟 Kotlin 的 trimIndent：去掉非空行的公共缩进。
// 必须模拟它，否则 node --check 会因为 shebang 前面有缩进而报
// Invalid or unexpected token —— 那是假失败，会让人误以为 JS 坏了。
function trimIndent(s) {
  const lines = s.split("\n");
  if (lines.length && lines[0].trim() === "") lines.shift();
  const indents = lines.filter(function (l) { return l.trim(); }).map(function (l) { return (l.match(/^ */) || [""])[0].length; });
  const min = indents.length ? Math.min.apply(null, indents) : 0;
  return lines.map(function (l) { return l.slice(min); }).join("\n");
}

// Kotlin 模板插值换成占位符 —— 它们不是合法 JS。
function stripKotlinTemplates(s) {
  return s.replace(/\$\{[^}]*\}/g, "PLACEHOLDER").replace(/\$[A-Za-z_]\w*/g, "PLACEHOLDER");
}

/** 抠出所有三引号块（原文，未 trim）。 */
function extractJsBlocks(src) {
  const blocks = [];
  const re = /"""([\s\S]*?)"""/g;
  let m;
  while ((m = re.exec(src)) !== null) blocks.push(m[1]);
  return blocks;
}

/** trimIndent + 插值占位之后的内嵌 JS；拿不到返回空串。 */
function extractJs(src) {
  const js = extractJsBlocks(src).filter(function (b) { return /#!\/usr\/bin\/env node/.test(b); });
  if (js.length !== 1) return "";
  return stripKotlinTemplates(trimIndent(js[0]));
}

// ---------------------------------------------------------------- 断言集
//
// 每条断言是 { group, id, msg, test(ctx) }。做成数据而不是一串 if，
// 是为了让变异测试能对**同一套**断言反复求值 —— 变异测试要验的正是
// 「这些断言有没有用」，用另一套断言去验没有意义。

function buildChecks(ctx) {
  const CODE = ctx.CODE;
  const js = ctx.js;
  const mf = ctx.mf;
  const idx = ctx.idx;
  const list = [];
  function add(group, id, msg, test) { list.push({ group: group, id: id, msg: msg, test: test }); }

  const G_SYNTAX = "内嵌 JS 的语法";
  const G_13 = "1.3.0 加固：CDP 超时 / 协议错误 / socket 名";
  const G_TOKEN = "v1.4.0 #1：token 鉴权（请求头，不是查询参数）";
  const G_CDP = "v1.4.0 #2：自动直连 cdpPort";
  const G_FIN = "v1.4.0 #3：TCP FIN 即时失败";
  const G_MF = "manifest 一致性";

  // ---- 语法 ----
  add(G_SYNTAX, "js-blocks", "抠出了三引号块（共 " + ctx.blocks.length + " 个）", function () {
    return ctx.blocks.length >= 1;
  });
  add(G_SYNTAX, "js-single", "恰好有 1 个 JS 块（实际 " + ctx.jsBlocks + "）", function () {
    return ctx.jsBlocks === 1;
  });
  add(G_SYNTAX, "js-size", "JS 块长度合理（" + js.length + " 字节）—— 太短说明提取正则失配", function () {
    return js.length > 5000;
  });
  add(G_SYNTAX, "js-syntax", "node --check 通过" + (ctx.syntaxErr ? "：" + ctx.syntaxErr : ""), function () {
    return ctx.syntaxOk;
  });

  // ---- 1.3.0 ----
  // #16a-1 CDP 超时。
  // 钉的是「有没有真的挂一个定时器」，不是「常量存在」。只查常量能被
  // const CDP_TIMEOUT_MS = 30000 加一句注释骗过去，而超时压根没接上。
  add(G_13, "timeout-const", "CDP 超时常量为 30000 毫秒", function () {
    return /const\s+CDP_TIMEOUT_MS\s*=\s*30000/.test(CODE);
  });
  add(G_13, "timeout-set", "真的挂了 setTimeout（不是只有常量）", function () {
    return /setTimeout\s*\(/.test(CODE);
  });
  // 超时必须覆盖两个阶段：握手（http.request 还没 upgrade）与响应。
  const timeoutCount = (CODE.match(/setTimeout\s*\(/g) || []).length;
  add(G_13, "timeout-both", "超时覆盖握手与响应两个阶段（实际 " + timeoutCount + " 处）", function () {
    return timeoutCount >= 2;
  });
  // 超时后必须销毁连接。超时路径必须销毁的是**活着的那个 socket 与 req**。
  const tStart = CODE.indexOf("setTimeout(function () {");
  const timeoutCb = tStart >= 0 ? CODE.slice(tStart, tStart + 900) : "";
  add(G_13, "timeout-destroy", "超时回调同时销毁 liveSocket 与 req（只销毁一个 = 进程仍挂着）", function () {
    return /liveSocket\.destroy\(\)/.test(timeoutCb) && /req\.destroy\(\)/.test(timeoutCb);
  });
  // req 必须在 setTimeout 之前声明，否则超时回调踩 TDZ。
  add(G_13, "req-before-timer", "req 声明在 setTimeout 之前（否则超时回调会踩 TDZ）", function () {
    return CODE.indexOf("const req = http.request(") < CODE.indexOf("timer = setTimeout(");
  });
  // 判据是「分支条件真的读了 msg.error」，不是「文件里出现过这个字符串」。
  add(G_13, "msg-error-branch", "分支条件是 msg.error（改成 if (false) 会漏抓）", function () {
    return /if\s*\(\s*msg\.error\s*\)/.test(CODE);
  });
  add(G_13, "msg-error-detail", "把 code 与 message 都带进错误信息", function () {
    return /msg\.error\.code/.test(CODE) && /msg\.error\.message/.test(CODE);
  });
  // 单帧与分片是两条独立的解析路径，两条都必须把 error 交给 reject。
  // 只认一处的话，把其中一条改回「resolve 空对象」仍然全绿 —— 而那条
  // 恰好就是大图截屏走的路径（变异 M0e 验证过）。
  const errRejects = (CODE.match(/settle\s*\(\s*reject\s*,\s*\w+\.error\s*\)/g) || []).length;
  add(G_13, "error-to-reject", "协议错误被交给 reject，单帧与分片两条路径都在（实际 " + errRejects + " 处）", function () {
    return errRejects >= 2;
  });
  // 反向断言：不能把错误吞掉、resolve 空对象。剥注释再判 ——
  // KDoc 里恰好引用了这行旧代码作反例，不剥就是假红。
  add(G_13, "no-swallow", "代码里没有「把 error 吞掉、resolve 空对象」的旧写法（已剥注释）", function () {
    return !/resolve\s*\(\s*msg\.result\s*\|\|\s*\{\s*\}\s*\)/.test(CODE);
  });
  // #16a-3 socket 名刷新：读 /proc/net/unix 拿真实名字，不推算 pid。
  add(G_13, "proc-unix", "从 /proc/net/unix 读真实 socket 名（不推算 pid）", function () {
    return /\/proc\/net\/unix/.test(CODE);
  });
  // 查**调用点**而不是定义：只查函数名存在的话，把调用删掉仍然绿。
  add(G_13, "refresh-called", "降级路径真的调用了 refreshSocketPid（不是只定义）", function () {
    return /const live = refreshSocketPid\(\)/.test(CODE);
  });
  add(G_13, "refresh-guard", "多候选/零候选时明确不写", function () {
    return /live\.length\s*!==\s*1/.test(CODE);
  });

  // ---- v1.4.0 #1 token ----
  // 头名必须与宿主（DshCdpBridge）约定一致。改错一个字，客户端会把 token
  // 发给一个没人看的头，宿主回 403，而报错会指向「token 不对」——
  // 排查方向直接跑偏。
  add(G_TOKEN, "token-header-name", "鉴权头名是 X-Dsh-Cdp-Token（与宿主约定一致）", function () {
    return /const\s+HEADER_TOKEN\s*=\s*'X-Dsh-Cdp-Token'/.test(CODE);
  });
  // 查的是**真的把值写进头**，不是「常量存在」。
  add(G_TOKEN, "token-in-header", "token 真的被写进请求头（h[HEADER_TOKEN] = token）", function () {
    return /h\[HEADER_TOKEN\]\s*=\s*token/.test(CODE);
  });
  // 两个调用点都要带：GET /json/list 与 WebSocket 升级都是普通 HTTP 请求，
  // 宿主在两步都校验。只带一个的话，另一条路径拿到的是 403 握手失败。
  add(G_TOKEN, "token-on-get", "GET 请求带 token（查调用点，不是查定义）", function () {
    return /http\.get\(u,\s*\{\s*headers:\s*authHeaders\(cdpToken\)/.test(CODE);
  });
  add(G_TOKEN, "token-on-upgrade", "WebSocket 升级请求带 token（查调用点）", function () {
    return /headers:\s*authHeaders\(cdpToken,\s*\{[\s\S]{0,200}'Upgrade':\s*'websocket'/.test(CODE);
  });
  // 反向：token 绝不进 URL。查询参数会进访问日志、shell history、ps 输出。
  // 剥注释再判 —— 那段 KDoc 里恰好写了 ?token=... 这个反例。
  add(G_TOKEN, "token-not-in-url", "token 没有被拼进 URL（查询参数会进日志 / history / ps，已剥注释）", function () {
    return !/\?token=/.test(CODE) && !/['"]token=['"]\s*\+/.test(CODE);
  });
  // 403 必须当失败。以前 get() 不看状态码：targets 会把 {"error":"bad_token"}
  // 原样打出来、退出码还是 0 —— 用户以为命令成功了，只是「列表长这样」。
  add(G_TOKEN, "http-403-fails", "非 200（尤其 403）被当成失败，而不是把响应体当结果", function () {
    return /res\.statusCode\s*!==\s*200/.test(CODE) && /res\.statusCode\s*===\s*403/.test(CODE);
  });

  // ---- v1.4.0 #2 cdpPort ----
  add(G_CDP, "cdp-endpoint-called", "启动时真的调用了 cdpEndpoint(cfg0)（不是只定义）", function () {
    return /const direct = cdpEndpoint\(cfg0\)/.test(CODE) && /if\s*\(\s*direct\s*\)/.test(CODE);
  });
  add(G_CDP, "cdp-endpoint-assigned", "走 direct 分支时真的把 endpoint / token 赋给外层变量", function () {
    return /endpoint = direct\.endpoint/.test(CODE) && /cdpToken = direct\.token/.test(CODE);
  });
  // 字段名是契约（第二节）：cdpPort / cdpToken。写成 cdp_port 就永远读不到。
  add(G_CDP, "cdp-field-names", "按契约字段名读 cdpPort / cdpToken", function () {
    return /parseInt\(cfg\.cdpPort,\s*10\)/.test(CODE) && /cfg\.cdpToken/.test(CODE);
  });
  // 优先级：direct 分支必须排在 socket 探测之前。
  add(G_CDP, "cdp-before-fallback", "cdpPort 直连排在 adb forward 降级之前", function () {
    const d = CODE.indexOf("const direct = cdpEndpoint(cfg0)");
    const f = CODE.indexOf("const live = refreshSocketPid()");
    return d >= 0 && f >= 0 && d < f;
  });
  // cdpPort 是上一次启动写下的，App 重启后端口会变。转发器没起来时
  // 用户只会看到一句 connect ECONNREFUSED 127.0.0.1:39217 —— 端口号看着像
  // 他自己该去开的东西，实际上他什么也做不了。必须把「去确认调试通道」说出来。
  add(G_CDP, "cdp-refused-hint", "连不上内建转发器时提示去确认调试通道（不是只抛 ECONNREFUSED）", function () {
    return /ECONNREFUSED/.test(CODE) && /WebView 调试通道/.test(CODE.slice(CODE.indexOf("ECONNREFUSED")));
  });
  // 优雅降级：拿不到 cdpPort 时仍然给出 adb forward 的做法，而不是直接死。
  const ifDirect = CODE.indexOf("if (direct) {");
  const elseStart = ifDirect >= 0 ? CODE.indexOf("} else {", ifDirect) : -1;
  const fallbackBlock = elseStart >= 0 ? CODE.slice(elseStart, elseStart + 2200) : "";
  add(G_CDP, "fallback-adb-forward", "拿不到 cdpPort 时降级提示 adb forward（不是直接报错退出）", function () {
    return /adb forward tcp:9222 localabstract:/.test(fallbackBlock);
  });

  // ---- v1.4.0 #3 FIN ----
  // 对端优雅关闭（发 FIN）但不发 WebSocket close 帧时必须立刻 reject。
  // 只有 30 秒超时的话，用户要干等半分钟，还拿到一句「可能是页面卡死」。
  add(G_FIN, "fin-end-listener", "socket 上挂了 'end' 监听（干净 FIN）", function () {
    return /socket\.on\('end', function \(\) \{/.test(CODE);
  });
  add(G_FIN, "fin-close-listener", "socket 上挂了 'close' 监听（RST / 管道被 destroy 时没有 'end'）", function () {
    return /socket\.on\('close', function \(\) \{/.test(CODE);
  });
  // 挂在 socket 上，不是 req 上。实测：upgrade 之后 req 立刻触发 'close'
  // （连接已交给 socket），挂在 req 上会在刚握手成功时就误报「连接已关闭」。
  add(G_FIN, "fin-on-socket-not-req", "FIN 监听挂在 socket 上而不是 req 上（req 在 upgrade 后立刻 close）", function () {
    return !/req\.on\('close'/.test(CODE) && !/req\.on\('end'/.test(CODE);
  });
  // 两个监听都必须真的走 peerGone（而不是注册一个空函数）。
  add(G_FIN, "fin-calls-peergone", "两个监听都真的调 peerGone（不是注册空函数）", function () {
    return /socket\.on\('end', function \(\) \{\s*peerGone\(/.test(CODE) &&
      /socket\.on\('close', function \(\) \{\s*peerGone\(/.test(CODE);
  });
  // peerGone 必须先判 settled：正常收完响应后我们会自己 socket.end()，
  // 那也会触发 'close' —— 不判就会把成功变成一条假失败。
  const pgStart = CODE.indexOf("const peerGone = function");
  const peerGone = pgStart >= 0 ? CODE.slice(pgStart, pgStart + 400) : "";
  add(G_FIN, "fin-settled-guard", "peerGone 先判 settled（否则正常收尾会变成假失败）", function () {
    const s = peerGone.indexOf("if (settled) return;");
    return s >= 0 && s < peerGone.indexOf("settle(reject");
  });
  // 报错要说明「对端关闭」，而不是复用 30 秒超时那句 —— 否则排查方向错。
  add(G_FIN, "fin-error-text", "FIN 的错误信息说的是「连接被对端关闭」，不是 30 秒超时", function () {
    return /连接被对端关闭|连接已关闭/.test(peerGone);
  });

  // ---- manifest ----
  add(G_MF, "mf-version", "manifest 版本是合法 semver：" + (mf ? mf.version : "(读不到)"), function () {
    return !!mf && /^\d+\.\d+\.\d+$/.test(mf.version);
  });
  add(G_MF, "mf-id", "manifest id 正确（CI 按它做 matrix 与产物命名）", function () {
    return !!mf && mf.id === "dsh-browser-bridge";
  });
  add(G_MF, "idx-entry", "index.json 里有这个扩展", function () {
    return !!idx && !!ctx.idxEntry;
  });
  return list;
}

// ---------------------------------------------------------------- 求值

function evaluate(src) {
  const blocks = extractJsBlocks(src);
  const jsBlocks = blocks.filter(function (b) { return /#!\/usr\/bin\/env node/.test(b); });
  const js = extractJs(src);
  let syntaxOk = false;
  let syntaxErr = "";
  if (js) {
    const tmp = path.join(os.tmpdir(), "bridge-gate-" + process.pid + ".js");
    try {
      fs.writeFileSync(tmp, js);
      execFileSync(process.execPath, ["--check", tmp], { stdio: "pipe" });
      syntaxOk = true;
    } catch (e) {
      const st = (e && e.stderr) ? e.stderr.toString() : String((e && e.message) || "");
      syntaxErr = st.split("\n").slice(0, 4).join(" ");
    } finally {
      try { fs.unlinkSync(tmp); } catch (e2) { /* 删不掉不影响判定 */ }
    }
  }
  let mf = null;
  try { mf = JSON.parse(fs.readFileSync(MANIFEST, "utf8")); } catch (e) { mf = null; }
  let idx = null;
  try { idx = JSON.parse(fs.readFileSync(path.join(ROOT, "index.json"), "utf8")); } catch (e) { idx = null; }
  const idxEntry = idx && (idx.extensions || []).filter(function (e) { return e.id === "dsh-browser-bridge"; })[0];

  const ctx = {
    SRC: src, CODE: codeOf(src), js: js,
    blocks: blocks, jsBlocks: jsBlocks.length, syntaxOk: syntaxOk, syntaxErr: syntaxErr,
    mf: mf, idx: idx, idxEntry: idxEntry,
  };
  const checks = buildChecks(ctx);
  const results = checks.map(function (c) {
    let pass = false;
    try { pass = !!c.test(); } catch (e) { pass = false; }
    return { group: c.group, id: c.id, msg: c.msg, pass: pass };
  });
  return { ctx: ctx, checks: checks, results: results };
}

// ---------------------------------------------------------------- 变异测试

/** 全局替换（源码里同一个串可能在注释里也出现，只换第一处会让变异落错位置）。 */
function all(src, a, b) { return src.split(a).join(b); }

/** 从 from 之后找第一处 a 换成 b（用于同一串出现多次、只能改某一处的变异）。 */
function after(src, from, a, b) {
  const i = src.indexOf(from);
  if (i < 0) return src;
  const j = src.indexOf(a, i);
  if (j < 0) return src;
  return src.slice(0, j) + b + src.slice(j + a.length);
}

const MUTATIONS = [
  ["M0a 超时常量改成 0", function (s) { return all(s, "const CDP_TIMEOUT_MS = 30000;", "const CDP_TIMEOUT_MS = 0;"); }],
  ["M0b 超时回调不销毁 req", function (s) { return all(s, "try { req.destroy(); } catch (e) { }", ""); }],
  ["M0c 超时回调不销毁 socket", function (s) { return all(s, "try { if (liveSocket) liveSocket.destroy(); } catch (e) { }", ""); }],
  ["M0d 不判 msg.error", function (s) { return all(s, "if (msg.error) {", "if (false) {"); }],
  ["M0e 单帧路径把错误当空结果", function (s) { return all(s, "else settle(reject, r1.error);", "else settle(resolve, {});"); }],
  ["M0f 不读 /proc/net/unix", function (s) { return all(s, "/proc/net/unix", "/proc/net/tcp"); }],
  ["M0g 调 refreshSocketPid 但不用返回值", function (s) { return all(s, "const live = refreshSocketPid();", "refreshSocketPid(); var live = [];"); }],
  ["M0h 多候选也照样写", function (s) { return all(s, "if (live.length !== 1) return live;", "if (live.length < 1) return live;"); }],
  ["M0i req 声明挪到 setTimeout 之后", function (s) {
    const i = s.indexOf("            const req = http.request({");
    if (i < 0) return s;
    const j = s.indexOf("            });", i);
    if (j < 0) return s;
    const block = s.slice(i, j + 16);
    const rest = s.slice(0, i) + s.slice(j + 16);
    const k = rest.indexOf("            timer = setTimeout(function () {");
    if (k < 0) return s;
    const lineEnd = rest.indexOf("\n", k) + 1;
    return rest.slice(0, lineEnd) + block + "\n" + rest.slice(lineEnd);
  }],
  ["M1 token 不写进请求头", function (s) { return all(s, "if (token) h[HEADER_TOKEN] = token;", "if (token) { /* 忘了带 */ }"); }],
  ["M2 token 拼进查询参数", function (s) {
    return all(s, "endpoint = direct.endpoint;", "endpoint = direct.endpoint + '?token=' + direct.token;");
  }],
  ["M3 不走 cdpPort 直连", function (s) { return after(s, "const direct = cdpEndpoint(cfg0);", "if (direct) {", "if (false) {"); }],
  ["M4 字段名写错", function (s) { return all(s, "parseInt(cfg.cdpPort, 10)", "parseInt(cfg.cdp_port, 10)"); }],
  ["M5 不挂 'end' 监听", function (s) { return all(s, "socket.on('end', function () {", "socket.on('endx', function () {"); }],
  ["M6 不挂 'close' 监听", function (s) { return all(s, "socket.on('close', function () {", "socket.on('closex', function () {"); }],
  ["M7 FIN 监听挂到 req 上", function (s) { return all(s, "socket.on('end', function () {", "req.on('end', function () {"); }],
  ["M8 peerGone 不判 settled", function (s) {
    return after(s, "const peerGone = function", "if (settled) return;", "if (false) return;");
  }],
  ["M9 403 当成功", function (s) { return all(s, "if (res.statusCode !== 200) {", "if (false) {"); }],
  ["M10 头名写错", function (s) { return all(s, "const HEADER_TOKEN = 'X-Dsh-Cdp-Token';", "const HEADER_TOKEN = 'X-Dsh-Token';"); }],
  ["M11 GET 不带 token", function (s) { return all(s, "http.get(u, { headers: authHeaders(cdpToken) }", "http.get(u, {}"); }],
  // 这条变异必须把**所有**出现都换掉：源码里 adb forward 出现在三处
  // （usage 文本、/proc 探测到的 socket 提示、cdpPort 缺失时的降级提示）。
  // 只换一处的话，很可能换到别的块上，而降级块原样保留 —— 变异没落地却显示 MISS，
  // 首轮就是这样（after() 命中的是别处的 "} else {"）。
  ["M13 去掉 ECONNREFUSED 提示", function (s) {
    return all(s, "if (usedDirect && /ECONNREFUSED/.test(msg)) {", "if (false) {");
  }],
  ["M12 去掉 adb forward 降级提示", function (s) {
    return all(s, "adb forward tcp:9222 localabstract:", "manual forward: ");
  }],
];

/**
 * 运行时变异：这几条只有真跑才能观测到（静态断言抓不到，因为源码形态合法）。
 *
 *  - RM1 去掉 'end' / 'close' 监听 → 必须跑满 30 秒超时才失败（R2 回归）
 *  - RM2 升级请求不带 token → /json/list 能过，CDP 命令 403（只带一半 token 的经典形态）
 *  - RM3 GET 不带 token → 连 /json/list 都过不去
 *
 * ## 一条**故意不做**的运行时变异
 *
 * 「peerGone 不判 settled」在运行时是**观测不到**的：settle() 自己也有
 * 「if (settled) return」。也就是说 peerGone 里那行是第二道保险，
 * 去掉它不会改变任何可观测行为（顶多多一次无害的 socket.destroy()）。
 * 静态断言 fin-settled-guard 仍然钉着它 —— 那是防御性写法，
 * 但不是行为保证。这里如实记下来，免得以后有人拿「变异测试全绿」
 * 反推「这行有行为意义」。
 */
const RUNTIME_MUTATIONS = [
  ["RM1 去掉 FIN 监听（R2 回归）", function (s) {
    let m = s.split("socket.on('end', function () {").join("socket.on('endx', function () {");
    m = m.split("socket.on('close', function () {").join("socket.on('closex', function () {");
    return m;
  }],
  ["RM2 升级请求不带 token", function (s) {
    return all(s, "headers: authHeaders(cdpToken, {", "headers: ({");
  }],
  ["RM3 GET 不带 token", function (s) {
    return all(s, "http.get(u, { headers: authHeaders(cdpToken) }", "http.get(u, {}");
  }],
];

async function runRuntimeMutations(src) {
  console.log("");
  console.log("-- 运行时变异（每条要真跑一次 CLI，慢） --");
  let caught = 0;
  for (const m of RUNTIME_MUTATIONS) {
    const mutated = m[1](src);
    if (mutated === src) {
      console.log("  MISS   " + m[0] + " —— 变异没落地（源码形态变了，请更新变异串）");
      continue;
    }
    const results = await runRuntime(mutated);
    const fails = results.filter(function (x) { return !x.pass; });
    if (fails.length) {
      caught++;
      console.log("  CAUGHT " + m[0] + "  ← " + fails.length + " 项运行时断言变红");
      fails.forEach(function (f) { console.log("         · " + f.msg); });
    } else {
      console.log("  MISS   " + m[0] + " —— 运行时断言全绿，说明这几条没用");
    }
  }
  console.log("");
  console.log("运行时变异捕获 " + caught + "/" + RUNTIME_MUTATIONS.length);
  return caught === RUNTIME_MUTATIONS.length;
}

function runMutations(src) {
  const base = evaluate(src);
  const baseFails = base.results.filter(function (r) { return !r.pass; });
  console.log("");
  console.log("-- 变异测试 --");
  if (baseFails.length) {
    console.log("  基线就不绿（" + baseFails.length + " 项失败），先修基线再谈变异");
    baseFails.forEach(function (r) { console.log("    FAIL " + r.id + "  " + r.msg); });
    process.exit(1);
  }
  let caught = 0;
  MUTATIONS.forEach(function (m) {
    const mutated = m[1](src);
    if (mutated === src) {
      // 变异没落地 = 这条变异本身失效（源码形态变了但变异串没跟着改）。
      // 必须报出来，否则「捕获率」是虚的。
      console.log("  MISS   " + m[0] + " —— 变异没落地（源码形态变了，请更新变异串）");
      return;
    }
    const r = evaluate(mutated);
    const fails = r.results.filter(function (x) { return !x.pass; });
    if (fails.length) {
      caught++;
      console.log("  CAUGHT " + m[0] + "  ← " + fails.map(function (f) { return f.id; }).join(", "));
    } else {
      console.log("  MISS   " + m[0] + " —— 门禁全绿，这条断言没用");
    }
  });
  console.log("");
  console.log("静态变异捕获 " + caught + "/" + MUTATIONS.length);
  // 静态变异只覆盖静态断言。运行时那 9 条断言必须由运行时变异来验，
  // 否则它们可能是「永远为真」的装饰。
  return caught === MUTATIONS.length;
}

async function runAllMutations(src) {
  const staticOk = runMutations(src);
  const runtimeOk = await runRuntimeMutations(src);
  process.exit(staticOk && runtimeOk ? 0 : 1);
}

// ---------------------------------------------------------------- 运行时
//
// 这里唯一的替身是**宿主那一侧**（假 CDP 服务器）。被测的客户端是源码里
// 抠出来的那一份 JS，一行都没有重写 —— 与「在 JS 侧另写一份 Kotlin 逻辑的
// 模拟」是两件相反的事。

/**
 * 起一个假的 CDP 对端。
 *
 * @param opts.requireToken     非空时，缺头/错头一律 403（与 DshCdpBridge 语义一致）
 * @param opts.finAfterUpgrade  升级成功后只发 101、不发任何帧，然后主动 end()（模拟 R2）
 */
function startMock(opts) {
  return new Promise(function (resolve) {
    const seen = [];
    const srv = http.createServer(function (req, res) {
      const tok = req.headers["x-dsh-cdp-token"] || "";
      seen.push({ url: req.url, token: tok });
      if (opts.requireToken && tok !== opts.requireToken) {
        res.writeHead(403, { "content-type": "application/json" });
        res.end('{"error":"bad_token"}');
        return;
      }
      if (req.url === "/json/version") {
        res.writeHead(200, { "content-type": "application/json" });
        res.end(JSON.stringify({ Browser: "MockCDP/1.0", "Protocol-Version": "1.3" }));
        return;
      }
      if (req.url === "/json/list") {
        res.writeHead(200, { "content-type": "application/json" });
        res.end(JSON.stringify([{ type: "page", webSocketDebuggerUrl: "ws://127.0.0.1:" + srv.address().port + "/devtools/page/1" }]));
        return;
      }
      res.writeHead(404);
      res.end("nope");
    });
    srv.on("upgrade", function (req, socket) {
      const tok = req.headers["x-dsh-cdp-token"] || "";
      seen.push({ url: req.url, token: tok, upgrade: true });
      if (opts.requireToken && tok !== opts.requireToken) {
        socket.end("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n");
        return;
      }
      socket.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: x\r\n\r\n");
      if (opts.finAfterUpgrade) {
        // 关键：不发 WebSocket close 帧（0x8），直接 end() —— 就是 R2 那个情形。
        setTimeout(function () { try { socket.end(); } catch (e) { } }, 80);
        return;
      }
      if (opts.wsReply) {
        // 回一条真的 CDP 响应：只有真的读到客户端那一帧才回，避免时序假设。
        socket.once("data", function () {
          const body = JSON.stringify({ id: 1, result: { result: { type: "number", value: 42 } } });
          const payload = Buffer.from(body, "utf8");
          const head = payload.length < 126
            ? Buffer.from([0x81, payload.length])
            : Buffer.concat([Buffer.from([0x81, 126]), Buffer.from([payload.length >> 8, payload.length & 0xff])]);
          socket.write(Buffer.concat([head, payload]));
          // 写完就关 —— 真实 Chromium 也是这样。这一关同时验证了一件重要的事：
          // 客户端收完响应后会自己 socket.end()，对端的 FIN 随之到达，
          // 而 peerGone 必须因为 settled 已经为 true 而不把成功改成失败。
          setTimeout(function () { try { socket.end(); } catch (e) { } }, 20);
        });
      }
    });
    srv.listen(0, "127.0.0.1", function () { resolve({ srv: srv, port: srv.address().port, seen: seen }); });
  });
}

/** 把内嵌 JS 落成临时文件，并把 CFG 指到临时配置（源码里那个路径只有容器内才有）。 */
function materialize(js, cfgObj) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "bridge-run-"));
  const cfgPath = path.join(dir, "fs-bridge.json");
  fs.writeFileSync(cfgPath, JSON.stringify(cfgObj));
  const needle = "const CFG = '/root/.dsh/fs-bridge.json';";
  if (js.indexOf(needle) < 0) return { ok: false, reason: "源码里找不到 " + needle + "（无法把配置路径重定向到临时文件）" };
  const cli = js.split(needle).join("const CFG = " + JSON.stringify(cfgPath) + ";");
  const cliPath = path.join(dir, "dsh-browser.js");
  fs.writeFileSync(cliPath, cli);
  return { ok: true, dir: dir, cliPath: cliPath };
}

function runCli(cliPath, args, timeoutMs) {
  return new Promise(function (resolve) {
    const t0 = Date.now();
    const p = spawn(process.execPath, [cliPath].concat(args), { stdio: ["ignore", "pipe", "pipe"] });
    let out = "";
    let err = "";
    let killed = false;
    p.stdout.on("data", function (c) { out += c.toString(); });
    p.stderr.on("data", function (c) { err += c.toString(); });
    const timer = setTimeout(function () { killed = true; try { p.kill("SIGKILL"); } catch (e) { } }, timeoutMs || 8000);
    p.on("close", function (code) {
      clearTimeout(timer);
      resolve({ code: code, out: out, err: err, ms: Date.now() - t0, killed: killed });
    });
  });
}

/**
 * 真跑内嵌 JS 的一组检查。返回 [{pass, msg}]。
 *
 * 返回结果而不是直接打印，是为了让变异模式能拿同一组检查去验变异后的源码 ——
 * 「这些运行时断言有没有用」必须由变异测试来回答。
 */
async function runRuntime(src) {
  const out = [];
  const ok = function (cond, msg) { out.push({ pass: !!cond, msg: msg }); };
  const js = extractJs(src);
  if (!js) { ok(false, "抠不出 JS，运行时检查无法进行"); return out; }

  // R1 有 cdpPort 时自动直连，并带上 token。
  {
    const mock = await startMock({ requireToken: "tok-abc" });
    const m = materialize(js, { port: 3080, token: "fs-tok", cdpPort: mock.port, cdpToken: "tok-abc" });
    if (!m.ok) { ok(false, m.reason); mock.srv.close(); return out; }
    const r = await runCli(m.cliPath, ["version"], 8000);
    mock.srv.close();
    const hit = mock.seen.filter(function (s) { return s.url === "/json/version"; })[0];
    ok(r.code === 0 && /MockCDP/.test(r.out) && !!hit && hit.token === "tok-abc",
      "有 cdpPort 时自动直连并带上 token（退出码 " + r.code + "，" + r.ms + "ms，服务端收到的头=" +
      (hit ? (hit.token || "空") : "（没收到请求）") + "）");
    ok(!/adb forward/.test(r.err + r.out), "走通时不再提示 adb forward（那句会让人以为还要配对）");
    try { fs.rmSync(m.dir, { recursive: true, force: true }); } catch (e) { }
  }

  // R2 带错 token 必须被拒，且不能把 403 的响应体当结果打印。
  {
    const mock = await startMock({ requireToken: "tok-abc" });
    const m = materialize(js, { port: 3080, token: "fs-tok", cdpPort: mock.port, cdpToken: "tok-WRONG" });
    if (!m.ok) { ok(false, m.reason); mock.srv.close(); return out; }
    const r = await runCli(m.cliPath, ["version"], 8000);
    mock.srv.close();
    ok(r.code !== 0 && /403/.test(r.err), "带错 token 被拒（退出码 " + r.code + "，错误里提到 403）");
    ok(!/"error"\s*:\s*"bad_token"/.test(r.out), "403 的响应体没有被当成命令结果打印到 stdout");
    try { fs.rmSync(m.dir, { recursive: true, force: true }); } catch (e) { }
  }

  // R4 完整链路：/json/list 拿地址 → 带 token 升级 WebSocket → 收到真的 CDP 响应。
  // 这一条把「token 在升级那一步也带上了」变成实测，而不是只靠 FIN 用例间接推断
  // （FIN 用例里升级成功只是副作用，断言没盯着它）。
  {
    const mock = await startMock({ requireToken: "tok-abc", wsReply: true });
    const m = materialize(js, { port: 3080, token: "fs-tok", cdpPort: mock.port, cdpToken: "tok-abc" });
    if (!m.ok) { ok(false, m.reason); mock.srv.close(); return out; }
    const r = await runCli(m.cliPath, ["eval", "1+1"], 8000);
    mock.srv.close();
    const up = mock.seen.filter(function (s) { return s.upgrade; })[0];
    ok(r.code === 0 && r.out.trim() === "42",
      "eval 走完整链路拿到结果（退出码 " + r.code + "，stdout=" + JSON.stringify(r.out.trim()) + "）");
    ok(!!up && up.token === "tok-abc", "WebSocket 升级那一步也带了 token（服务端收到=" +
      (up ? (up.token || "空") : "（没有升级请求）") + "）");
    try { fs.rmSync(m.dir, { recursive: true, force: true }); } catch (e) { }
  }

  // R3 对端发 FIN 不发 close 帧：必须秒失败，而不是等满 30 秒。
  {
    const mock = await startMock({ requireToken: "tok-abc", finAfterUpgrade: true });
    const m = materialize(js, { port: 3080, token: "fs-tok", cdpPort: mock.port, cdpToken: "tok-abc" });
    if (!m.ok) { ok(false, m.reason); mock.srv.close(); return out; }
    const r = await runCli(m.cliPath, ["eval", "1+1"], 20000);
    mock.srv.close();
    ok(!r.killed && r.ms < 5000 && r.code !== 0,
      "对端 FIN 后立刻失败（" + r.ms + "ms，退出码 " + r.code + "，上限 5000ms；踩到旧行为会跑满 30 秒）");
    ok(/连接被对端关闭|连接已关闭/.test(r.err), "错误信息说明是「对端关闭」，不是 30 秒超时");
    ok(!/30 秒超时/.test(r.err), "没有落到 30 秒超时那句（那会把排查引向「页面卡死」）");
    try { fs.rmSync(m.dir, { recursive: true, force: true }); } catch (e) { }
  }
  return out;
}

// ---------------------------------------------------------------- main

(async function () {
  const SRC = fs.readFileSync(BRIDGE, "utf8");

  if (MUTATION) { await runAllMutations(SRC); return; }

  const ev = evaluate(SRC);
  let bad = 0;
  let n = 0;
  function ok(cond, msg) {
    n++;
    if (cond) console.log("  OK   " + msg);
    else { bad++; console.log("  FAIL " + msg); }
  }

  let lastGroup = null;
  ev.results.forEach(function (r) {
    if (r.group !== lastGroup) {
      lastGroup = r.group;
      console.log("");
      console.log("-- " + r.group + " --");
    }
    ok(r.pass, r.msg);
  });

  // manifest 版本不同步只警告（CI 回填 job 会在 release 后写）。
  const mf = ev.ctx.mf;
  const entry = ev.ctx.idxEntry;
  if (entry && mf && entry.version !== mf.version) {
    console.log("  WARN index.json 版本 " + entry.version + " 与 manifest " + mf.version + " 不同（CI 回填后会一致）");
  }

  console.log("");
  console.log("-- 运行时（真跑内嵌 JS，假宿主对端） --");
  const rt = await runRuntime(SRC);
  rt.forEach(function (x) { ok(x.pass, x.msg); });

  console.log("");
  if (bad > 0) {
    console.log(bad + " 项失败（共 " + n + " 项）");
    process.exit(1);
  }
  console.log("全部通过（" + n + " 项断言）");
})();
