/**
 * headless Chrome を CDP で動かして司会画面の UI を実測する検査（LT-System `check-browser.ts` の
 * M21 移植。**検査対象は KonpeTools の Swift サーバ**）。
 * ★エージェント用シェルでは Chrome が起動しない（`caffeinate` のアサーションと同じ制約）ため、
 * **Terminal.app で実行して緑を確認するまで信用しないこと**（`doc/kb-signing-tcc.md` と同じ世界）。
 *
 *   # ターミナル 1: Swift サーバ（build-check 品で可。headless でも）
 *   build-check/Build/Products/Debug/KonpeTools.app/Contents/MacOS/KonpeTools --lt-serve --no-open -presentationBaseURL ""
 *   # 末尾の `-presentationBaseURL ""` は**設定タブ（UserDefaults）の隔離**。開発機に base URL が
 *   # 入っているとモーダルの URL が ts.net になり `^http://` 系の検査が機械依存で落ちる。
 *   # （HOME 隔離は cfprefsd が UID+bundle ID で cache するため効かない。2026-12-22 実測）
 *   # banner から司会トークンを控える
 *   # ターミナル 2:
 *   "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" \
 *     --headless=new --remote-debugging-port=9333 --user-data-dir=/tmp/rt-chrome about:blank &
 *   /opt/homebrew/bin/bun scripts/lt-check/check-browser.ts http://localhost:8787/h/<司会トークン>
 *   #   ★ LOG=/tmp/rt-$$.log を渡すと **上映/参加者/マイク画面の検査**（M26 P0-2・DOM 契約の網）が増える。
 *   #     LOG は --lt-serve の stdout（新しいファイル）。無い場合はそのセクションだけ正直 skip する
 *
 * 狙いは「コードを読んでも確定できない」ものだけ:
 *   1. モーダルが開く / URL が 3 行 / 司会行は既定マスキング / [表示] で全文
 *   2. QR の `<img>` が実際にロードされる（naturalWidth > 0）
 *   3. コピーが実際にクリップボードへ入る（localhost = secure context の経路）
 *   4. ★**Esc でモーダルだけが閉じ、上映が止まらない**（Host のグローバル Esc との衝突）
 *   5. 背景クリックで閉じる
 *   6. **P18: base ⇄ 127.0.0.1 トグル**（3 行が切り替わる／パス＝トークンは不変／戻ると base）
 *   7. **M26 P0-2: Display/Pad/Mic の DOM 契約**（移行前に「今の React 版が実際に出す DOM」を
 *      機械に覚えさせる網。待ちは固定 sleep でなく poll・契約は doc/web-dom-contract.md）
 */
const BASE = process.env.BASE ?? "http://localhost:8787";
/** --lt-serve の起動ログ（新しいファイル）。上映/参加者トークンはここから拾う（check-api と同じ口） */
const LOG = process.env.LOG ?? "";
const HOST_URL = process.argv[2] ?? "";
if (!HOST_URL) {
  console.error("usage: bun scripts/lt-check/check-browser.ts <司会 URL>");
  process.exit(1);
}
import { check, summary, tokenFrom } from "./check-harness";

const DBG = "http://127.0.0.1:9333";

// D13: headless Chrome に渡す JS 文字列。**同じものを 4 回 / 3 回書いていた**ので名前を付ける
const OPEN_URLS = `[...document.querySelectorAll(".host-tools button")].find(b => b.textContent.includes("URL / QR")).click()`;
const ONAIR_KIND =
  `(async () => (await (await fetch("/api/h/state",{headers:{"x-rt-token":location.pathname.slice(3)}})).json()).onair.kind)()`;

// --- CDP クライアント（最小）---------------------------------------------
type Msg = { id: number; method: string; params?: unknown; sessionId?: string };
let nextId = 1;
const pending = new Map<number, (v: any) => void>();

