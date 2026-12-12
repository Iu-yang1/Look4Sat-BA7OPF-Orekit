/*
 * Look4Sat. Amateur radio satellite tracker and pass predictor.
 * Copyright (C) 2019-2026 Arty Bishop and contributors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.rtbishop.look4sat.core.domain.utility

import com.rtbishop.look4sat.core.domain.model.SatRadio
import com.rtbishop.look4sat.core.domain.predict.OrbitalData
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.InputStream
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

class DataParser(private val dispatcher: CoroutineDispatcher) {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val ommEpochPattern = Regex(
        """(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})?"""
    )

    private fun ommEpoch(timestamp: String): Double {
        val match = ommEpochPattern.matchEntire(timestamp) ?: error("Invalid OMM epoch")
        val zone = match.groupValues[8]
        val offsetMinutes = if (zone.isEmpty() || zone == "Z") 0 else {
            val hours = zone.substring(1, 3).toInt()
            val minutes = zone.substring(4, 6).toInt()
            require(hours in 0..18 && minutes in 0..59 && (hours < 18 || minutes == 0))
            (hours * 60 + minutes) * if (zone.startsWith('-')) -1 else 1
        }
        val utc = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear()
            isLenient = false
            set(match.groupValues[1].toInt(), match.groupValues[2].toInt() - 1,
                match.groupValues[3].toInt(), match.groupValues[4].toInt(),
                match.groupValues[5].toInt(), match.groupValues[6].toInt())
            timeInMillis -= offsetMinutes * 60_000L
        }
        val year = utc.get(Calendar.YEAR)
        require(year in 1957..2056) // YYDDD epoch convention.
        val fraction = match.groupValues[7].toDoubleOrNull() ?: 0.0
        val seconds = utc.get(Calendar.HOUR_OF_DAY) * 3600 + utc.get(Calendar.MINUTE) * 60 +
            utc.get(Calendar.SECOND) + fraction
        return (year % 100) * 1000 + utc.get(Calendar.DAY_OF_YEAR) + seconds / 86_400.0
    }

    suspend fun parseCSVStream(stream: InputStream): List<OrbitalData> = withContext(dispatcher) {
        stream.bufferedReader().useLines { lines ->
            lines.drop(1).mapNotNull { parseCSV(it.split(",")) }.toList()
        }
    }

    suspend fun parseTLEStream(stream: InputStream): List<OrbitalData> = withContext(dispatcher) {
        stream.bufferedReader().use { reader ->
            reader.readLines()
                .chunked(3)
                .filter { it.size == 3 && it[1].startsWith("1") && it[2].startsWith("2") }
                .mapNotNull { parseTLE(it) }
        }
    }

    /** Flat CCSDS OMM JSON (SatNOGS orbital API, CelesTrak GP JSON). */
    suspend fun parseOmmJsonStream(stream: InputStream): List<OrbitalData> = withContext(dispatcher) {
        val root = runCatching {
            json.parseToJsonElement(stream.bufferedReader().readText().removePrefix("\uFEFF"))
        }.getOrNull()
        when (root) {
            is JsonArray -> root.mapNotNull { (it as? JsonObject)?.let(::parseOmm) }
            is JsonObject -> listOfNotNull(parseOmm(root))
            else -> emptyList()
        }
    }

    private fun parseOmm(row: JsonObject): OrbitalData? = runCatching {
        fun field(key: String): String =
            (row[key] as? JsonPrimitive)?.content ?: error("Missing OMM field: $key")
        fun number(key: String): Double = field(key).toDouble().also { require(it.isFinite()) }
        val catnum = field("NORAD_CAT_ID").toInt().also { require(it > 0) }
        OrbitalData(
            name = field("OBJECT_NAME").trim().removePrefix("0 ").also {
                require(it.isNotBlank() && it != "null")
            },
            epoch = ommEpoch(field("EPOCH")),
            meanmo = number("MEAN_MOTION").also { require(it > 0) },
            eccn = number("ECCENTRICITY").also { require(it >= 0 && it < 1) },
            incl = number("INCLINATION").also { require(it in 0.0..180.0) },
            raan = number("RA_OF_ASC_NODE"),
            argper = number("ARG_OF_PERICENTER"),
            meanan = number("MEAN_ANOMALY"),
            catnum = catnum,
            bstar = number("BSTAR"),
            ndot = number("MEAN_MOTION_DOT")
        )
    }.onFailure { println("OMM JSON parsing exception: $it") }.getOrNull()

    suspend fun parseJSONStream(stream: InputStream, activeOnly: Boolean = false): List<SatRadio> = withContext(dispatcher) {
        stream.bufferedReader().use { reader ->
            runCatching {
                val root = json.parseToJsonElement(reader.readText())
                (root as? JsonArray)?.mapNotNull { element ->
                    if (activeOnly && ((element as? JsonObject)?.get("status") as? JsonPrimitive)?.content != "active") {
                        return@mapNotNull null
                    }
                    runCatching { json.decodeFromJsonElement<SatRadio>(element) }
                        .onFailure { println("JSON parsing exception: $it") }
                        .getOrNull()
                } ?: emptyList()
            }.getOrDefault(emptyList())
        }
    }

    private fun parseCSV(values: List<String>): OrbitalData? = runCatching {
        val name = values[0]
        val timestamp = values[2]
        val year = timestamp.substring(0, 4)
        val month = timestamp.substring(5, 7).toInt()
        val dayOfMonth = timestamp.substring(8, 10).toInt()
        val dayInt = getDayOfYear(year.toInt(), month, dayOfMonth)
        val day = dayInt.toString().padStart(3, '0')
        val hour = timestamp.substring(11, 13).toInt() * 3600000
        val min = timestamp.substring(14, 16).toInt() * 60000
        val sec = timestamp.substring(17, 19).toInt() * 1000
        val ms = timestamp.substring(20, 26).toInt() / 1000.0
        val frac = ((hour + min + sec + ms) / 86400000.0).toString().substring(1)
        val epoch = "${year.substring(2)}$day$frac".toDouble()
        OrbitalData(
            name = name,
            epoch = epoch,
            meanmo = values[3].toDouble(),
            eccn = values[4].toDouble(),
            incl = values[5].toDouble(),
            raan = values[6].toDouble(),
            argper = values[7].toDouble(),
            meanan = values[8].toDouble(),
            catnum = values[11].toInt(),
            bstar = values[14].toDouble(),
            ndot = values[15].toDouble()
        )
    }.onFailure { println("CSV parsing exception: $it") }.getOrNull()

    private fun parseTLE(tle: List<String>): OrbitalData? = runCatching {
        val line1 = tle[1]
        val line2 = tle[2]
        val catnum = parseTleCatalogNumber(line1.substring(2, 7))
        require(catnum == parseTleCatalogNumber(line2.substring(2, 7))) {
            "TLE catalog numbers do not match"
        }
        OrbitalData(
            name = tle[0].trim().removePrefix("0 "),
            epoch = line1.substring(18, 32).toDouble(),
            meanmo = line2.substring(52, 63).toDouble(),
            eccn = line2.substring(26, 33).toDouble() / 1e7,
            incl = line2.substring(8, 16).toDouble(),
            raan = line2.substring(17, 25).toDouble(),
            argper = line2.substring(34, 42).toDouble(),
            meanan = line2.substring(43, 51).toDouble(),
            catnum = catnum,
            bstar = parseTleExponent(line1.substring(53, 61)),
            ndot = line1.substring(33, 43).trim().toDouble()
        )
    }.onFailure { println("TLE parsing exception: $it") }.getOrNull()

    private fun parseTleExponent(field: String): Double {
        require(field.length == 8)
        require(field[0] == ' ' || field[0] == '+' || field[0] == '-')
        require(field.substring(1, 6).all(Char::isDigit))
        require(field[6] == '+' || field[6] == '-')
        require(field[7].isDigit())
        val mantissaSign = if (field[0] == '-') "-" else ""
        return "${mantissaSign}0.${field.substring(1, 6)}E${field.substring(6)}".toDouble()
    }

    /** Decode the five-column TLE catalog field, including Space-Track Alpha-5.
     * A=10, B=11, ..., Z=33; I and O are excluded. The suffix is four decimal digits.
     * Internally all catalogs (including numeric OMM/CSV) use the same Int identifier.
     */
    private fun parseTleCatalogNumber(field: String): Int {
        val value = field.trim()
        require(value.isNotEmpty()) { "Empty TLE catalog number" }
        if (value.all { it in '0'..'9' }) return value.toInt()

        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        require(value.length == 5 && value.substring(1).all { it in '0'..'9' }) {
            "Invalid Alpha-5 catalog number: $value"
        }
        val prefix = alphabet.indexOf(value[0])
        require(prefix >= 0) { "Invalid Alpha-5 prefix: $value" }
        return (prefix + 10) * 10_000 + value.substring(1).toInt()
    }

    fun isLeapYear(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

    fun getDayOfYear(year: Int, month: Int, dayOfMonth: Int): Int {
        val daysInMonth = intArrayOf(31, if (isLeapYear(year)) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        return daysInMonth.take(month - 1).sum() + dayOfMonth
    }
}
