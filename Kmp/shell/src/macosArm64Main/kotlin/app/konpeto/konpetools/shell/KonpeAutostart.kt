@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell

import app.konpeto.konpetools.bind.facade.BindLaunchAgent
import app.konpeto.konpetools.bind.facade.LaunchAgentSpec
import app.konpeto.konpetools.bind.facade.PRODUCTION_LAUNCH_LABEL
import app.konpeto.konpetools.core.api.presentationRun
import platform.Foundation.NSBundle

/// ログイン時起動の実体化（Swift `Sources/LaunchAgent.swift` の K/N 側・D-12）。
///
/// plist の生成/削除は B の `bind.facade.BindLaunchAgent`（既定は本番 label 拒否・
/// **P3-S4 で本番 ID としての稼働時だけ `allowProduction=true` を渡して通す**）、
/// `launchctl bootstrap/bootout` の実行はここでやる（facade は引数生成まで・実行しない）。
/// Swift と同じ順序: 書く（既存 plist は facade が `.prev` に退避）→ bootout（既存登録、
/// 失敗無視）→ bootstrap。外すときは bootout → plist 削除。RunAtLoad=true / KeepAlive なし。
///
/// **ラベルは実行中バンドルの bundle ID と同値**（Swift の `AppIdentity.bundleID` と同じ思想）。
/// .app 外（kexe 直実行）では bundle ID が取れないので適用不可とみなし、保存された
/// 意図フラグだけ残して noop にする（間違ったパスの LaunchAgent を書かない）。
object KonpeAutostart {

    /** 現在の状態説明（selftest・ログ用）。 */
    data class State(val label: String?, val installed: Boolean, val note: String)

    /** 実行中バンドルの label（.app 外実行なら null）。本番 ID は本番そのものなのでそのまま通す。 */
    fun currentLabel(): String? = NSBundle.mainBundle.bundleIdentifier

    /** 稼働 bundle ID == 本番 ID のときだけ facade の本番許可を有効にする（P3-S4 の門番）。 */
    private fun allowProduction(): Boolean = currentLabel() == PRODUCTION_LAUNCH_LABEL

    /** 現状スナップショット（ファイル実在基準 = Swift `isInstalled` と同じ定義）。 */
    fun currentState(): State {
        val label = currentLabel() ?: return State(null, false, ".app 外実行（label 無し）— noop")
        return State(label, BindLaunchAgent.isInstalled(label), "")
    }

    /**
     * 実体化の結果（K23-3・null=成功の反 Kotlin 節をやめ、意図を型にする）。
     * [Failed.message] は**ユーザー向け文言**（設定窓/ログにそのまま出せる）。
     */
    sealed interface ApplyResult {
        /** 実体化完了（ON: bootstrap 済み / OFF: bootout+削除済み）。 */
        data object Success : ApplyResult

        /** 適用失敗（理由文言付き）。 */
        data class Failed(val message: String) : ApplyResult
    }

    /**
     * ON/OFF を実体化する。設定窓の即時反映（OK ボタン無し）から呼ばれることを想定。
     */
    fun apply(enabled: Boolean): ApplyResult {
        val label = currentLabel()
            ?: return ApplyResult.Failed("この起動では利用できません（.app にして起動してください）")
        val allowProd = allowProduction()
        if (enabled) {
            val exe = NSBundle.mainBundle.executablePath
                ?: return ApplyResult.Failed("実行ファイルのパスを取得できませんでした")
            val spec = LaunchAgentSpec(label = label, programArguments = listOf(exe))
            val res = BindLaunchAgent.install(spec, dryRun = false, allowProduction = allowProd)
            if (!res.ok) return ApplyResult.Failed(res.problems.joinToString(" / "))
            // 再インストールに備え既存登録は先に外す（Swift と同じ・失敗無視）
            runLaunchctl(BindLaunchAgent.launchctlBootoutArgs(label))
            val out = runLaunchctl(BindLaunchAgent.launchctlBootstrapArgs(res.plistPath))
            if (out.first != 0) {
                return ApplyResult.Failed("launchctl bootstrap 失敗 (status ${out.first}): ${out.second}")
            }
            return ApplyResult.Success
        }
        runLaunchctl(BindLaunchAgent.launchctlBootoutArgs(label))
        val res = BindLaunchAgent.uninstall(label, dryRun = false, allowProduction = allowProd)
        return if (res.ok) ApplyResult.Success else ApplyResult.Failed(res.problems.joinToString(" / "))
    }

    /**
     * `/bin/launchctl` を 1 発叩いて (終了コード, 合成出力) を返す。
     * K23-4 T4: 自前 popen から core `presentationRun`（fork/exec+pipe+poll・stdout/stderr
     * 同一 pipe 合成 = 旧 `2>&1` と同じ意味）へ寄せる。argv 直渡しなのでシェルクォートの
     * 罠が消え、ハング時は timeout で terminate→SIGKILL（launchd 相手なので待つ前提は従来どおり）。
     * 旧 pclose の返り値は wait ステータス生の値（表示のみで使用）→ 復元済み exit code に改善。
     */
    private fun runLaunchctl(args: List<String>): Pair<Int, String> {
        val res = presentationRun(listOf("/bin/launchctl") + args, LAUNCHCTL_TIMEOUT_MS)
        return res.code to res.out.trim()
    }

    private const val LAUNCHCTL_TIMEOUT_MS = 10_000L
}
