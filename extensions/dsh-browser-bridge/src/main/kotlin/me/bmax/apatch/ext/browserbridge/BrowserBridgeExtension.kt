package me.bmax.apatch.ext.browserbridge

import me.bmax.apatch.dsh.ext.DshExtension
import me.bmax.apatch.dsh.ext.DshExtensionHost
import me.bmax.apatch.dsh.ext.ExtensionHookRegistry
import me.bmax.apatch.dsh.ext.HostSwitch

/**
 * 浏览器桥：让容器里的 dsh 操作应用内的 WebView。
 *
 * ## 这个扩展自己做了哪些事
 *
 * 1. **开浏览器模式** —— 不开的话 WebView 只加载回环的 dsh 页面，没有"别的网页"可操作。
 * 2. **开 WebView 调试通道** —— 容器里的 `dsh-browser` 靠它连进来。
 * 3. **把 `dsh-browser` 命令装进容器** —— 脚本在下面，通过 `host.container` 落盘。
 *
 * 第 3 条是这一版的重点：命令由扩展提供，宿主不再内置。卸载扩展时宿主按归属标记
 * 把命令一并摘掉，不会留下"我卸载了、命令还在"。
 *
 * ## 为什么装命令要等 onContainerReady
 *
 * onLoad 在 App 启动时跑，那时运行时可能还没装（首次启动、刚清数据）。往不存在的
 * rootfs 里写命令只会失败。宿主在"运行时可用"时回调 onContainerReady，那里才是
 * 正确的安装时机。
 */
class BrowserBridgeExtension : DshExtension {

    override fun onLoad(host: DshExtensionHost) {
        // 浏览器模式先开：调试通道只在有页面可操作时才有意义。
        val browserOk = host.host.set(HostSwitch.BROWSER_MODE, true)
        if (!browserOk) {
            // 只有 manifest 没声明才会走到这里 —— 那是打包错误，不是用户的问题。
            host.log("无法开启浏览器模式：manifest 未声明 host:browser-mode")
        }
        // 调试通道**必须**自己开。
        //
        // 1.1.0 及以前只开了浏览器模式，靠用户在设置里手动打开调试通道 —— 但扩展的整个
        // 卖点就是「装好就能用」，用户没有任何理由知道要去哪开它。表现是：扩展显示已启用、
        // 命令也装进容器了，一执行就报「WebView 调试通道没有开启」，而那句提示只说要用户
        // 去开，扩展自己却什么都没做。
        val debugOk = host.host.set(HostSwitch.WEBVIEW_DEBUG, true)
        if (!debugOk) {
            host.log("无法开启 WebView 调试通道：manifest 未声明 host:webview-debug")
        }
        // 提示词注入：让容器里的 Agent **知道**有这个命令。
        //
        // 不注入的话，命令在容器里躺着但没人会去用 —— Agent 不知道它存在，用户也不知道
        // 该让 Agent 做什么。注入走 host-facts.json 的 sections（见宿主 DshHostPrompt），
        // 每轮重新读取，装/卸扩展不必重启 dsh。
        registerPromptHook(host)
        host.log(
            "浏览器桥已加载（浏览器模式=" + host.host.get(HostSwitch.BROWSER_MODE) +
                "，调试通道=" + host.host.get(HostSwitch.WEBVIEW_DEBUG) + "）",
        )
    }

    /**
     * 容器就绪：装命令。
     *
     * **幂等**：宿主可能在重装运行时、切换通道后再调一次。
     * `installCommand` 本身是"写文件 + 写归属标记"，重复调用结果相同，
     * 所以这里直接装，不做额外的存在性判断。
     */
    override fun onContainerReady(host: DshExtensionHost) {
        val ok = host.container.installCommand("dsh-browser", BROWSER_CLI)
        if (ok) {
            host.log("已把 dsh-browser 装进容器")
        } else {
            // 装失败不是致命错误：容器可能还没就绪、或 rootfs 只读。
            // 下次 onContainerReady 会再试。
            host.log("安装 dsh-browser 失败，等下次容器就绪时重试")
        }
    }

