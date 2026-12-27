# P3 cutover 計画 — KonpeShell（K/N）を本番常駐へ移行する（M22・P3）

作成: 2026-12-27（司会）。**承認待ち**。着手前に本 md の範囲・順序をユーザー承認を得る。
前提: P0〜P2-V・R3・回帰レビュー・重複整理・実機不良調査まですべてクローズ済み
（`doc/PROGRESS.md` M22。コミット `7ee95c5` ベース）。

## 目的

K/N 産 `KonpeShell.app`（現状 demo bundle ID・ad-hoc 署名）を、**本番 bundle ID +
正式署名 + 本番 LaunchAgent** で常駐させ、Swift 版 KonpeTools のバトンを渡す。
Swift 版は「正（表示・挙動の黄金実装）」としてリポジトリに残り、**署名・リリース・
Updater の続投は本 plan の裁定 2 で決める**（既定案: Updater は Swift 側で続投）。

## 既製の前提（P1/P2 で証明済み・やり直ししない）

- K/N 産 .app で **TCC 取得可**（demo ID でアクセシビリティ取得・AX 読み書き実証済み）
- 設定保存は `PreferencesStore` が `suiteName = "app.konpeto.konpetools"` に**既に固定**
  → 同一 bundle ID で起動すれば Swift 版の設定 plist をそのまま読む（移行コード不要）
- 履歴ストアも同一場所（`~/Library/Application Support/KonpeTools/history.json`）
- Updater は `releases/latest` の asset を見に行く（B 実装・dry-run 既定）。
  K/N リリースを**同じ Release の zip 名**で上げれば Updater 側の改修は要らない
- **funnel 禁止不変**: 検証は偽 tailscale スタブのみ。ラウンド毎に drift チェック
  （`check-serve-drift.sh`）。DRIFT が出たら停止・報告・自己修復しない

## 前提事実として先に検証する事柄（計画の賭け所）

1. **キー名の同一性**: `SettingsModule` / `bind` facade が使う UserDefaults キーが
   Swift `AppSettings` のキーと一致しているか全数突き合わせ。
   一致しなければ移行前に K/N 側を正へ寄せる（K/N 側だけ直す・正は触らない）
2. **TCC の継承**: TCC は bundle ID + 署名 ID 紐付（kb-signing-tcc）。
   同一 bundle ID + 同一 team で**バイナリが Swift → K/N に変わっても**
   アクセシビリティ許可が維持されるかは実機でしか確定できない。
   剥がれた場合の復旧手順（許可 OFF→ON・または再許可 1 回）を確立して kb に記録
3. **Updater の比較基準**: Swift Updater は pbxproj `MARKETING_VERSION` 系の版数で
   判定する。K/N 産 zip の版数をどう決めるか（既定案: `scripts/kn-release.sh` が
   pbxproj の `MARKETING_VERSION` を読み Info.plist に焼き、zip 名=タグと一致させる）

## 手順（P3-S1〜S6・この順。各段の緑を実測してから次へ）

### P3-S1 設定キー全数突き合わせ検査（開発シェルで可・リスクなし）**✅ 完了 2026-12-27**

- Swift `AppSettings`（`Core/` 含む）の全キー・型・既定値を表にし、
  K/N `SettingsModule`/`bind` facade の読み書きキーと照合する検査を core か shell の
  selftest に追加（golden キー表）。不一致はここで K/N 側を是正
- 完了条件: 検査緑 + 不一致 0 件（不一致が出たら是正コミットを挟む）

### P3-S2 本番 bundling / 正式署名スクリプト（`scripts/kn-release.sh` 新設）**✅ 完了 2026-12-27**

- `kn-bundle-shell.sh` を本番版に拡張したリリーススクリプト:
  bundle ID `app.konpeto.konpetools` / `MARKETING_VERSION` 由来の版数 /
  **正式署名（team `5VYPKFVQYU`・Automatic + Apple Development）** /
  `codesign -dv` + `--verify --strict` アサート（`scripts/build.sh` と同じ検証口）
- **実行は GUI セッション（Terminal.app）のみ**（login 鍵束制約・kb-signing-tcc）。
  開発シェルでは「本番 bundling を拒否して demo だけ通す」ガードを入れる
