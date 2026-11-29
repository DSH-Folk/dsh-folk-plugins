#!/usr/bin/env node
/**
 * 浏览器桥（dsh-browser-bridge）的门禁。
 *
 * ## 为什么需要它
 *
 * 这个扩展的全部逻辑是一段写在 Kotlin 字符串里的 400+ 行 JS。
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
 */
const fs = require("fs");
const path = require("path");
const os = require("os");
const { execFileSync } = require("child_process");

const ROOT = path.resolve(__dirname, "..");
const BRIDGE = path.join(ROOT, "extensions/dsh-browser-bridge/src/main/kotlin/me/bmax/apatch/ext/browserbridge/BrowserBridgeExtension.kt");

let n = 0;
let bad = 0;
function ok(cond, msg) {
  n++;
  if (cond) console.log("  OK   " + msg);
  else { bad++; console.log("  FAIL " + msg); }
}

if (!fs.existsSync(BRIDGE)) {
  console.log("  FAIL 找不到浏览器桥源码：" + BRIDGE);
  process.exit(1);
}
const SRC = fs.readFileSync(BRIDGE, "utf8");

/**
 * 剥掉注释后的源码。
 *
 * **所有「代码里有没有 X」的断言都必须用它，不能用 SRC。**
 *
 * 理由：这个文件的 KDoc 极其详尽，而且刻意引用了被修掉的旧代码作为反例
 * （例如「以前这里直接 resolve(msg.result || {})」、「为什么读 /proc/net/unix 而不是推算 pid」）。
 * 用 SRC 判断的话：
 *  - 反向断言会假红（把说明文字当违规代码，让人去删一段有用的注释）
 *  - 正向断言会假绿（代码删了、注释还在，照样匹配）
 * 后者更危险：变异测试里「去掉 msg.error 判断」「去掉 /proc/net/unix」「去掉 destroy」
 * 三条就是这么漏抓的。
 */
const CODE = SRC.replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, "");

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

