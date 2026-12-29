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
 *   bun scripts/lt-check/check-wasm-spike.ts core  # P2-3 アプリ層自己検査（Api/Sse/Theme/Wire を
 *                                                  #   本番コードそのままで叩く・1 窓）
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

// --- staging（検証用 webroot）: dist を**フラットに**コピー（index.html/styles.css/web.js/*.wasm）
// index.html は `Kmp/web/src/wasmJsMain/resources/index.html`（WasmGC ローダ込み）が本体。
// dist 側の成果物が新しければ毎回張り替える。
function makeStaging() {
  if (!existsSync(`${DIST}/web.js`)) {
    console.error(`wasm 配布が無い: ${DIST}\n（先に cd Kmp && ./gradlew :web:wasmJsBrowserDistribution）`);
    process.exit(2);
  }
  // サーバの静的配付は index.html + /assets/** のレイアウト（BundleWebStaticProvider）
  rmSync(WEBROOT, { recursive: true, force: true });
  mkdirSync(`${WEBROOT}/assets`, { recursive: true });
  const { execSync } = require("node:child_process");
  execSync(`cp ${DIST}/index.html ${WEBROOT}/`);
  execSync(`cp ${DIST}/web.js ${DIST}/*.wasm ${DIST}/styles.css ${WEBROOT}/assets/`);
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
        const line = `[page-exc] ${JSON.stringify(m.params?.exceptionDetails?.exception?.description ?? m.params?.exceptionDetails?.text).slice(0, 300)}`;
        this.lines.push(line);
        if (process.env.RT_VERBOSE) console.log("!! " + line);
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
// core — P2-3 アプリ層自己検査（Api/Sse/Theme/Wire を本番コードそのままで叩く・1 窓）
// =============================================================================================
async function runCore(server: { log: () => string }) {
  const PT = tok(server.log(), "p");
  const DT = tok(server.log(), "d");
  const HT = tok(server.log(), "h");
  launchChrome(9441, "/tmp/rt-spike-chrome-core", []);
  await waitCdp(9441);
  const cdp = new Cdp(9441);
  await cdp.attach();
  await cdp.navigate(`${BASE}/p/${PT}#mode=core&pt=${PT}&dt=${DT}&ht=${HT}`);
  const done = await cdp.waitForLine(/\[selftest\] ST-DONE/, 1, 40000);
  console.log("--- selftest console ---");
  for (const l of cdp.lines.filter((l) => l.startsWith("[selftest]"))) console.log("  " + l);
  console.log("------------------------");

  check("Api: POST comments（皿→body→data.id まで通る）", true, /ok=true status=201 id=true/.test(cdp.line(/ST-api-post/)));
  check("Api: 検証 422（ok=false・error 文面が載る）", true, /ok=false status=422 errorNonEmpty=true/.test(cdp.line(/ST-api-invalid/)));
  check("Api: GET h/state（司会皿が読める）", true, /ok=true seqNum=true hostStateReadable=true/.test(cdp.line(/ST-api-state/)));
  check("Api: 404 文面契約（このページはありません）", true, /status=404 msgContract=true/.test(cdp.line(/ST-api-404/)));
  check("Sse: snapshot 受診・up 合図・theme 初期値", true, /up=true got=true seq=\d+ theme=(dark|light)/.test(cdp.line(/ST-sse-snapshot/)));
  check("Sse: item 着弾・seq が snapshot 以降", true, /got=true afterSnap=true/.test(cdp.line(/ST-sse-item/)));
  check("Theme: 司会 POST→SSE→paintTheme（light class 付く）", true, /event=true classLight=true/.test(cdp.line(/ST-theme-light/)));
  check("Theme: dark 戻し（class 外れる）", true, /event=true classGone=true/.test(cdp.line(/ST-theme-dark/)));
  check("Theme: watchSystemTheme（class 状態が OS 計測と一致）", true, /consistent=true/.test(cdp.line(/ST-watch/)));
  check("isTyping: 入力欄=true / null・body=false（Esc ガードの部品）", true, /input=true null=false body=false/.test(cdp.line(/ST-typing/)));
  check("postKeepalive: 閉じ際送信の形が SSE まで着弾", true, /delivered=true/.test(cdp.line(/ST-keepalive/)));
  check("core: 自動完走（ST-DONE 行）", true, done);
  const exc = cdp.lines.filter((l) => l.startsWith("[page-exc]"));
  check("ページ例外ゼロ（wasm/promise の未捕捉無し）", "0", String(exc.length));
  if (exc.length) console.log("  " + exc.join("\n  "));
}

// =============================================================================================
// pad — P2-4 参加者画面（実 `/p/<t>` ルート・DOM 契約 §2 の wasm 版）
// =============================================================================================
async function runPad(server: { log: () => string }) {
  const PT = tok(server.log(), "p");
  launchChrome(9441, "/tmp/rt-spike-chrome-pad", []);
  await waitCdp(9441);
  const cdp = new Cdp(9441);
  await cdp.attach();
  await cdp.navigate(`${BASE}/p/${PT}`);
  const q = (sel: string, prop = "textContent") =>
    cdp.eval(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); return e ? String(e[${JSON.stringify(prop)}]) : null; })()`);
  const waitQ = async (sel: string, prop = "textContent", re?: RegExp, timeoutMs = 8000) => {
    const t0 = Date.now();
    for (;;) {
      const v = (await q(sel, prop)) as string | null;
      if (v != null && (!re || re.test(v))) return v;
      if (Date.now() - t0 > timeoutMs) return v ?? "(無し)";
      await Bun.sleep(150);
    }
  };

  check("Pad: main.pad > form.pad-form（契約 §2 ルート）", true, (await waitQ("main.pad > form.pad-form", "className")) !== "(無し)");
  console.log("  root.innerHTML=" + String(await cdp.eval(`document.getElementById("root")?.innerHTML?.slice(0, 200) ?? "(root無し)"`)));
  check("Pad: label.sr-only[for=text]=コメント", "コメント", await waitQ('label.sr-only[for="text"]'));
  const ph = await waitQ("#text.pad-input", "placeholder", /自由に/);
  const ml = (await q("#text.pad-input", "maxLength")) as string;
  check("Pad: textarea#text の placeholder=ひと言、自由に", "ひと言、自由に", ph);
  check("Pad: maxLength=LIMITS.COMMENT(30)", "30", ml);
  check("Pad: mode 2 ボタン（role=group）", "2", String(await cdp.eval(`document.querySelectorAll("div.mode[role=group] button").length`)));
  // onair polling（2 秒）→ フッターに状態
  const foot = await waitQ("p.pad-foot .pad-onair", "textContent", /議題|つなが/, 10000);
  check("★Pad: フッター 1 行に onair 状態（polling 2 秒）", true, /いま議題は出ていません|つながっています/.test(String(foot)));

  // 入力 → count 同期（wasm は直接 DOM なので native setter 回避不要・契約 §6-5）
  const setVal = (sel: string, val: string) =>
    cdp.eval(`(() => { const t = document.querySelector(${JSON.stringify(sel)}); if (!t) return "NOEL";
      t.value = ${JSON.stringify(val)}; t.dispatchEvent(new Event("input", { bubbles: true })); return "OK"; })()`);
  await setVal("#text", "wasm 移植テスト");
  check("★Pad: count はコードポイント数（10/30）", "10/30", String(await waitQ("div.pad-row .count")));
  await setVal("#text", "あ".repeat(30));
  check("Pad: used>=max で .count.full", true, (await cdp.eval(`!!document.querySelector(".count.full")`)) === true);

  // 質問トグル（placeholder・send ラベル・aria-pressed が同時切換）
  await cdp.click('div.mode button:last-child').catch(() => {});
  check("★Pad: 質問トグルで placeholder 切換", "司会者に読んでほしい質問", String(await q("#text", "placeholder")));
  check("★Pad: 質問トグルで send ラベル=質問を送る", "質問を送る", String(await q("button.pad-send")));
  await cdp.click('div.mode button:first-child').catch(() => {});

  // 楽観送信 → 送信済み n 件
  await setVal("#text", "wasm から送信");
  await cdp.click("button.pad-send").catch(() => {});
  const sent = await waitQ("p.pad-foot .pad-sent", "textContent", /送信済み/, 8000);
  console.log("  foot=" + String(await q("p.pad-foot", "innerHTML")));
  for (const l of cdp.lines.filter((l) => l.startsWith("[pad-dbg]"))) console.log("  " + l);
  check("★Pad: 送信成功で「送信済み n 件」（aria-live=status）", true, /送信済み \d+ 件/.test(String(sent)));
  check("Pad: 送信後 textarea クリア（楽観送信）", "", String(await q("#text", "value")));
  const exc = cdp.lines.filter((l) => l.startsWith("[page-exc]"));
  check("ページ例外ゼロ", "0", String(exc.length));
  if (exc.length) console.log("  " + exc.join("\n  "));
}

// =============================================================================================
// urls — P2-4 URL/QR モーダル（`#mode=urls` 足場・契約 §4.1 の wasm 版）
// =============================================================================================
async function runUrls(server: { log: () => string }) {
  const HT = tok(server.log(), "h");
  launchChrome(9441, "/tmp/rt-spike-chrome-urls", []);
  await waitCdp(9441);
  const cdp = new Cdp(9441);
  await cdp.attach();
  await cdp.navigate(`${BASE}/h/${HT}#mode=urls&ht=${HT}`);
  const waitDom = async (expr: string, timeoutMs = 10000) => {
    const t0 = Date.now();
    for (;;) {
      const v = await cdp.eval(expr).catch(() => null);
      if (v) return v;
      if (Date.now() - t0 > timeoutMs) return null;
      await Bun.sleep(150);
    }
  };
  check("★Urls: dialog.urls が showModal で開く（:modal 判定）", true, !!(await waitDom(`!!document.querySelector("dialog.urls:modal")`)));
  check("Urls: url-row 4 本", "4", String(await cdp.eval(`document.querySelectorAll("div.url-row").length`)));
  const labels = (await cdp.eval(`[...document.querySelectorAll(".url-label")].map(e => e.firstChild.textContent).join(",")`)) as string;
  check("★Urls: 行ラベル順 参加者/上映/マイク/司会（行特定は index でなくラベル）", "参加者,上映,マイク（字幕）,司会（この画面）", String(labels));
  check("★Urls: 司会行は既定マスキング（value にトークン全文なし）", true, (await cdp.eval(
    `(() => { const rows = [...document.querySelectorAll(".url-row")]; const h = rows.find(r => r.textContent.includes("司会"));
       const v = h.querySelector("textarea.url-text").value; return v.includes("・") && !v.includes(${JSON.stringify(HT)}); })()`)) === true);
  check("★Urls: QR img（naturalWidth>0・base 固定）", true, !!(await waitDom(
    `(() => { const i = document.querySelector("img.qr-img"); return i && i.naturalWidth > 0; })()`)));
  check("★Urls: 参加者行は認可済み応答の base 版（/api/h/urls と一致・base は LAN IP 既定）", true, (await cdp.eval(
    `fetch("/api/h/urls").then(r => r.json()).then(j => document.querySelector(".url-row textarea.url-text").value === j.participant)`)) === true);
  // base ⇄ 127.0.0.1 トグル（パス＝トークンは不変・契約 §4.1）
  const pathOnly = (u: string) => {
    const s = u.indexOf("://");
    const p = u.indexOf("/", s + 3);
    return p < 0 ? "/" : u.slice(p);
  };
  const pUrl1 = String(await cdp.eval(`document.querySelector(".url-row textarea.url-text").value`));
  console.log("  participant=" + pUrl1 + " BASE=" + BASE);
  await cdp.click("dialog.urls .urls-head button.btn.mini");
  const pUrl2 = String(await cdp.eval(`document.querySelector(".url-row textarea.url-text").value`));
  check(
    "★Urls: 127.0.0.1 トグル（行が切り替わる／パス＝トークン不変）",
    true,
    pUrl2.startsWith(`http://127.0.0.1:${PORT}/p/`) && pathOnly(pUrl1) === pathOnly(pUrl2),
  );
  await cdp.click("dialog.urls .urls-head button.btn.mini");
  // 司会行 [表示] → 全文
  await cdp.eval(`(() => { const rows = [...document.querySelectorAll(".url-row")]; const h = rows.find(r => r.textContent.includes("司会"));
    [...h.querySelectorAll("button")].find(b => b.textContent === "表示").click(); })()`);
  check("★Urls: 司会行 [表示] で全文", true, (await cdp.eval(
    `(() => { const rows = [...document.querySelectorAll(".url-row")]; const h = rows.find(r => r.textContent.includes("司会"));
       return h.querySelector("textarea.url-text").value.includes(${JSON.stringify(HT)}); })()`)) === true);
  // コピー（trusted クリック・clipboard 不可でも execCommand 経路でどちらかの合図）
  await cdp.click('.url-row .url-acts button.btn');
  const copied = await waitDom(`(() => { const b = [...document.querySelectorAll(".url-row .url-acts button")].find(x => /コピー ✓|長押し/.test(x.textContent)); return !!b; })()`, 4000);
  check("★Urls: コピー操作が合図を返す（✓ か 長押し案内）", true, copied === true);
  // 閉じるボタン → dialog 除去（close→onClose→remove）
  await cdp.click("dialog.urls .urls-head button.btn:not(.mini)");
  await Bun.sleep(300);
  check("Urls: 閉じるで dialog 除去（close 結線）", true, (await cdp.eval(`!document.querySelector("dialog.urls")`)) === true);
  const exc = cdp.lines.filter((l) => l.startsWith("[page-exc]"));
  check("ページ例外ゼロ", "0", String(exc.length));
  if (exc.length) console.log("  " + exc.join("\n  "));
}

