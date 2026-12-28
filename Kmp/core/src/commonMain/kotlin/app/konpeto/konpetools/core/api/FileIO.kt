package app.konpeto.konpetools.core.api

/**
 * ファイル IO の共有公開ファサード。
 *
 * OS プリミティブそのものは `Platform.kt` の internal expect/actual（public 契約面の
 * 凍結規律は維持）で、本ファイルは**モジュール境界を跨ぐ唯一の公開入口**。
 * 重複調査 #1（2026-12-27）: presentation（shell）が core internal と同じ IO を
 * 再実装していた（internal は跨げないため）。依存方向は shell→core 一方向（D-7）なので
 * 集約先は core 側。呼び出し側は既存の薄いラッパ（エラー文言・tmp 命名・mode）を
 * ここへ委托する。
 */
public object KonpeFileIO {

    /** ファイルを byte 列で読む。存在しない・読めないなら null。 */
    public fun readBytes(path: String): ByteArray? = readFileBytes(path)

    /**
     * ディレクトリを途中分込みで作る（mkdir -p 相当）。
     * [mode] は POSIX 許可ビット — 既定 0x1FFu（0777）。トークン等を含む機微ファイルの
     * 親は 0x1C0u（0700）を渡すこと（presentation autosave の契約）。
     */
    public fun mkdirs(path: String, mode: UInt = 0x1FFu): Boolean = makeDirectories(path, mode)

    /** 存在確認（種別問わない・F_OK 相当）。K23-4 T4: shell の access 直呼びを集約（#1 系 IO 集約）。 */
    public fun exists(path: String): Boolean = fileExists(path)

    /** アトミック書き込み（Boolean 版・失敗で半成品を残さない）。 */
    public fun writeAtomic(path: String, bytes: ByteArray): Boolean =
        writeFileBytesAtomic(path, bytes)

    /**
     * アトミック書き込みの失敗理由文言版（Swift throw 代替）。成功 null、
     * 失敗「action（errno N: 文言）」。[tmpSuffix] で tmp 名を `<path><suffix>` に
     * 固定できる（呼び出し側の命名契約維持・null でプロセス内 salt 付き）。
     */
    public fun writeAtomicReport(
        path: String,
        bytes: ByteArray,
        tmpSuffix: String? = null,
    ): String? = writeFileBytesAtomicReport(path, bytes, tmpSuffix)
}
