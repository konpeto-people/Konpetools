@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell.presentation

import app.konpeto.konpetools.core.api.KonpeFileIO
import app.konpeto.konpetools.core.api.PresentationDefaults
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSUserDefaults
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.AF_INET
import platform.posix.F_OK
import platform.posix.access
import platform.posix.getenv
import platform.posix.write
import platform.posix.sockaddr
import platform.posix.sockaddr_in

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
    if (dir.isNotEmpty() && access(dir, F_OK) != 0 && !presentationMkdirs(dir)) {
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
 * LAN の IPv4。`en0` 優先、無ければ非 loopback IPv4 の fallback 選択（Swift `lanIPv4()` と同じ「1 個目」精神）。
 * `getifaddrs` は platform.darwin、IPv4 は byte 手書き整形（inet_ntop は klib 生成済みだが
 * AF_INET 専用なので engine と同じやり方で揃える）。IFF_UP/IFF_LOOPBACK は net/if.h の ABI 値
 * （platform klib に定数が生成されないためここに書く — 値は macOS ABI で固定）。
 */
internal fun presentationLanIPv4(): String? {
    memScoped {
        val holder = alloc<CPointerVar<ifaddrs>>()
        if (getifaddrs(holder.ptr) != 0) return null
        var fallback: String? = null
        var cur = holder.value
        while (cur != null) {
            val entry = cur.pointed
            val addr = entry.ifa_addr
            val flags = entry.ifa_flags.toULong()
            val name = entry.ifa_name?.toKString() ?: ""
            if (addr != null && addr.pointed.sa_family.toInt() == AF_INET &&
                flags and IFF_UP.toULong() != 0UL && flags and IFF_LOOPBACK.toULong() == 0UL
            ) {
                val b = addr.reinterpret<sockaddr_in>().pointed.sin_addr.s_addr.toInt()
                val ip = "${b and 0xff}.${(b shr 8) and 0xff}.${(b shr 16) and 0xff}.${(b ushr 24) and 0xff}"
                if (name == "en0") {
                    freeifaddrs(holder.value)
                    return ip // 有線/主インターフェース優先
                }
                if (fallback == null || ((name.startsWith("en") || name.startsWith("awdl")) && fallback.startsWith("utun"))) {
                    fallback = ip
                }
            }
            cur = entry.ifa_next
        }
        freeifaddrs(holder.value)
        return fallback
    }
}

/** net/if.h の ABI 定数（platform klib に生成されないため自前。macOS ABI で固定値）。 */
private const val IFF_UP = 0x1
private const val IFF_LOOPBACK = 0x8

// MARK: - funnel 証跡（presentationFunnelAttempted）

/**
 * funnel を「開けた試み」の証跡 plist（Swift `PresentationRuntime.funnelAttemptKey` と同名・同一 plist、
 * R3 で `--lt-serve` 側に導入済みの実装を常駐と共有に引き上げたもの）。
 * kill -9 / クラッシュでは stop() を通らず true が残る → **次回起動時に警告 + reset 提案**
 * （このフラグが唯一の公共安全側）。閉じた確認が取れたときだけ false にする（レビュー#2 の契約）。
 */
object PresentationFunnelEvidence {
    /** 証跡キー（Swift と同名。`--lt-serve` と常駐が同じ plist を読む）。 */
    private const val KEY = "presentationFunnelAttempted"

    /** 証跡の置き先。Swift 版 `UserDefaults.standard`（= bundle ID ドメイン）と同じ plist。
     *  解決口は `konpePreferences()` 共通（**自分の bundle ID を suiteName に渡すと nil** のため
     *  本番 ID 稼働時は standard 経路に切り替わる・P3-S3 実測）。 */
    private fun defaults(): NSUserDefaults =
        app.konpeto.konpetools.shell.uimods.konpePreferences()

    /** funnel を開いた試みが閉じられずに残っているか（起動時 checkFunnelLeak の読み取り）。 */
    fun leaked(): Boolean = defaults().boolForKey(KEY)

    /** 証跡を付ける/消す。消すのは**閉じた確認が取れたときだけ**（閉じ損ないで消すと取り残しが無監視になる）。 */
    fun mark(tried: Boolean) {
        defaults().setBool(tried, forKey = KEY)
    }
}
