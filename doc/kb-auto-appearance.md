# kb-auto-appearance — 自動外観（周囲光→Light/Dark）の落とし穴

出典タスク: M30（2027-01-02・`doc/plan-auto-appearance.md` / DESIGN D-33）

## 1. MacAutoDarkMode 流用範囲の読み合わせ実測（2027-01-02）

- 周囲光 reader（`NativeAmbientLightReader`）は**本物**: BezelServices（非公開 framework）を
  dlopen し `ALCALSCopyALSServiceClient` / `IOHIDServiceClientCopyEvent` /
  `IOHIDEventGetFloatValue` の 3 シンボルで lux を読む。新規 cinterop 不要
  （`platform.IOKit.IOHIDServiceClientRef` と posix のみ。元リポの `ambientlight.def` は
  **未使用の遺物**だった）
- 「明るさキー長押し判定」は**模擬実装**（`StateStore.nextBrightnessEvent()` が
  `simulatedManualBrightness` を tick ででたらめ加算する疑似シーケンス。CGEventTap も
  IOHID キー監視も実画面輝度読みも存在せず、Accessibility 権限判定まで env 変数の模擬）。
  流用対象は無く、状態機械の仕様（最大付近→離す→再長押し N 秒）だけ参考にした。
  判定材料はキーイベント主軸（CGEventTap listen-only・NX systemdefined の下り/上り）に裁定
- 元リポ既定値: Dark ≤ 180 lux / Light ≥ 420 lux・連続 3 サンプル・クールダウン 30s。
  プリセット DimRoom 40/80・BrightRoom 140/260（いずれも元リポ実測値として採用）

## 2. 本番機（Mac Studio）に ALS は無い

- `hw.model=Mac17,14`（Mac Studio）は**周囲光センサー非搭載**。bind demo 実測:
  `symbols ok=true`（dlopen・シンボル解決は成功）なのに `available=false`
  （`ALCALSCopyALSServiceClient` が null）。「シンボルは生きているがクライアント取れず」が
  センサー無しの signature。**无しも結果**（バッテリー無し機の電源 facade と同じ思想）で、
  ON でも polling を張らない安全側結線にした
- 実 lux 較正・実切替検証は MacBook で行う（バッテリー検証と同じ「MacBook 実機基準」）

## 3. 参照管理と実行口

- event は読みごと Copy +1 → `CFRelease`（M24-c 契約）。demo の 1000 回リークループが門
  （実測 diff=-48KB PASS）。ALS クライアント +1 は生命間 1 個保持（close 口を作らない裁定）
- 外観 read/set は `osascript -e 'tell application "System Events" to tell appearance
  preferences to (get|set) dark mode'` を core `presentationRun` 経由。**Automation TCC**
  （System Events 制御）は既存アクセシビリティとは別許可で初回にダイアログが出る
- NSObject 派生クラスの companion object はフィールドを持てない（K/N 実測・
  「Fields are not supported for Companion of subclass of ObjC type」）。定数はファイルスコープへ
- gui-selftest の偽注入（センサー有偽+偽 osascript）で「センサー有り世界」の結線を
  本機（センサー無し）でも決定的に通せる。`polling == (enabled && sensor)` を
  両機で成り立つ不変条件として検査している（autoAppearanceWiring/autoAppearanceFake）

## 4. M1 実機確認結果と「ENOENT 幽霊パス」の落とし穴（2027-01-03・MacBook Pro 13" 2021=Mac14,2）

- **ALS 実在・実切替 OK**: Automation TCC ダイアログ（System Events 制御）は ON 時
  （seed の `get dark mode`）に初回出現→許可後、暗くして Dark / 明るくして Light を実測。
  机上前（室内灯・画面発光込み）の実 lux ≈ **44**（既定 180/420 に対し暗い部屋寄り。
  Light 側 420 は室内灯では届きにくい=スライダー較正の動機）
- **`presentationRun` は絶対パスを通していなかった**（実バグ）: `presentationWhich` が
  PATH dir と `"$dir/$name"` 結合するだけで、`/usr/bin/osascript` が
  `/usr/bin//usr/bin/osascript` という**幽霊候補**にしかならず全呼び ENOENT。
  実在コマンドなのに「無い」扱いになるため TCC 以前で全滅した。修正= `/` 始まりは
  PATH 走査せず直接検証（PresentationR3Tests に pure+実 fork の回帰 2 本）
- **停止後の凍結ライブ行は誤読の元**: 切替失敗 3 連続で `stoppedByFailure` にすると
  tick が止まり `lastLux` が最終値（44）で凍結。「sensor 44 lux から変わらない」=
  センサー故障と誤認した（実際は polling 停止+ENOENT）。**停止中ポラーの最終値行を
  出し続けない** — 停止状態を文言で出す（M30b では窓のライブ行を「直読み」にして構造的に回避）

