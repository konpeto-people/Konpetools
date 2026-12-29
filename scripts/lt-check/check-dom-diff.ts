/**
 * M26・P2-8 **DOM スナップショット照会**（`doc/plan-presentation-wasm-dom.md` P2-6 の手順 6）。
 *
 * P0-5 の React 版ベースライン（`scripts/lt-check/baseline-dom/*.html`）と wasm 版の実 DOM を、
 * **同一の正規化関数**で「構造シグネチャ」（タグ / class ソート済 / 静的属性の集合）へ落として
 * 差分表にする。方針は plan どおり **「契約一致が必須・完全一致は努力目標」** —
 * 差分は出しても exit 0（解析台）。出た差分は理由分類して `doc/web-dom-contract.md` へ反映する。
 *
 * 正規化で**意図的に落とす**もの（=分類済みの既知差。理由を契約付属節に記す）:
 *  - テキストノード（タイトル・時刻・トークン等の動的内容。静的ラベルは各画面網で既に契約化済み）
 *  - `src`/`href`（QR・トークン URL は起動ごとに変わる）/ `style`（弾幕の --travel 等）
 *  - `value` 属性（React は属性として描画、wasm は property 設定で outerHTML に出ない構造差）
 *  - `data-id`/`data-clap`（弾幕の実体 id）/ `fresh` class（新着 2.5 秒の時間依存）
 *
 *   # 前提: Kmp の wasm 配布ビルド + staging が有ること（check-wasm-spike.ts と同じ）
 *   bun scripts/lt-check/check-dom-diff.ts
 */
import { existsSync, mkdirSync, rmSync, readFileSync } from "node:fs";

const PORT = Number(process.env.PORT ?? 8806);
const BASE = `http://localhost:${PORT}`;
const REPO = `${import.meta.dir}/../..`;
const KONPE =
  process.env.KONPE_BIN ?? `${REPO}/Kmp/shell/build/bundle/KonpeShell.app/Contents/MacOS/KonpeShell`;
const WEBROOT = process.env.WEBROOT ?? "/tmp/rt-dom-diff";
const DIST = `${REPO}/Kmp/web/build/dist/wasmJs/productionExecutable`;
const CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";
const BASELINE = `${REPO}/scripts/lt-check/baseline-dom/rt-dom-snapshot-`;

function makeStaging() {
  if (!existsSync(`${DIST}/web.js`)) {
    console.error(`wasm 配布が無い: ${DIST}\n（先に cd Kmp && ./gradlew :web:wasmJsBrowserDistribution）`);
    process.exit(2);
  }
  rmSync(WEBROOT, { recursive: true, force: true });
  mkdirSync(`${WEBROOT}/assets`, { recursive: true });
  const { execSync } = require("node:child_process");
  execSync(`cp ${DIST}/index.html ${WEBROOT}/`);
  execSync(`cp ${DIST}/web.js ${DIST}/*.wasm ${DIST}/styles.css ${WEBROOT}/assets/`);
}

