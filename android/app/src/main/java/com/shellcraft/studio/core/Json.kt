package com.shellcraft.studio.core

import android.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/** A file written into JSON as a base64 string, without holding either in memory. */
class Embedded(val file: File)

/**
 * Reads JSON into maps, lists, strings, Long, Double, Boolean and null.
 *
 * Projects carry whole photos as base64 strings, so a string under one of the [spill] keys is decoded
 * straight into a file from [newFile] and comes back as that File (or null if it isn't valid base64).
 */
class JsonReader(input: InputStream, private val spill: Set<String> = emptySet(), private val newFile: () -> File = { error("unused") }) {
    private val src = BufferedInputStream(input, 1 shl 16)
    private var cur = src.read()

    private fun next(): Int = cur.also { cur = src.read() }
    private fun bad(): Nothing = throw IOException("Not valid JSON")

    private fun skipSpace() {
        while (cur == ' '.code || cur == '\n'.code || cur == '\r'.code || cur == '\t'.code) next()
    }

    fun read(): Any? = value(null, 0).also { skipSpace(); if (cur != -1) bad() }

    private fun value(key: String?, depth: Int): Any? {
        if (depth > 64) bad()
        skipSpace()
        return when (cur) {
            '{'.code -> obj(depth)
            '['.code -> array(depth)
            '"'.code -> { next(); if (key in spill) base64File() else string() }
            else -> word()
        }
    }

    private fun array(depth: Int): List<Any?> {
        next()
        val out = ArrayList<Any?>()
        skipSpace()
        if (cur == ']'.code) { next(); return out }
        while (true) {
            out += value(null, depth + 1)
            skipSpace()
            when (next()) { ','.code -> {} ; ']'.code -> return out; else -> bad() }
        }
    }

    private fun obj(depth: Int): Map<String, Any?> {
        next()
        val out = LinkedHashMap<String, Any?>()
        skipSpace()
        if (cur == '}'.code) { next(); return out }
        while (true) {
            skipSpace()
            if (next() != '"'.code) bad()
            val k = string()
            skipSpace()
            if (next() != ':'.code) bad()
            out[k] = value(k, depth + 1)
            skipSpace()
            when (next()) { ','.code -> {} ; '}'.code -> return out; else -> bad() }
        }
    }

    private fun word(): Any? {
        val sb = StringBuilder()
        while (cur != -1 && (cur.toChar().isLetterOrDigit() || cur == '-'.code || cur == '+'.code || cur == '.'.code)) sb.append(next().toChar())
        return when (val s = sb.toString()) {
            "true" -> true
            "false" -> false
            "null" -> null
            else -> s.toLongOrNull() ?: s.toDoubleOrNull() ?: bad()
        }
    }

    private fun escape(): Char = when (val c = next()) {
        'n'.code -> '\n'
        't'.code -> '\t'
        'r'.code -> '\r'
        'b'.code -> '\b'
        'f'.code -> '\u000c'
        'u'.code -> {
            var v = 0
            repeat(4) { v = v * 16 + Character.digit(next(), 16).also { d -> if (d < 0) bad() } }
            v.toChar()
        }
        -1 -> bad()
        else -> c.toChar()
    }

    private fun string(): String {
        val sb = StringBuilder()
        val bytes = ByteArrayOutputStream()
        fun flush() { if (bytes.size() > 0) { sb.append(bytes.toString("UTF-8")); bytes.reset() } }
        while (true) when (val c = next()) {
            -1 -> bad()
            '"'.code -> { flush(); return sb.toString() }
            '\\'.code -> { flush(); sb.append(escape()) }
            else -> bytes.write(c)
        }
    }

    private fun base64File(): File? {
        val file = newFile()
        var ok = true
        file.outputStream().buffered().use { out ->
            val chunk = ByteArray(4 * 4096)
            var n = 0
            fun flush() {
                if (n == 0 || !ok) return
                try { out.write(Base64.decode(chunk, 0, n, Base64.DEFAULT)) } catch (e: IllegalArgumentException) { ok = false }
                n = 0
            }
            while (true) {
                var c = next()
                if (c == -1) bad()
                if (c == '"'.code) break
                if (c == '\\'.code) c = escape().code
                if (c <= ' '.code) continue
                chunk[n++] = c.toByte()
                if (n == chunk.size) flush()
            }
            flush()
        }
        if (!ok || file.length() == 0L) { file.delete(); return null }
        return file
    }
}

/** Writes the values [JsonReader] makes, plus [Embedded] files. */
class JsonWriter(private val out: OutputStream) {
    private fun raw(s: String) = out.write(s.toByteArray())

    fun write(v: Any?) {
        when (v) {
            null -> raw("null")
            is Map<*, *> -> {
                raw("{")
                v.entries.forEachIndexed { i, (k, x) -> if (i > 0) raw(","); string(k.toString()); raw(":"); write(x) }
                raw("}")
            }
            is List<*> -> { raw("["); v.forEachIndexed { i, x -> if (i > 0) raw(","); write(x) }; raw("]") }
            is Double -> raw(if (v.isFinite()) v.toString() else "0.0")
            is Number, is Boolean -> raw(v.toString())
            is Embedded -> { raw("\""); base64(v.file, out); raw("\"") }
            else -> string(v.toString())
        }
    }

    private fun string(s: String) {
        val sb = StringBuilder(s.length + 2).append('"')
        for (c in s) when {
            c == '"' || c == '\\' -> sb.append('\\').append(c)
            c < ' ' -> sb.append(String.format(Locale.ROOT, "\\u%04x", c.code))
            else -> sb.append(c)
        }
        raw(sb.append('"').toString())
    }
}

/** Write a file as base64 text. */
fun base64(file: File, out: OutputStream) {
    val buf = ByteArray(3 * 8192)
    file.inputStream().use { src ->
        while (true) {
            var n = 0
            while (n < buf.size) { val r = src.read(buf, n, buf.size - n); if (r < 0) break; n += r }
            if (n == 0) break
            out.write(Base64.encode(buf, 0, n, Base64.NO_WRAP))
            if (n < buf.size) break
        }
    }
}

// Lenient access to parsed values.
@Suppress("UNCHECKED_CAST")
fun Any?.obj(): Map<String, Any?> = this as? Map<String, Any?> ?: emptyMap()
fun Any?.list(): List<Any?> = this as? List<Any?> ?: emptyList()
fun Map<String, Any?>.num(key: String, default: Double): Double = (this[key] as? Number)?.toDouble() ?: default
fun Map<String, Any?>.int(key: String, default: Int): Int = (this[key] as? Number)?.toInt() ?: default
fun Map<String, Any?>.bool(key: String, default: Boolean): Boolean = this[key] as? Boolean ?: default
fun Map<String, Any?>.str(key: String, default: String = ""): String = this[key] as? String ?: default
