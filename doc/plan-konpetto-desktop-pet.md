# M29 こんぺっと（マウス付近にマスコットをオーバーレイするデスクトップペット）

## 目的

デスクトップに「こんぺっと」を出す。透明・クリック素通しのオーバーレイ窓にマスコット画像を
表示し、マウスカーソルの付近を**遅れて追尾**する（ユーザー裁定 2026-12-31: 追尾型・
PNG 素材同梱・完全クリック素通し・**設定画面トグル・既定 OFF**）。
KonpeTools「スイーツアプリ」のマスコットとして、操作に干渉しない見て楽しむペットを加える。

## 方針（裁定記録は DESIGN.md D-32）

- **追尾は AppKit ポーリング**（`NSEvent.mouseLocation` を 1/30 秒 Timer で読む）。
  グローバルイベント監視（`addGlobalMonitorForEvents`）は入力監視の権限議論を呼ぶため不採用。
  `mouseLocation` は権限不要と確認済み（OS ネイティブ）。静止時は窓を動かさない（setFrame しない）
- **追従式は core の純ロジック**（`Konpetto.followStep`・lerp 追従 + スナップ停止 + 画面クランプ）。
  ui は窓、shell は結線（Timer・マウス読み・画像ロード）に寄せ、収束判定は core テストで決定的に検証
- **素通し**: `ignoresMouseEvents=true` の borderless 窓（履歴窓と違い key を取らないので
  `OverlayPanel` の canBecomeKey 機構は不要。新規の runtime 口なし）
- **素材**: 元絵はユーザー提供の Flying こんぺっと（`Resources/KonpettoSrc/konpet-source.png`・
  透過 PNG・バンドルしない）。`scripts/make-konpetto-png.swift`（Swift/AppKit・追加依存なし）で
  512 角にクロップ整形し `Resources/Konpetto/konpetto.png` として生成・コミット。
  バンドルスクリプト（`kn-bundle-shell.sh` / `kn-release.sh`）は **`Konpetto/`（加工後のみ）** を
  `Contents/Resources/` へ ditto（zip を太らせない）。画像が無い環境（バンドル外 kexe 実行）では
  機能は黙って OFF（ログに出す）

## 手順

1. **core**
   - `api/Konpetto.kt` 新設: 定数（tick 1/30s・追従ゲイン・スナップ距離・カーソルオフセット・
     窓サイズ・リソースパス）+ `PetPoint` + 純関数 `spawnPoint` / `followStep` / `clampOrigin`
   - `AppSettings.konpettoEnabled`（キー `konpettoEnabled`・既定 false）追加。
     K/N 専用キーとして `SettingsKeyGoldenTests` のヘッダ注記に追記（正に無いので金庫表本体は不変）
   - `KonpettoTests`（commonTest）: 収束・スナップ停止・オフセット方向・画面端クランプ、
     `konpettoEnabled` の既定値と往復
2. **ui**
   - `components/KonpettoPanel.kt` 新設: borderless + `ignoresMouseEvents` + 透明 +
     `NSFloatingWindowLevel` + `CanJoinAllSpaces|FullScreenAuxiliary` の窓に `NSImageView`。
     `show/hide/moveTo/isVisible/selfTestReport`（窓仕様の実値出し）
   - `SettingsFormWindow` にタブ 6「こんぺっと」: チェック「こんぺっとを表示（マウスについてくる）」
     + 注記（素通しである旨）。`SettingsFormTarget.konpettoEnabled`（既定実装付き）追加、
     `refreshFromTarget` / トグル handler（ステータス行文案）/ `selfTestFitReport` の
     tab 索引を 6 枚に追随
3. **shell**
   - `KonpettoModule.kt` 新設: `enabled` provider 注入。`refresh()` で ON&&画像あり→窓表示+
     .common 1/30s Timer 開始、OFF→窓隠し+Timer 停止。tick は `NSEvent.mouseLocation` →
     `Konpetto.followStep` → 動いたときだけ `moveTo`（画面併合範囲でクランプ）
   - `ShellApplication`: 結線（既定 OFF なら起動時何もしない）。設定窓 target ラッパで
     チェック切替を `refresh()` に即反映（即 ON/OFF、再起動不要）
   - `GuiSelfTest`: 検査 2 項目追加 — `konpettoFollow`（偽マウス注入の純ロジック収束/静止/クランプ）、
     `konpettoState`（表示状態 == 設定 && 素材有無の整合、窓仕様レポート）。
     `settingsModuleSelfTest` に `konpettoEnabled` 往復 + 金庫ピン（生キー一字一致）追加
4. **素材とバンドル**
   - `scripts/make-konpetto-png.swift`（Swift/AppKit・追加依存なし）で元絵
     `Resources/KonpettoSrc/konpet-source.png` を 512px 角（クロップ+余白+高補間）へ整形し
     `Resources/Konpetto/konpetto.png` を生成してコミット（元絵はバンドルしない）
   - `kn-bundle-shell.sh` / `kn-release.sh` に `Konpetto/` の ditto を 1 行ずつ追加
5. **検証**: `:core:macosArm64Test` / `:ui:macosArm64Test` / `:shell:link` /
   demo バンドルで `--gui-selftest` / `scripts/audit-shell-syscalls.sh`（非 UI 系呼び追加なしの確認）
6. **doc**: DESIGN.md へ D-32 採番、PROGRESS に M29 行、知見があれば `doc/kb-konpetto.md`

## 完了条件

- 自動検証緑（core/ui テスト・shell link・gui-selftest・syscalls 監査）
- 実機（ユーザー確認 → ✅）: 設定窓「こんぺっと」ON で星のこんぺっとがマウスの右下に現れ、
  遅れてついてきて、止まると隣で静止。OFF で消える。ON のままクリックしても操作に支障なし

## リスク

- **常駐 CPU**: 1/30s Timer は常時発火（読み取りだけ）。idle gate ≤0.2%（kb-residency）を
  実機運用で超えるなら「静止 N 秒で Timer 停止・マウス移動で再開」へ改良余地（v1 では入れない）
- マウスが画面端にあるとき窓が画面外へ半分出る → 画面併合矩形でクランプするが、
  複数画面の隙間（併合矩形の空白域）では位置が飛ぶように見える可能性（低頻度・実機で見て判断）
- フルスクリーン Space には `CanJoinAllSpaces|FullScreenAuxiliary` で出る想定（履歴窓で実証済みの
  構成だが、レベル floating が全屏窓の下敷きになる可能性は実機目視でのみ確定）
- 既定 OFF なので既存ユーザーへのサプライズなし。素材欠落環境（開発中 kexe 直実行）は
  黙って出ないだけ（FAIL ログで可視）