    /**
     * 卸载时**不**关浏览器模式。
     *
     * 用户可能自己在用它浏览网页，替他关掉是另一种意外。命令由宿主按归属标记收回，
     * 这里不用管；调试通道也由宿主按"有没有已启用扩展声明它"自动失效。
     */
    override fun onUnload() {
    }


    /**
     * 把 `dsh-browser` 的用法写进系统提示词。
     *
     * 内容只讲**怎么用**，不讲实现：Agent 需要知道命令名、四个子命令、以及那个绕不开的
     * 前置条件（先 adb forward）。写得含糊的话，Agent 会去猜端口、或者直接放弃。
     *
     * 走 `before` 而不是 `around`：`around` 能拦下宿主默认实现（返回 false 就整段跳过），
     * 而这里只想**追加**一段，没有理由能影响别的扩展。
     */
    private fun registerPromptHook(host: DshExtensionHost) {
        ExtensionHookRegistry.before(host.id, ExtensionHookRegistry.Point.PROMPT_RENDER) { payload ->
            // sections 是宿主推荐的追加位（见 DshHostPrompt.collectExtensionPrompts）。
            // 类型是 MutableList<String>；取不到就静默跳过 —— 钩子抛异常会被宿主记日志，
            // 但那条日志说的是"钩子失败"，对排查提示词没出现没有帮助。
            val sections = payload["sections"] as? MutableList<*> ?: return@before
            @Suppress("UNCHECKED_CAST")
            (sections as MutableList<String>).add(PROMPT_SECTION)
        }
    }

