# plan: アプリ名・アイコンの gradle プロパティ化（konpetolin 0.8.0 と同じオプション名で差し替え）

2027-01-02 起票・承認待ち。対象: プレゼン web フロント（`:web` → `Resources/PresentationWeb`）と
`KonpeTools.app` バンドル本体。アプリ名「こんぺツール」・元画像 `icon.JPG`（2458×2449・JPG）。

## 0. 前提（調査実測）

- konpetolin 0.8.0 の「アプリ名・アイコンの gradle プロパティ化」は **web dist への焼き込み**機能:
  - `app.konpetolin.icon`（P13）: `konpetolin.icon`=元画像（相対は**適用プロジェクト dir 基準**・
    ImageIO で JPG 読める・EXIF 補正済）。`konpetolin.icon.dist` 必須。既定 3 枚
    （`apple-touch-icon.png:180 / icon-192.png:192 / icon-512.png:512`）を dist へ。
    finalizer 結線は既定で `wasmJsBrowserDistribution` を探す → `:web` の組立順序にそのまま噛む
  - `app.konpetolin.pwa`（P20）: `konpetolin.pwa.name` → dist の `<title>` と
    `manifest.webmanifest` の name/short_name を書き換え。**dist に manifest.webmanifest が
    無いとビルド失敗**（`bakeNamesInto` の check・正書仕様）。dist 指定は
    `konpetolin.pwa.name.dist` で足りる（extension 不要）
- 当 repo `:web` は `app.konpetolin.embed` のみ適用。pluginManagement の includeBuild は
  `embed-gradle` だけ → `icon-gradle` / `pwa-gradle` を足す（隣接ビルドなのでローカル konpetolin
  の 0.8.0 コードが即使える）。CI は release workflow のみで `:web` を組まない → 影響なし
- `KonpeTools.app` 本体は 0.8.0 機能の適用外: Info.plist にアイコンキー無し・`CFBundleName=KonpeTools`・
  LSUIElement。バンドル組立は bash（`scripts/kn-bundle-shell.sh` / `scripts/kn-release.sh`）
- TCC は bundle ID + 署名 ID の紐付（D-2）。**表示名・アイコン変更は権限に波及しない**。
  `.app` ファイル名・実行体名・bundle ID・署名は今回も不変（LaunchAgent / Updater / TCC 安全側）

## 1. 第1段: web プレゼン窓（0.8.0 機能をそのまま使用）

1. `icon.JPG` を `Resources/icon.JPG` へ移動し追跡コミット（web と .icns の単一ソース）
2. `Kmp/settings.gradle.kts` pluginManagement に includeBuild 2 本:
   `../../konpetolin/icon-gradle`、`../../konpetolin/pwa-gradle`
3. `Kmp/gradle.properties`（root）に追記 — 名前の単一ソースはここ。**宣言は root でなければならない**
   （Gradle は subproject の gradle.properties を読まない実測・bake タスクが無音登録される）。
   パスの解決先はプラグイン規約どおり適用プロジェクト（`:web`=Kmp/web）基準の相対:
   ```properties
   konpetolin.icon=../../Resources/icon.JPG
   konpetolin.icon.dist=build/dist/wasmJs/productionExecutable
   konpetolin.pwa.name=こんぺツール
   konpetolin.pwa.name.dist=build/dist/wasmJs/productionExecutable
   ```
4. `Kmp/web/build.gradle.kts` plugins に `app.konpetolin.icon` / `app.konpetolin.pwa` を追加
5. `Kmp/web/src/wasmJsMain/resources/`:
   - `manifest.webmanifest` 新規（最小: `name` / `short_name` の 2 キー。値は焼き込みが上書き）
   - `index.html` に `<link rel="icon" href="icon-192.png" sizes="192x192">` と
     `<link rel="apple-touch-icon" href="apple-touch-icon.png">` を追加（プラグインは PNG を
     dist へ置くだけで link は Inject しないため、使う側の仕事）
6. `./gradlew :web:syncEmbeddedDist` → `Resources/PresentationWeb` に title「こんぺツール」・
   アイコン 3 枚・manifest が反映 → `bash scripts/check-web-artifact.sh` 緑 → 成果物コミット

## 2. 第2段: `KonpeTools.app` 本体（bash 側・同じ 2 プロパティを出所に読む）

1. 両バンドルスクリプト共通処理: `Kmp/gradle.properties` から `konpetolin.icon`（`Kmp/web`
   基準で解決）と `konpetolin.pwa.name` を読み、`sips` + `iconutil` で `AppIcon.icns` を
   組立時に生成（16/32/128/256/512 の 1x/2x・iconset 経由）→ `Contents/Resources/` へ
2. Info.plist（`Resources/Info.plist`・demo・release の 3 箇所）に
   `CFBundleIconFile=AppIcon` と `CFBundleDisplayName=<プロパティ値>` を追加。
   `CFBundleName` は `KonpeTools` のまま（Updater の `DEFAULT_APP_NAME` リテラル・zip 名・
   LaunchAgent パスと無関係にしないため。表示は DisplayName が優先される）
3. 不変: `.app` ファイル名（KonpeTools.app / demo は KonpeShell）・`CFBundleExecutable`・
   bundle ID・署名 ID・TeamID

## 3. 完了条件

1. `Resources/PresentationWeb`: `<title>こんぺツール</title>` + アイコン 3 枚 + manifest 焼き済み、
   `check-web-artifact.sh` 緑（再ビルド差分ゼロ）
2. ブラウザ（司会 URL）でタブタイトル・favicon が反映（`scripts/lt-check/check-browser.ts` の
   既存検査を壊さないこと）
3. demo バンドル（`kn-bundle-shell.sh`）を Finder で確認: アイコン表示・表示名「こんぺツール」・
   `plutil -lint` 緑。権限設定画面で既存のアクセシビリティ許可が**残ったまま**表示名だけ変わった実測
4. 本番 `kn-release.sh`（GUI セッション・ユーザー実行）で同じ差替が効くこと
5. 名前・画像の出し所が `Kmp/gradle.properties` 1 箇所であること（散在リテラルを作らない）

## 4. リスク・注記

- **JPG にアルファ無し** → Finder のアイコンは水色背景込みの四角で出る。角丸/影の加工は
  元画像側の仕事（今回は素材そのまま。見た目が気になったら加工済み PNG を差し替えるだけ）
- 焼き込み後 `<title>` は「こんぺツール」で**丸ごと置換**（「プレゼン」接尾は残らない）。
  0.8.0 機能の仕様どおり。残したいなら konpetolin 側議論（今回はやらない）
- `manifest.webmanifest` 追加を忘れると pwa プラグインの check で落ちる（黙らない・仕様）
- `check-web-artifact.sh` / `:web` ビルドは隣接 `../konpetolin`（0.8.0 以上）の checkout に依存
  （既存の隣接ビルド運用そのまま。konpetolin klib の版数 `libs.versions.toml=0.2.5` は別物で不変）
- 採番: 変更は chore/patch 級。ブランチはセッション運用に従いユーザー指示で（main 直 push は
  採番に数えられるため PR に乗せるのが正・kb-release-drafter）
