package com.retainpdf.android.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** JSON 工具:规范化序列化(键排序,摘要用)、深度相等、常用读取。 */
object Json {
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    /** 键排序的紧凑 JSON。只用于本机摘要与 base_json,确定性即可。 */
    fun canonical(value: Any?): String {
        val sb = StringBuilder()
        writeCanonical(value, sb)
        return sb.toString()
    }

    private fun writeCanonical(value: Any?, sb: StringBuilder) {
        when (value) {
            null, JSONObject.NULL -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int, is Long -> sb.append(value.toString())
            is Double -> {
                if (value.isNaN() || value.isInfinite()) sb.append("null")
                else if (value == Math.floor(value) && !value.isInfinite() && kotlin.math.abs(value) < 9.007199254740992E15) {
                    sb.append(value.toLong().toString())
                } else sb.append(value.toString())
            }
            is Float -> writeCanonical(value.toDouble(), sb)
            is Number -> sb.append(value.toString())
            is String -> writeString(value, sb)
            is JSONObject -> {
                sb.append('{')
                val keys = value.keys().asSequence().toList().sorted()
                for ((index, key) in keys.withIndex()) {
                    if (index > 0) sb.append(',')
                    writeString(key, sb)
                    sb.append(':')
                    writeCanonical(value.get(key), sb)
                }
                sb.append('}')
            }
            is JSONArray -> {
                sb.append('[')
                for (index in 0 until value.length()) {
                    if (index > 0) sb.append(',')
                    writeCanonical(value.get(index), sb)
                }
                sb.append(']')
            }
            is Map<*, *> -> {
                sb.append('{')
                val keys = value.keys.map { it.toString() }.sorted()
                for ((index, key) in keys.withIndex()) {
                    if (index > 0) sb.append(',')
                    writeString(key, sb)
                    sb.append(':')
                    writeCanonical(value[key], sb)
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                for ((index, item) in value.withIndex()) {
                    if (index > 0) sb.append(',')
                    writeCanonical(item, sb)
                }
                sb.append(']')
            }
            else -> writeString(value.toString(), sb)
        }
    }

    private fun writeString(text: String, sb: StringBuilder) {
        sb.append('"')
        for (ch in text) {
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch == '\b' -> sb.append("\\b")
                ch == '\u000C' -> sb.append("\\f")
                ch < ' ' -> sb.append("\\u%04x".format(ch.code))
                else -> sb.append(ch)
            }
        }
        sb.append('"')
    }

    /** 深度相等;整数与等值浮点视为相等(行值来自 SQLite,类型稳定)。 */
    fun equal(a: Any?, b: Any?): Boolean {
        val na = normalize(a)
        val nb = normalize(b)
        if (na == null || nb == null) return na == null && nb == null
        if (na is JSONObject && nb is JSONObject) {
            if (na.length() != nb.length()) return false
            for (key in na.keys()) {
                if (!nb.has(key) || !equal(na.get(key), nb.get(key))) return false
            }
            return true
        }
        if (na is JSONArray && nb is JSONArray) {
            if (na.length() != nb.length()) return false
            for (index in 0 until na.length()) {
                if (!equal(na.get(index), nb.get(index))) return false
            }
            return true
        }
        if (na is Number && nb is Number) return na.toLong() == nb.toLong() && na.toDouble() == nb.toDouble()
        return na == nb
    }

    private fun normalize(value: Any?): Any? = if (value == JSONObject.NULL) null else value

    fun optString(obj: JSONObject, key: String): String? =
        if (obj.has(key) && !obj.isNull(key)) obj.get(key).toString() else null

    fun optLong(obj: JSONObject, key: String): Long? = when {
        !obj.has(key) || obj.isNull(key) -> null
        else -> (obj.get(key) as? Number)?.toLong() ?: obj.get(key).toString().toLongOrNull()
    }

    /** SQL 值(Int/Long/Double/String/ByteArray/null) -> JSON 值。 */
    fun fromSql(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Int -> value
        is Long -> value
        is Short -> value.toInt()
        is Byte -> value.toInt()
        is Float -> value.toDouble()
        is Double -> value
        is String -> value
        is ByteArray -> JSONObject().put("\$blob", value.joinToString("") { "%02x".format(it) })
        is Boolean -> if (value) 1 else 0
        else -> value.toString()
    }

    /** JSON 值 -> SQL 绑定值。对象只认 $blob;数组不支持。 */
    fun toSql(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is Boolean -> if (value) 1L else 0L
        is Int -> value.toLong()
        is Long -> value
        is Double -> if (value == Math.floor(value) && kotlin.math.abs(value) < 9.007199254740992E15) value.toLong() else value
        is Float -> toSql(value.toDouble())
        is Number -> value.toLong()
        is String -> value
        is JSONObject -> {
            if (!value.has("\$blob")) throw IllegalArgumentException("unsupported object value in sync row")
            val hex = value.getString("\$blob")
            require(hex.length % 2 == 0) { "bad blob hex" }
            ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
        else -> throw IllegalArgumentException("unsupported value in sync row: ${value.javaClass}")
    }
}
