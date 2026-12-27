package com.mahmoudadel.masmirror.phone

import java.io.ByteArrayOutputStream

/**
 * Minimal protobuf encoder/decoder. The two protocols we speak (Google TV pairing "polo"
 * and the Android TV remote protocol) need a handful of small messages, so a few dozen
 * lines of wire format beat a code-generation step in the build.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream(64)

    fun varint(value: Long) {
        var v = value
        while (true) {
            if (v and 0x7FL.inv() == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())

    fun int(field: Int, value: Int) {
        tag(field, 0)
        varint(value.toLong() and 0xFFFFFFFFL)
    }

    fun bool(field: Int, value: Boolean) = int(field, if (value) 1 else 0)

    fun bytes(field: Int, value: ByteArray) {
        tag(field, 2)
        varint(value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun message(field: Int, body: ProtoWriter.() -> Unit) {
        val nested = ProtoWriter()
        nested.body()
        bytes(field, nested.toByteArray())
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

class ProtoReader(private val data: ByteArray) {
    private val fields = LinkedHashMap<Int, MutableList<Any>>()

    init {
        parse()
    }

    private fun parse() {
        var i = 0
        while (i < data.size) {
            val tagValue = readVarint(data, i) ?: return
            var pos = tagValue.second
            val field = (tagValue.first ushr 3).toInt()
            val wire = (tagValue.first and 7L).toInt()
            when (wire) {
                0 -> {
                    val v = readVarint(data, pos) ?: return
                    pos = v.second
                    fields.getOrPut(field) { mutableListOf() }.add(v.first)
                }
                2 -> {
                    val lenValue = readVarint(data, pos) ?: return
                    pos = lenValue.second
                    val len = lenValue.first.toInt()
                    if (len < 0 || pos + len > data.size) return
                    fields.getOrPut(field) { mutableListOf() }.add(data.copyOfRange(pos, pos + len))
                    pos += len
                }
                1 -> {
                    if (pos + 8 > data.size) return
                    pos += 8
                }
                5 -> {
                    if (pos + 4 > data.size) return
                    pos += 4
                }
                else -> return
            }
            i = pos
        }
    }

    private fun readVarint(buf: ByteArray, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var i = start
        while (i < buf.size) {
            val b = buf[i].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            i++
            if (b and 0x80 == 0) return result to i
            shift += 7
            if (shift > 63) return null
        }
        return null
    }

    fun has(field: Int): Boolean = fields.containsKey(field)

    fun int(field: Int, fallback: Int = 0): Int {
        val v = fields[field]?.lastOrNull() as? Long ?: return fallback
        return v.toInt()
    }

    fun bool(field: Int): Boolean = int(field, 0) != 0

    fun bytes(field: Int): ByteArray? = fields[field]?.lastOrNull() as? ByteArray

    fun string(field: Int): String? = bytes(field)?.toString(Charsets.UTF_8)
}

/** Frames protobuf messages with a varint length prefix, as both TV protocols do. */
object ProtoFraming {
    fun frame(payload: ByteArray): ByteArray {
        val header = ProtoWriter()
        header.varint(payload.size.toLong())
        return header.toByteArray() + payload
    }
}
