# DOM 契約（プレゼンフロント・M26 Kotlin/Wasm 移行の凍結台）

出典: React 版（旧 `Web/presentation/src/`・M26 P5 で退役・来歴は git 履歴・タグ `web-wasm-cutover-2026-12-29` 以前）の実測 DOM。
`scripts/lt-check/check-browser.ts` が
この契約の**実行可能な本体**（実測値から書いた）。Kotlin/Wasm 版は **P2/P3 でこの契約に合格する**
ことが出口条件の一つ（CSS は `styles.css` を移植して同一見た目、クラス名は変更禁止）。
**例外 1 件**: ボタン語彙の `.btn` 系は 2026-12-30 のユーザー承認で konpetolin 正書へ改訂した
（§4 の注記・konpetolin `doc/plan-p9-konpetools-ui-cutover.md` §7 バッチ 1）。

- 変更ルールの根拠: `doc/plan-presentation-wasm-dom.md` §5（DOM 契約凍結）・D-24
- サーバ・API・SSE イベントは不変（本契約は**ブラウザ側出力だけ**を扱う）
- ★ 印 = check-browser.ts が実際にアサートしている項目（移行後の回帰網）

## 0. 全画面共通

- 実体は 1 ページ SPA。`main.tsx` がパス先頭で画面を選ぶ: `/p/<t>`=Pad / `/d/<t>`=Display /
  `/m/<t>`=Mic / `/h/<t>`=Host。**トークンは URL パス、API は `x-rt-token` ヘッダ**（契約不変）。
  4 ルート以外の SPA 到達時は `p.no-page`=「このページはありません」（main.tsx）。ただし通常の
  未知トークン・未知パスは**サーバ側 404**（`このページはありません`・HTML でない）で React まで届かない
- 未知トークンのページルートは**サーバ側 404**（`このページはありません`）。React の stale 画面は
  「読み込み時は有効→セッション中に失効」でしか出ない（P3 実機項目）
- 弾幕ノードは CSS animation 駆動（rAF 不要・`animationend` で自己削除）。JS は毎フレーム触らない
- theme は `matchMedia("(prefers-color-scheme: light)")` + 司会トグルの `control.theme`（`paintTheme`）

## 1. 上映 `/d/<t>`（Display.tsx）

| ★ | 選択規則 | 要素・内容 |
|---|---|---|
| ★ | `.screen` | ルート。修飾クラス `idle-screen` / `sharing` / `toc-screen`（複合・順序なし） |
| | `section.onair` | 上映枠。idle 時は `div.idle > img.qr.huge + p.idle-note` |
| ★ | `p.badge.{kind}` | kind ∈ `topic/question/toc`。文言は `ONAIR_LABEL`（shared.ts）。**C-6（2026-12-30）**: 基本肌は konpetolin `components.css` `.badge` 正書（DOM・クラス不変）。`question` 色・`toc` pill はプレゼン固有修飾として styles.css 残置 |
| ★ | `h1.onair-title.{kind}` | 上映タイトル。detail は `p.onair-detail`（有るときだけ） |
| | `ol.onair-toc > li` | 目次上映中のみ。番号は list-style（文字列に焼かない）。空は `p.onair-detail`=「議題はまだ登録されていません」 |
| ★ | `img.qr`（通常版） | 参加 QR。`src=/api/d/qr.svg?t=`（`naturalWidth>0` まで poll） |
| | `section.danmaku-area` | `div.danmaku-stage`（弾幕親）+ 共有レイヤー + 字幕帯 |
| | `div.share-layer.{state} > video.share-video` | `state ∈ connecting/live/error`。`sharing = state!=="off" && !tocOn`。live 以外だけ `p.share-caption`（「接続中…」/「映像が止まりました（司会タブを確認して）」/「共有が切れました（司会タブを確認して）」） |
| ★ | `div.danmaku-item` | 弾幕 1 件。`span.danmaku-nick`（昵称）+ 本文 span。`--travel`/`animationDuration` は style |
| ★ | `div.subtitle-band[aria-live=off]` | 字幕帯（下部固定・不透明）。`p.subtitle-final`（直近 2 行 join " "）+ interim 時 `p.subtitle-interim`。`control.subtitles` OFF で要素ごと消える |
| ★ | `footer.status[aria-live=polite]` | `span.dot.up/.down`（SSE 接続）+ 再接続中… + `control.paused` 時「⏸ 弾幕を止めています」。**C-6**: 灯の色は正書（up=`--kl-accent`・down=`--kl-danger`・§7 承認済みの意図的変化）。blink はプレゼン固有として styles.css 残置 |

契約として効かせる見張り（移行後も同等の挙動）: 映像 stall 見張り（2s×3→`report("error")`）、
字幕 60s 見張りで消去、`EVT.snapshot` 時の `ready` 再要求。

## 2. 参加者 `/p/<t>`（Pad.tsx）