- 成果物は `dist/` 新設（`build/` の Swift 正式署名ビルドを上書きしない）
- 完了条件: demo ID で署名込みバンドルが通り、`codesign` 検証緑（開発シェルでは
  ad-hoc オーバーライドで機構検証、正式署名自体は次段の GUI セッション実測）

### P3-S3 TCC 継承の実機確認（**要ユーザー・1 回だけ許可が動く可能性あり**）**✅ 完了 2026-12-27**

- 本番 ID + 正式署名の K/N .app を**手動起動**（LaunchAgent はまだ切り替えない）。
  Swift 版 KonpeTools は終了させた状態で
- 確認: アクセシビリティ許可が生きているか（タイル書き込み・⌘V 送出が効くか）。
  剥がれていたら再許可 →「以後も維持されるか」を 2 回目の起動で確認
- 完了条件: 本番 ID K/N 版でタイル/自動 ⌘V/ホットキーが実機動作。結果（継承/再許可）を
  `doc/kb-signing-tcc.md` に追記

### P3-S4 LaunchAgent 本番 label への切替 **✅ 完了 2026-12-27（ユーザー実機 OK）**

- `LaunchAgent.kt` の「本番 label 常に拒否」を**撤去するのではなく段階化する**:
  `install/uninstall` は本番 label を `allowProduction=true` の明示引数のときだけ許可
  （既定は拒否のまま。呼び出し側=移行手順からのみ通す）。デモ運用の事故防止は不変
- plist の `ProgramArguments` が K/N .app を指すこと、`launchctl bootstrap` で
  常駐確認。Swift 版の既存 plist は**同一 label を上書き**する（退避コピーを残す）
- **実装記録（2026-12-27）**: facade `validate/install/uninstall` に `allowProduction`
  （既定 false=従来どおり拒否）追加。実書き込み直前に既存 plist を `<label>.plist.prev` へ
  1 世代退避（S6 ロールバックの足場）。shell `KonpeAutostart` が「稼働 bundle ID == 本番 ID」
  のときだけ true を渡す門番（demo ID・kexe 直実行は従来どおり通らない）。
  設定窓の**状態源を実態基準へ**（S1 送り分）: .app 稼働時は plist 実在 = 正
  `LaunchAgent.isInstalled` と同じ基準、意図フラグは .app 外実行のフォールバック。
  FacadeSelfTest に「本番既定拒否 + allowProduction dry-run 通過」検査追加（PASS）。
  gui-selftest `autostartState` は本番 label を正当値として許可（21 項目緑）
- **実機切替手順（ユーザー）**: dist/ の本番 K/N 版を起動 → 設定窓のログイン時起動を
  **OFF→ON**（OFF で Swift 版登録の bootout+削除、ON で K/N パスを書き直し bootstrap。
  OFF に見えるときは ON だけでも可=上書き経路）→ `launchctl print gui/$(id -u)/app.konpeto.konpetools`
  とログアウト/再ログインで確認
- 完了条件:再起動/ログアウト後も K/N 版が常駐し、ホットキーが効く
- **実機完了（2026-12-27・ユーザー確認 OK）**: 設定窓 OFF→ON の切替で本番 label が
  K/N パスに差し替わり（Swift 版 plist は `.prev` に退避）、ログアウト/再ログイン後も
  K/N 版が常駐してホットキーが効くことを確認。**これで常駐も K/N 生産に交接済み**

### P3-S5 Swift 版の役割整理と退役手順 🚧 手順整備完了・次リリースで本番適用

- 退役: Swift 版 KonpeTools は常駐を解く（S4 で plist は上書き済み）。
  `.app` 実体と Swift ソースは**正としてリポジトリ/リポジトリ外アーカイブに保持**
- **実施記録（2026-12-27）**: 常駐解隊は S4 で実現済み（label=dist/ K/N・Swift plist は
  `.prev` 退避）。~~Swift ソースは読み取り専用の正として不変~~ →**後続で退役実施**
  （`doc/plan-kmp-swift-retire.md`・2026-12-27: Sources//Core//build.sh 削除、履歴はタグ
  `v0.7.0` に保持）。`build/Release/KonpeTools.app` 実体はロールバック比較用として保持
  （**LaunchAgent を build/ へ戻さない**約束を AGENTS 明記）