// =============================================================================================

// =============================================================================================
// mic — P2-5 マイク画面（実 `/m/<t>` ルート・DOM 契約 §3 の wasm 版）
// 音声認識の有無はマシン/ブラウザ依存なので期待値にしない（React 網と同じ哲学）。
// 「どの分岐でも .mic-status に『認識』」と DOM 構造、停止時の字幕クリア POST を見る。
// =============================================================================================
async function runMic(server: { log: () => string }) {
  const MT = tok(server.log(), "m");
  launchChrome(9441, "/tmp/rt-spike-chrome-mic", []);
  await waitCdp(9441);
  const cdp = new Cdp(9441);
  await cdp.attach();
  await cdp.navigate(`${BASE}/m/${MT}`);
  const q = (sel: string, prop = "textContent") =>
    cdp.eval(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); return e ? String(e[${JSON.stringify(prop)}]) : null; })()`);
  const waitQ = async (sel: string, prop = "textContent", re?: RegExp, timeoutMs = 8000) => {
    const t0 = Date.now();
    for (;;) {
      const v = (await q(sel, prop)) as string | null;
      if (v != null && (!re || re.test(v))) return v;
      if (Date.now() - t0 > timeoutMs) return v ?? "(無し)";
      await Bun.sleep(150);
    }
  };

  check("Mic: div.mic-page > h1 =字幕マイク（契約 §3）", "字幕マイク", await waitQ(".mic-page h1"));
  check("★Mic: p.mic-note は React 版と一字一句（改行=半角1つの文間）",
    "押すと音声認識が始まり、上映画面の下に字幕が出ます。音声の行き先は下の表示どおり。 画面オン・このタブ最前面のまま置いてください（閉じると止まります）",
    await waitQ(".mic-page p.mic-note"));
  check("Mic: トグル開始ラベル=▶ 字幕をはじめる", "▶ 字幕をはじめる", await waitQ("button.mic-toggle"));
  check("★Mic: 子順 h1→p.mic-note→button.mic-toggle→div.mic-preview（engine/status は条件付き兄弟）",
    "H1,P,BUTTON,DIV",
    String(await cdp.eval(`[...document.querySelector(".mic-page").children].map(e => e.tagName).join(",")`)));
  check("Mic: div.mic-preview[aria-live=polite]", true,
    (await cdp.eval(`!!document.querySelector('.mic-preview[aria-live="polite"]')`)) === true);
  check("★Mic: 空&非稼働時「まだ何も認識していません」(p.mic-old)", "まだ何も認識していません", await waitQ(".mic-preview p.mic-old"));

  // fetch を押さえておく（wasm 橋は window.fetch を通る → 字幕クリア POST の着弾を見る）
  await cdp.eval(`window.__posts = []; const of = window.fetch.bind(window);
    window.fetch = (...a) => of(...a).then(r => { try { window.__posts.push(a[0] + " " + r.status + " " + ((a[1] && a[1].body) || "")); } catch {} return r; });`);

  await cdp.click("button.mic-toggle");
  const st = await waitQ(".mic-page p.mic-status", "textContent", /認識/, 8000);
  check("★Mic: 開始押下で .mic-status に「認識」（分岐不問・オンデバイス/クラウド/無し）", true, /認識/.test(String(st)));
  // 稼働中なら停止押下（許可エラー分岐では既に停止済み → 二重 start を避けて条件付き）
  const labelNow = String(await q("button.mic-toggle"));
  if (labelNow.includes("とめる")) await cdp.click("button.mic-toggle").catch(() => {});
  const back = await waitQ("button.mic-toggle", "textContent", /字幕/, 8000);
  check("Mic: 再押下で開始ラベルへ戻る（停止）", "▶ 字幕をはじめる", String(back));

  // 停止（または許可エラー時の stop）で sendClear → /api/m/subtitle に空 final が飛ぶ（2xx）
  let hit = false;
  const t0 = Date.now();
  for (; Date.now() - t0 < 6000; ) {
    const arr = String(await cdp.eval(`(window.__posts || []).join("\\n")`));
    hit = /\/api\/m\/subtitle 2\d\d \{"text":"","final":true\}/.test(arr);
    if (hit) { console.log("  posts=" + arr.split("\n").slice(-3).join(" | ")); break; }
    await Bun.sleep(200);
  }
  if (!hit) {
    console.log("  [diag] status=" + String(await q(".mic-page p.mic-status")) +
      " engine=" + String(await cdp.eval(`!!document.querySelector(".mic-engine")`)) +
      " posts=" + String(await cdp.eval(`(window.__posts || []).length`)) +
      " body=" + String(await cdp.eval(`JSON.stringify((window.__posts || []).slice(0,3))`).catch(() => "?")));
  }
  check("★Mic: 停止で字幕クリア POST（/api/m/subtitle {text:'',final:true} が 2xx）", true, hit);

  const exc = cdp.lines.filter((l) => l.startsWith("[page-exc]"));
  check("ページ例外ゼロ", "0", String(exc.length));
  if (exc.length) console.log("  " + exc.join("\n  "));
}

// =============================================================================================
// display — P2-6 上映画面（実 `/d/<t>` ルート・DOM 契約 §1 の wasm 版）
// 弾幕/字幕/共有レイヤー/onair をサーバ API から実際に流して DOM の着弾を見る。
// WebRTC の映像そのものは b/rtc モードが既に検証済み（ここでは「レイヤーと字-caption の契約」）。
// =============================================================================================
async function runDisplay(server: { log: () => string }) {
  const DT = tok(server.log(), "d");
  const PT = tok(server.log(), "p");
  const HT = tok(server.log(), "h");
  const MT = tok(server.log(), "m");
  const api = (path: string, token: string, body: unknown) =>
    fetch(`${BASE}${path}`, {
      method: "POST",
      headers: { "content-type": "application/json", "x-rt-token": token },
      body: JSON.stringify(body),
    }).then(async (r) => ({ status: r.status, json: await r.json().catch(() => null) as any }));

  launchChrome(9441, "/tmp/rt-spike-chrome-display", []);
  await waitCdp(9441);
  const cdp = new Cdp(9441);
  await cdp.attach();
  await cdp.navigate(`${BASE}/d/${DT}`);
  const q = (sel: string, prop = "textContent") =>
    cdp.eval(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); return e ? String(e[${JSON.stringify(prop)}]) : null; })()`);
  const waitQ = async (sel: string, prop = "textContent", re?: RegExp, timeoutMs = 8000) => {
    const t0 = Date.now();
    for (;;) {
      const v = (await q(sel, prop)) as string | null;
      if (v != null && (!re || re.test(v))) return v;
      if (Date.now() - t0 > timeoutMs) return v ?? "(無し)";
      await Bun.sleep(150);
    }
  };
  const waitExpr = async (expr: string, timeoutMs = 8000) => {
    const t0 = Date.now();
    for (;;) {
      const v = await cdp.eval(expr).catch(() => null);
      if (v) return true;
      if (Date.now() - t0 > timeoutMs) return false;
      await Bun.sleep(150);
    }
  };

  check("Display: div.screen.idle-screen（待機 = QR 全画面・契約 §1）", true, await waitExpr(`!!document.querySelector("div.screen.idle-screen")`));
  check("★Display: div.idle > img.qr.huge が実画像（naturalWidth>0）", true,
    await waitExpr(`(() => { const i = document.querySelector("img.qr.huge"); return i && i.naturalWidth > 0; })()`));
  check("Display: p.idle-note は既定文面", "QR を読み込むと書き込めます", await waitQ("div.idle p.idle-note"));
  check("★Display: footer.status に dot.up（SSE 接続）", true, await waitExpr(`!!document.querySelector("footer.status span.dot.up")`, 10000));

  // onair: 議題登録 → 上映（badge/h1/detail はサーバ応答経由で wasm 画面に流れる）
  const tj = await api("/api/h/topics", HT, { title: "wasm 議題", detail: "詳細です" });
  const TID = tj.json?.id ?? tj.json?.topic?.id;
  await api("/api/h/onair", HT, { kind: "topic", id: TID });
  check("★Display: p.badge.topic=議題（onair 反映）", "議題", await waitQ("p.badge.topic"));
  check("★Display: h1.onair-title.topic + p.onair-detail", "wasm 議題", await waitQ("h1.onair-title.topic"));
  check("Display: detail 付き", "詳細です", await waitQ("p.onair-detail"));
  check("Display: 通常版 img.qr（idle でないときも出る）", true, await waitExpr(`!!document.querySelector("section.onair img.qr")`));

  // 目次上映 → toc-screen + ol.onair-toc（番号は list-style・文字列に焼かない）
  await api("/api/h/onair", HT, { kind: "toc" });
  await waitExpr(`!!document.querySelector("ol.onair-toc")`);
  check("★Display: 目次上映 ol.onair-toc>li=1（登録済み議題・番号は list-style）", "1",
    String(await cdp.eval(`document.querySelectorAll("ol.onair-toc > li").length`)));
  check("Display: .screen.toc-screen クラス", true, await waitExpr(`!!document.querySelector("div.screen.toc-screen")`));

  // 目次中は共有レイヤーを出さない → 待機に戻すと connecting レイヤーが出る（契約 §1）
  await api("/api/h/share/start", HT, { kind: "screen", label: "Wasm — Window" });
  await Bun.sleep(900);
  check("★Display: 目次上映中は共有レイヤーを出さない", true, (await cdp.eval(`!document.querySelector("div.share-layer")`)) === true);
  await api("/api/h/onair", HT, { kind: null });
  check("★Display: 共有 connecting → div.share-layer.connecting + 「接続中…」", true,
    await waitExpr(`(() => { const l = document.querySelector("div.share-layer.connecting"); return l && l.querySelector("p.share-caption")?.textContent === "接続中…"; })()`));
  await api("/api/h/share/stop", HT, {});
  check("Display: stop で共有レイヤー消える（off）", true, await waitExpr(`!document.querySelector("div.share-layer")`));

  // 弾幕停止 → footer に ⏸（aria-live polite）→ 解除 → コメント着弾
  await api("/api/h/control", HT, { paused: true });
  check("★Display: paused で footer に「⏸ 弾幕を止めています」", true,
    await waitExpr(`document.querySelector("footer.status")?.textContent.includes("弾幕を止めています") ?? false`));
  await api("/api/h/control", HT, { paused: false });
  const cm = await api("/api/p/" + PT + "/comments", PT, { text: "wasm 上映テスト", nickname: "検" });
  check("Display: paused 解除後の送信が 201", 201, cm.status);
  check("★Display: div.danmaku-item 着弾（data-id 付き）", true, await waitExpr(`!!document.querySelector("div.danmaku-item[data-id]")`));
  check("★Display: span.danmaku-nick + 本文 span（契約 §1）", "wasm 上映テスト", await waitQ(
    `div.danmaku-item[data-id] span:last-child`));
  check("Display: 昵称 span", "検", await waitQ("div.danmaku-item .danmaku-nick"));
  check("★Display: --travel と animationDuration が style に（CSS animation 移動）", true, (await cdp.eval(
    `(() => { const e = document.querySelector("div.danmaku-item[data-id]"); if (!e) return false;
      const t = e.style.getPropertyValue("--travel"); return /^-[0-9.]+px$/.test(t) && parseFloat(e.style.animationDuration) > 0; })()`)) === true);

  // 拍手（サーバは clap 1 bit・「8」の列はこの画面で合成）
  await api("/api/h/control", HT, { clap: true });
  check("★Display: clap で data-clap の「8」が出る（上映側合成）", true, await waitExpr(`!!document.querySelector('div.danmaku-item[data-clap="1"]')`, 6000));
  await api("/api/h/control", HT, { clap: false });

  // 字幕帯（final/interim/消去）
  await api("/api/m/subtitle", MT, { text: "wasm 字幕", final: true });
  check("★Display: div.subtitle-band[aria-live=off] > p.subtitle-final", "wasm 字幕", await waitQ('div.subtitle-band[aria-live="off"] p.subtitle-final'));
  await api("/api/m/subtitle", MT, { text: "書きかけ中", final: false });
  check("★Display: interim で p.subtitle-interim", "書きかけ中", await waitQ("div.subtitle-band p.subtitle-interim"));
  await api("/api/m/subtitle", MT, { text: "", final: true });
  check("Display: 消去指示で帯ごと消える", true, await waitExpr(`!document.querySelector("div.subtitle-band")`));

  const exc = cdp.lines.filter((l) => l.startsWith("[page-exc]"));
  check("ページ例外ゼロ", "0", String(exc.length));
  if (exc.length) console.log("  " + exc.join("\n  "));
  if (process.env.DISP_DBG) console.log(cdp.lines.filter((l) => l.includes("d-dbg")).map((l) => "  DBG " + l).join("\n"));
}

