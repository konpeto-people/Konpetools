/**
 * M26 **P1 橋実走スパイク・ドライバ**（`doc/plan-presentation-wasm-dom.md` P1 の B1〜B3）。
 *
 * 実 `--lt-serve`（+ `--lt-webroot` の Kotlin/Wasm スパイクページ）を相手に、wasm-dom 0.3.0 の
 * 橋（fetch / SSE / RTC / Media）が実戦で使えるかを機械に取らせる。**abort ゲート**の判定資料が
 * output（→ `doc/kb-presentation.md` へ実測を移す）。
 *
 *   # 前提: Kmp の wasm 配布ビルド + staging が有ること（無ければこのスクリプトが作る）
 *   cd Kmp && ./gradlew --no-daemon :web:wasmJsBrowserDistribution
 *   # 実行:
 *   bun scripts/lt-check/check-wasm-spike.ts b     # B1(fetch)+B2(SSE)。headless 1 窓・自動完走
 *   bun scripts/lt-check/check-wasm-spike.ts rtc   # B3(WebRTC)。headless Chrome **2 プロセス**・
 *                                                  #   --auto-select-desktop-capture-source で画面取込
 *
 * サーバはドライバが起動する（`KONPE_BIN` 差し替え可・AUTOSAVE=0・レート緩和）。
 * スパイクページ（`Kmp/web/.../Spike.kt`）は結果を `[spike] <TAG> <msg>` の console 行へ出す —
 * ここがその console を集めて check に落とす。funnel 不変: 実 tailscale は触らない。
 */
import { check, summary } from "./check-harness";
import { existsSync, mkdirSync, rmSync } from "node:fs";

const MODE = process.argv[2] ?? "b";
const PORT = Number(process.env.PORT ?? (MODE === "rtc" ? 8803 : 8802));
const BASE = `http://localhost:${PORT}`;
const REPO = `${import.meta.dir}/../..`;
const KONPE =
  process.env.KONPE_BIN ?? `${REPO}/Kmp/shell/build/bundle/KonpeShell.app/Contents/MacOS/KonpeShell`;
const WEBROOT = process.env.WEBROOT ?? "/tmp/rt-wasm-spike";
const DIST = `${REPO}/Kmp/web/build/dist/wasmJs/productionExecutable`;
const CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";

// --- staging（スパイク用 webroot）: dist が新しければ毎回コピー -----------------------------
function makeStaging() {
  if (!existsSync(`${DIST}/web.js`)) {
    console.error(`wasm 配布が無い: ${DIST}\n（先に cd Kmp && ./gradlew :web:wasmJsBrowserDistribution）`);
    process.exit(2);
  }
  rmSync(`${WEBROOT}/assets`, { recursive: true, force: true });
  mkdirSync(`${WEBROOT}/assets`, { recursive: true });
  const { execSync } = require("node:child_process");
  execSync(`cp ${DIST}/web.js ${WEBROOT}/assets/`);
  execSync(`cp ${DIST}/*.wasm ${WEBROOT}/assets/`);
  const html =
    `<!doctype html>\n<html lang="ja">\n<head><meta charset="utf-8"><title>wasm spike (P1)</title></head>\n` +
    `<body><div id="root"></div><script type="module" src="/assets/web.js"></script></body>\n</html>\n`;
  require("node:fs").writeFileSync(`${WEBROOT}/index.html`, html);
}

// --- CDP クライアント（1 プロセス 1 接続・console を集める）-----------------------------------
class Cdp {
  port: number;
  ws: any;
  lines: string[] = [];
  private nextId = 1;
  private pending = new Map<number, (v: any) => void>();