- Updater 続投案（既定）: Swift Updater は Swift バイナリの中に生き続けるため、
  K/N 版が自己更新するには「次 zip を K/N 産に差し替える」運用になる。
  **裁定ポイント**: ①当面は Releases 画面から人が zip を差し替える手運用（Updater は
  最新版を拾ってスワップし、中身が K/N になる）②K/N 側に適用経路を作る（B の
  dry-run 設計決定 21ed1fd の改訂）。既定は ①（作らない）
- **裁定①確定（2026-12-27）**: K/N 側に適用経路は作らない。安全側は手順遵守 —
  Releases 添付 zip は必ず K/N 産（Swift 産が最新になると本番 K/N が拾って逆戻りする）。
  AGENTS「リリース」/ README「リリースの流儀」に注意書き明記
- リリース手順（README/AGENTS の更新）: `./scripts/kn-release.sh` → gh release upload
  （zip 名はタグと一致・pbxproj bump は現行 Release workflow のまま流用）
- **手順更新完了（2026-12-27）**: AGENTS.md「ビルド/テスト」本番ビルド=K/N 産
  `scripts/kn-release.sh`（Swift build.sh は比較・ロールバック用に残存、LaunchAgent を
  build/ に戻さない禁止線明記）・「リリース」step4=kn-release.sh+Updater 裁定①・
  「署名と権限」=LaunchAgent ProgramArguments は dist/ K/N 産（.prev 足場）。
  README も同旨更新（状態=P3 cutover 済み・TCC 継承・ビルド=K/N 産）
- 完了条件: 次リリース 1 本が「K/N 産 zip で」手順どおり出せる

### P3-S6 ロールバックと観測ウィンドウ 🚧 観測稼働中（〜2027-01-03 頃）

- ロールバック手順を md 化して実測: Swift 版 plist 復元 → `launchctl` 再読込 →
  Swift .app 起動（設定・履歴は同一 plist/同一 store なのでどちらの版でも読める）
- **手順 md 化完了・実測免除（ユーザー裁定 2026-12-27）**: `doc/runbook-kn-rollback.md`
  （.prev 復元 → bootout/bootstrap → 確認項目 → 実体消失時の再ビルド経路 → 前方復旧=
  設定窓 OFF→ON）。**実行はしない**。未実行経路である旨と TCC 逆方向未実測の注記を明記
- 1 週間ほど demo/Swift 併走なしで本番常駐を観測（クラッシュ・メモリ・ホットキー）。
  measure-load の gate（Footprint ≤35MB・CPU idle ≤0.2%）を本番ビルドでも再実測
- **本番ビルド gate 再実測（2026-12-27・司会）**: 同一セッション・同一条件（Release 署名・
  1 本ずつ起動・30s サンプリング）で **K/N 本番 dist/ = CPU idle avg 0.09%（max 0.89）・
  phys_footprint 15MB（peak 16）・RSS avg 63.8MB** / **Swift 正 build/Release = CPU idle
  avg 0.18%（max 1.76）・phys_footprint 13MB・RSS avg 68.5MB**。**両者 gate 緑**。
  K/N は CPU が正の半分・RSS も下回り、footprint のみ +2MB（ゲート余裕は十分）。
  単発 1 回・アイドルのみの比較。クリップボード流入負荷（`--copy`）は pbcopy が開発シェル
  から GUI ペースボードへ届かないため未測（GUI ターミナル実行が必要・kb-residency）
- **`--copy` 流入負荷ラウンド追測（2026-12-27・GUI ターミナル・スワップ込み 1 本脚本）**:
  0.6s 間隔 pbcopy 流入下で **K/N = cpu_avg 0.61%（max 0.97）・footprint 24MB・RSS avg
  75.0MB** / **Swift = cpu_avg 0.61%（max 2.89）・footprint 13MB・RSS avg 69.3MB**。
  CPU avg は並び、**max は K/N が 1/3（Swift はスパイク 2.89%）**。メモリは対照的:
  Swift は流入でも footprint 横ばい（13MB）、K/N は稼働で 15→24MB へ膨らむ
  （JSON 記録の作業セット + GC ヒープ保持か）。いずれも gate（≤35MB/≤0.2% アイドル）緑。
  **K/N の「流入時に +9MB 膨らむ」性質は S6 の 1 週間観測で追跡する項目に明記**
  （→ **2026-12-28 顕在化**: 実機 9 時間で 15→171MB。S6 の追跡項目は **M24 に移管**
  ・`doc/plan-kn-memory-growth.md`。coroutine 導入前のビルドで発生 = K23 の退行ではない）
  （長時間で頭打ちか増続かの確認）
