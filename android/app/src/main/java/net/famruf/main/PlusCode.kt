package net.famruf.main

import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Open Location Code („Plus Code“), as used by Google Maps: encodes a
 * position as e.g. „9F4MGCH7+2V“. Pure logic, no network. 11 digits
 * ≈ 3 × 3 m (the default here), 10 digits ≈ 14 × 14 m.
 * Reference: github.com/google/open-location-code (Apache 2.0).
 */
object PlusCode {
    private const val ALPHABET = "23456789CFGHJMPQRVWX"
    private const val PAIR_PRECISION = 8000L          // 20^3: 5 pairs
    private const val GRID_ROWS = 5L
    private const val GRID_COLS = 4L

    fun encode(latitude: Double, longitude: Double, length: Int = 11): String {
        require(length == 10 || length == 11) { "length 10 or 11" }
        val latP = PAIR_PRECISION * GRID_ROWS        // 1/40000 degree
        val lngP = PAIR_PRECISION * GRID_COLS        // 1/32000 degree
        var lat = latitude.coerceIn(-90.0, 90.0) + 90
        var lng = ((longitude + 180) % 360 + 360) % 360
        var latVal = floor(((lat * latP) * 1e6).roundToLong() / 1e6).toLong()
        var lngVal = floor(((lng * lngP) * 1e6).roundToLong() / 1e6).toLong()
        if (latVal >= 180 * latP) latVal = 180 * latP - 1   // the north pole
        val sb = StringBuilder()
        // Grid digit (11th), least significant first.
        val grid = ((latVal % GRID_ROWS) * GRID_COLS + (lngVal % GRID_COLS)).toInt()
        latVal /= GRID_ROWS
        lngVal /= GRID_COLS
        val pairs = CharArray(10)
        for (i in 4 downTo 0) {
            pairs[i * 2 + 1] = ALPHABET[(lngVal % 20).toInt()]
            pairs[i * 2] = ALPHABET[(latVal % 20).toInt()]
            latVal /= 20
            lngVal /= 20
        }
        sb.append(pairs, 0, 8).append('+').append(pairs, 8, 2)
        if (length == 11) sb.append(ALPHABET[grid])
        return sb.toString()
    }
}
