package app.konpeto.konpetools.core.api

// JSON パースの実装体（PresentationModels.kt から責務分割・PresentationJSONEncode.kt の対）。
// 型定義（PresentationJSON / PresentationFrame 群）は PresentationModels.kt に同居させ、
// ここは「文字列 → PresentationJSON」の自前再帰下降パーサだけを置く。

/**
 * JSON 文字列 → [PresentationJSON]。壊れた JSON は null（呼び出し側の「壊れていたら新規開始」
 * フォールバックに乗せる）。**パース自前は外部依存ゼロの方針・A の実装責任**（kb-kotlin-native）。
 */
fun parsePresentationJSON(text: String): PresentationJSON? =
    // 自前再帰下降パーサ（外部依存ゼロ方針・kb-kotlin-native）。
    // 壊れた JSON は null。深さ上限で病的な入れ子からのスタックオーバーフローを防ぐ
    // （autosave.json は外部ファイルなので信頼しない — Swift 側 JSONDecoder の depth limit 相当。
    // runCatching は Throwable を無選別で拾うので、従来の catch (Throwable) と同型）
    runCatching { JSONTextParser(text).parseDocument() }.getOrNull()

/**
 * [parsePresentationJSON] の実体。失敗は null を返す（例外を呼び出し側へ漏らさない）。
 * キー順は LinkedHashMap で保持する（TS `JSON.parse` → `JSON.stringify` の往復契約）。
 */
private class JSONTextParser(private val s: String) {
    private var i = 0

    /** 文書全体を parse。末尾ゴミ（閉じ後の文字）は拒否して null。 */
    fun parseDocument(): PresentationJSON? {
        skipWs()
        val value = parseValue(0) ?: return null
        skipWs()
        if (i != s.length) return null // 末尾ゴミは拒否（Swift JSONDecoder と同じ）
        return value
    }

    private fun skipWs() {
        while (i < s.length) {
            val c = s[i]
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++ else break
        }
    }

    private fun parseValue(depth: Int): PresentationJSON? {
        if (depth > MAX_DEPTH) return null
        if (i >= s.length) return null
        return when (s[i]) {
            '{' -> parseObject(depth)
            '[' -> parseArray(depth)
            '"' -> parseString()?.let { PresentationJSON.Str(it) }
            't' -> if (s.startsWith("true", i)) { i += 4; PresentationJSON.Bool(true) } else null
            'f' -> if (s.startsWith("false", i)) { i += 5; PresentationJSON.Bool(false) } else null
            'n' -> if (s.startsWith("null", i)) { i += 4; PresentationJSON.Null } else null
            else -> parseNumber()
        }
    }

    private fun parseObject(depth: Int): PresentationJSON? {
        i++ // '{'
        val fields = LinkedHashMap<String, PresentationJSON>()
        skipWs()
        if (i < s.length && s[i] == '}') {
            i++
            return PresentationJSON.Obj(fields)
        }
        while (true) {
            skipWs()
            if (i >= s.length || s[i] != '"') return null
            val key = parseString() ?: return null
            skipWs()
            if (i >= s.length || s[i] != ':') return null
            i++
            skipWs()
            val value = parseValue(depth + 1) ?: return null
            fields[key] = value
            skipWs()
            if (i >= s.length) return null
            when (s[i]) {
                ',' -> i++
                '}' -> {
                    i++
                    return PresentationJSON.Obj(fields)
                }
                else -> return null
            }
        }
    }

    private fun parseArray(depth: Int): PresentationJSON? {
        i++ // '['
        val items = mutableListOf<PresentationJSON>()
        skipWs()
        if (i < s.length && s[i] == ']') {
            i++
            return PresentationJSON.Arr(items)
        }
        while (true) {
            skipWs()
            val value = parseValue(depth + 1) ?: return null
            items.add(value)
            skipWs()
            if (i >= s.length) return null
            when (s[i]) {
                ',' -> i++
                ']' -> {
                    i++
                    return PresentationJSON.Arr(items)
                }
                else -> return null
            }
        }
    }

    private fun parseString(): String? {
        i++ // 開始 '"'
        val out = StringBuilder()
        while (i < s.length) {
            val c = s[i]
            when (c) {
                '"' -> {
                    i++
                    return out.toString()
                }
                '\\' -> {
                    i++
                    if (i >= s.length) return null
                    when (val e = s[i]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\u0008')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (i + 4 >= s.length) return null
                            val hex = s.substring(i + 1, i + 5)
                            val cp = hex.toIntOrNull(16) ?: return null
                            out.append(cp.toChar()) // サロゲート上位/下位は対のまま並べば UTF-16 として復元される
                            i += 4
                        }
                        else -> return null
                    }
                    i++
                }
                else -> {
                    if (c.code < 0x20) return null // 制御文字生混入は拒否（JSON 標準）
                    out.append(c)
                    i++
                }
            }
        }
        return null // 閉じ引用符無し
    }

    private fun parseNumber(): PresentationJSON? {
        val start = i
        if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
        while (i < s.length && s[i].isDigit()) i++
        if (i < s.length && s[i] == '.') {
            i++
            while (i < s.length && s[i].isDigit()) i++
        }
        if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
            i++
            if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
            while (i < s.length && s[i].isDigit()) i++
        }
        val token = s.substring(start, i)
        // 先頭ゼロ（"01"）や空・記号のみの数字は拒否（Swift JSONDecoder と同じ方向に弾く）
        if (!NUMBER_SHAPE.matches(token)) return null
        val d = token.toDoubleOrNull() ?: return null
        return PresentationJSON.Num(d)
    }

    private companion object {
        const val MAX_DEPTH = 256
        val NUMBER_SHAPE = Regex("""-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][-+]?\d+)?""")
    }
}