- 完了条件: 観測期間にクラッシュ 0・gate 緑 → **P3 クローズ = M22 クローズ**

## 完了条件（全体）

1. 本番 ID + 正式署名の K/N 版が LaunchAgent で常駐し、既存機能
   （履歴/貼り出し/タイル/ホットキー/バッテリー/プレゼン/設定）が実機で総動作
2. TCC（アクセシビリティ）が本番 ID で確立・維持（結果を kb に記録）
3. 設定・履歴が Swift 版からの引き継ぎなしで同一 plist/store から読める
4. 次リリースが K/N 産 zip で手順化され、ロールバックが実測済み
5. funnel 不変: ラウンド毎の drift OK を維持（本物 tailscale 実行 0 回を継続）
6. ✅ はすべてユーザー実機確認 OK を受けてから（progress-flow 不変）

## リスクと手当て

| リスク | 手当て |
|---|---|
| TCC 剥がれ（バイナリ差し替えで権限消滅） | S3 を「まだ LaunchAgent を触らない」段階で実施。再許可 1 回で復旧見込み（demo で TCC 取得可は実証済）。kb-signing-tcc に記録 |
| 本番 ID 作業の間違いで demo TCC / 本番 Swift の権限を破壊 | 本番作業の成果物は `dist/` 独立。`build/` と demo バンドル（別 ID・別 plist）に触らない。デモ label 拒否ガードは撤去しない |
| 設定キー不一致で「設定が消えた」に見える | S1 を全段より先に。不一致は移行前に潰す。plist は常に退避コピー |
| 二重常駐（Swift と K/N が同一ホットキーを取り合う） | S3/S4 の手順に「先に Swift 版を終了」を明記。常駐確認は `pgrep` で機械判定 |
| Updater が旧 Swift zip を拾って元に戻る | S5 の裁定（既定=人が zip を差し替える）で Releases の asset を K/N 産に置換済み状態を作る。dry-run 既定は維持 |
| 版数漂移（Info.plist とタグ不一致） | kn-release.sh が pbxproj `MARKETING_VERSION` を単一ソースに読取。zip 名=タグ検証をスクリプトに内蔵 |
| 常駐移行直後の未知クラッシュ | S6 の観測ウィンドウ + ロールバック実測。診断ログ（suspend/resume 等）は常時ログのまま残す |

## 範囲外

- Swift 版ソースの削除・アーカイブ先の変更（リポジトリに正として残す運用は不変）
- iPad シェル（D-7 の境界が生きるための構造は P0〜P2 で作り済み・今回触らない）
- funnel/serve の本番設定変更（drift 検査で無傷を継続確認するのみ）
- GitHub Actions でのアプリビルド（正式署名が login 鍵束を要するため不変・kb-signing-tcc）

## 実施記録

### S1 完了（2026-12-27・自動検証）— 設定キー全数突合: 不一致 0 件

正 Swift 側（`Core/Sources/KonpeToolsCore/AppSettings.swift` の `Key` enum・
`"shortcut.\(id).\(field)"` フォーマット・`PresentationRuntime.swift:193`・
`LaunchAgent.isInstalled`）と K/N 側を全数突合した。結果:

| 領域 | 結果 |
|---|---|
| 素のキー 11 種（maxHistoryCount/pollInterval/shortcut×3/tilingDragRestore/debugLog/batteryMenuBar/presentation×3） | **一字一致**。core `SettingsKeyGoldenTests`（golden キー表検査・実書き込みでストアに届くキー名を固定）で常設化 |
| per-id タイルキー `shortcut.<id>.keyCode\|modifiers\|display` | **形式一致**（tile id 集合も 12 行 bindings 写しで一致済）。golden 検査に含む |
| funnel 証跡 `presentationFunnelAttempted` | 両側同キー（ソース grep 突合。`PresentationSupport.kt:130` ⇔ `PresentationRuntime.swift:193`） |
| 履歴ストア/autosave 格納先 | 一致（`~/Library/Application Support/KonpeTools/history.json` / `lt/autosave.json`） |
| `loginLaunchEnabled` | **K/N 専用キー**（正に無く衝突しない）。ただし正のチェック状態源は `LaunchAgent.isInstalled`（実体）で、K/N は意図フラグ読み — **S4 で状態を実態基準へ寄せる**（本番 plist 実体があるのに ON 表示が OFF になり得る差分） |

