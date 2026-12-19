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

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Minimal protobuf wire-format encoder and bounds-checked decoder used for
 * Connect device registration (`PutState`) and cluster binary notifications.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun varint(field: Int, value: Long): ProtoWriter {
        tag(field, WIRE_VARINT)
        writeRawVarint(value)
        return this
    }

    fun bool(field: Int, value: Boolean): ProtoWriter = varint(field, if (value) 1L else 0L)

    fun string(field: Int, value: String?): ProtoWriter {
        if (value == null) return this
        return bytes(field, value.toByteArray(StandardCharsets.UTF_8))
    }

    fun bytes(field: Int, value: ByteArray?): ProtoWriter {
        if (value == null) return this
        tag(field, WIRE_LENGTH_DELIMITED)
        writeRawVarint(value.size.toLong())
        out.write(value, 0, value.size)
        return this
    }

    fun message(field: Int, value: ProtoWriter?): ProtoWriter =
        if (value == null) this else bytes(field, value.toByteArray())

    fun double(field: Int, value: Double): ProtoWriter {
        tag(field, WIRE_FIXED64)
        val bits = java.lang.Double.doubleToLongBits(value)
        for (i in 0 until 8) {
            out.write(((bits ushr (8 * i)) and 0xffL).toInt())
        }
        return this
    }

    fun entry(field: Int, key: String, value: String): ProtoWriter =
        message(field, ProtoWriter().string(1, key).string(2, value))

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, wireType: Int) {
        writeRawVarint((field.toLong() shl 3) or wireType.toLong())
    }

    private fun writeRawVarint(initial: Long) {
        var value = initial
        while ((value and 0x7fL.inv()) != 0L) {
            out.write(((value and 0x7fL) or 0x80L).toInt())
            value = value ushr 7
        }
        out.write(value.toInt())
    }

    companion object {
        const val WIRE_VARINT: Int = 0
        const val WIRE_FIXED64: Int = 1
        const val WIRE_LENGTH_DELIMITED: Int = 2
        const val WIRE_FIXED32: Int = 5
    }
}

sealed class WireField(val number: Int) {
    class Varint(number: Int, val value: Long) : WireField(number)

    class Bytes(number: Int, val value: ByteArray) : WireField(number) {
        fun utf8(): String = String(value, StandardCharsets.UTF_8)
    }
}

object ProtoReader {

    fun decodeFields(data: ByteArray?): List<WireField> {
        if (data == null || data.isEmpty()) return emptyList()
        val out = ArrayList<WireField>()
        var at = 0
        while (at < data.size) {
            val tagResult = readVarint(data, at) ?: break
            val key = tagResult.first
            at = tagResult.second
            val number = (key ushr 3).toInt()
            val wireType = (key and 7L).toInt()
            when (wireType) {
                ProtoWriter.WIRE_VARINT -> {
                    val valueResult = readVarint(data, at) ?: break
                    at = valueResult.second
                    out.add(WireField.Varint(number, valueResult.first))
                }
                ProtoWriter.WIRE_LENGTH_DELIMITED -> {
                    val lenResult = readVarint(data, at) ?: break
                    val length = lenResult.first
                    at = lenResult.second
                    if (length < 0 || length > data.size - at) break
                    val slice = data.copyOfRange(at, at + length.toInt())
                    at += length.toInt()
                    out.add(WireField.Bytes(number, slice))
                }
                ProtoWriter.WIRE_FIXED64 -> {
                    if (at + 8 > data.size) break
                    at += 8
                }
                ProtoWriter.WIRE_FIXED32 -> {
                    if (at + 4 > data.size) break
                    at += 4
                }
                else -> break
            }
        }
        return out
    }

    fun findBytes(data: ByteArray?, wantedField: Int): ByteArray? {
        if (data == null) return null
        for (field in decodeFields(data)) {
            if (field is WireField.Bytes && field.number == wantedField) {
                return field.value
            }
        }
        return null
    }

    fun findString(data: ByteArray?, wantedField: Int): String? =
        findBytes(data, wantedField)?.let { String(it, StandardCharsets.UTF_8) }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
        var at = start
        var value = 0L
        var shift = 0
        while (true) {
            if (at >= data.size || shift > 63) return null
            val b = data[at++].toInt() and 0xff
            value = value or ((b and 0x7f).toLong() shl shift)
            if ((b and 0x80) == 0) return value to at
            shift += 7
        }
    }
}