console.log("");
console.log("-- 内嵌 JS 的语法 --");
{
  const blocks = [];
  const re = /"""([\s\S]*?)"""/g;
  let m;
  while ((m = re.exec(SRC)) !== null) blocks.push(m[1]);
  ok(blocks.length >= 1, "抠出了三引号块（共 " + blocks.length + " 个）");

  // 只挑真正的 JS：以 shebang 开头的块。另一个块是给 Agent 看的 Markdown 文档。
  const jsBlocks = blocks.filter(function (b) { return /#!\/usr\/bin\/env node/.test(b); });
  ok(jsBlocks.length === 1, "恰好有 1 个 JS 块（实际 " + jsBlocks.length + "）");

  if (jsBlocks.length === 1) {
    const js = stripKotlinTemplates(trimIndent(jsBlocks[0]));
    ok(js.length > 5000, "JS 块长度合理（" + js.length + " 字节）—— 太短说明提取正则失配");
    const tmp = path.join(os.tmpdir(), "bridge-gate-" + process.pid + ".js");
    let syntaxOk = false;
    let errText = "";
    try {
      fs.writeFileSync(tmp, js);
      execFileSync(process.execPath, ["--check", tmp], { stdio: "pipe" });
      syntaxOk = true;
    } catch (e) {
      const st = (e && e.stderr) ? e.stderr.toString() : String((e && e.message) || "");
      errText = st.split("\n").slice(0, 4).join(" ");
    } finally {
      try { fs.unlinkSync(tmp); } catch (e2) { /* 删不掉不影响判定 */ }
    }
    ok(syntaxOk, "node --check 通过" + (syntaxOk ? "" : "：" + errText));
  }
}

console.log("");
console.log("-- 三项加固的行为形状 --");
{
  // #16a-1 CDP 超时。
  // 钉的是「有没有真的挂一个定时器」，不是「常量存在」。只查常量能被
  // const CDP_TIMEOUT_MS = 30000 加一句注释骗过去，而超时压根没接上。
  ok(/const\s+CDP_TIMEOUT_MS\s*=\s*30000/.test(CODE), "CDP 超时常量为 30000 毫秒");
  ok(/setTimeout\s*\(/.test(CODE), "真的挂了 setTimeout（不是只有常量）");
  // 超时必须覆盖两个阶段：握手（http.request 还没 upgrade）与响应。
  // 只覆盖后者的话，服务端接受了 TCP 却不回 101，客户端会永远挂在握手。
  const timeoutCount = (CODE.match(/setTimeout\s*\(/g) || []).length;
  ok(timeoutCount >= 2, "超时覆盖握手与响应两个阶段（实际 " + timeoutCount + " 处）");
  // 超时后必须销毁连接，否则 socket 泄漏、且 WebView 那边还占着调试通道。
  // 同理：只查 .destroy( 会被 req.destroy() / r.destroy() 这两处「非超时路径」满足。
  // 超时路径必须销毁的是**活着的那个 socket 与 req**，所以查超时回调体内的调用。
  const tStart = CODE.indexOf("setTimeout(function () {");
  const timeoutCb = tStart >= 0 ? CODE.slice(tStart, tStart + 900) : "";
  // 两处都要：liveSocket 与 req。只销毁一个的话，另一个仍占着资源，
  // 进程照样挂在那儿 —— 这正是「光 reject 不够」那句话在说的事。
  ok(/liveSocket\.destroy\(\)/.test(timeoutCb) && /req\.destroy\(\)/.test(timeoutCb),
    "超时回调同时销毁 liveSocket 与 req（只销毁一个 = 进程仍挂着）");
  // 不判它就会把错误当「成功但结果为空」。

  // req 必须在 setTimeout 之前声明。
  //
  // 超时回调要 req.destroy()，如果 req 声明在 setTimeout 之后，靠的是
  // 「定时器晚于同步代码」这个隐含时序。一旦有人把超时改到 0 或重排这段，
  // 就会变成 TDZ ReferenceError —— 而且是在超时那一刻才炸，最难查。
  ok(CODE.indexOf("const req = http.request(") < CODE.indexOf("timer = setTimeout("),
    "req 声明在 setTimeout 之前（否则超时回调会踩 TDZ）");
  // 判据是「分支条件真的读了 msg.error」，不是「文件里出现过这个字符串」。
  // 改成 if (false) 之后 msg.error 仍出现在 .code / .message / JSON.stringify 三处 ——
  // 只查出现次数会漏抓，而漏掉的正是「错误被静默吞掉」这个 bug 本身。
  ok(/if\s*\(\s*msg\.error\s*\)/.test(CODE), "分支条件是 msg.error（改成 if (false) 会漏抓）");
  ok(/msg\.error\.code/.test(CODE) && /msg\.error\.message/.test(CODE), "把 code 与 message 都带进错误信息");
  // `settle(reject, r2.error)`（先判 r.ok 再分派），字面 `reject(` 反而不出现。
  // 所以判据是「error 对象被交给了 reject」，两种形态都认。
  ok(/settle\s*\(\s*reject\s*,\s*\w+\.error\s*\)/.test(CODE) || /reject\s*\(\s*[\w.]*error/.test(CODE),
    "协议错误被交给 reject（settle(reject, x.error) 或 reject(x.error)）");
  // 而且不能同时又 resolve 一个空对象 —— 那会把错误吞掉。
  // 反向断言必须剥注释再判。
  //
  // 实现里的 KDoc 恰恰**引用**了这行旧代码作为反例（「以前这里直接 resolve(msg.result || {})」），
  // 不剥注释就会把说明文字当成违规代码 —— 那是假红，会让人去删一段有用的注释。
  // 这类坑在本项目已出现多次（见主仓 tools/_paths.js 的「剥注释会吃掉双斜杠」一节）。
  const codeOnly = SRC.replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, "");
  ok(!/resolve\s*\(\s*msg\.result\s*\|\|\s*\{\s*\}\s*\)/.test(codeOnly),
    "代码里没有「把 error 吞掉、resolve 空对象」的旧写法（已剥注释）");

  // #16a-3 socket 名刷新。
  // 读 /proc/net/unix 拿真实 socket 名，不推算 pid：
  // 容器里 process.pid 是容器视角，与宿主进程无关，猜不出来。
  ok(/\/proc\/net\/unix/.test(CODE), "从 /proc/net/unix 读真实 socket 名（不推算 pid）");
  // 查**调用点**而不是定义：只查函数名存在的话，把调用删掉仍然绿。
  ok(/const live = refreshSocketPid\(\)/.test(CODE), "启动时真的调用了 refreshSocketPid（不是只定义）");
  // 拿不到时必须不写 —— 写一个猜的 pid 比留一个旧的更糟。
  ok(/live\.length\s*!==\s*1/.test(CODE), "多候选/零候选时明确不写");
}

console.log("");
console.log("-- manifest 一致性 --");
{
  const MF = path.join(ROOT, "extensions/dsh-browser-bridge/manifest.json");
  if (fs.existsSync(MF)) {
    const mf = JSON.parse(fs.readFileSync(MF, "utf8"));
    ok(/^\d+\.\d+\.\d+$/.test(mf.version), "manifest 版本是合法 semver：" + mf.version);
    ok(mf.id === "dsh-browser-bridge", "manifest id 正确（CI 按它做 matrix 与产物命名）");
    const IDX = path.join(ROOT, "index.json");
    if (fs.existsSync(IDX)) {
      const idx = JSON.parse(fs.readFileSync(IDX, "utf8"));
      const entry = (idx.extensions || []).filter(function (e) { return e.id === "dsh-browser-bridge"; })[0];
      ok(!!entry, "index.json 里有这个扩展");
      // 版本不一致是正常的中间态（CI 回填 job 会在 release 后写），只警告不判红。
      if (entry && entry.version !== mf.version) {
        console.log("  WARN index.json 版本 " + entry.version + " 与 manifest " + mf.version + " 不同（CI 回填后会一致）");
      }
    }
  }
}

console.log("");
if (bad > 0) {
  console.log(bad + " 项失败（共 " + n + " 项）");
  process.exit(1);
}
console.log("全部通过（" + n + " 项断言）");