// --- Cdp（check-wasm-spike.ts と同一の最小クライアント・console は不要なので集めないだけ） -------
class Cdp {
  port: number;
  ws: any;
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
function launchChrome(port: number, userData: string) {
  rmSync(userData, { recursive: true, force: true });
  Bun.spawn([CHROME, "--headless=new", `--remote-debugging-port=${port}`, `--user-data-dir=${userData}`, "about:blank"], {
    stdout: "ignore",
    stderr: "ignore",
  });
}
async function bootServer(): Promise<{ log: () => string; kill: () => void }> {
  if (!existsSync(KONPE)) {
    console.error(`検査対象が無い: ${KONPE}（KONPE_BIN か kn-bundle-shell.sh）`);
    process.exit(2);
  }
  const p = Bun.spawn([KONPE, "--lt-serve", "--no-open", "--lt-webroot", WEBROOT], {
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
    if (["参加者", "司会"].every((k) => out.includes(k))) break;
    if (Date.now() - t0 > 15000) {
      console.error(`サーバ起動超时。出力:\n${out}`);
      process.exit(2);
    }
    await Bun.sleep(150);
  }
  return { log: () => out, kill: () => { try { p.kill(15); } catch {} } };
}
const tok = (log: string, k: string) => (log.match(new RegExp(`/${k}/[A-Za-z0-9_-]{22}`)) ?? [""])[0]?.slice(3) ?? "";

// --- 構造シグネチャ（**両側に同一関数**を eval して正規化のズレをなくす） ------------------------
const SIG_FN = `((root) => {
  const SKIP = new Set(["src","href","style","value","data-id","data-clap"]);
  const out = [];
  const walk = (el, d) => {
    const cls = (el.getAttribute("class") || "").split(/\\s+/).filter(Boolean).filter(c => c !== "fresh").sort().join(" ");
    const attrs = [...el.attributes]
      .filter(a => !SKIP.has(a.name) && a.name !== "class")
      .map(a => a.name + "=" + JSON.stringify(a.value)).sort().join(" ");
    out.push("  ".repeat(d) + el.tagName.toLowerCase() + (el.id ? "#" + el.id : "") + (cls ? "." + cls.split(" ").join(".") : "") + (attrs ? " [" + attrs + "]" : ""));
    for (const c of el.children) walk(c, d + 1);
  };
  walk(root, 0);
  return out.join("\\n");
})`;

async function sigOfHtml(cdp: Cdp, html: string): Promise<string> {
  // ベースライン HTML を about:blank の body に注入して同じ関数で取る（正規化コード一本）
  await cdp.eval(`document.documentElement.innerHTML = ${JSON.stringify("<head></head><body>" + html + "</body>")};true`);
  return String(await cdp.eval(`${SIG_FN}(document.querySelector("#root") || document.body)`));
}
async function sigOfRoute(cdp: Cdp, url: string, readySel: string, timeoutMs = 10000): Promise<string> {
  await cdp.navigate(url);
  const t0 = Date.now();
  for (;;) {
    const ok = await cdp.eval(`!!document.querySelector(${JSON.stringify(readySel)})`).catch(() => false);
    if (ok) break;
    if (Date.now() - t0 > timeoutMs) throw new Error(`描画待ち超时: ${url} (${readySel})`);
    await Bun.sleep(150);
  }
  await Bun.sleep(400); // SSE snapshot→render を一度待つ
  return String(await cdp.eval(`${SIG_FN}(document.querySelector("#root") || document.body)`));
}

/** 差分: 共通前缀/後缀を落として変化区間だけ出す（木が近い前提で十分）。 */
function diffSig(a: string, b: string): string {
  const al = a.split("\n"), bl = b.split("\n");
  let s = 0;
  while (s < al.length && s < bl.length && al[s] === bl[s]) s++;
  let ea = al.length, eb = bl.length;
  while (ea > s && eb > s && al[ea - 1] === bl[eb - 1]) { ea--; eb--; }
  const lines: string[] = [];
  for (let i = s; i < ea; i++) lines.push("  - " + al[i]);
  for (let i = s; i < eb; i++) lines.push("  + " + bl[i]);
  return lines.join("\n");
}

async function main() {
  makeStaging();
  const server = await bootServer();
  const HT = tok(server.log(), "h");
  const PT = tok(server.log(), "p");
  const DT = tok(server.log(), "d");
  const MT = tok(server.log(), "m");
  const api = (path: string, token: string, body: unknown, method = "POST") =>
    fetch(`${BASE}${path}`, {
      method,
      headers: { "content-type": "application/json", "x-rt-token": token },
      body: JSON.stringify(body),
    }).then(async (r) => ({ status: r.status, json: await r.json().catch(() => null) as any }));

  // ベースラインと同じ「座談会状態」を API で用意（議題 1=onair / 質問 0 / コメント 2 / 字幕 OFF）
  const tj = await api("/api/h/topics", HT, { title: "差分議題", detail: "" });
  await api("/api/h/onair", HT, { kind: "topic", id: tj.json?.id ?? tj.json?.topic?.id });
  await api("/api/p/" + PT + "/comments", PT, { text: "コメントA", nickname: "検" });
  await api("/api/p/" + PT + "/comments", PT, { text: "コメントB", nickname: "検" });
  await api("/api/h/control", HT, { subtitles: false });

  launchChrome(9443, "/tmp/rt-spike-chrome-diff");
  await waitCdp(9443);
  const cdp = new Cdp(9443);
  await cdp.attach();

  const routes: Array<[string, string, string]> = [
    ["p", `${BASE}/p/${PT}`, "main.pad"],
    ["d", `${BASE}/d/${DT}`, "footer.status"],
    ["h", `${BASE}/h/${HT}`, "div.host-panes"],
    ["m", `${BASE}/m/${MT}`, ".mic-page"],
  ];

  try {
    console.log("# M26 P2-8 DOM 差分（- = React ベースライン / + = wasm）");
    let totalDiff = 0;
    for (const [k, url, readySel] of routes) {
      const baseHtml = readFileSync(`${BASELINE}${k}.html`, "utf8");
      const baseSig = await sigOfHtml(cdp, baseHtml);
      const wasmSig = await sigOfRoute(cdp, url, readySel);
      const d = diffSig(baseSig, wasmSig);
      const n = d.length ? d.split("\n").length : 0;
      totalDiff += n;
      console.log(`\n## /${k} — 差分 ${n} 行（ベースライン ${baseSig.split("\n").length} 要素 / wasm ${wasmSig.split("\n").length} 要素）`);
      if (n) console.log(d);
    }
    console.log(`\n合計差分行 ${totalDiff}（解析台・ゲートではない。分類は doc/web-dom-contract.md 付属節へ）`);
  } finally {
    server.kill();
    Bun.spawn(["pkill", "-f", "rt-spike-chrome-diff"], { stdout: "ignore", stderr: "ignore" });
  }
  process.exit(0);
}
await main();