検査の口の改善: `settingsModuleSelfTest()` がどこからも呼ばれていない司会手動口だったため、
gui-selftest に `uimodsSelfTest` 項目として組み込み（**20 項目**・金庫ピン
`SettingsModule.KEY_LOGIN_LAUNCH == "loginLaunchEnabled"` が gate で発火するようになった）。
検証: core **246/0**（+3）・gui-selftest **20 項目**・clip 2・check-api **180/0**・drift OK。

### S2 進行中（2026-12-27）— `scripts/kn-release.sh` 新設・機構検証緑

- 版数=pbxproj `MARKETING_VERSION` 単一ソース（実測 0.7.0 を読取）・Release kexe を**必ず再リンク**
  （教訓: `kn-bundle-shell.sh` は Debug kexe を積むのでバンドル古着化に注意）
- バンドル組立→本番 ID/版数の Info.plist→（identity が見つかるときだけ）正式署名→
  `Identifier`/`TeamIdentifier=5VYPKFVQYU` アサート→`ditto` zip（build.sh と同じ作法）。
  成果物は `dist/` のみ・**スクリプト自体は起動しない**（実機確認は S3）
- GUI セッションガードは「`security find-identity -p codesigning` で本番 team の鍵が
  見えるときだけ署名を進める」自然判定（開発シェルは login 鍵束が見えないので 0 個で落ちる）。
  `--check` モードは開発シェルで組立+検証まで通る（実測緑）
- 機構検証: `--check` 緑 + **Release kexe を demo バンドルで gui-selftest 20 項目緑**
  （`CONFIG=Release bash scripts/kn-bundle-shell.sh`）。**残=GUI セッションでの正式署名実測**
- 安全 refinement（レビュー反映）: ①`--check` は**検査専用 ID**
  `app.konpeto.konpetools.check` / `KonpeToolsCheck.app` で組む（本番 ID の無署名バンドルを
  ディスクに残さず LaunchServices/TCC 解決を汚さない）②release モードは署名 identity を
  **組立前に**確認して開発シェルでは即停止（実測: 本番 ID 残骸 0）③同名 zip が有れば
  退避名 `-kn` 付きで出す（dist/ の Swift 産過去 zip を壊さない・正式差し替えは S5 の人運用）
- 注意（S5 で扱う）: `dist/KonpeTools-0.7.0-Release.zip`（Swift 産）が既に存在。
  K/N 産 zip は新バージョン（PR merge で bump）で上げる
- **GUI セッション実測完了（2026-12-27）**: 正式署名成功（`Identifier=app.konpeto.konpetools`
  `TeamIdentifier=5VYPKFVQYU` flags=runtime・zip は退避名 `-kn` で出力）。初走りで
  bash 3.2+ja locale と鍵ラベルの 2 陷阱を踏んで是正（`kb-signing-tcc` §5 §6）

### S3 完了（2026-12-27・ユーザー実機確認 OK）✅ — **TCC 継承: 再許可なしでそのまま有効**

- 本番 ID + 正式署名の K/N 版（dist/）を手動起動して実機 1 周: **⌥⌘V 履歴窓・選択→自動 ⌘V
  貼り出し・タイルショートカット・設定値の表示（Swift 版からの plist 引き継ぎ）すべて OK**
  = bundle ID + team 不変ならバイナリ差し替え（Swift→K/N）でもアクセシビリティ許可が
  **維持される**ことが実証された（P3 の最大の賭け所だった項目）
- 発覚した陷阱 1 件を是正済み: `NSUserDefaults(suiteName:)` が自己 bundle ID で nil に
  → `konpePreferences()` 共通口 + 回帰 `prefsRoundTrip`（`kb-kotlin-native-appkit` §7・`8603093`）
