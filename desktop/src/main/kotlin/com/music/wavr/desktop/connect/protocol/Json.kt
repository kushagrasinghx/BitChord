/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.wavr.desktop.connect.protocol

/**
 * Lightweight, dependency-free JSON object model and RFC 8259 parser/serializer
 * shared across runtime code and JVM unit tests.
 */
sealed class JsonValue {
    data class Str(val value: String) : JsonValue()

    data class Num(val value: Double) : JsonValue() {
        fun toLong(): Long = value.toLong()
        fun toInt(): Int = value.toInt()
    }

    data class Bool(val value: Boolean) : JsonValue()

    data object Null : JsonValue()

    data class Arr(val items: List<JsonValue> = emptyList()) : JsonValue() {
        val size: Int get() = items.size

        fun optObject(index: Int): Obj? = items.getOrNull(index) as? Obj

        fun optString(index: Int, default: String = ""): String = when (val item = items.getOrNull(index)) {
            is Str -> item.value
            is Num -> if (item.value % 1.0 == 0.0) item.toLong().toString() else item.value.toString()
            is Bool -> item.value.toString()
            else -> default
        }

        fun getOrNull(index: Int): JsonValue? = items.getOrNull(index)
    }

    data class Obj(val fields: Map<String, JsonValue> = emptyMap()) : JsonValue() {
        fun has(key: String): Boolean = fields.containsKey(key)

        fun isNull(key: String): Boolean = fields[key] == null || fields[key] is Null

        fun optString(key: String, default: String = ""): String = when (val v = fields[key]) {
            is Str -> v.value
            is Num -> if (v.value % 1.0 == 0.0) v.toLong().toString() else v.value.toString()
            is Bool -> v.value.toString()
            else -> default
        }

        fun optStringOrNull(key: String): String? = when (val v = fields[key]) {
            is Str -> v.value
            is Num -> if (v.value % 1.0 == 0.0) v.toLong().toString() else v.value.toString()
            is Bool -> v.value.toString()
            else -> null
        }

        fun optBoolean(key: String, default: Boolean = false): Boolean = when (val v = fields[key]) {
            is Bool -> v.value
            is Str -> v.value.equals("true", ignoreCase = true)
            is Num -> v.value != 0.0
            else -> default
        }

        fun optInt(key: String, default: Int = 0): Int = when (val v = fields[key]) {
            is Num -> v.toInt()
            is Str -> v.value.toIntOrNull() ?: default
            else -> default
        }

        fun optLong(key: String, default: Long = 0L): Long = when (val v = fields[key]) {
            is Num -> v.toLong()
            is Str -> v.value.toLongOrNull() ?: default
            else -> default
        }

        fun optObject(key: String): Obj? = fields[key] as? Obj

        fun optArray(key: String): Arr? = fields[key] as? Arr

        fun keys(): Set<String> = fields.keys
    }
}

/**
 * Parses and serializes [JsonValue] trees.
 */
object JsonCodec {

    fun parse(text: String): JsonValue {
        val reader = Reader(text)
        val value = reader.readValue()
        reader.skipWhitespace()
        if (!reader.eof()) {
            throw IllegalArgumentException("Unexpected trailing JSON content at index ${reader.pos}")
        }
        return value
    }

    fun parseObjectOrNull(text: String?): JsonValue.Obj? {
        if (text.isNullOrBlank()) return null
        return try {
            parse(text) as? JsonValue.Obj
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun stringify(value: JsonValue): String {
        val sb = StringBuilder()
        writeTo(value, sb)
        return sb.toString()
    }

    fun quote(raw: String): String {
        val sb = StringBuilder(raw.length + 2)
        appendQuoted(raw, sb)
        return sb.toString()
    }

    fun obj(vararg pairs: Pair<String, Any?>): JsonValue.Obj {
        val map = LinkedHashMap<String, JsonValue>(pairs.size)
        for ((k, v) in pairs) {
            map[k] = wrap(v)
        }
        return JsonValue.Obj(map)
    }

    fun arr(vararg items: Any?): JsonValue.Arr = JsonValue.Arr(items.map { wrap(it) })

    fun arr(items: List<Any?>): JsonValue.Arr = JsonValue.Arr(items.map { wrap(it) })

    private fun wrap(value: Any?): JsonValue = when (value) {
        null -> JsonValue.Null
        is JsonValue -> value
        is String -> JsonValue.Str(value)
        is Boolean -> JsonValue.Bool(value)
        is Number -> JsonValue.Num(value.toDouble())
        is Map<*, *> -> {
            val map = LinkedHashMap<String, JsonValue>()
            for ((k, v) in value) {
                if (k != null) map[k.toString()] = wrap(v)
            }
            JsonValue.Obj(map)
        }
        is Iterable<*> -> JsonValue.Arr(value.map { wrap(it) })
        else -> JsonValue.Str(value.toString())
    }

    private fun writeTo(value: JsonValue, sb: StringBuilder) {
        when (value) {
            is JsonValue.Null -> sb.append("null")
            is JsonValue.Bool -> sb.append(value.value)
            is JsonValue.Num -> {
                val d = value.value
                if (d.isFinite() && d % 1.0 == 0.0 && d >= Long.MIN_VALUE.toDouble() && d <= Long.MAX_VALUE.toDouble()) {
                    sb.append(d.toLong())
                } else {
                    sb.append(d)
                }
            }
            is JsonValue.Str -> appendQuoted(value.value, sb)
            is JsonValue.Arr -> {
                sb.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) sb.append(',')
                    writeTo(item, sb)
                }
                sb.append(']')
            }
            is JsonValue.Obj -> {
                sb.append('{')
                var first = true
                for ((k, v) in value.fields) {
                    if (!first) sb.append(',')
                    first = false
                    appendQuoted(k, sb)
                    sb.append(':')
                    writeTo(v, sb)
                }
                sb.append('}')
            }
        }
    }

