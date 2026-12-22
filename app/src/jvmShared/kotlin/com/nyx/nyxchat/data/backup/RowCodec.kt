package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.utils.memberNames
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Base64

/**
 * The JSON of a `0x02` rows record: `{"t": table, "rows": [{column: value}]}`. A value is null, an
 * integer, a real, a string, or `{"b": base64}` for a BLOB. Columns are named, so a reader skips
 * the ones it does not know and fills the ones it lacks from the column defaults.
 */
internal object RowCodec {
    /** Reads the current row of [cursor] into a column-keyed map. */
    fun readRow(cursor: RawCursor): Map<String, Any?> {
        val row = LinkedHashMap<String, Any?>(cursor.columnCount)
        for (i in 0 until cursor.columnCount) {
            row[cursor.columnName(i)] = when (cursor.type(i)) {
                ColumnType.NULL -> null
                ColumnType.INTEGER -> cursor.long(i)
                ColumnType.FLOAT -> cursor.double(i)
                ColumnType.BLOB -> cursor.blob(i)
                ColumnType.TEXT -> cursor.text(i)
            }
        }
        return row
    }

    /** The JSON object of one row, and an estimate of its size in bytes. */
    fun encodeRow(row: Map<String, Any?>): JSONObject {
        val json = JSONObject()
        for ((column, value) in row) {
            when (value) {
                null -> json.put(column, JSONObject.NULL)
                is ByteArray -> json.put(column, JSONObject().put("b", Base64.getEncoder().encodeToString(value)))
                is Long, is Int -> json.put(column, (value as Number).toLong())
                is Double -> json.put(column, value)
                else -> json.put(column, value.toString())
            }
        }
        return json
    }

    fun encodeRecord(table: String, rows: JSONArray): ByteArray = JSONObject().put("t", table).put("rows", rows).toString().toByteArray(Charsets.UTF_8)

    class Decoded(val table: String, val rows: List<Map<String, Any?>>)

    /** @throws ArchiveCorruptException when the payload is not a rows record */
    fun decodeRecord(payload: ByteArray): Decoded = try {
        val json = JSONObject(payload.toString(Charsets.UTF_8))
        val table = json.getString("t")
        val array = json.getJSONArray("rows")
        val rows = ArrayList<Map<String, Any?>>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val row = LinkedHashMap<String, Any?>()
            for (column in obj.memberNames()) row[column] = decodeValue(obj.get(column))
            rows += row
        }
        Decoded(table, rows)
    } catch (e: JSONException) {
        throw ArchiveCorruptException("A rows record is not readable", e)
    } catch (e: IllegalArgumentException) {
        throw ArchiveCorruptException("A blob is not base64", e)
    }

    private fun decodeValue(value: Any): Any? = when (value) {
        JSONObject.NULL -> null
        is JSONObject -> Base64.getDecoder().decode(value.getString("b").filterNot { it in LINE_WHITESPACE })
        is Int -> value.toLong()
        is Long -> value
        is Double -> value
        is String -> value
        else -> throw ArchiveCorruptException("Unexpected value type")
    }

    /** The only bytes skipped, line wrapping and spaces. The Android decoder skipped every byte outside the alphabet; refusing the rest is deliberate. Its encoder in `NO_WRAP` mode wrote none. */
    private const val LINE_WHITESPACE = " \t\r\n"
}
