package app.konpeto.konpetools.core.api

/// 明るさキー長押しによる手動外観切替（M30-M2・輝度＝スイッチ・D-34）の純状態機械。
///
/// 元リポ MacAutoDarkMode の Manual モード踏襲（ユーザー裁定 2027-01-03）。画面輝度そのものを
/// スイッチにする: **輝度を下げれば Dark、最大付近で一度離して再長押し ≥ [HOLD_SEC] 秒で Light**。
/// 読み取り専用（輝度は書かない）で、実読み（bind `DisplayBrightnessReader`）・キー tap
/// （bind `BindBrightnessKeys`）・外観実行（osascript）には触れない — 結線は shell の
/// `ManualBrightnessModule`（[AutoAppearance] と同じ分担・D-7/D-11 境界）。
///
/// 判定仕様（元リポ StateStore の読み合わせで確定・plan-manual-brightness-appearance）:
/// - 輝度 < [NEAR_MAX] → **Dark 候補指示**（現在外観と違えば）。下げる操作は tap 不要で
///   輝度ポーリングだけで足りる
/// - 輝度 ≥ [NEAR_MAX] のあいだは最大を跨いだだけで Light にならない。最大付近での
///   **KeyUp → 再KeyDown** で hold 開始（arm）、hold 中に [HOLD_SEC] 秒経ても依然最大付近なら
///   **Light 候補指示**。hold 中の KeyUp・輝度低下は取消し（再 arming は可）
/// - 指示は「現在外観（[State.appearance]）と違うときだけ」出す（連発防止・クールダウン不要:
///   指示直後に arm を解くため自ずと間隔が開く）
object ManualBrightness {

    /** 「最大付近」とみなす輝度下限（元リポ NEAR_MAX 踏襲。0..1 正規化値）。 */
    const val NEAR_MAX: Double = 0.99

    /** 再長押しで Light 発火に必要な保持秒（元リポ HOLD_SEC 踏襲）。 */
    const val HOLD_SEC: Double = 0.35

    /** 輝度ポーリング間隔（秒）。tap イベント時にも即時再読するので 1s で十分軽い。 */
    const val POLL_SEC: Double = 1.0

    /** hold 中の満了確認 tick 間隔（秒）。[HOLD_SEC] より細かい解像度で見る。 */
    const val HOLD_TICK_SEC: Double = 0.1

    /** 輝度キー識別子集合: NX_KEYTYPE 2/3（systemDefined・主経路）+ 標準 keyCode 144/145
     *  （クラムシェル等のフォールバック・bind が間引いてから負 subType で運ぶ）。 */
    val BRIGHTNESS_KEY_CODES: Set<Int> = setOf(2, 3, 144, 145)

    /** 判定状態。[appearance]=直近で適用した外観（未確定 null）、[lastBrightness]=直近実測値。 */
    data class State(
        val appearance: AutoAppearance.Appearance? = null,
        val lastBrightness: Double? = null,
        /** 最大付近で KeyUp 済み（再長押し待ちの arm 要求）。 */
        val releasedAtMax: Boolean = false,
        /** hold（再長押し）開始秒。null=非保持。 */
        val holdStartSec: Double? = null,
    ) {
        /** hold 中か（結線側が tick タイマを張るかの判断に使う）。 */
        val isHolding: Boolean
            get() = holdStartSec != null
    }

    /** tap が観測したキー位相（repeat は状態を変えない・仕様は down/up+tick で完結）。 */
    enum class KeyPhase { Down, Repeat, Up }

    /**
     * 輝度実測 1 件の反映。最大未満なら arm/hold を解いて Dark 候補指示（現在外観と違えば）、
     * 最大付近なら [State.lastBrightness] の更新だけ（跨いだだけでの Light 化防止）。
     *
     * @param state 前回までの状態。
     * @param brightness 実測輝度 0..1。
     * @return (新状態, 切替指示)。
     */
    fun onBrightness(state: State, brightness: Double): Pair<State, AutoAppearance.Appearance?> {
        if (brightness >= NEAR_MAX) {
            return state.copy(lastBrightness = brightness) to null
        }
        val next = state.copy(lastBrightness = brightness, releasedAtMax = false, holdStartSec = null)
        return if (state.appearance == AutoAppearance.Appearance.Dark) {
            next to null
        } else {
            next.copy(appearance = AutoAppearance.Appearance.Dark) to AutoAppearance.Appearance.Dark
        }
    }