| ★ | 選択規則 | 要素・内容 |
|---|---|---|
| ★ | `main.pad > form.pad-form` | ルート。`label.sr-only[for=text]`（コメント/質問） |
| ★ | `textarea#text.pad-input` | placeholder ★「ひと言、自由に」⇄★「司会者に読んでほしい質問」。`maxLength`=LIMITS（comment 200/question…shared.ts 由来） |
| | `div.pad-row > span.count` | `n/max`。`used>=max` で `span.count.full` |
| ★ | `div.mode.toggle-row[role=group]`（`div.toggle-thumb` + `button.toggle`×2） | konpetolin ui `SegmentedToggle`（動くピル・スライド選択。**C-3 契約改訂 2026-12-30**・旧 `div.mode > button` の `class="on"` は廃止）。2 セグメント「コメント」「質問」はラベル不変。選択は `.toggle.is-selected` + `aria-pressed="true"`。ボタンは `type="button"`（form 内でトグルが送信を起こさない。konpetolin-ui 0.2.6 で正書化） |
| | `input#nick.pad-nick` | `label.nick-label`=「おなまえ（任意）」。localStorage `rt.nickname` に保存 |
| ★ | `button.pad-send.button-primary.wide[type=submit]` | ラベル ★「送る」⇄★「質問を送る」⇄「送信中…」。`disabled = pending || used===0`（C-2 で正書 `button-primary wide` を併記・2026-12-30） |
| ★ | `p.pad-foot[role=status]` | 通常 `span.pad-onair`（★「上映中: …」/「いま議題は出ていません…」/「つながっています…」）、错误時 `span.error`、★送信後 `span.pad-sent`=「送信済み n 件」 |
| | `main.pad > p.stale` | セッション中失効時のみ（QR 読み直し案内）。ブラウザ網では再現不能→P3 実機 |

送信は楽観（即クリア→失敗時リストア）。onair は 2 秒 polling（常時接続しない）。

## 3. マイク `/m/<t>`（Mic.tsx）

| ★ | 選択規則 | 要素・内容 |
|---|---|---|
| ★ | `div.mic-page` > `h1` | タイトル★「字幕マイク」+ `p.mic-note`（説明） |
| ★ | `button.mic-toggle.button-primary.wide` | 停止時★「▶ 字幕をはじめる」、稼働時 `class="on"`（停止ラベルへ）。押下で★`.mic-status` に「認識」を含むステータス（オンデバイス/クラウド/無しどの分岐でも通す）。C-2 で正書 `button-primary wide` を併記・2026-12-30 |
| | `p.mic-engine.local` / `.cloud` | 🔒 オンデバイス認識 / ☁ クラウド認識（エンジンを明示。音声の外部流出の可視化） |
| ★ | `div.mic-preview[aria-live=polite]` | `p.mic-interim`（書きかけ）+ `p.mic-latest`（直近 1 行）/`p.mic-old`（それまで）。空＆非稼働時「まだ何も認識していません」 |

音声認識の有無はマシン/ブラウザ依存なので**期待値にしない**（check-browser も分岐非依存の検査）。
送信経路（不変）: interim/final を `POST /api/m/subtitle {text, final}`、消去は `{text:"", final:true}`。

## 4. 司会 `/h/<t>`（Host.tsx）— check-browser の P10 網が実測済み

> **ボタン語彙（C-1/C-2・2026-12-30 契約改訂）**: 全画面のボタンは konpetolin `css/components.css`
> の正書を使う — `button.button-primary`（黄緑地・`--kl-on-accent` 茶文字）/ `button.button-ghost`
> （**プレゼンは白地に上書き**。KM と同じ前例・2026-12-29 ユーザー要求の系譜）。サイズは
> `.mini`（司会の toolbar/行内/モーダルはすべて付く。ユーザー要求「前の見た目どおり小さく」）で、
> 大ボタン（§2「送る」・§3「▶ 字幕をはじめる」）のみ `.wide`。プレゼン固有の修飾
> `.warn` / `.clap` / `.host-burger[.down]` / `.on` は**名前のまま維持**。`.btn` 語彙は廃止。

枠: `main.host` / `header.host-top[data-menu]`（`p.host-onair`・`span.idle-tag`・
`span.badge.small.{kind}`（基本肌=konpetolin `.badge` 正書・C-6/2026-12-30・DOM 不変）・`button.button-ghost.mini.host-burger[.down]`・`button.button-ghost.mini`）/
`div.host-scrim` / `div.host-tools#host-tools`（ボタン群: URL・開会/閉会・
拍手 `.button-ghost.mini.clap`（**拍手中は `.button-primary.mini.clap`**）・一時停止
`.button-ghost.mini[.warn]`・字幕 `.button-ghost.mini[.warn]`・消去・export・`span.host-conn`）。

