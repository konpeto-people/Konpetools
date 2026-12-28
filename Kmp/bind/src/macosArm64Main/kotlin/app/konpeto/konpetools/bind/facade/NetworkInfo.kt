// バインド層: 系ネットワーク情報の facade（K23-4 T4）。
// getifaddrs 系は「非 UI のシステム呼び」なので shell 散在ではなくここに寄せる
// （AGENTS 設計規則「系呼びの境界」）。呼び出し側は presentation の LAN IP 解決。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.AF_INET
import platform.posix.sockaddr
import platform.posix.sockaddr_in

/**
 * LAN の IPv4。`en0` 優先、無ければ非 loopback IPv4 の fallback 選択
 * （Swift `lanIPv4()` と同じ「1 個目」精神・実装は shell PresentationSupport から移管）。
 * IPv4 は byte 手書き整形（inet_ntop は AF_INET 専用だが engine 側と同じやり方で揃えた）。
 * IFF_UP/IFF_LOOPBACK は net/if.h の ABI 値（platform klib に定数が生成されないため
 * ここに書く — 値は macOS ABI で固定）。
 */
object BindNetworkInfo {
    /** UP かつ非 loopback の IPv4 を 1 個（en0 > en/awdl > utun 順の精神・見つからなければ null）。 */
    fun lanIPv4(): String? {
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
}

/** net/if.h の ABI 定数（platform klib に生成されないため自前。macOS ABI で固定値）。 */
private const val IFF_UP = 0x1
private const val IFF_LOOPBACK = 0x8
