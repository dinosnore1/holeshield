package com.dino.holeshield

/**
 * Small JSON writer/parser used by the desktop dashboard API. The Android
 * build uses org.json; the desktop port intentionally depends only on the JDK.
 */
object Json {

    class Obj {
        @JvmField
        val values: LinkedHashMap<String, Any?> = LinkedHashMap()

        fun put(key: String, value: Any?): Obj {
            values[key] = value
            return this
        }

        fun put(key: String, value: String?): Obj {
            values[key] = value
            return this
        }

        fun put(key: String, value: Long): Obj {
            values[key] = value
            return this
        }

        fun put(key: String, value: Int): Obj {
            values[key] = value
            return this
        }

        fun put(key: String, value: Double): Obj {
            values[key] = value
            return this
        }

        fun put(key: String, value: Boolean): Obj {
            values[key] = value
            return this
        }

        fun putNull(key: String): Obj {
            values[key] = null
            return this
        }

        override fun toString(): String = Json.write(this)
    }

    class Arr {
        @JvmField
        val values: MutableList<Any?> = ArrayList()

        fun add(value: Any?): Arr {
            values.add(value)
            return this
        }

        fun add(value: String?): Arr {
            values.add(value)
            return this
        }

        fun add(value: Long): Arr {
            values.add(value)
            return this
        }

        fun add(value: Int): Arr {
            values.add(value)
            return this
        }

        fun add(value: Boolean): Arr {
            values.add(value)
            return this
        }

        fun size(): Int = values.size

        override fun toString(): String = Json.write(this)
    }

    @JvmStatic
    fun quote(value: String?): String {
        if (value == null) return "null"
        val out = StringBuilder(value.length + 16)
        out.append('"')
        for (i in value.indices) {
            val c = value[i]
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> {
                    if (c.code < 0x20) {
                        out.append(String.format("\\u%04x", c.code))
                    } else {
                        out.append(c)
                    }
                }
            }
        }
        out.append('"')
        return out.toString()
    }

    @JvmStatic
    fun write(value: Any?): String {
        val out = StringBuilder()
        append(out, value)
        return out.toString()
    }

    private fun append(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is String -> out.append(quote(value))
            is Boolean, is Number -> out.append(value.toString())
            is Obj -> {
                out.append('{')
                var first = true
                for ((key, entryValue) in value.values) {
                    if (!first) out.append(',')
                    first = false
                    out.append(quote(key)).append(':')
                    append(out, entryValue)
                }
                out.append('}')
            }
            is Arr -> {
                out.append('[')
                var first = true
                for (item in value.values) {
                    if (!first) out.append(',')
                    first = false
                    append(out, item)
                }
                out.append(']')
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, entryValue) in value) {
                    if (!first) out.append(',')
                    first = false
                    out.append(quote(key.toString())).append(':')
                    append(out, entryValue)
                }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    append(out, item)
                }
                out.append(']')
            }
            else -> out.append(quote(value.toString()))
        }
    }

    /** Parses a JSON object into a plain map. Returns an empty map on error. */
    @JvmStatic
    fun parseObject(text: String?): MutableMap<String, Any?> {
        try {
            val value = Parser(text).parse()
            if (value is Map<*, *>) {
                @Suppress("UNCHECKED_CAST")
                return value as MutableMap<String, Any?>
            }
        } catch (ignored: Exception) {
        }
        return LinkedHashMap()
    }

    private class Parser(textIn: String?) {
        private val text: String = textIn ?: ""
        private var at = 0

        fun parse(): Any? {
            skip()
            val value = value()
            skip()
            if (at != text.length) throw IllegalArgumentException("trailing data")
            return value
        }

        private fun value(): Any? {
            skip()
            if (at >= text.length) throw IllegalArgumentException("eof")
            val c = text[at]
            if (c == '{') return objectValue()
            if (c == '[') return array()
            if (c == '"') return string()
            if (c == 't' && text.startsWith("true", at)) {
                at += 4
                return true
            }
            if (c == 'f' && text.startsWith("false", at)) {
                at += 5
                return false
            }
            if (c == 'n' && text.startsWith("null", at)) {
                at += 4
                return null
            }
            return number()
        }

        private fun objectValue(): MutableMap<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            at++
            skip()
            if (peek() == '}') {
                at++
                return map
            }
            while (true) {
                skip()
                val key = string()
                skip()
                expect(':')
                val value = value()
                map[key] = value
                skip()
                val c = next()
                if (c == '}') return map
                if (c != ',') throw IllegalArgumentException("object")
            }
        }

        private fun array(): MutableList<Any?> {
            val list = ArrayList<Any?>()
            at++
            skip()
            if (peek() == ']') {
                at++
                return list
            }
            while (true) {
                list.add(value())
                skip()
                val c = next()
                if (c == ']') return list
                if (c != ',') throw IllegalArgumentException("array")
            }
        }

        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (at < text.length) {
                val c = text[at++]
                if (c == '"') return out.toString()
                if (c != '\\') {
                    out.append(c)
                    continue
                }
                val e = text[at++]
                when (e) {
                    '"' -> out.append('"')
                    '\\' -> out.append('\\')
                    '/' -> out.append('/')
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'u' -> {
                        out.append(
                            text.substring(at, at + 4).toInt(16).toChar(),
                        )
                        at += 4
                    }
                    else -> throw IllegalArgumentException("escape")
                }
            }
            throw IllegalArgumentException("string")
        }

        private fun number(): Number {
            val start = at
            if (peek() == '-') at++
            while (at < text.length && text[at].isDigit()) at++
            if (at < text.length && text[at] == '.') {
                at++
                while (at < text.length && text[at].isDigit()) at++
            }
            if (at < text.length && (text[at] == 'e' || text[at] == 'E')) {
                at++
                if (at < text.length && (text[at] == '+' || text[at] == '-')) at++
                while (at < text.length && text[at].isDigit()) at++
            }
            val raw = text.substring(start, at)
            if (raw.isEmpty() || raw == "-") throw IllegalArgumentException("number")
            if (!raw.contains('.') && !raw.contains('e') && !raw.contains('E')) {
                try {
                    return raw.toLong()
                } catch (ignored: Exception) {
                }
            }
            return raw.toDouble()
        }

        private fun skip() {
            while (at < text.length && text[at].isWhitespace()) at++
        }

        private fun peek(): Char = if (at < text.length) text[at] else '\u0000'

        private fun next(): Char {
            if (at >= text.length) throw IllegalArgumentException("eof")
            return text[at++]
        }

        private fun expect(c: Char) {
            if (next() != c) throw IllegalArgumentException("expected $c")
        }
    }
}
