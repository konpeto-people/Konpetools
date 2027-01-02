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

- **DisplayServicesGetBrightness は dlopen で読める**: 非公開 framework を绝对路径 dlopen +
  1 シンボル解決で内蔵ディスプレイ（`CGGetActiveDisplayList`→`CGDisplayIsBuiltin`）の
  実輝度 0..1 が読めた（実測 0.539）。`DisplayServicesSetBrightness` も在るが**読み取り専用**運用（D-34）
- **listen-only CGEventTap と入力監視 TCC（最終実測 2027-01-03・2 時間かけ確定）**:
  **未許可でも tap の作成は成功するが、イベントは 1 本も流れない**（silent drop）。実押し（実キー）と
  合成 `CGEventPost`（keyUp/systemDefined）を **常駐 .app と dev shell demo の両 tap** に交差検証して
  全 0 本＝経路・keyCode の問題ではなく配信側の許可ゲート。イベント tap は **入力監視**
  （Input Monitoring・`kIOHIDServiceListenEvent`）が正で、アクセシビリティとは別枠
  - `IOHIDCheckAccess/IOHIDRequestAccess` は klib の型导出が不安定（IOHIDRequestType が列挙のまま
    渡せない）なので **dlopen/dlsym で呼ぶ**（IOKit.framework・C enum=int ABI）
  - `start` は「許可済みでなければ request → 応答なし/拒否なら false」ゲートを実装。ただし
    **LSUIElement + ad-hoc 署名のバンドルではダイアログが出せず request は即 false**
    （`tccutil reset ListenEvent` 後も同じ）。→ **運用は手動許可が必須**:
    「システム設定 > プライバシーとセキュリティ > 入力監視」で `KonpeShell.app` を + して ON → 再起動
  - 合成 `CGEventPost` 自体も無許可プロセスからは tap に届かない（送信側も許可制）——
    配信断の切り分けは「実キー実押し + 全受信件ログ印字」でやること
  - **ad-hoc バンドルの再ビルドで許可が消える**（TCC は ad-hoc では cdhash 照合 → `kn-bundle-shell.sh`
    で積むたびに「入力監視」の再トグル/再追加が必要。本番の正式版署名は identity 照合で安定するはず）。
    開発イテレーション中は「再ビルド → 入力監視 OFF/ON し直し → 常駐再起動」が既定の手順
  - 輝度キーの press/repeat/release 実値（2027-01-03 確定・上記 NSEvent 方式で読めた）:
    NX_KEYTYPE **2=up / 3=down**、state **0x0A=down / 0x0B=up**、bit0=autorepeat。
    `0xA0/0xA1` という値は**別表（CGEvent 標準 keyCode 側）で NX ではない**——当初の想定は誤りだった
- **輝度キーの press/repeat/release 実値は未確定**: 状態機械は UP キー（keyCode 0xA0/0xA1 両受容）の
  KeyDown/KeyUp のみ使う設計で、subType の位相エンコード（既定 release=2）は
  `Kmp/bind/scripts/demo-brightness.sh` の実押し実測で確定する想定。違う値でも
  `ManualBrightness.phaseFor(releaseSubTypes=…)` 注入で寄せられる（結線 1 箇所の修正で済む形）
- **システムの「明るさを自動調整」が干渉する**: 本機は実測 ON（Yes）。自動補正が輝度を動かすと
  「輝度=外観」の対応が崩れるため、外観タブの注記で OFF を案内（アプリ側では制御しない）
