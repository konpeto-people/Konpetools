package app.konpeto.konpetools.core.api

// commonMain は `platform.*` を import しない（D-7 境界）。OS の穴は expect/actual で
// ターゲット実装側（macosArm64Main）に置く。本ファイルの宣言は internal —
// public 契約面（api/*.kt の凍結契約）には出さない。

/**
 * ユーザーホーム（POSIX パス）。取れない環境なら null（呼び出し側がフォールバックを決める）。
 * macOS 実装 = `$HOME` 環境変数（Swift 側の `FileManager.homeDirectoryForCurrentUser` 相当）。
 */
internal expect fun defaultUserHome(): String?

/**
 * CSPRNG バイト列（既定実装の注入穴）。[count] バイトの暗号安全乱数を返す。
 *
 * macOS 実装 = `platform.posix.arc4random_buf`（Kerberos 以来の実装済み CSPRNG。
 * 司会承認済み特例: commonMain は platform を叩かず、actual 側のみが platform.posix を import する）。
 * 失敗する状況（カーネル異常）は回復不能なので例外で見せる（Swift 側の precondition と同じ建て方）。
 */
internal expect fun platformSecureBytes(count: Int): ByteArray

/**
 * ディレクトリを途中分込みで作る（Swift `createDirectory(withIntermediateDirectories:)` 相当）。
 * 失敗（権限・ディスク）は false — 例外にしない（常駐は落とさない）。
 * [mode] は POSIX 許可ビット（既定 0x1FF=0777。トークン等を含む機微ファイルの親は 0x1C0=0700 を渡す）。
 */
internal expect fun makeDirectories(path: String, mode: UInt = 0x1FFu): Boolean

/** ファイルを byte 列で読む。存在しない・読めないなら null。 */
internal expect fun readFileBytes(path: String): ByteArray?

/** 存在確認（種別は問わない・F_OK 相当）。K23-4 T4: shell 散在の access(F_OK) をここへ集約。 */
internal expect fun fileExists(path: String): Boolean

/** ファイルをアトミックに書く（途中失敗で半成品が残らない）。失敗は false。 */
internal expect fun writeFileBytesAtomic(path: String, bytes: ByteArray): Boolean

/**
 * [writeFileBytesAtomic] の失敗理由文言版（Swift の throw 代替の調査可能性のため）。
 * 成功で null、失敗で「action（errno N: 文言）」形的消息。
 * [tmpSuffix] 指定時は tmp を `<path><suffix>` に固定（呼び出し側の命名契約維持）、
 * null はプロセス内 salt 付き（連写衝突回避）。shell 側公開口は `KonpeFileIO` 経由。
 */
internal expect fun writeFileBytesAtomicReport(
    path: String,
    bytes: ByteArray,
    tmpSuffix: String?,
): String?

/** 一意な一時ディレクトリを作り、そのパスを返す（テスト注入用。Swift テストの temporaryDirectory 相当）。 */
internal expect fun makeTempDirectory(prefix: String): String?

/** ディレクトリを再帰的に消す（テスト後始末用）。失敗しても黙る。 */
internal expect fun removeRecursively(path: String)
