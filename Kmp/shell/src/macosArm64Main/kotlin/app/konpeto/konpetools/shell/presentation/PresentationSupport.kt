@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell.presentation

import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.KonpeFileIO
import app.konpeto.konpetools.core.api.PresentationDefaults
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import app.konpeto.konpetools.shell.uimods.PreferencesKeyValueStore
import platform.posix.getenv
import platform.posix.write

// presentation パッケージ共通の素朴ヘルパ（`--lt-serve`（PresentationServe）と常駐ランタイム
// （PresentationRuntime）が**同じ byte 契約**で読む書き込み・パス解決・LAN IP を 1 本に集めた
// （P2-V A の常駐移植時に散在を避ける）。表示文言（out/err/banner）は各呼び出し側のまま。

// MARK: - パス解決（autosave / resume）

/** ホーム（env `HOME` 無ければ "." — CLI と常駐で同じ読み方）。 */
internal fun presentationHome(): String = getenv("HOME")?.toKString() ?: "."

/** 相対パスをホームから解決（絶対パスはそのまま）。 */
internal fun presentationResolveRelative(path: String): String =
    if (path.startsWith("/")) path else "${presentationHome()}/$path"

/** 既定の autosave ファイル（`PresentationDefaults.AUTOSAVE_RELATIVE_PATH` をホームから解決）。 */
fun presentationDefaultAutosaveFile(): String =
    presentationResolveRelative(PresentationDefaults.AUTOSAVE_RELATIVE_PATH)

// MARK: - ファイル I/O（同期・atomic。重複調査 #1（2026-12-27）で core [KonpeFileIO] へ集約。
// ここには presentation 固有の契約だけ薄いラッパで残す: 事前 mkdir と「ディレクトリを作れない」
// 接頭辞・tmp 名 `.tmp` 固定・mode 0700（autosave は司会トークンを含むため））

/** ファイルを text で読む（存在しない・読めないなら null）。 */
internal fun presentationReadText(path: String): String? =
    presentationReadFileBytes(path)?.decodeToString()

/** ファイルを byte 列で読む（存在しない・読めないなら null）。 */
internal fun presentationReadFileBytes(path: String): ByteArray? = KonpeFileIO.readBytes(path)

/** 成功時 null、失敗時「なぜ失敗したか」（Swift の throw の代わりに文言を返す）。 */
internal fun presentationWriteTextAtomic(path: String, text: String): String? {
    val dir = path.substringBeforeLast('/', "")
    if (dir.isNotEmpty() && !KonpeFileIO.exists(dir) && !presentationMkdirs(dir)) {
        return "ディレクトリを作れない: $dir"
    }
    return KonpeFileIO.writeAtomicReport(path, text.encodeToByteArray(), tmpSuffix = ".tmp")
}

/** mkdir -p（途中分込み。mode 0700 — autosave は司会トークンを含むので他ユーザーに読ませない）。 */
internal fun presentationMkdirs(path: String): Boolean = KonpeFileIO.mkdirs(path, mode = 0x1C0u)

/** stderr に直接書く（K/N の print 経路は stdout 専用。終了報告の順序保証）。 */
internal fun presentationWriteStderr(s: String) {
    val bytes = s.encodeToByteArray()
    bytes.usePinned { write(2, it.addressOf(0), bytes.size.convert()) }
}

// MARK: - LAN IP

/**
 * LAN の IPv4（K23-4 T4: 実装は bind `BindNetworkInfo` へ移管。getifaddrs は
 * 非 UI のシステム呼びなので facade 経由 — AGENTS 設計規則「系呼びの境界」）。
 * 呼び出し側（base URL 解決）の byte 契約は不変。
 */
internal fun presentationLanIPv4(): String? = app.konpeto.konpetools.bind.facade.BindNetworkInfo.lanIPv4()

// MARK: - funnel 証跡（presentationFunnelAttempted）

/**
 * funnel を「開けた試み」の証跡 plist（Swift `PresentationRuntime.funnelAttemptKey` と同名・同一 plist、
 * R3 で `--lt-serve` 側に導入済みの実装を常駐と共有に引き上げたもの）。
 * kill -9 / クラッシュでは stop() を通らず true が残る → **次回起動時に警告 + reset 提案**
 * （このフラグが唯一の公共安全側）。閉じた確認が取れたときだけ false にする（レビュー#2 の契約）。
 */
object PresentationFunnelEvidence {
    /** 設定 codec 経由で読む（K23-2・キー `presentationFunnelAttempted` は core AppSettings が単一ソース。
     *  置き先 plist は `PreferencesKeyValueStore` の suite 解決＝Swift 版 standardUserDefaults と同一）。 */
    private val settings = AppSettings(PreferencesKeyValueStore())

    /** funnel を開いた試みが閉じられずに残っているか（起動時 checkFunnelLeak の読み取り）。 */
    fun leaked(): Boolean = settings.presentationFunnelAttempted

    /** 証跡を付ける/消す。消すのは**閉じた確認が取れたときだけ**（閉じ損ないで消すと取り残しが無監視になる）。 */
    fun mark(tried: Boolean) {
        settings.presentationFunnelAttempted = tried
    }
}
