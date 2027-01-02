# kb: konpetolin 名前・アイコン焼き込みの落とし穴（M31・2027-01-02）

出典タスク: M31（`doc/plan-app-name-icon-bake.md`）。`app.konpetolin.icon` / `app.konpetolin.pwa`
を `:web` に結び、bash バンドル側でも同じプロパティを読んだ実測。

## 1. プロパティ宣言は root の gradle.properties 必須

`Kmp/web/gradle.properties` に置いた `konpetolin.icon` / `konpetolin.pwa.name` は
**読まれない**。プラグインは `apply` 時に `providers.gradleProperty(...)` で見て、
無ければ**無音で no-op**（bake タスク自体が登録されない。`generateServiceWorker` だけ
無条件登録なので「プラグインは効いているのに何も起きない」に見える）。
Gradle が project プロパティとして読むのは **root project の gradle.properties**（と
user home）だけ。パス値（`../../Resources/icon.JPG` 等）は宣言場所に関係なく
**適用プロジェクト dir（:web=Kmp/web）基準**で解決される（プラグイン規約）。

## 2. gradle.properties は ISO-8859-1 読み・日本語は `\uXXXX`

`konpetolin.pwa.name=こんぺツール` をそのままの生文字で書くと焼き込み結果が `ããºãä¼ã` に
（UTF-8 バイトを ISO-8859-1 でデコードした姿・java.util.Properties 仕様）。
正は `konpetolin.pwa.name=\u3053\u3093\u307A\u30C4\u30FC\u30EB` + 可読性コメント。
bash 側で同じ値を復号するときは `perl -CSD -pe 's/\\u([0-9a-fA-F]{4})/chr hex $1/ge'`
（`-CSD` が無いと "Wide character in print" 警告）。

## 3. sips は元画像の形式を保持する（iconutil 前の罠）

`icon.JPG` から `sips -z … --out icon_16x16.png` とやっても**中身は JPEG のまま**
（「Output file suffix should be jpg」警告 → `iconutil -c icns` が Failed to generate ICNS）。
`sips -s format png` で明示変換するのが正。10 種（16/32/128/256/512 と @2x）で
iconset を組めば icns 化できる（実測 909KB・M31）。

## 4. embed Sync は焼き込み finalizer を explicit に待つ必要がある

icon/name 焼きは `wasmJsBrowserDistribution` の **finalizer** だが、
`syncEmbeddedDist`（dependents 側）が**finalizer より先に走った実測**
（bake は前・icons は後という不安定順。成果物にアイコン PNG が欠落した）。
`sync/checkEmbeddedDist` の `dependsOn` に `installKonpetolinIcons` /
`bakeKonpetolinNames` を明示的に足して解決（css と同じ寄せ方）。

## 5. dist ⇔ 内蔵レイアウトのパス差

焼き込みは dist **直下**（正書位置）に置き、embed の Sync が index.html 以外を
`assets/` へ正規化する。よって **index.html の link は `/assets/icon-192.png` 側**で書く
（`/icon-192.png` だと本番配りで 404）。manifest.webmanifest も同様に
`assets/manifest.webmanifest` で配られる（P20 の焼き込みは dist 直下が正書なので両立する）。

## 6. バンドル側（bash）の寄せる先

- 読み出し・icns 生成・Info.plist キー生成は `scripts/kn-app-identity.sh` に集約
  （`kn-bundle-shell.sh` / `kn-release.sh` が source）。名前の複製は禁止
- demo スクリプトの identity 検出パイプは `grep` 非検出 + `pipefail` で**無音 exit** した
  （鍵の見えないシェル）。`|| true` で ad-hoc fallback 設計どおりに通す
- `.app` ファイル名・`CFBundleName`・bundle ID・署名 ID は不変のまま
  `CFBundleDisplayName` + `CFBundleIconFile` だけで表示が替わる（TCC は ID+署名紐付なので
  権限維持。LaunchAgent パス・Updater の `DEFAULT_APP_NAME` と衝突しない）