    private companion object {
        /**
         * 注入到系统提示词里的说明。
         *
         * 用 trimIndent 而不是手写缩进：这段文字会原样进提示词，多余的前导空格会被
         * 模型当成格式信号（它可能据此认为这是引用块）。
         */
        val PROMPT_SECTION = """
        |## 浏览器操作（dsh-browser）
        |
        |容器里装了 `dsh-browser`，可以通过 DevTools 协议操作应用内的 WebView：
        |
        |- `dsh-browser targets` —— 列出可调试的页面
        |- `dsh-browser version` —— 打印 WebView 的 DevTools 版本
        |- `dsh-browser eval "<js>"` —— 在页面里执行 JS，打印返回值
        |- `dsh-browser shot <file>` —— 截屏保存为 PNG
        |
        |前置条件：需要在应用里开启 WebView 调试通道，并做一次端口转发
        |（`adb forward tcp:9222 localabstract:<socket>`），然后用
        |`--endpoint http://127.0.0.1:9222` 指定地址。socket 名可以在应用设置里看到。
        """.trimMargin()

        /**
         * `dsh-browser` 的脚本正文。
         *
         * ## 为什么内嵌在代码里而不是放 assets
         *
         * 扩展的 assets 要在运行期从扩展目录读，而 .dshx 里只有 manifest + classes.dex
         * （见扩展仓库的打包步骤）。内嵌进 dex 是唯一不需要改打包格式的做法。
         *
         * ## 它是自包含的
         *
         * 自带最小 CDP 客户端（手写 WebSocket 握手），不依赖容器里有没有 ws 包 ——
         * 依赖运行时的内部 node_modules 会在 dsh 升级时静默坏掉。
         */
        val BROWSER_CLI = """
        #!/usr/bin/env node
        const fs = require('fs');
        const http = require('http');
        const CFG = '/root/.dsh/fs-bridge.json';
        
        function usage() {
          console.error([
            'usage: dsh-browser <command> [options]',
            '',
            '  targets                          列出可调试的页面',
            '  version                          打印 WebView 的 DevTools 版本',
            '  eval <js>                        在页面里执行 JS，打印结果',
            '  shot <file>                      截屏保存为 PNG',
            '',
            'options:',
            '  --endpoint <url>   DevTools 地址（默认由 adb forward 提供）',
            '',
            '需要先在应用里打开「WebView 调试通道」，并做一次端口转发：',
            '  adb forward tcp:9222 localabstract:<webviewSocket>',
            'socket 名可以在应用设置里看到。',
          ].join('\n'));
        }
        
        function fail(msg) { console.error('dsh-browser: ' + msg); process.exit(1); }

        /** 读 fs-bridge.json；文件不存在或内容坏了返回 null。 */
        function readCfg() {
          try {
            if (!fs.existsSync(CFG)) return null;
            return JSON.parse(fs.readFileSync(CFG, 'utf8'));
          } catch (e) { return null; }
        }

        /**
         * 从内核的 unix socket 表里读**当前真实存在**的 WebView 调试 socket 名。
         *
         * 为什么读 /proc/net/unix 而不是推算 pid：
         *  - socket 名形如 webview_devtools_remote_<pid>，这个 pid 是**宿主 App 进程**的，
         *    而容器里的 process.pid 是容器内视角的，两者无关，猜不出来。
         *  - /proc/net/unix 是内核维护的 socket 表，里面列出的名字就是**活着的 socket 本身**。
         *    这是真实值，不是推算。
         *  - 容器由 proot 启动、不隔离 PID 命名空间（宿主 DshRuntime 的注释也这么写：
         *    「proot 不隔离 PID，容器内 /proc 看到宿主全部进程」），所以容器内能看到它。
         *
         * 读不到（权限或 SELinux 限制）就返回空数组 —— 调用方据此**不写文件**。
         */
        function liveWebviewSockets() {
          const out = [];
          try {
            const text = fs.readFileSync('/proc/net/unix', 'utf8');
            const lines = text.split('\n');
            for (let i = 0; i < lines.length; i++) {
              const m = lines[i].match(/webview_devtools_remote_\d+/);
              if (m && out.indexOf(m[0]) < 0) out.push(m[0]);
            }
          } catch (e) { /* 读不到就当作不知道 */ }
          return out;
        }

        /**
         * 把 fs-bridge.json 里的 webviewSocket 校正成**当前真实**的 socket 名。
         *
         * ## 为什么需要这一步
         *
         * 宿主写这个文件时取的是 SharedPreferences 里记下的 socket 名，而那个名字是上一次
         * WebView 创建时写进去的（DshWebUiActivity 的 setWebviewDebugSocket）。App 重启后
         * 宿主进程 pid 变了，prefs 里却还是旧 pid —— 容器按旧名字去连，连不上，报的却是
         * 「调试通道没有开启」，与真实原因毫无关系。
         *
         * ## 什么时候**不**写
         *
         *  - 拿不到真实值（/proc/net/unix 读不到，或里面没有任何 webview socket）：
         *    写一个猜的 pid 比留一个旧的更糟 —— 下一次排查会从错误的地方开始。
         *  - 找到多个候选（设备上不止一个开着调试的 WebView 进程）：判不出哪个属于本应用。
         *  - 与文件里已经一致。
         *
         * @return 本次看到的真实 socket 列表（空数组 = 没拿到）
         */
        function refreshSocketPid() {
          const live = liveWebviewSockets();
          if (live.length !== 1) return live;   // 0 个：不知道；多个：判不出
          const cfg = readCfg();
          if (!cfg) return live;                // 文件都没有，交给上层报「没开启」
          const real = live[0];
          if (cfg.webviewSocket === real) return live;
          // 只改 webviewSocket，port / token 原样带过去 —— 那两个是宿主写的，
          // 重写整个对象时漏掉它们会把文件桥一起弄坏。
          cfg.webviewSocket = real;
          try {
            fs.writeFileSync(CFG, JSON.stringify(cfg));
            console.error('dsh-browser: 已把 fs-bridge.json 的 webviewSocket 校正为 ' + real);
          } catch (e) { /* 写不了就算了，不影响本次使用 */ }
          return live;
        }
        
        const argv = process.argv.slice(2);
        if (argv.length === 0 || argv[0] === '-h' || argv[0] === '--help') { usage(); process.exit(argv.length ? 0 : 1); }
        
        let endpoint = '';
        const rest = [];
        for (let i = 0; i < argv.length; i++) {
          if (argv[i] === '--endpoint') { endpoint = argv[++i] || ''; }
          else rest.push(argv[i]);
        }
        
        if (!endpoint) {
          // 每次进程启动先校正一次 socket 名（见 refreshSocketPid 的 KDoc）。
          //
          // 放在这里、而不是每个子命令各自调用：所有需要 socket 的路径都从这一处过，
          // 而且只有真的要用 socket 时才去读 /proc（用 --endpoint 的调用完全不受影响）。
          const live = refreshSocketPid();

          let socket = '';
          const cfg = readCfg();
          if (cfg) socket = cfg.webviewSocket || '';

          if (!socket) {
            // 分两种情形报错：/proc 里明明有 socket，说明调试通道是开着的，
            // 只是 fs-bridge.json 里没记下来（宿主还没写、或写的时候通道还没开）。
            // 这时说「没开启」是错的，会把人引到设置页去白找一圈。
            if (live.length > 0) {
              fail('fs-bridge.json 里没有 socket 记录，但系统里检测到 ' + live.length +
                   ' 个调试 socket（' + live.join(', ') + '）。\n' +
                   '可以先用 --endpoint 配合转发：\n' +
                   '  adb forward tcp:9222 localabstract:' + live[0] + '\n' +
                   '  dsh-browser ... --endpoint http://127.0.0.1:9222');
            }
            fail('WebView 调试通道没有开启。请在应用设置里打开它，或用 --endpoint 指定 adb forward 的地址。');
          }
          // 抽象 socket 不能直接 HTTP 访问，必须经 adb forward。
          // 这里只提示，不猜一个端口 —— 猜错了报的错更难懂。
          fail('检测到 socket ' + socket + '，但它需要先转发：\n' +
               '  adb forward tcp:9222 localabstract:' + socket + '\n' +
               '然后用 --endpoint http://127.0.0.1:9222 重试。');
        }
        
        /**
         * 最小 CDP 客户端：手写 WebSocket 握手 + 单帧收发。
         *
         * ## 为什么不引 ws 依赖
         *
         * 容器里 node_modules 确实有 ws（dsh 的依赖），但那是**运行时的内部细节**：
         * dsh 换版本、换打包方式都可能让它消失，而那时这个 CLI 会静默坏掉。
         * 手写一份只够发一条命令的实现（约 40 行），比绑一个不受控的依赖稳。
         *
         * 只支持：客户端发起、文本帧、无分片、payload < 64KB。CDP 的单条响应
         * 基本都在这个范围内；截屏 base64 可能超，所以 shot 走的是分片读取。
         */
        /** CDP 无响应的等待上限。超时就主动断开并报错，绝不无限挂着。 */
        const CDP_TIMEOUT_MS = 30000;

        /**
         * 处理一条 id=1 的 CDP 响应：有 error 就 reject，否则 resolve(result)。
         *
         * ## 为什么必须显式检查 msg.error
         *
         * CDP 把**协议级错误**放在响应的 error 字段里，而不是用 WebSocket 层错误：
         *   { id: 1, error: { code: -32601, message: "'Foo.bar' wasn't found" } }
         * 这类错误的来源是方法名拼错、参数类型不对、域没启用 —— 都是用户会真的踩到的。
         *
         * 以前这里直接 `resolve(msg.result || {})`：error 被丢掉，result 是 undefined 于是
         * 变成 {}，调用方拿到一个空对象，按「成功但结果为空」继续走。于是 `eval` 打印
         * [无返回值: unknown]、`shot` 报「截屏返回空」—— 真正的原因（方法不存在、参数错）
         * 被彻底掩盖，用户完全无从下手。
         *
         * code 与 message 都要带上：那是用户唯一能拿去搜索/反馈的东西。
         */
        function cdpResult(msg) {
          if (msg.error) {
            const code = (msg.error.code === undefined || msg.error.code === null) ? '?' : msg.error.code;
            const text = msg.error.message || JSON.stringify(msg.error);
            return { ok: false, error: new Error('CDP 协议错误 [' + code + ']：' + text) };
          }
          return { ok: true, result: msg.result || {} };
        }

        function cdp(wsUrl, method, params) {
          return new Promise(function (resolve, reject) {
            const u = new URL(wsUrl);
            const key = require('crypto').randomBytes(16).toString('base64');
            // 超时兜底。
            //
            // ## 为什么必须有
            //
            // 没有它的时候：WebView 卡死、或调试通道被系统关掉，这个 Promise 既不 resolve
            // 也不 reject —— 进程一直挂着，CLI 永远不退出。用户看到的是「命令跑着不动」，
            // 没有任何错误信息，也无从判断该去查什么。
            //
            // ## 为什么从请求发起时就开始计时（而不是 upgrade 之后）
            //
            // 握手阶段同样会挂：TCP 连上了但对端不完成 HTTP Upgrade，'upgrade' 事件永远不来。
            // 只给 socket 设超时的话，这种「握手挂住」的情况完全不受保护。
            let timer = null;
            let settled = false;
            let liveSocket = null;
            const settle = function (fn, arg) {
              if (settled) return;
              settled = true;
              if (timer) { clearTimeout(timer); timer = null; }
              fn(arg);
            };
            // req 必须在 setTimeout **之前**声明。
            //
            // 超时回调里要 `req.destroy()`，而 setTimeout 在本行之后注册。虽然定时器
            // 30 秒后才触发、那时 req 必然已赋值（所以现在能跑），但这依赖的是
            // 「定时器晚于同步代码」这个隐含时序。一旦有人把超时改到 0、或把这段重排，
            // 就会变成 TDZ ReferenceError —— 而且是在**超时那一刻**才炸，最难查。
            // 声明在前就没有这个隐患。
            const req = http.request({
              host: u.hostname, port: u.port || 80, path: u.pathname + (u.search || ''),
              headers: {
                'Connection': 'Upgrade', 'Upgrade': 'websocket',
                'Sec-WebSocket-Version': '13', 'Sec-WebSocket-Key': key,
              },
            });
            timer = setTimeout(function () {
              // 主动销毁：光 reject 不够 —— req 与 socket 还开着，node 的事件循环
              // 不会退出，进程照样挂在那儿。
              try { if (liveSocket) liveSocket.destroy(); } catch (e) { }
              try { req.destroy(); } catch (e) { }
              settle(reject, new Error(
                'CDP 无响应（' + (CDP_TIMEOUT_MS / 1000) + ' 秒超时）：可能是页面卡死，' +
                '或 WebView 调试通道被关闭。可以重试，或在应用里重新打开调试通道。'));
            }, CDP_TIMEOUT_MS);
            req.on('upgrade', function (res, socket) {
              // 记下来：超时处理要用它主动断开，否则只 reject 不关连接，
              // 事件循环仍被占着，进程不会退出。
              liveSocket = socket;
              let buf = Buffer.alloc(0);
              let done = false;
              const send = function (obj) {
                const payload = Buffer.from(JSON.stringify(obj), 'utf8');
                const mask = require('crypto').randomBytes(4);
                const len = payload.length;
                let header;
                if (len < 126) {
                  header = Buffer.from([0x81, 0x80 | len]);
                } else if (len < 65536) {
                  header = Buffer.alloc(4); header[0] = 0x81; header[1] = 0x80 | 126; header.writeUInt16BE(len, 2);
                } else {
                  header = Buffer.alloc(10); header[0] = 0x81; header[1] = 0x80 | 127;
                  header.writeUInt32BE(0, 2); header.writeUInt32BE(len, 6);
                }
                const masked = Buffer.alloc(len);
                for (let i = 0; i < len; i++) masked[i] = payload[i] ^ mask[i % 4];
                socket.write(Buffer.concat([header, mask, masked]));
              };
              // 分片拼接状态。
              //
              // WebSocket 允许把一条消息拆成多帧：首帧 FIN=0（还有后续）+ opcode=0x1，
              // 之后每帧 FIN 位表示是不是最后一帧、opcode=0x0（continuation）。
              // 1.1.0 直接 `if (opcode !== 0x1) continue` 把续帧全丢了 —— 于是任何
              // 超过一帧的消息都解析失败。
              //
              // 最典型的受害者是 `shot`：截屏是 base64 PNG，几百 KB 起步，CDP 必然分片。
              // 表现是 shot 偶尔成功（小图）、大图永远「截屏返回空」——因为首帧只到一半，
              // JSON.parse 失败，被 continue 吞掉，最后超时。
              let frag = null;      // 已收到的分片（Buffer），null = 当前不在拼接中
              let fragOpcode = 0;   // 首帧的 opcode（用来区分是文本还是别的）
              socket.on('data', function (chunk) {
                buf = Buffer.concat([buf, chunk]);
                while (buf.length >= 2 && !done) {
                  const b0 = buf[0];
                  const fin = (b0 & 0x80) !== 0;
                  const opcode = b0 & 0x0f;
                  let off = 2;
                  let len = buf[1] & 0x7f;
                  if (len === 126) { if (buf.length < 4) return; len = buf.readUInt16BE(2); off = 4; }
                  else if (len === 127) { if (buf.length < 10) return; len = Number(buf.readBigUInt64BE(2)); off = 10; }
                  if (buf.length < off + len) return;
                  const data = buf.slice(off, off + len);
                  buf = buf.slice(off + len);
                  if (opcode === 0x8) { if (!done) { done = true; settle(reject, new Error('WebSocket 被关闭')); } return; }
                  // ping：按协议要回 pong，否则某些实现对端会主动断开。
                  // 这里只需要活到收完一条响应，回一个空 pong 就够。
                  if (opcode === 0x9) {
                    const mask2 = require('crypto').randomBytes(4);
                    const payload = data;
                    const masked = Buffer.alloc(payload.length);
                    for (let i = 0; i < payload.length; i++) masked[i] = payload[i] ^ mask2[i % 4];
                    const h = Buffer.from([0x8a, 0x80 | payload.length]);
                    socket.write(Buffer.concat([h, mask2, masked]));
                    continue;
                  }
                  if (opcode === 0xa) continue;   // pong：忽略
                  // 数据帧：0x1 文本 / 0x2 二进制，都是新消息的开头
                  if (opcode === 0x1 || opcode === 0x2) {
                    if (fin) {
                      // 单帧整条消息，最常见的情况
                      frag = null; fragOpcode = 0;
                    } else {
                      // 首帧还有后续：开一段拼接
                      frag = data; fragOpcode = opcode;
                      continue;
                    }
                  } else if (opcode === 0x0) {
                    // 续帧：接到正在拼的那段后面
                    if (frag === null) continue;   // 没有首帧就来续帧，丢弃
                    frag = Buffer.concat([frag, data]);
                    if (!fin) continue;            // 还有后续，继续攒
                    // 收到最后一帧：整条消息齐了
                    const whole = frag;
                    const wholeOp = fragOpcode;
                    frag = null; fragOpcode = 0;
                    // 用**清空前**记下的 opcode 判断：顺序写反的话这里恒为 0，
                    // 所有分片消息都会被丢掉 —— 而 shot 恰恰只能走分片。
                    if (wholeOp !== 0x1) continue;
                    let msg2;
                    try { msg2 = JSON.parse(whole.toString('utf8')); } catch (e) { continue; }
                    if (msg2.id === 1) {
                      done = true; socket.end();
                      const r2 = cdpResult(msg2);
                      if (r2.ok) settle(resolve, r2.result); else settle(reject, r2.error);
                    }
                    continue;
                  } else {
                    continue;   // 其他控制帧（0xB/0xC 等）忽略
                  }
                  let msg;
                  try { msg = JSON.parse(data.toString('utf8')); } catch (e) { continue; }
                  if (msg.id === 1) {
                    done = true; socket.end();
                    const r1 = cdpResult(msg);
                    if (r1.ok) settle(resolve, r1.result); else settle(reject, r1.error);
                  }
                }
              });
              socket.on('error', function (e) { settle(reject, e); });
              send({ id: 1, method: method, params: params });
            });
            req.on('error', function (e) { settle(reject, e); });
            req.end();
          });
        }
        
        /**
         * GET 一个 CDP 的 HTTP 端点（/json/list、/json/version）。
         *
         * ## 为什么这里也要超时
         *
         * eval / shot 在发 CDP 命令**之前**先要 GET /json/list 拿页面地址。
         * 只给 cdp() 加超时是不够的：对端不响应时，命令会卡在这个 GET 上，
         * 根本走不到 cdp()。实测（对一个只接连接不回包的端口）表现为等 28 秒
         * 才被内核 TCP 超时打断，报的是「socket hang up」—— 用户看不懂，
         * 而且那 28 秒里没有任何输出。
         */
        function get(path) {
          return new Promise(function (resolve, reject) {
            const u = new URL(path, endpoint);
            let settled = false;
            let timer = null;
            const settle = function (fn, arg) {
              if (settled) return;
              settled = true;
              if (timer) { clearTimeout(timer); timer = null; }
              fn(arg);
            };
            const r = http.get(u, function (res) {
              const chunks = [];
              res.on('data', function (c) { chunks.push(c); });
              res.on('end', function () { settle(resolve, Buffer.concat(chunks).toString('utf8')); });
              res.on('error', function (e) { settle(reject, e); });
            });
            timer = setTimeout(function () {
              // destroy 是必须的：只 reject 不关连接，进程会继续等事件循环，
              // 命令行看起来还是「卡着」。
              try { r.destroy(); } catch (e) { }
              settle(reject, new Error(
                'CDP 无响应（' + (CDP_TIMEOUT_MS / 1000) + ' 秒超时）：连 ' + path +
                ' 没有回应。可能是页面卡死，或 WebView 调试通道被关闭。'));
            }, CDP_TIMEOUT_MS);
            r.on('error', function (e) { settle(reject, e); });
          });
        }
        
        (async function () {
          const cmd = rest[0];
          try {
            if (cmd === 'version') {
              console.log(await get('/json/version'));
            } else if (cmd === 'targets') {
              console.log(await get('/json/list'));
            } else if (cmd === 'eval' || cmd === 'shot') {
              // 走 CDP：先问 /json/list 拿到页面 WebSocket 地址，再发一条命令。
              const list = JSON.parse(await get('/json/list'));
              const page = list.find(function (t) { return t.type === 'page' && t.webSocketDebuggerUrl; });
              if (!page) fail('没有可调试的页面（WebView 可能还没加载内容）');
              const method = cmd === 'eval' ? 'Runtime.evaluate' : 'Page.captureScreenshot';
              const params = cmd === 'eval'
                ? { expression: rest[1] || '', returnByValue: true, awaitPromise: true }
                : { format: 'png' };
              if (cmd === 'eval' && !rest[1]) fail('eval 需要一个 JS 表达式');
              const result = await cdp(page.webSocketDebuggerUrl, method, params);
              if (cmd === 'eval') {
                // cdp() 已经把 WebSocket 消息的 msg.result 解出来了（见它的 resolve）。
                // CDP 的 Runtime.evaluate 响应形状是：
                //   { result: { result: { type, value }, exceptionDetails? } }
                // 所以这里 result.result 才是 RemoteObject，再往里 .value 才是值。
                // 1.1.0 多取了一层（result.result.result.value），取值恒为 undefined ——
                // 表现是 eval 永远打印 undefined，看起来像页面里没返回值。
                if (result.exceptionDetails) {
                  fail('页面里抛了异常：' + JSON.stringify(result.exceptionDetails));
                }
                const remote = result.result || {};
                const v = remote.value;
                // 没有 value 说明返回的是对象/函数这类不可序列化的东西，把类型说清楚，
                // 而不是打印 undefined 让人以为表达式没生效。
                if (v === undefined) {
                  console.log('[无返回值: ' + (remote.type || 'unknown') + ']');
                } else {
                  console.log(typeof v === 'string' ? v : JSON.stringify(v));
                }
              } else {
                const data = (result.data || '');
                if (!data) fail('截屏返回空');
                const out = rest[1] || '/root/shot.png';
                fs.writeFileSync(out, Buffer.from(data, 'base64'));
                console.log(out);
              }
            } else {
              usage();
              process.exitCode = 1;
            }
          } catch (e) {
            fail('请求失败：' + (e && e.message ? e.message : String(e)));
          }
        })();
        """.trimIndent()
    }
}