  constructor(port: number) {
    this.port = port;
  }
  async attach() {
    const list = await (await fetch(`http://127.0.0.1:${this.port}/json/list`)).json();
    const page = list.find((t: any) => t.type === "page");
    if (!page) throw new Error(`page target not found on ${this.port}`);
    this.ws = new WebSocket(page.webSocketDebuggerUrl);
    await new Promise((res, rej) => {
      this.ws.onopen = res;
      this.ws.onerror = rej;
    });
    this.ws.onmessage = (ev: any) => {
      const m = JSON.parse(String(ev.data));
      if (m.id && this.pending.has(m.id)) {
        this.pending.get(m.id)!(m);
        this.pending.delete(m.id);
      }
      if (m.method === "Runtime.consoleAPICalled") {
        for (const a of m.params?.args ?? []) if (a?.value) this.lines.push(String(a.value));
      }
      if (m.method === "Runtime.exceptionThrown") {
        this.lines.push(`[page-exc] ${JSON.stringify(m.params?.exceptionDetails?.exception?.description ?? m.params?.exceptionDetails?.text).slice(0, 300)}`);
      }
    };
    await this.send("Runtime.enable");
    await this.send("Page.enable");
  }
  send(method: string, params: unknown = {}): Promise<any> {
    return new Promise((res) => {
      const id = this.nextId++;
      this.pending.set(id, res);
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }
  async eval(expr: string): Promise<any> {
    const r = await this.send("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true });
    if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 300));
    return r.result?.result?.value;
  }
  async navigate(url: string) {
    await this.send("Page.navigate", { url });
  }
  /** trusted クリック（user activation が必要なので synthetic click は使わない） */
  async click(sel: string) {
    const pos = await this.eval(
      `(() => { const b = document.querySelector(${JSON.stringify(sel)}); if (!b) return null;
        const r = b.getBoundingClientRect(); return JSON.stringify({ x: r.x + r.width / 2, y: r.y + r.height / 2 }); })()`,
    );
    if (!pos) throw new Error(`click: not found ${sel}`);
    const { x, y } = JSON.parse(pos as string);
    await this.send("Input.dispatchMouseEvent", { type: "mouseMoved", x, y });
    await this.send("Input.dispatchMouseEvent", { type: "mousePressed", x, y, button: "left", clickCount: 1 });
    await this.send("Input.dispatchMouseEvent", { type: "mouseReleased", x, y, button: "left", clickCount: 1 });
  }
  /** console に regex の行が現れるまで poll。現れた行数 >= want なら true */
  async waitForLine(re: RegExp, want = 1, timeoutMs = 20000): Promise<boolean> {
    const t0 = Date.now();
    for (;;) {
      if (this.lines.filter((l) => re.test(l)).length >= want) return true;
      if (Date.now() - t0 > timeoutMs) return false;
      await Bun.sleep(200);
    }
  }
  line(re: RegExp): string {
    return this.lines.find((l) => re.test(l)) ?? "(無し)";
  }
}

async function waitCdp(port: number, timeoutMs = 25000) {
  const t0 = Date.now();
  for (;;) {
    try {
      const r = await fetch(`http://127.0.0.1:${port}/json/version`).then((x) => x.ok);
      if (r) return;
    } catch {}
    if (Date.now() - t0 > timeoutMs) throw new Error(`CDP が起動しない: port ${port}`);
    await Bun.sleep(300);
  }
}

function launchChrome(port: number, userData: string, extra: string[]) {
  rmSync(userData, { recursive: true, force: true });
  Bun.spawn([CHROME, "--headless=new", `--remote-debugging-port=${port}`, `--user-data-dir=${userData}`, ...extra, "about:blank"], {
    stdout: "ignore",
    stderr: "ignore",
  });
}

async function bootServer(): Promise<{ log: () => string; kill: () => void }> {
  if (!existsSync(KONPE)) {
    console.error(`検査対象が無い: ${KONPE}（KONPE_BIN か kn-bundle-shell.sh）`);
    process.exit(2);
  }
  const p = Bun.spawn([KONPE, "--lt-serve", "--no-open", "-presentationBaseURL", "", "--lt-webroot", WEBROOT], {
    env: { ...process.env, PORT: String(PORT), AUTOSAVE: "0", RATE_LIMIT_PER_MIN: "10000" },
    stdout: "pipe",
    stderr: "pipe",
  });
  let out = "";
  (async () => {
    const dec = new TextDecoder();
    for await (const chunk of p.stdout as ReadableStream) out += dec.decode(chunk, { stream: true });
  })().catch(() => {});
  const t0 = Date.now();
  for (;;) {
    if (out.includes("BASE=")) break;
    if (Date.now() - t0 > 15000) {
      console.error(`サーバ起動超时。出力:\n${out}`);
      process.exit(2);
    }
    await Bun.sleep(150);
  }
  return { log: () => out, kill: () => { try { p.kill(15); } catch {} } };
}

const tok = (log: string, k: string) => (log.match(new RegExp(`/${k}/[A-Za-z0-9_-]{22}`)) ?? [""])[0]?.slice(3) ?? "";

// =============================================================================================
// b — B1 fetch + B2 SSE（headless 1 窓）
// =============================================================================================
async function runB(server: { log: () => string }) {
  const PT = tok(server.log(), "p");
  const DT = tok(server.log(), "d");
  const HT = tok(server.log(), "h");
  launchChrome(9441, "/tmp/rt-spike-chrome-b", []);
  await waitCdp(9441);
  const cdp = new Cdp(9441);
  await cdp.attach();
  await cdp.navigate(`${BASE}/p/${PT}#mode=b&pt=${PT}&dt=${DT}&ht=${HT}`);
  const done = await cdp.waitForLine(/\[spike\] DONE/, 1, 75000); // hb 待ちで最大 ~50s
  console.log("--- spike console ---");
  for (const l of cdp.lines.filter((l) => l.startsWith("[spike]"))) console.log("  " + l);
  console.log("---------------------");

  const status = (re: RegExp) => (cdp.line(re).match(/\b(\d{3})\b/) ?? ["", ""])[1];
  check("B1: comments POST（橋 fetchRequest）は 2xx", true, /^2\d\d$/.test(status(/B1-post-status/)));
  check("B1: 未知トークンは 404（存在を漏らさない 403 区別なし・check-api と同じ契約）", "404", status(/B1-badtoken-status/));
  check("B1: 空 text は 422（検証の型が橋を越える）", true, cdp.line(/B1-empty-status/).includes("422"));
  check("B1: 壊れた JSON は 422", true, cdp.line(/B1-badjson-status/).includes("422"));
  check("B1: keepalive=true でも 2xx（pagehide 送信の形）", true, /^2\d\d$/.test(status(/B1-keepalive-status/)));
  check("B5: localStorage 往復 + 削除（Pad の昵称保存の形）", true, cdp.line(/B5-localStorage/).includes("往復=true") && cdp.line(/B5-localStorage/).includes("削除後=true"));
  check("B5: matchMedia（theme 初帧の形）読める", true, /prefersLight=(true|false)/.test(cdp.line(/B5-matchMedia/)));
  check("B5: clipboard 能力判定が応答", true, /canReadClipboard=(true|false)/.test(cdp.line(/B5-clipboard/)));
  check("B2: snapshot 受診・lastEventId は数値文字列", true, cdp.line(/B2-snapshot/).includes("got=true") && cdp.line(/B2-snapshot/).includes("数値=true"));
  check("B2: item 受診・id は snapshot より進む", true, cdp.line(/B2-item/).includes("got=true") && cdp.line(/B2-item/).includes("snapshot 以降=true"));
  check("B2: since リプレイで閉じた間の 1 件を受け直す", true, cdp.line(/B2-replay/).includes("再着弾=true"));
  check("B2: heartbeat 受診（正常で watchdog 不发火）", true, /受診=[1-9]/.test(cdp.line(/B2-hb/)) && cdp.line(/B2-hb/).includes("watchdog発火=false"));
  check("B: 自動完走（DONE 行）", true, done);
  const exc = cdp.lines.filter((l) => l.startsWith("[page-exc]"));
  check("ページ例外ゼロ（wasm/promise の未捕捉無し）", "0", String(exc.length));
  if (exc.length) console.log("  " + exc.join("\n  "));
}

// =============================================================================================
// rtc — B3 WebRTC（Chrome 2 プロセス・司会=送 / 上映=recvonly・headless なので映像は fake device）
// =============================================================================================
async function runRtc(server: { log: () => string }) {
  const DT = tok(server.log(), "d");
  const HT = tok(server.log(), "h");
  // mDNS 候補を平文化（別プロセス同士は mDNS を解れない・React 実測と同じ教訓を橋版で潰す）
  launchChrome(9441, "/tmp/rt-spike-chrome-host", ["--force-mdns-hide-send-address=false", "--use-fake-ui-for-media-stream", "--use-fake-device-for-media-stream"]);
  launchChrome(9442, "/tmp/rt-spike-chrome-display", ["--force-mdns-hide-send-address=false"]);
  await waitCdp(9441);
  await waitCdp(9442);
  const host = new Cdp(9441);
  const disp = new Cdp(9442);
  await host.attach();
  await disp.attach();

  // 上映を先に出す（ready を先出し → 司会 start への合流経路の実測）
  await disp.navigate(`${BASE}/d/${DT}#mode=display&dt=${DT}`);
  check("D: SSE open", true, await disp.waitForLine(/\[spike\] D-sse open/, 1, 10000));
  await host.navigate(`${BASE}/h/${HT}#mode=host&ht=${HT}&fake=1`);
  check("H: 司会スパイク起動", true, await host.waitForLine(/\[spike\] H 司会スパイク/, 1, 10000));

  // 共有開始（trusted クリック → getDisplayMedia auto-select）
  await host.click("#btn-share");
  check("H: share/start は 200", true, await host.waitForLine(/H-start .*-> 200/, 1, 15000));
  check("H: iceRestart offer 送信", true, await host.waitForLine(/\[spike\] H-offer/, 1, 15000));
  check("D: offer 受診→setRemote ok", true, await disp.waitForLine(/D-offer setRemote\(offer\) -> true/, 1, 15000));
  check("D: answer 生成・送信", true, await disp.waitForLine(/\[spike\] D-conn (connecting|connected)/, 1, 15000));
  check("D: track 着弾（recvonly）", true, await disp.waitForLine(/\[spike\] D-track/, 1, 15000));
  check("★D: 初フレーム（B3-OK・videoWidth>0）", true, await disp.waitForLine(/\[spike\] B3-OK/, 1, 20000));
  check("H: ICE connected", true, await host.waitForLine(/\[spike\] H-conn connected/, 1, 20000));
  check("H: connected 後 capMaxBitrate 成功", true, await host.waitForLine(/H-cap capMaxBitrate\(2\.5M\) -> true/, 1, 10000));

  // offer 差し替え再造作（司会リロード相当の自癒経路）
  await host.click("#btn-rebuild");
  check("★D: offer 差し替え → PC 再造作", true, await disp.waitForLine(/\[spike\] D-rebuild/, 1, 15000));
  check("★D: 再造作後も初フレーム（B3-OK 2 回目）", true, await disp.waitForLine(/\[spike\] B3-OK/, 2, 25000));

  console.log("--- host console ---");
  for (const l of host.lines.filter((l) => l.startsWith("[spike]"))) console.log("  " + l);
  console.log("--- display console ---");
  for (const l of disp.lines.filter((l) => l.startsWith("[spike]"))) console.log("  " + l);
  const exc = [...host.lines, ...disp.lines].filter((l) => l.startsWith("[page-exc]"));
  check("ページ例外ゼロ（2 プロセス）", "0", String(exc.length));
  if (exc.length) console.log("  " + exc.join("\n  "));
}

// =============================================================================================

makeStaging();
const server = await bootServer();
try {
  if (MODE === "b") await runB(server);
  else if (MODE === "rtc") await runRtc(server);
  else {
    console.error("usage: check-wasm-spike.ts <b|rtc>");
    process.exit(2);
  }
} finally {
  server.kill();
  Bun.spawn(["pkill", "-f", "rt-spike-chrome-"], { stdout: "ignore", stderr: "ignore" });
}
console.log("");
process.exit(summary());