async function main() {
  const list = await fetch(`${DBG}/json/list`).then((r) => r.json());
  const page = list.find((t: any) => t.type === "page");
  if (!page) throw new Error("page target not found");
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((res, rej) => {
    ws.onopen = res;
    ws.onerror = rej;
  });
  const send = (method: string, params: unknown = {}): Promise<any> =>
    new Promise((res) => {
      const id = nextId++;
      pending.set(id, res);
      ws.send(JSON.stringify({ id, method, params } satisfies Msg));
    });
  ws.onmessage = (ev) => {
    const m = JSON.parse(String(ev.data));
    if (m.id && pending.has(m.id)) {
      pending.get(m.id)!(m);
      pending.delete(m.id);
    }
  };

  await send("Runtime.enable");
  await send("Page.enable");
  await send("Browser.grantPermissions", { origin: BASE, permissions: ["clipboardReadWrite", "clipboardSanitizedWrite"] });
  await send("Page.navigate", { url: HOST_URL });

  const evalJs = async (expression: string): Promise<any> => {
    const r = await send("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true });
    if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400));
    return r.result?.result?.value;
  };

  // --- 待ちヘルパ（固定 sleep 廃止・M26 P0-2）---------------------------------------------
  // 移行後は描画タイミングがエンジン差で変わるため、固定 sleep は「移行と無関係な偽陽性落ち」の元。
  // `expr` は boolean（または Promise<boolean>）を返すページ側式。**タイムアウトも通さずに
  // その後の check を赤くする**（until の戻り値を握りつぶさない）
  const until = async (expr: string, timeoutMs = 8000): Promise<boolean> => {
    const t0 = Date.now();
    for (;;) {
      if (await evalJs(expr)) return true;
      if (Date.now() - t0 > timeoutMs) return false;
      await Bun.sleep(150);
    }
  };
  const untilEq = async (expr: string, want: unknown, timeoutMs = 8000): Promise<boolean> => {
    const t0 = Date.now();
    for (;;) {
      if (String(await evalJs(expr)) === String(want)) return true;
      if (Date.now() - t0 > timeoutMs) return false;
      await Bun.sleep(150);
    }
  };
  const goto = (url: string) => send("Page.navigate", { url });

  // 初回描画 + Cookie 昇格をここで待つ（poll 化・固定 sleep 廃止）。navigate はヘルパ定義前に撃ってある
  await until("!!document.querySelector('.host-top')");

  console.log("=== P10: URL / QR モーダル（headless Chrome）===");
  const TOK = tokenFrom(HOST_URL, "h");
  check("司会画面が描画される", true, await evalJs(`!!document.querySelector(".host-top")`));
  check("ヘッダに URL / QR ボタンがある", true,
    await evalJs(`[...document.querySelectorAll(".host-tools button")].some(b => b.textContent.includes("URL / QR"))`));
  check("トークンが DOM に無い（開く前・バンドル also）", false,
    await evalJs(`document.documentElement.outerHTML.includes(${JSON.stringify(TOK)})`));

  // 契約 §5（WasmGC フォールバック）+ 起動行の正書化（P9-c・★契約アサート）。
  // WasmGC 無しブラウザ（Chrome<119/iOS<26）はこの網で実物擬似ができないため、
  // **配信されている index.html ソースに配線が在る**ことを契約文言ごとアサートする
  const indexSrc = String(await evalJs("fetch(window.location.pathname).then(r => r.text())"));
  check("§5 <script nomodule> フォールバックが配られている", true, indexSrc.includes("<script nomodule>"));
  check("§5 __konpeFail と 10 秒起動旗が配線されている", true,
    indexSrc.includes("window.__konpeFail") && indexSrc.includes("setTimeout(window.__konpeFail, 10000)"));
  check("§5 p.no-wasmgc の契約凍結文言", true,
    indexSrc.includes("このブラウザでは開けません（Chrome 119+ / Safari iOS 26+ が必要です）"));
  check("起動行 `.booting` が在る（konpetolin 正書・P9-c）", true, indexSrc.includes('class="booting"'));

  // モーダルを開く（クリック = ユーザージェスチャなので clipboard も user activation あり）
  await evalJs(`(() => { ${OPEN_URLS}; })()`);
  await until('!!document.querySelector("dialog.urls:modal")');
  check("dialog が modal として開く", true, await evalJs(`!!document.querySelector("dialog.urls:modal")`));
  // モーダル出現と URL 行の確定（`/api/h/urls` の非同期取得）は別フレーム。行数まで待つ
  await until('document.querySelectorAll(".url-row").length === 4');
  check("URL 行が 4 本（参加者 / 上映 / マイク / 司会）", 4, await evalJs(`document.querySelectorAll(".url-row").length`));

  const rows = await evalJs(`[...document.querySelectorAll(".url-row")].map(r => ({
    label: r.querySelector(".url-label").textContent,
    value: r.querySelector(".url-text").value,
  }))`);
  // 司会行は index でなくラベルで特定する。P22 のマイク行追加で 司会 が [2] から [3] へずれ、
  // index 依存が「表示ボタンが見つからない」クラッシュになった（2026-12-22 実測）
  const hostRow = rows.find((r: { label: string }) => r.label.startsWith("司会"));
  check("参加者行は全文（http://.../p/<token>）", true, /^http:\/\/.+\/p\/[A-Za-z0-9_-]{22}$/.test(rows[0].value));
  check("★司会行は既定マスキング（トークンが見えない）", true, /\/h\/・+.{3}$/.test(hostRow.value));
  check("上映行は全文", true, /^http:\/\/.+\/d\/[A-Za-z0-9_-]{22}$/.test(rows[1].value));
  check("マスキングでも DOM の value は全文ではない", false, hostRow.value.includes(rows[0].value.slice(-22)));

  check("★QR がロードされている（naturalWidth > 0）", true,
    await until(`(document.querySelector(".qr-img")?.naturalWidth ?? 0) > 0`));
  check("QR を拡大すると大きくなる", true, await evalJs(`(() => { const b=[...document.querySelectorAll(".urls-qr-acts button")][0]; const w0=document.querySelector(".qr-img").getBoundingClientRect().width; b.click(); return new Promise(r => setTimeout(() => r(document.querySelector(".qr-img").getBoundingClientRect().width > w0), 200)); })()`));

  // --- P18: base ⇄ 127.0.0.1 トグル --------------------------------------
  // 押すと 3 行の textarea が `urls.local` 由来になり、もう一度押すと base へ戻る。
  // 2 回押して戻した状態で終わる（この後のコピー検査は base 版を見る）
  const TOGGLE = `(() => {
    const b = [...document.querySelectorAll(".urls-head button")].find((x) => /127\\.0\\.0\\.1|base で表示/.test(x.textContent));
    b.click();
    return new Promise((r) => setTimeout(() => r([...document.querySelectorAll(".url-row .url-text")].map((t) => t.value)), 200));
  })()`;
  const localRows: string[] = await evalJs(TOGGLE);
  check("★トグルで 4 行が 127.0.0.1 になる", 4, localRows.filter((v) => v.startsWith("http://127.0.0.1:")).length);
  const samePath = (a: string | undefined, b: string) => !!a && new URL(a).pathname === new URL(b).pathname;
  check("トグルしてもトークン（パス）は変わらない", true,
    samePath(localRows[0], rows[0].value) && samePath(localRows[1], rows[1].value));
  const backRows: string[] = await evalJs(TOGGLE);
  check("トグルを戻すと base 表示", true,
    backRows.every((v) => new URL(v).host === new URL(rows[0].value).host));

  // コピー（secure context = localhost なので clipboard がある）。
  // **CDP の trusted クリック**で押す。`el.click()`（synthetic）は user activation を作らないため、
  // permissions を grant していても clipboard.writeText が NotAllowedError になる（2026-12-22 実測）
  const btnPos = await evalJs(`(() => {
    const b = document.querySelectorAll(".url-row")[0].querySelectorAll("button")[0];
    const r = b.getBoundingClientRect();
    return { x: r.x + r.width / 2, y: r.y + r.height / 2 };
  })()`);
  for (const type of ["mouseMoved", "mousePressed", "mouseReleased"]) {
    await send("Input.dispatchMouseEvent", { type, x: btnPos.x, y: btnPos.y, button: "left", clickCount: type === "mouseMoved" ? 0 : 1 });
  }
  await untilEq('document.querySelectorAll(".url-row")[0].querySelectorAll("button")[0].textContent', "コピー ✓");
  const copied = await evalJs(`(async () => {
    const btn = document.querySelectorAll(".url-row")[0].querySelectorAll("button")[0];
    const label = btn.textContent;
    let clip = "";
    try { clip = await navigator.clipboard.readText(); } catch (e) { clip = "read-blocked"; }
    return { label, clip };
  })()`);
  check("コピーボタンが成功を返す", "コピー ✓", copied.label);
  check("クリップボードに参加者 URL が入った", true, /^http:\/\/.+\/p\/[A-Za-z0-9_-]{22}$/.test(copied.clip));

  // --- ★Esc の衝突（P10 の最大のリスク）---------------------------------
  // 上映を ON にしてからモーダルを開き、**trusted な Esc** を打つ。
  // モーダルだけ閉じて上映が残るのが期待値。
  const H: Record<string, string> = { "content-type": "application/json", "x-rt-token": TOK };
  const topicId: string | null = await fetch(`${BASE}/api/h/topics`, {
    method: "POST",
    headers: H,
    body: JSON.stringify({ title: "Esc 検査の議題", detail: "" }),
  }).then((r) => r.json()).then((t: any) => t.id ?? null);
  await fetch(`${BASE}/api/h/onair`, { method: "POST", headers: H, body: JSON.stringify({ kind: "topic", id: topicId }) });
  await untilEq(ONAIR_KIND, "topic");
  check("前提: 上映中である", "topic", await evalJs(ONAIR_KIND));

  const escTest = await evalJs(`(async () => {
    const before = document.querySelectorAll("dialog").length;
    ${OPEN_URLS};
    await new Promise(r => setTimeout(r, 500));
    const opened = !!document.querySelector("dialog.urls:modal");
    document.querySelector("dialog.urls .url-text").blur(); // focus を dialog 側に置く
    return { before, opened };
  })()`);
  check("Esc の前にモーダルが開いている", true, escTest.opened);

  // trusted key event（keydown → char → keyup）。native dialog はこれでの閉じる
  const key = (type: string) => send("Input.dispatchKeyEvent", {
    type, key: "Escape", code: "Escape", windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27,
  });
  await key("rawKeyDown");
  await key("keyUp");
  await until('!document.querySelector("dialog.urls:modal")');

  check("★Esc でモーダルが閉じた", false, await evalJs(`!!document.querySelector("dialog.urls:modal")`));
  check("★Esc でも上映は止まっていない", "topic",
    await evalJs(ONAIR_KIND));

  // 背景クリックで閉じる
  const backdrop = await evalJs(`(async () => {
    ${OPEN_URLS};
    await new Promise(r => setTimeout(r, 400));
    const d = document.querySelector("dialog.urls");
    const r0 = d.getBoundingClientRect();
    d.dispatchEvent(new MouseEvent("click", { bubbles: true, clientX: r0.left - 20, clientY: r0.top - 20 }));
    await new Promise(r => setTimeout(r, 300));
    return !d.open;
  })()`);
  check("背景クリックで閉じる", true, backdrop);
  check("閉じた後も上映は生きている", "topic",
    await evalJs(ONAIR_KIND));

  // 司会 URL を [表示] したら全文が出る
  const reveal = await evalJs(`(async () => {
    ${OPEN_URLS};
    await new Promise(r => setTimeout(r, 400));
    // ラベルで司会行を特定（行順は モーダル実装に依存。index 依存はマイク行追加で崩れた）
    const row = [...document.querySelectorAll(".url-row")].find(r => r.querySelector(".url-label").textContent.startsWith("司会"));
    const masked = row.querySelector(".url-text").value;
    [...row.querySelectorAll("button")].find(b => b.textContent === "表示").click();
    await new Promise(r => setTimeout(r, 200));
    return { masked, shown: row.querySelector(".url-text").value };
  })()`);
  check("[表示] で司会 URL が全文になる", true, /^http:\/\/.+\/h\/[A-Za-z0-9_-]{22}$/.test(reveal.shown));
  check("[表示] の前はマスキング", true, reveal.masked !== reveal.shown);

  // === M26 P0-2: 上映/参加者/マイク画面の DOM 契約（doc/web-dom-contract.md）=================
  // Kotlin/Wasm 移行の**前**に、今の React 版が実際に出す DOM を期待値として機械に覚えさせる網。
  // LOG が無い場合は正直に skip（トークン抜き取り無しでは検査したふりができる）
  if (!LOG) {
    skip("上映/参加者/マイク画面検査", "LOG 未指定（--lt-serve の stdout を LOG 環境変数へ）");
  } else {
    const logText = await Bun.file(LOG).text();
    const PT = tokenFrom(logText, "p");
    const DT = tokenFrom(logText, "d");
    // マイクトークンは**別系統**（banner の /m/。参加者トークンで打つと 403 になる実測）
    const MT = tokenFrom(logText, "m");
    if (!PT || !DT || !MT) {
      skip("上映/参加者/マイク画面検査", `LOG からトークンが抜けない（p=${PT} d=${DT} m=${MT} — 新しい LOG ファイルを使うこと）`);
    } else {
      const apiPost = (path: string, tok: string, body: unknown) =>
        fetch(`${BASE}${path}`, {
          method: "POST",
          headers: { "content-type": "application/json", "x-rt-token": tok },
          body: JSON.stringify(body),
        }).then((r) => r.status);

      // --- 上映 /d/<d> ------------------------------------------------------------------
      console.log("=== M26: 上映画面 (/d) 契約 ===");
      await goto(`${BASE}/d/${DT}`);
      check("上映画面が描画される (.screen)", true, await until("!!document.querySelector('.screen')"));
      // この実行フローは直前の Esc 検査で議題を上映済み → そのフレーム期待（index 依存しない）
      check("badge.topic が出ている", true, await until("!!document.querySelector('.badge.topic')"));
      check("onair-title に上映中の議題文言", "Esc 検査の議題",
        await evalJs(`document.querySelector(".onair-title")?.textContent ?? ""`));
      check("参加 QR がロードされている (img.qr・naturalWidth>0)", true,
        await until(`(document.querySelector("img.qr")?.naturalWidth ?? 0) > 0`));
      // 弾幕: 素の POST → SSE で上映 DOM に .danmaku-item（CSS animation 駆動・JS は毎フレーム触らない）。
      // POST 自体のステータスを先に検査する — 429（直前の check-api と同一 IP 窓）や 403 を
      // 「着弾しない」の切り分け無しに赤くしないため
      check("弾幕 POST は 2xx", true, await apiPost(`/api/p/${PT}/comments`, PT, { text: "弾幕検査テキスト", nickname: "検" }).then((s) => s >= 200 && s < 300));
      check("弾幕が着弾する (.danmaku-item 出現)", true, await until("!!document.querySelector('.danmaku-item')", 6000));
      check("弾幕のテキストと nickname span", true,
        await evalJs(`[...document.querySelectorAll(".danmaku-item")].some(n => n.textContent.includes("弾幕検査テキスト") && !!n.querySelector(".danmaku-nick"))`));
      // 字幕帯（P22）: 司会スイッチ ON → マイクトークンで字幕 → .subtitle-band（下部固定帯）
      await apiPost("/api/h/control", TOK, { subtitles: true });
      check("字幕 POST（final）は 200", 200, await apiPost("/api/m/subtitle", MT, { text: "字幕検査いち", final: true }));
      check("字幕帯が出る (.subtitle-band)", true, await until("!!document.querySelector('.subtitle-band .subtitle-final')", 6000));
      check("字幕に final 文言", true,
        await evalJs(`document.querySelector(".subtitle-final")?.textContent.includes("字幕検査いち") ?? false`));
      await apiPost("/api/m/subtitle", MT, { text: "", final: true }); // 消去（pagehide と同じ 消去）
      await apiPost("/api/h/control", TOK, { subtitles: false });
      // 弾幕一時停止の ⏸（footer.status に出て消える）。見終わったら状態を戻す（ベースライン汚し防止）
      await apiPost("/api/h/control", TOK, { paused: true });
      check("停止中 footer に ⏸", true, await until(`document.querySelector("footer.status").textContent.includes("⏸")`, 6000));
      await apiPost("/api/h/control", TOK, { paused: false });
      check("停止解除で ⏸ 消える", true,
        await until(`!document.querySelector("footer.status").textContent.includes("⏸")`, 6000));

      // --- 参加者 /p/<p> ------------------------------------------------------------------
      console.log("=== M26: 参加者画面 (/p) 契約 ===");
      await goto(`${BASE}/p/${PT}`);
      check("参加者画面が描画される (main.pad + #text)", true, await until("!!document.querySelector('main.pad textarea#text.pad-input')"));
      // 議題上映中 → 2s polling のフッターが「上映中:」に辿り着く（固定 sleep は 2s 境界で落ちる）
      check("フッターが上映状態を追う（上映中:）", true,
        await until(`document.querySelector(".pad-onair")?.textContent.includes("上映中") ?? false`, 8000));
      // React の controlled 要素は native setter + input イベントで打つ（素の .value= は onChange に届かない）
      const setInput = (sel: string, value: string) =>
        evalJs(`(() => { const el = document.querySelector(${JSON.stringify(sel)});
          const s = Object.getOwnPropertyDescriptor(el.constructor.prototype, "value").set;
          s.call(el, ${JSON.stringify(value)});
          el.dispatchEvent(new Event("input", { bubbles: true }));
          return el.value; })()`);
      await setInput("#nick", "検");
      await setInput("#text", "パッド送信検査");
      check("入力で送信ボタンが活性化する", false, await evalJs(`document.querySelector(".pad-send").disabled`));
      await evalJs(`document.querySelector(".pad-send").click()`);
      check("送信で 送信済み 行 (.pad-sent)", true, await until("!!document.querySelector('.pad-sent')", 8000));
      // コメントの一覧を読み返す REST は無い（設計）。到着の証明は ①この送信済みカウント
      // ②先の /d 側 .danmaku-nick（nickname がサーバ経由で上映まで届く）で十分
      check("送信済みカウントが刻まれる", true,
        await until(`document.querySelector(".pad-sent")?.textContent.includes("1 件") ?? false`));
      // コメント⇄質問トグル（placeholder と送信ラベルが契約）
      await evalJs(`[...document.querySelectorAll(".mode button")].find(b => b.textContent === "質問").click()`);
      check("質問トグルで placeholder", "司会者に読んでほしい質問",
        await evalJs(`document.querySelector(".pad-input").placeholder`));
      check("質問トグルで送信ラベル", "質問を送る",
        await evalJs(`document.querySelector(".pad-send").textContent`));
      // C-3（2026-12-30 契約改訂）: SegmentedToggle の選択正書 is-selected（旧 class="on" 廃止）
      check("質問トグルで .toggle.is-selected", "質問",
        await evalJs(`document.querySelector(".mode .toggle.is-selected")?.textContent`));
      await evalJs(`[...document.querySelectorAll(".mode button")].find(b => b.textContent === "コメント").click()`);
      check("コメント戻しで placeholder 復元", "ひと言、自由に",
        await evalJs(`document.querySelector(".pad-input").placeholder`));
      check("コメント戻しで .toggle.is-selected", "コメント",
        await evalJs(`document.querySelector(".mode .toggle.is-selected")?.textContent`));
      // 未知トークンのページルートは **サーバ側 404**（React まで届かない・check-api と同じ契約）。
      // `p.stale`（QR 読み直し案内）は「読み込み時は有効 → セッション中に失効」でしか出ないため、
      // ブラウザ網では再現不能 → P3 実機項目（再起動後の旧 QR 読み直し）で担保する
      check("未知トークンの /p ページルートはサーバ側 404", 404,
        await fetch(`${BASE}/p/${"x".repeat(22)}`).then((r) => r.status));

      // --- マイク /m/<p>（マイクトークン＝参加者トークン） ---------------------------------
      console.log("=== M26: マイク画面 (/m) 契約 ===");
      await goto(`${BASE}/m/${MT}`);
      check("マイク画面が描画される (.mic-page)", true, await until("!!document.querySelector('.mic-page')"));
      check("タイトルは 字幕マイク", "字幕マイク", await evalJs(`document.querySelector(".mic-page h1").textContent`));
      check("開始前のトグルラベル", "▶ 字幕をはじめる",
        await evalJs(`document.querySelector(".mic-toggle").textContent`));
      // 音声認識の有無はマシン/ブラウザ依存なので期待値にしない。開始ステータスは
      // どの分岐（オンデバイス/クラウド/無し）でも「認識」を含む — それを見る
      await evalJs(`document.querySelector(".mic-toggle").click()`);
      check("開始押下で認識ステータスが出る", true,
        await until(`document.querySelector(".mic-status")?.textContent.includes("認識") ?? false`, 8000));
      await evalJs(`document.querySelector(".mic-toggle").click()`);
      check("再押下で開始ラベルへ戻る（停止状態）", true,
        await untilEq("document.querySelector('.mic-toggle').textContent", "▶ 字幕をはじめる", 8000));
      check("字幕プレビュー領域がある", true, await evalJs(`!!document.querySelector(".mic-preview")`));
    }
  }

  const fail = summary();
  ws.close();
  process.exit(fail > 0 ? 1 : 0);
}

await main();

export {};