    /**
     * 輝度キーイベント 1 件の反映。
     *
     * @param state 前回までの状態。
     * @param phase down/repeat/up（demo 実測確定済みの位相として受ける）。
     * @param nowSec 単調増加秒（結線側注入・テストは決定的値）。
     * @return (新状態, 切替指示)。この関数自体は指示を出さない（満了は [onTick] 側）。
     */
    fun onKey(state: State, phase: KeyPhase, nowSec: Double): Pair<State, AutoAppearance.Appearance?> {
        val nearMax = state.lastBrightness != null && state.lastBrightness >= NEAR_MAX
        return when (phase) {
            // 最大付近での KeyUp = 「一度離した」確定 → 再長押し要求をアーム
            KeyPhase.Up -> state.copy(releasedAtMax = nearMax, holdStartSec = null) to null
            // 要求あり + 依然最大付近 + 非保持なら hold 開始。最大を跨いだだけの押下は arm しない
            KeyPhase.Down ->
                if (state.releasedAtMax && nearMax && state.holdStartSec == null) {
                    state.copy(holdStartSec = nowSec) to null
                } else {
                    state to null
                }
            // repeat は hold 満了の別経路になりうるが、tick 形が主軸なので状態不変（YAGNI）
            KeyPhase.Repeat -> state to null
        }
    }

    /**
     * hold 保持中の満了確認（結線側は [State.isHolding] のあいだ [HOLD_TICK_SEC] で叩く）。
     * 満了で依然最大付近なら Light 候補指示 + arm 解き。それ以外は状態不変。
     *
     * @param state 前回までの状態。
     * @param nowSec 単調増加秒。
     * @return (新状態, 切替指示)。
     */
    fun onTick(state: State, nowSec: Double): Pair<State, AutoAppearance.Appearance?> {
        val start = state.holdStartSec ?: return state to null
        val nearMax = state.lastBrightness != null && state.lastBrightness >= NEAR_MAX
        if (!nearMax) {
            return state.copy(holdStartSec = null, releasedAtMax = false) to null
        }
        if (nowSec - start < HOLD_SEC) return state to null
        val next = state.copy(releasedAtMax = false, holdStartSec = null)
        return if (state.appearance == AutoAppearance.Appearance.Light) {
            next to null
        } else {
            next.copy(appearance = AutoAppearance.Appearance.Light) to AutoAppearance.Appearance.Light
        }
    }

    /**
     * tap の生イベント（bind `BrightnessKeyEvent` 相当）を状態機械へ流すかの純判定。
     * 輝度キー（[BRIGHTNESS_KEY_CODES]）の down/up のみ受容し位相へ変換する。
     * subType の press/release 実値は demo 実測で確定する（plan 手順 1・実測までは
     * [releaseSubTypes] 以外を down 扱い）。
     *
     * @param keyCode 抽出 keyCode。
     * @param subType 抽出 subType。**実測値（ev_keymap.h）: 0x0A=down / 0x0B=up**。
     *   **負値は標準 keyCode 経路**で -CGEventType（-13=KeyUp、その他負値=KeyDown）。
     * @param releaseSubTypes release の subType 集合（既定 0x0B・実測確定）。
     * @return 状態機械へ渡す位相。輝度キーでなければ null（無視）。
     */
    fun phaseFor(
        keyCode: Int,
        subType: Int,
        releaseSubTypes: Set<Int> = setOf(0x0B),
    ): KeyPhase? {
        if (keyCode !in BRIGHTNESS_KEY_CODES) return null
        if (subType < 0) return if (subType == -13) KeyPhase.Up else KeyPhase.Down
        if (subType == 0x0A) return KeyPhase.Down
        return if (subType in releaseSubTypes) KeyPhase.Up else null
    }
}