    private fun appendQuoted(raw: String, sb: StringBuilder) {
        sb.append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch < ' ') {
                    sb.append("\\u")
                    val hex = ch.code.toString(16).padStart(4, '0')
                    sb.append(hex)
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private class Reader(private val text: String) {
        var pos: Int = 0
            private set

        fun eof(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in charArrayOf(' ', '\t', '\r', '\n')) {
                pos++
            }
        }

        fun readValue(): JsonValue {
            skipWhitespace()
            if (eof()) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val ch = text[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> JsonValue.Str(readString())
                't', 'f' -> readBoolean()
                'n' -> readNull()
                '-', in '0'..'9' -> readNumber()
                else -> throw IllegalArgumentException("Unexpected character '$ch' at index $pos")
            }
        }

        private fun readObject(): JsonValue.Obj {
            expect('{')
            skipWhitespace()
            val map = LinkedHashMap<String, JsonValue>()
            if (peek() == '}') {
                pos++
                return JsonValue.Obj(map)
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw IllegalArgumentException("Expected object key at $pos")
                val key = readString()
                skipWhitespace()
                expect(':')
                val value = readValue()
                map[key] = value
                skipWhitespace()
                when (val next = peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(map)
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' in object at $pos, got '$next'")
                }
            }
        }

        private fun readArray(): JsonValue.Arr {
            expect('[')
            skipWhitespace()
            val items = ArrayList<JsonValue>()
            if (peek() == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                items.add(readValue())
                skipWhitespace()
                when (val next = peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' in array at $pos, got '$next'")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < text.length) {
                val ch = text[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\') {
                    if (eof()) throw IllegalArgumentException("Unterminated escape in JSON string")
                    when (val esc = text[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > text.length) throw IllegalArgumentException("Incomplete unicode escape at $pos")
                            val code = text.substring(pos, pos + 4).toIntOrNull(16)
                                ?: throw IllegalArgumentException("Invalid unicode escape at $pos")
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("Unknown escape '\\$esc' at $pos")
                    }
                } else {
                    sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun readBoolean(): JsonValue.Bool {
            return if (text.startsWith("true", pos)) {
                pos += 4
                JsonValue.Bool(true)
            } else if (text.startsWith("false", pos)) {
                pos += 5
                JsonValue.Bool(false)
            } else {
                throw IllegalArgumentException("Invalid boolean token at $pos")
            }
        }

        private fun readNull(): JsonValue.Null {
            if (!text.startsWith("null", pos)) {
                throw IllegalArgumentException("Invalid null token at $pos")
            }
            pos += 4
            return JsonValue.Null
        }

        private fun readNumber(): JsonValue.Num {
            val start = pos
            if (peek() == '-') pos++
            while (pos < text.length && text[pos] in '0'..'9') pos++
            if (pos < text.length && text[pos] == '.') {
                pos++
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            val token = text.substring(start, pos)
            val parsed = token.toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid JSON number '$token' at $start")
            return JsonValue.Num(parsed)
        }

        private fun peek(): Char {
            if (eof()) throw IllegalArgumentException("Unexpected end of JSON at $pos")
            return text[pos]
        }

        private fun expect(expected: Char) {
            if (eof() || text[pos] != expected) {
                throw IllegalArgumentException("Expected '$expected' at $pos")
            }
            pos++
        }
    }
}
