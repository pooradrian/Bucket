package com.bucket.legacy

/**
 * Minimal reader for a Jetpack DataStore `*.preferences_pb` file (the store
 * react-native-keychain 10 uses). Only string values are returned; that is all
 * the keychain writes. Format: `PreferenceMap { map<string, Value> preferences = 1 }`,
 * `Value.string = 5`.
 */
object PreferencesPb {
    fun parseStrings(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val r = Reader(bytes, 0, bytes.size)
        while (r.hasMore()) {
            val (field, wire) = r.tag()
            if (field == 1 && wire == 2) {
                val entry = r.sub()
                var key: String? = null
                var value: String? = null
                while (entry.hasMore()) {
                    val (f, w) = entry.tag()
                    when {
                        f == 1 && w == 2 -> key = entry.string()
                        f == 2 && w == 2 -> value = parseValueString(entry.sub())
                        else -> entry.skip(w)
                    }
                }
                if (key != null && value != null) out[key] = value
            } else {
                r.skip(wire)
            }
        }
        return out
    }

    private fun parseValueString(r: Reader): String? {
        var s: String? = null
        while (r.hasMore()) {
            val (f, w) = r.tag()
            if (f == 5 && w == 2) s = r.string() else r.skip(w)
        }
        return s
    }

    private class Reader(val buf: ByteArray, var pos: Int, val end: Int) {
        fun hasMore() = pos < end

        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                require(pos < end) { "Truncated varint" }
                val b = buf[pos++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                require(shift < 64) { "Varint too long" }
            }
        }

        fun tag(): Pair<Int, Int> {
            val t = varint()
            return (t ushr 3).toInt() to (t and 7).toInt()
        }

        fun sub(): Reader {
            val len = varint().toInt()
            require(len >= 0 && pos + len <= end) { "Bad length" }
            val r = Reader(buf, pos, pos + len)
            pos += len
            return r
        }

        fun string(): String {
            val s = sub()
            return String(buf, s.pos, s.end - s.pos, Charsets.UTF_8)
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> sub()
                5 -> pos += 4
                else -> error("Unsupported wire type $wire")
            }
            require(pos <= end) { "Truncated field" }
        }
    }
}
