package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * P3-S1 移行 golden キー表（2026-12-27・plan-kmp-p3-cutover）。
 *
 * 正 Swift 版が `UserDefaults`（= bundle ID スコープの同一 plist）に実際に使うキーを、
 * 実装現物（`Core/Sources/KonpeToolsCore/AppSettings.swift` の `Key` enum・
 * per-id フォーマット `"shortcut.<id>.<field>"`・テスト実測
 * `shortcut.tile-left.keyCode|modifiers|display`）から転写した**金庫表**にする。
 * K/N 側がリネーム・タイポで別キーへ逸脱すると「移行時に設定が読めない/別キーを
 * 書く」事故になるため、プロパティ実書き込みでストアに届くキー名を固定する。
 *
 * 正は read-only 凍結（本リポジトリの正は更新されない）。仮に正側キーが将来変わったら
 * この表も手で更新すること（自動検出はしない・表が仕様の正本）。
 *
 * K/N 専用キー（正に無く衝突しないもの）:
 * - `loginLaunchEnabled`（ログイン時起動の「意図」フラグ・shell SettingsModule。
 *   正はチェック状態を `LaunchAgent.isInstalled` 実体から読む — 状態源の差分は
 *   P3-S4 で実態基準へ寄せる検討対象）
 * - `presentationFunnelAttempted`（funnel 証跡・shell PresentationSupport。
 *   正 `PresentationRuntime.swift:193` と同キーをソース grep で突合済）
 * - `konpettoEnabled`（こんぺっと表示トグル・M29。正に無い新機能なので衝突しない。
 *   金庫ピンは `settingsModuleSelfTest` §7 が生キー一字一致を検証）
 * - `autoAppearanceEnabled` / `autoAppearanceDarkLux` / `autoAppearanceLightLux`
 *   （自動外観・M30。正に無い新機能。金庫ピンは `AutoAppearanceTests` の生キー一字一致）
 * - `manualBrightnessEnabled`（明るさキー長押し手動外観・M30-M2。正に無い新機能。
 *   金庫ピンと排他両 setter は `ManualBrightnessTests`）
 */
class SettingsKeyGoldenTests {

    private fun newStore() = InMemoryKeyValueStore()

    @Test
    fun testPlainKeysMatchSwiftGolden() {
        val store = newStore()
        val settings = AppSettings(store)
        settings.maxHistoryCount = 42
        settings.pollInterval = 0.7
        settings.shortcutKeyCode = 9u
        settings.shortcutModifiers = 0x900u
        settings.shortcutDisplay = "⌥⌘V"
        settings.tilingDragRestoreEnabled = false
        settings.debugLogEnabled = true
        settings.batteryMenuBarEnabled = false
        settings.presentationPort = 8799
        settings.presentationBaseURLOverride = "http://10.0.0.2:8787"
        settings.presentationAutoOpenHost = false
        assertEquals(
            setOf(
                "maxHistoryCount", // Swift Key.maxHistoryCount
                "pollInterval", // Swift Key.pollInterval
                "shortcutKeyCode", // Swift Key.shortcutKeyCode
                "shortcutModifiers", // Swift Key.shortcutModifiers
                "shortcutDisplay", // Swift Key.shortcutDisplay
                "tilingDragRestoreEnabled", // Swift Key.tilingDragRestoreEnabled
                "debugLogEnabled", // Swift Key.debugLogEnabled
                "batteryMenuBarEnabled", // Swift Key.batteryMenuBarEnabled
                "presentationPort", // Swift Key.presentationPort
                "presentationBaseURL", // Swift Key.presentationBaseURL
                "presentationAutoOpenHost", // Swift Key.presentationAutoOpenHost
            ),
            store.keys(),
        )
    }

    @Test
    fun testUserShortcutKeyShapeMatchesSwift() {
        val store = newStore()
        val settings = AppSettings(store)
        settings.setUserShortcut("tile-left", keyCode = 123u, modifiers = 0x1000u, display = "⌘←")
        assertEquals(
            setOf(
                "shortcut.tile-left.keyCode",
                "shortcut.tile-left.modifiers",
                "shortcut.tile-left.display",
            ),
            store.keys(),
        )
        // 書き込んだ 3 点組が読み戻せる（= 正が書いた plist をそのまま読める同一形）
        assertEquals(
            AppSettings.UserShortcut(keyCode = 123u, modifiers = 0x1000u, display = "⌘←"),
            settings.userShortcut("tile-left"),
        )
        // clear は 3 キーとも消える（正 removeObject 3 点と同じ後始末）
        settings.clearUserShortcut("tile-left")
        assertEquals(emptySet(), store.keys())
    }

    @Test
    fun testClearShortcutRemovesPlainKeys() {
        val store = newStore()
        val settings = AppSettings(store)
        settings.shortcutKeyCode = 9u
        settings.shortcutModifiers = 0x900u
        settings.shortcutDisplay = "⌥⌘V"
        assertEquals(3, store.keys().size)
        settings.clearShortcut()
        assertEquals(emptySet(), store.keys())
    }
}