一覧: `div.mode.host-tabs[role=group]`（`span.n` 件数）→ `div.host-panes[data-tab]` →
`section.pane[data-pane=topics|questions|comments]`（`h2>span.n` / `ul.rows[role=listbox]` /
`span.row-text[.fresh]` / `em.row-sub` / `p.pane-empty` / `form.host-add`）。
フッタ: `p.host-foot[role=status]` + `span.hint`。

### 4.1 URL/QR モーダル（UrlsModal.tsx）★=P10 網

- `dialog.urls[aria-label="URL と QR"]` を **`showModal()` で開く**（`:modal` で判定★。
  Esc はブラウザ原生＋Host のグローバル Esc との衝突を検査済み★）
- ★`div.url-row` **4 本**（参加者/上映/マイク/司会・この順）。行頭行末の DOM 構造:
  `p.url-label(+span.url-hint)` / `input.url-text`（★司会行は既定マスキング、★value も全文でない。
  `[表示]`★で全文、`コピー`★で clipboard、`開く`）/ `div.url-acts`
- ★`img.qr-img`（`.huge` 修飾で拡大）は `naturalWidth>0` まで poll。QR は base 固定（トグル不変）
- ★base ⇄ 127.0.0.1 トグル: 4 行が切り替わる／★パス（トークン）は不変／★戻すと base
- 読み込み中は `p.urls-note`=「読み込み中…」、错误時 `p.urls-err`

## 5. フォールバックページ（**将来契約**・M26 P2 で新設）

現 React 版には無い（wasm 版で新設する唯一の新出力）。D-25 の WasmGC 下限（Chrome 119+ /
Firefox 120+ / Safari・iOS 26+）に掛からないブラウザへローダが見せる静的ページ:

- 検出は wasm 本体加载前にローダ（`index.html` インラインスクリプト）で行う — wasm 自体が
  動かない環境に wasm 側のコードは使えない
- 契約: `p.no-wasmgc` に「このブラウザでは開けません（Chrome 119+ / Safari iOS 26+ が
  必要です）」の文言。文言・クラス名はここで固定し、P2 実装時に check-browser へ検査を足す
- サーバ側 404（`このページはありません`）と混同させないため、**ページルートは 200 で返す**

## 6. 移行実装が守るべき不文律（コードを読んでも落ちるもの）

1. **行の特定は index でなくラベル**（P22 の教訓。司会行は 4 本目のラベル「司会」で探す）
2. 弾幕・共有・字幕の**要素生成/破棄タイミング**（`share-layer` は connecting から出す。
   `<video>` より `ontrack` が先着するため stream は ref に退けて要素出現時に貼る）
3. `screen` の修飾クラスは**複合で共存**しうる（`sharing` と `toc-screen` は排他ではない:
   `sharing` 自体が `!tocOn` で決まる）。CSS grid の組み替えは `.screen.sharing` 頼み
4. clipboard 書き込みは user activation 必須（trusted クリック経由）、Esc も trusted key event
5. React の controlled 要素Input は検査では native setter + `input` イベント（wasm 移行後は
   直接 DOM 操作になるためこの回避は不要になるが、**検査側は移行後もそのまま通す**）

## 7. P2-8 wasm ⇄ React 構造差分の分類（2026-12-29 実測・`scripts/lt-check/check-dom-diff.ts`）

比較法: P0-5 ベースライン（`scripts/lt-check/baseline-dom/`）と wasm 実 DOM を**同一の正規化関数**で
「タグ / class ソート / 静的属性集合」の構造シグネチャへ落とす。正規化で**意図的に落とすもの**と理由:

| 落とすもの | 理由 |
|---|---|
| テキストノード | タイトル・時刻・トークン等は起動ごとの動的内容。静的ラベルは各画面網（`check-wasm-spike.ts <mode>`）で契約化済み |
| `src` / `href` / `style` | QR・トークン URL・弾幕の `--travel` 等が毎回変わる |
| `value` **属性** | React は controlled input を属性として描画し、wasm は property 設定のため outerHTML に現れない**構造的差**（見え方は同一と実測） |
| `data-id` / `data-clap` / `fresh` | 弾幕の実体 id・新着 2.5 秒の時間依存クラス |

**実測結果**（同条件シード: 議題 1=onair・質問 0・コメント 2・字幕 OFF）:

- `/d`（10 要素）・`/h`（65 要素）・`/m`（7 要素）は**構造シグネチャ完全一致**
- `/p` は 2 要素の差のみ: `p.stale`（+内部 `br`）を **React は条件マウント / wasm は常時マウント +
  `display:none`**。視覚・支援技術（display:none は読み上げ対象外・フォーカス可能要素なし）への
  見えは等価 → **受理**（§2 の不文律には触れない）。以後この種の「保持+hidden」差は受理対象
- 照合中に 1 件の実差を発見し修正済: `data-sel` は React の `data-sel={true}` 描画（`"true"`）へ一致させた