## 5. M2 輝度＝スイッチの実測（2027-01-03・MacBook Pro 13" 2021）

- **DisplayServicesGetBrightness は dlopen で読める**: 非公開 framework を絶対パス dlopen +
  1 シンボル解決で内蔵ディスプレイ（`CGGetActiveDisplayList`→`CGDisplayIsBuiltin`）の
  実輝度 0..1 が読めた（実測 0.539）。`DisplayServicesSetBrightness` も在るが**読み取り専用**運用（D-34）
- **listen-only CGEventTap と入力監視 TCC（最終実測 2027-01-03・2 時間かけ確定）**:
  **未許可でも tap の作成は成功するが、イベントは 1 本も流れない**（silent drop）。実押し（実キー）と
  合成 `CGEventPost`（keyUp/systemDefined）を **常駐 .app と dev shell demo の両 tap** に交差検証して
  全 0 本＝経路・keyCode の問題ではなく配信側の許可ゲート。イベント tap は **入力監視**
  （Input Monitoring・`kIOHIDServiceListenEvent`）が正で、アクセシビリティとは別枠
  - `IOHIDCheckAccess/IOHIDRequestAccess` は klib の型エクスポートが不安定（IOHIDRequestType が列挙のまま
    渡せない）なので **dlopen/dlsym で呼ぶ**（IOKit.framework・C enum=int ABI）
  - `start` のゲート方針（最終形）: **許可済み=張る／拒否=張らず機能 OFF／未決定=guidance 印字付きで張る**、
    status 実値（0=許可 1=拒否 2=未決定）を常時ログ。**本機では `IOHIDRequestAccess` はダイアログを
    出さず、tccd に「拒否(1)」を自動記録するだけ**（常駐・単独 kexe とも実測。LSUIElement 由来の
    帰属不能が原因と推定）。→ **許可の入れ口は「システム設定 > 入力監視」への手動 `+` のみ**
    （手動追加は拒否記録を上書きできる）。**`tccutil reset ListenEvent` は許可済エントリごと消す
    ので安易に打つな**（実測ミス・2027-01-03。reset 後の request=即拒否記録に落ちる）
  - 合成 `CGEventPost` 自体も無許可プロセスからは tap に届かない（送信側も許可制）——
    配信断の切り分けは「実キー実押し + 全受信件ログ印字」でやること
  - **ad-hoc バンドルの再ビルドで許可が消える**（TCC は ad-hoc では cdhash 照合）。→ 対策投入済:
    `kn-bundle-shell.sh` は **Apple Development identity 優先署名**（開発シェルから codesign 使用可を
    実測・TeamIdentifier 付与）。identity 照合なら再ビルドでも許可不変（ad-hoc はフォールバック）
  - 輝度キー実値（**2027-01-03 実機ジェスチャ完走で最終確定**）: NX_KEYTYPE **2=up / 3=down**、
    state **0x0A=押 / 0x0B=離**、bit0=autorepeat。実ログ `keyCode=0x2 subType=10/11` →
    arm → 再長押し 0.35s → `Light へ切替` まで一気通貫実証（外観 Light 確認済）。
    `0xA0/0xA1` という値は**別表（CGEvent 標準 keyCode 側）で NX ではない**——当初の想定は誤りだった
- **NSEvent 変換が必須**: CGEvent の `kCGEventSourceUserData`（field 66）は systemDefined でも
  **実測 0**（Chromium/VLC 同款の手順どおり `NSEvent.eventWithCGEvent` 変換 → `subtype==8`
  （AUX_CONTROL_BUTTONS）確認 → `data1` から keyCode/state を読む。type 14 限定なので変換は安全）
- **システムの「明るさを自動調整」が干渉する**: 本機は実測 ON（Yes）。自動補正が輝度を動かすと
  「輝度=外観」の対応が崩れるため、外観タブの注記で OFF を案内（アプリ側では制御しない）
- **key event 経路の輝度再読で切替指示を捨てるバグ（2027-01-05 実機報告・修正済）**:
  `ManualBrightnessModule.onKeyEvent` が `onBrightness(...).first`（状態のみ採録）としていたため、
  輝度下げキーが**状態だけ Dark** にして osascript を実行せず、以後 pollTick も「済」と沈黙した
  （実ログ: `Light へ切替` のみで `Dark へ切替` も失敗印字もゼロ）。selftest の偽駆動は
  輝度低下を `pollTick()` で入れており key event 経路が検査盲区だった → 再読を `applyStep` 通しに
  修正し、gui-selftest に「再 Light → 下げキー Down で set true 2 回目」回帰ステップを追加。
  **教訓: 注入形の偽駆動テストは「実機で通る経路」と「通らない経路」を揃えないと盲区が残る**