// =============================================================================================
// host — P2-7 司会画面（実 `/h/<t>` ルート・DOM 契約 §4 の wasm 版）
// 3 ペイン・フォーム・picker・共有・拍手・字幕を全部実サーバ往復で見る（楽観更新しないので
// 反映はすべて SSE echo 経由＝「ボタンがサーバの真実を向いているか」の実測になる）。
// 共有はカメラ経路（--use-fake-device で見える化）。映像そのものは rtc モードが検証済み。
// =============================================================================================
async function runHost(server: { log: () => string }) {
  const HT = tok(server.log(), "h");
  const PT = tok(server.log(), "p");
  const api = (path: string, token: string, body: unknown, method = "POST") =>
    fetch(`${BASE}${path}`, {
      method,
      headers: { "content-type": "application/json", "x-rt-token": token },
      body: JSON.stringify(body),
    }).then(async (r) => ({ status: r.status, json: await r.json().catch(() => null) as any }));

  launchChrome(9441, "/tmp/rt-spike-chrome-host", [
    "--use-fake-ui-for-media-stream",
    "--use-fake-device-for-media-stream",
  ]);
  await waitCdp(9441);
  const cdp = new Cdp(9441);
  await cdp.attach();
  await cdp.navigate(`${BASE}/h/${HT}`);
  const q = (sel: string, prop = "textContent") =>
    cdp.eval(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); return e ? String(e[${JSON.stringify(prop)}]) : null; })()`);
  const waitQ = async (sel: string, prop = "textContent", re?: RegExp, timeoutMs = 8000) => {
    const t0 = Date.now();
    for (;;) {
      const v = (await q(sel, prop)) as string | null;
      if (v != null && (!re || re.test(v))) return v;
      if (Date.now() - t0 > timeoutMs) return v ?? "(無し)";
      await Bun.sleep(150);
    }
  };
  const waitExpr = async (expr: string, timeoutMs = 8000) => {
    const t0 = Date.now();
    for (;;) {
      const v = await cdp.eval(expr).catch(() => null);
      if (v) return true;
      if (Date.now() - t0 > timeoutMs) return false;
      await Bun.sleep(150);
    }
  };
  const waitVal = async (expr: string, re: RegExp, timeoutMs = 8000) => {
    const t0 = Date.now();
    for (;;) {
      const v = String(await cdp.eval(expr).catch(() => ""));
      if (re.test(v)) return v;
      if (Date.now() - t0 > timeoutMs) return v;
      await Bun.sleep(150);
    }
  };
  const esc = async () => {
    // native dialog を閉じるには rawKeyDown が要る（check-browser P10 実測。JS 合成 keydown は非 trusted）
    await cdp.send("Input.dispatchKeyEvent", { type: "rawKeyDown", key: "Escape", code: "Escape", windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
    await cdp.send("Input.dispatchKeyEvent", { type: "keyUp", key: "Escape", code: "Escape", windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
  };
  // 入力（wasm 側は input イベントの currentTarget から読む・native setter 不要の素の代入で足りる）
  const type = (sel: string, v: string) =>
    cdp.eval(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false;
      e.value = ${JSON.stringify(v)}; e.dispatchEvent(new Event("input", { bubbles: true })); return true; })()`);

  check("★Host: main.host + 待機中タグ（契約 §4・楽観ない初期値）", "待機中（上映は QR 全画面）",
    await waitQ(".host-top p.host-onair span.idle-tag"));
  check("Host: burger/scrim/#host-tools が各 1", "1,1,1", String(await cdp.eval(
    `["button.host-burger","div.host-scrim","div#host-tools"].map(s => document.querySelectorAll(s).length).join(",")`)));
  check("★Host: ツール順（URL→共有2つ→拍手→弾幕→字幕→export・契約 §4）", true, await cdp.eval(
    `(() => { const t = [...document.querySelectorAll("#host-tools > button")].map(b => b.textContent);
      return t[0] === "URL / QR" && t[1] === "画面を共有" && t[2] === "カメラ" &&
        t[3].includes("拍手") && /弾幕を(止める|動かす)/.test(t[4]) && /字幕を(とめる|再開する)/.test(t[5]) &&
        t.includes("全消去") && t.includes("export"); })()`) === true);
  check("★Host: SSE 接続で dot.up + host-conn=接続中", "接続中", await waitQ("#host-tools span.host-conn", "textContent", /接続中/, 10000));
  check("Host: tabs role=group・span.n 初期 0,0,0", "0,0,0", await waitVal(
    `[...document.querySelectorAll("div.mode.host-tabs[role='group'] button span.n")].map(s => s.textContent).join(",")`, /^0,0,0$/));
  check("★Host: 3 pane + listbox 2 個（comments は plain ul.rows）", "3,2,3", String(await cdp.eval(
    `[document.querySelectorAll("section.pane[data-pane]").length,
      document.querySelectorAll('div.host-panes[data-tab="topics"] ul.rows[role="listbox"][tabindex="0"]').length,
      document.querySelectorAll("div.host-panes ul.rows").length].join(",")`)));
  check("Host: form.host-add の maxlength 40/200・タイトル空で追加 disabled", "40,200,true", String(await cdp.eval(
    `(() => { const f = document.querySelector("form.host-add"); const [a, b] = f.querySelectorAll("input");
      return [a.maxLength, b.maxLength, f.querySelector("button[type=submit]").disabled].join(","); })()`)));

  // --- 議題フォーム（実 POST → SSE topics → 行の着弾） -------------------------------------------------
  await type("form.host-add input:first-of-type", "司会議題A");
  await type("form.host-add input:nth-of-type(2)", "補足です");
  await cdp.click("form.host-add button[type=submit]");
  check("★Host: 追加で SSE topics から行が着弾（フォームは楽観でなく echo で空く）", "司会議題A補足です",
    await waitQ("section[data-pane=topics] ul.rows li.row", "textContent", /司会議題A/).then((v) => String(v).replace(/上映|✎|×/g, "")));
  check("Host: tab と h2 の件数が echo で 1 に", "1,1", String(await cdp.eval(
    `[document.querySelector("div.mode.host-tabs button span.n").textContent,
      document.querySelector("section[data-pane=topics] h2 span.n").textContent].join(",")`)));
  check("Host: 追加後 submit ラベルは「追加」のまま・入力クリア", "追加,", String(await cdp.eval(
    `(() => { const f = document.querySelector("form.host-add");
      return f.querySelector("button[type=submit]").textContent + "," + f.querySelector("input").value; })()`)));

  // --- 行クリック=上映 → ヘッダ badge → Esc で待機（グローバル Esc） ------------------------------------
  await cdp.click("section[data-pane=topics] ul.rows li.row button.btn.primary");
  check("★Host: 上映で header に badge.small.topic + strong タイトル", "議題", await waitQ(".host-top span.badge.small.topic"));
  check("Host: 上映中は「上映をやめる」ボタン（kbd Esc 付き）", true,
    await waitExpr(`(() => { const b = [...document.querySelectorAll("p.host-onair button")].find(x => x.textContent.includes("上映をやめる")); return !!b && !!b.querySelector("kbd"); })()`));
  await esc();
  check("★Host: グローバル Esc で待機（idle-tag 复活・楽観でなく echo）", "待機中（上映は QR 全画面）",
    await waitQ(".host-top p.host-onair span.idle-tag", "textContent", /待機中/));

  // --- 目次（primary 反映）と共有トグルの効き ----------------------------------------------------------------
  await cdp.click("section[data-pane=topics] .pane-head button.btn.mini");
  check("Host: 目次上映で badge.small.toc=目次・ボタン primary", "目次,true", await waitQ(".host-top span.badge.small.toc").then(async (v) =>
    `${v},${await cdp.eval(`document.querySelector('[data-pane=topics] .pane-head button').className.includes("primary")`)}`));
  check("★Host: 目次中は共有ボタン 2 個が disabled（映像を出さない約束）", "true,true", String(await cdp.eval(
    `[...document.querySelectorAll("#host-tools > button")].filter(b => ["画面を共有","カメラ"].includes(b.textContent)).map(b => b.disabled).join(",")`)));
  await esc();
  await waitExpr(`!document.querySelector(".host-top span.badge.small.toc")`);

  // --- 編集（✎ → 更新モード → PATCH echo） -----------------------------------------------------------------
  await cdp.click("section[data-pane=topics] ul.rows li.row button[title^=編集]");
  check("Host: ✎ でフォームが更新モード（更新 + 取り消す）", "更新", await waitQ("form.host-add button[type=submit]"));
  await type("form.host-add input:first-of-type", "司会議題A改");
  await cdp.click("form.host-add button[type=submit]");
  check("★Host: 更新が echo で行に反映（PATCH → topics フレーム）", true,
    await waitExpr(`document.querySelector("section[data-pane=topics] ul.rows li.row .row-text")?.textContent.startsWith("司会議題A改") ?? false`));

  // --- 質問・議題化・コメント隠し（panes タブ切替込み） --------------------------------------------------------
  await api("/api/p/" + PT + "/questions", PT, { text: "質問Q", nickname: "" });
  await cdp.click("div.mode.host-tabs button:nth-child(2)");
  check("★Host: タブ切替で div.host-panes[data-tab=questions]", true,
    await waitExpr(`document.querySelector("div.host-panes")?.getAttribute("data-tab") === "questions"`));
  check("Host: 質問行（上映・議題化・匿名の時刻付き row-sub）", true, await waitExpr(
    `(() => { const li = document.querySelector("section[data-pane=questions] ul.rows li.row"); if (!li) return false;
      return !![...li.querySelectorAll("button")].find(b => b.textContent === "議題化") &&
        /質問Q/.test(li.querySelector(".row-text")?.textContent || "") &&
        /匿名/.test(li.querySelector("em.row-sub")?.textContent || ""); })()`));
  await cdp.click("section[data-pane=questions] ul.rows li.row button[title='質問を議題として登録して上映']");
  check("★Host: 議題化で議題数が 2 に（SSE topics）", "2", await waitQ("section[data-pane=topics] h2 span.n", "textContent", /^2$/));
  await api("/api/p/" + PT + "/comments", PT, { text: "コメC", nickname: "牙" });
  await cdp.click("div.mode.host-tabs button:nth-child(3)");
  check("Host: コメント行（隠すボタン付き）", true, await waitExpr(
    `!![...document.querySelectorAll("section[data-pane=comments] li.row button")].find(b => b.textContent === "隠す")`));
  await cdp.click("section[data-pane=comments] li.row button");
  check("★Host: hide フレームで行が is-hidden＋・隠しました（ボタン消える）", true,
    await waitExpr(`(() => { const li = document.querySelector("section[data-pane=comments] li.row.is-hidden");
      return !!li && /・隠しました/.test(li.textContent) && !li.querySelector("button"); })()`));

  // --- picker（↑↓+Enter・ul 保持のままカーソル移動） ------------------------------------------------------------
  await cdp.click("div.mode.host-tabs button:nth-child(1)");
  await cdp.eval(`document.querySelector('section[data-pane=topics] ul.rows[role="listbox"]').focus()`);
  await cdp.eval(`document.querySelector('section[data-pane=topics] ul.rows').dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowDown", bubbles: true }))`);
  check("Host: ArrowDown で 2 行目が data-sel（カーソル反映・再構築でも ul は保持）", true,
    await waitExpr(`document.querySelector('section[data-pane=topics] ul.rows').children[1]?.getAttribute("data-sel") === "true"`));
  await cdp.eval(`document.querySelector('section[data-pane=topics] ul.rows').dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }))`);
  check("★Host: Enter でその行を上映（badge に 2 行目タイトル）", true,
    await waitExpr(`(() => { const strong = document.querySelector(".host-top p.host-onair strong");
      const row2 = document.querySelector('section[data-pane=topics] ul.rows').children[1];
      return !!strong && !!row2 && row2.querySelector(".row-text")?.textContent.startsWith(strong.textContent); })()`, 8000));
  await esc();
  await waitQ(".host-top p.host-onair span.idle-tag", "textContent", /待機中/);

  // --- 拍手（fetch 着弾＋echo でラベル） ---------------------------------------------------------------------------
  await cdp.eval(`window.__posts = []; const of = window.fetch.bind(window);
    window.fetch = (...a) => of(...a).then(r => { try { window.__posts.push(a[0] + " " + r.status + " " + ((a[1] && a[1].body) || "")); } catch {} return r; });`);
  await cdp.eval(`(() => { const b = document.querySelector("#host-tools button.btn.clap");
    b.dispatchEvent(new PointerEvent("pointerdown", { pointerId: 1, bubbles: true })); })()`);
  check("★Host: pointerdown で clap:true 発射（指が真実・echo 待ちなし）", true,
    await waitExpr(`/\\/api\\/h\\/control .*\\{"clap":true\\}/.test((window.__posts || []).join("\\n"))`, 6000));
  check("Host: echo で拍手ボタンが 拍手中…", true,
    await waitExpr(`document.querySelector("#host-tools button.btn.clap")?.textContent.includes("拍手中") ?? false`));
  await cdp.eval(`(() => { const b = document.querySelector("#host-tools button.btn.clap");
    b.dispatchEvent(new PointerEvent("pointerup", { pointerId: 1, bubbles: true })); })()`);
  check("★Host: pointerup で clap:false 押し返し＋700ms 保険の 2 本目", true,
    await waitExpr(`((window.__posts || []).filter(p => /"clap":false/.test(p)).length >= 2)`, 6000));
  check("Host: 解除 echo でラベル復帰（👏 拍手）", true,
    await waitExpr(`document.querySelector("#host-tools button.btn.clap")?.textContent.includes("拍手") ?? false`));

  // --- 字幕トグル・テーマ・待機中文面 ---------------------------------------------------------------------------
  await cdp.eval(`(() => { const b = [...document.querySelectorAll("#host-tools > button")].find(x => x.textContent === "字幕をとめる"); b.click(); })()`);
  const subsOk = await waitExpr(
    `(() => { const b = [...document.querySelectorAll("#host-tools > button")].find(x => x.textContent.includes("字幕")); return /再開する/.test(b.textContent) && b.className.includes("warn"); })()`, 8000);
  check("★Host: 字幕とめる→echo で「字幕を再開する」＋warn", true, subsOk);
  if (!subsOk) {
    console.log("  [diag] subs=" + String(await cdp.eval(`[...document.querySelectorAll("#host-tools > button")].map(b => b.textContent + "[" + b.className + "]").join(" | ")`)) +
      " posts=" + String(await cdp.eval(`JSON.stringify((window.__posts || []).slice(-6))`)));
  }
  await cdp.eval(`(() => { const b = [...document.querySelectorAll("#host-tools > button")].find(x => x.textContent.includes("再開する")); b?.click(); })()`);
  await waitExpr(`[...document.querySelectorAll("#host-tools > button")].some(b => b.textContent === "字幕をとめる")`);
  await cdp.eval(`(() => { const b = [...document.querySelectorAll("#host-tools > button")].find(x => /背景にする/.test(x.textContent)); b.click(); })()`);
  check("★Host: テーマ POST→echo でラベルが ☀→🌙（司会と上映が同じ 1 個の値に従う）", true,
    await waitExpr(`(window.__posts || []).some(p => /\\/api\\/h\\/theme 2\\d\\d \\{"theme":"light"\\}/.test(p)) &&
      [...document.querySelectorAll("#host-tools > button")].some(b => b.textContent === "🌙 黒背景にする")`, 8000));

  await type("input.note-input", "検証待ち文面");
  await cdp.eval(`document.querySelector("input.note-input").dispatchEvent(new Event("blur"))`);
  check("★Host: 待機中文面の blur で /api/h/idle-note POST", true,
    await waitExpr(`/\\/api\\/h\\/idle-note 2\\d\\d \\{"note":"検証待ち文面"\\}/.test((window.__posts || []).join("\\n"))`, 6000));

  // --- 共有（カメラ経路・fake device）: start→connecting 字→やめる→off -----------------------------------------
  await cdp.eval(`(() => { const b = [...document.querySelectorAll("#host-tools > button")].find(x => x.textContent === "カメラ"); b.click(); })()`);
  const started = await waitExpr(`!!document.querySelector("#host-tools button.btn.warn") && [...document.querySelectorAll("#host-tools button")].some(b => b.textContent.includes("共有をやめる"))`, 12000);
  check("★Host: 共有開始で「■ 共有をやめる」+ share-tag（このタブが主語）", true, started);
  if (started) {
    check("Host: share-tag は 接続中/上映中 のいずれか（server 真実）", true, await waitExpr(
      `/共有 (接続中|上映中)/.test(document.querySelector("#host-tools .share-tag")?.textContent || "")`));
    check("Host: footer に共有 note（role=status）", true, await waitExpr(
      `/上映と接続中|共有中:/.test(document.querySelector("p.host-foot")?.textContent || "")`));
    await cdp.eval(`(() => { const b = [...document.querySelectorAll("#host-tools button")].find(x => x.textContent.includes("共有をやめる")); b.click(); })()`);
    check("★Host: やめる→stop POST→off で開始ボタン 2 個に戻る・tag 消滅", true,
      await waitExpr(`/\\/api\\/h\\/share\\/stop 2\\d\\d/.test((window.__posts || []).join("\\n")) &&
        [...document.querySelectorAll("#host-tools > button")].some(b => b.textContent === "画面を共有") &&
        !document.querySelector("#host-tools .share-tag")`, 10000));
  }

  // --- URL モーダルと Esc 衝突（契約 §4.1 の司会側） --------------------------------------------------------------
  await cdp.eval(`(() => { const b = [...document.querySelectorAll("#host-tools > button")].find(x => x.textContent === "URL / QR"); b.click(); })()`);
  check("★Host: URL/QR で dialog.urls が native モーダル（:modal）", true,
    await waitExpr(`!!document.querySelector('dialog.urls[aria-label="URL と QR"]:modal')`));
  const postsBeforeEsc = String(await cdp.eval(`(window.__posts || []).join("\\n")`));
  await cdp.eval(`(() => { const d = document.querySelector("dialog.urls");
    const inp = d.querySelector(".url-text"); (inp || d).focus(); })()`);
  await esc();
  check("★Host: trusted Esc でモーダルが閉じて DOM から消える（close 結線・実測どおりの口で）", true,
    await waitExpr(`!document.querySelector("dialog.urls")`));
  check("★Host: モーダルを閉じた同一打で上映は止まらない（Host の Esc は入力を優先・二重発火なし）", true,
    await cdp.eval(`!(window.__posts || []).join("\\n").slice(${postsBeforeEsc.length}).includes("/api/h/onair")`) === true);

  // --- ☰ メニュー（狭い窓の開閉契約・広い窓でも属性は同じ） --------------------------------------------------------
  await cdp.click("button.host-burger");
  check("Host: ☰ で header[data-menu] + aria-expanded=true", true,
    await waitExpr(`document.querySelector("header.host-top")?.getAttribute("data-menu") === "" &&
      document.querySelector("button.host-burger")?.getAttribute("aria-expanded") === "true"`));
  await cdp.click("button.host-burger");
  check("Host: ☰ 再押下で data-menu 外れ", true, await waitExpr(`!document.querySelector("header.host-top[data-menu]")`));

  const exc = cdp.lines.filter((l) => l.startsWith("[page-exc]"));
  check("ページ例外ゼロ", "0", String(exc.length));
  if (exc.length) console.log("  " + exc.join("\n  "));
}

makeStaging();
const server = await bootServer();
try {
  if (MODE === "b") await runB(server);
  else if (MODE === "rtc") await runRtc(server);
  else if (MODE === "core") await runCore(server);
  else if (MODE === "pad") await runPad(server);
  else if (MODE === "urls") await runUrls(server);
  else if (MODE === "mic") await runMic(server);
  else if (MODE === "display") await runDisplay(server);
  else if (MODE === "host") await runHost(server);
  else {
    console.error("usage: check-wasm-spike.ts <b|rtc|core|pad|urls|mic|display|host>");
    process.exit(2);
  }
} finally {
  server.kill();
  Bun.spawn(["pkill", "-f", "rt-spike-chrome-"], { stdout: "ignore", stderr: "ignore" });
}
console.log("");
process.exit(summary());
