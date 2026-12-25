package com.soham.pixelweather.engine

import kotlin.math.*

enum class WeatherCondition(val key: String) {
    CLEAR("clear"),
    PARTLY_CLOUDY("partly-cloudy"),
    CLOUDY("cloudy"),
    RAIN("rain"),
    STORM("storm"),
    SNOW("snow"),
    WIND("wind"),
    FOG("fog");

    companion object {
        fun fromKey(k: String?): WeatherCondition =
            entries.firstOrNull { it.key == k } ?: CLEAR
    }
}

data class PixelWeatherHour(
    val temp: Double,
    val condition: WeatherCondition = WeatherCondition.CLEAR,
    val intensity: Double? = null,
    val label: String? = null,
    val windKmh: Double = 0.0,
    val weatherCode: Int = 0,
    val feelsLike: Double = temp,
    val humidity: Int = 0,
    val precipProb: Int = 0
)

data class Levels(
    val storm: Double = 0.0,
    val rain: Double = 0.0,
    val bolt: Double = 0.0,
    val snow: Double = 0.0,
    val fog: Double = 0.0,
    val wind: Double = 0.0
)

data class Body(val x: Double, val y: Double, val up: Boolean)

data class SceneState(
    val h: Double,
    val t: Double = 0.0,
    val rainT: Double = 0.0,
    val flash: Double = 0.0,
    val bolt: Boolean = false
)

object PixelWeatherEngine {

    const val K = 2
    const val UNITS = 138
    const val SHORE = 71
    const val CW = UNITS * K      // 276
    const val SH = 108 * K        // 216
    const val CH = 142 * K        // 284
    const val WATER = SHORE * K   // 142

    // Strip and numerals constants (in cells)
    const val TICK0 = 10 * K
    const val PITCH = 5 * K
    const val BAR = 3 * K
    const val TICK_BASE = 132 * K + 1
    const val THUMB_Y = 124 * K
    const val NUM_X = 79 * K
    const val NUM_Y = 8 * K
    const val NUM_STEP = 20 * K
    const val NUM_ROLL = 37 * K
    const val DROP = K
    const val FEATHER = 5 * K

    fun hourToCell(h: Double): Double = TICK0 + BAR / 2.0 + h * PITCH

    /* ---- Small math ---- */
    fun clamp(v: Double, a: Double = 0.0, b: Double = 1.0): Double = min(b, max(a, v))
    fun clampInt(v: Int, a: Int, b: Int): Int = min(b, max(a, v))
    fun lerp(a: Double, b: Double, t: Double): Double = a + (b - a) * t
    fun smooth(a: Double, b: Double, v: Double): Double {
        if (b == a) return if (v >= b) 1.0 else 0.0
        val t = clamp((v - a) / (b - a), 0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

    private fun unit(cell: Int): Double = (cell + 0.5) / K - 0.5

    // 8x8 Bayer ordered dither matrix
    private val BAYER: FloatArray = FloatArray(64) { i ->
        val x = i and 7
        val y = i shr 3
        var v = 0
        for (bit in 0 until 3) {
            val bx = (x shr bit) and 1
            val by = (y shr bit) and 1
            val q = if (by != 0) (if (bx != 0) 1 else 3) else (if (bx != 0) 2 else 0)
            v = v * 4 + q
        }
        ((v + 0.5) / 64.0).toFloat()
    }

    fun screen(x: Int, y: Int): Double = BAYER[((y and 7) shl 3) or (x and 7)].toDouble()

    /** Fast 8x8 Bayer lookup used by the 30–60 FPS colorize path. */
    fun screenFast(x: Int, y: Int): Float = BAYER[((y and 7) shl 3) or (x and 7)]

    private class Mulberry32(seed: Int) {
        private var a: Int = seed
        fun next(): Double {
            a = a + 0x6d2b79f5
            var t = (a xor (a ushr 15)) * (1 or a)
            t = (t + (t xor (t ushr 7)) * (61 or t)) xor t
            val u = (t xor (t ushr 14)).toLong() and 0xFFFFFFFFL
            return u.toDouble() / 4294967296.0
        }
    }

    private fun hash(x: Int, y: Int): Double {
        var h = x * 374761393 + y * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        val u = (h xor (h ushr 16)).toLong() and 0xFFFFFFFFL
        return u.toDouble() / 4294967296.0
    }

    private fun noise(x: Double, y: Double): Double {
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        val u = smooth(0.0, 1.0, x - xi)
        val v = smooth(0.0, 1.0, y - yi)
        return lerp(
            lerp(hash(xi, yi), hash(xi + 1, yi), u),
            lerp(hash(xi, yi + 1), hash(xi + 1, yi + 1), u),
            v
        )
    }

    private fun fbm(x: Double, y: Double): Double =
        noise(x, y) * 0.55 + noise(x * 2.1, y * 2.1) * 0.3 + noise(x * 4.3, y * 4.3) * 0.15

    private fun ridge(p: DoubleArray): (Double) -> Double = { x ->
        var i = 0
        while (i < p.size - 4 && x > p[i + 2]) i += 2
        val x0 = p[i]
        val x1 = p[i + 2]
        val k = smooth(x0, x1, x) * 0.35 + clamp((x - x0) / (x1 - x0), 0.0, 1.0) * 0.65
        lerp(p[i + 1], p[i + 3], k)
    }

    private fun keyed(p: DoubleArray): (Double) -> Double = { x ->
        var out = p[p.size - 1]
        var i = 0
        while (i < p.size - 2) {
            if (x <= p[i + 2]) {
                out = lerp(p[i + 1], p[i + 3], smooth(p[i], p[i + 2], x))
                break
            }
            i += 2
        }
        out
    }

    /* ---- OKLab Inks ---- */
    data class Inks(
        val lab: Array<DoubleArray>,   // 5 OKLab triples
        val argb: IntArray,            // 6 ARGB colors (4 inks + ground + shadow)
        val tone: DoubleArray          // 11 tone floats
    )

    data class Stop(val h: Double, val inks: Inks)

    data class Palette(
        val a: IntArray,
        val b: IntArray,
        val wave: Double,
        val mix: IntArray,
        val tone: DoubleArray
    )

    private fun toLinear(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun toGamma(c: Double): Double =
        if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1.0 / 2.4) - 0.055

    private fun hexToLab(hex: String): DoubleArray {
        val r = toLinear(hex.substring(0, 2).toInt(16) / 255.0)
        val g = toLinear(hex.substring(2, 4).toInt(16) / 255.0)
        val b = toLinear(hex.substring(4, 6).toInt(16) / 255.0)
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return doubleArrayOf(
            0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s
        )
    }

    private fun labToArgb(lab: DoubleArray, alpha: Int = 255): Int {
        val L = lab[0]; val a = lab[1]; val b = lab[2]
        val l = (L + 0.3963377774 * a + 0.2158037573 * b).let { it * it * it }
        val m = (L - 0.1055613458 * a - 0.0638541728 * b).let { it * it * it }
        val s = (L - 0.0894841775 * a - 1.291485548 * b).let { it * it * it }
        val r = (255.0 * clamp(toGamma(clamp(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s)))).roundToInt()
        val g = (255.0 * clamp(toGamma(clamp(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s)))).roundToInt()
        val bl = (255.0 * clamp(toGamma(clamp(-0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s)))).roundToInt()
        return ((alpha and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (bl and 0xFF)
    }

    private fun mixLab(a: DoubleArray, b: DoubleArray, t: Double): DoubleArray =
        doubleArrayOf(lerp(a[0], b[0], t), lerp(a[1], b[1], t), lerp(a[2], b[2], t))

    private fun inks(hexes: String, vararg tone: Double): Inks {
        val lab = hexes.split(" ").map { hexToLab(it) }.toTypedArray()
        val ground = lab[4]
        val light = ground[0] > 0.5
        val shadow = mixLab(ground, lab[if (light) 1 else 0], if (light) 0.26 else 0.6)
        val argb = IntArray(6) { idx ->
            if (idx < 5) labToArgb(lab[idx]) else labToArgb(shadow)
        }
        return Inks(lab, argb, tone)
    }

    private const val NIGHT_HEX = "0a1526 17375a 5b8fa8 f7e6b4 14293f"

    private val CLEAR_DAY: List<Pair<Double, Inks>> = listOf(
        0.0 to inks(NIGHT_HEX, 0.04, 1.95, 1.75, 0.62, 0.0, 0.06, 0.0, 10.0, 1.1, 1.4, 1.0),
        4.2 to inks("0c1a30 1b4268 6a9db3 f8e4b9 1b3850", 0.2, 2.0, 1.6, 0.6, 0.03, 0.1, 0.2, 12.0, 1.3, 1.7, 1.0),
        5.6 to inks("14233c 2f5d7e e79a86 ffe2bb 6f8796", 0.75, 2.15, 1.6, 0.46, 0.05, 0.2, 0.8, 14.0, 1.7, 2.1, 0.8),
        7.0 to inks("26304a c5545a f9a47c ffeac4 f5cba9", 1.0, 2.3, 1.5, 0.68, 0.1, 0.2, 0.9, 10.0, 2.5, 2.6, 1.1),
        8.2 to inks("1c4049 4f9585 f5c389 fff1cb f3dcb0", 1.0, 2.45, 1.45, 0.78, 0.1, 0.24, 0.9, 11.0, 2.7, 2.7, 1.0),
        9.6 to inks("133e49 168a94 86cfc2 fff2ce f0e4ba", 1.0, 2.5, 1.5, 0.95, 0.1, 0.22, 0.8, 10.0, 3.0, 2.7, 1.0),
        12.0 to inks("10394c 1576a8 78c4cb fff6da ebe2c0", 1.0, 2.4, 1.6, 1.0, 0.05, 0.15, 0.75, 9.0, 3.1, 2.6, 0.9),
        15.2 to inks("15414c 1c7f93 8accbd fff3cf ede3bb", 1.0, 2.45, 1.55, 0.95, 0.08, 0.2, 0.8, 10.0, 3.0, 2.6, 1.0),
        17.7 to inks("1a3138 2c7a74 ecb559 fff1c0 efcf93", 1.0, 2.4, 1.3, 0.75, 0.05, 0.15, 0.9, 12.0, 2.5, 2.4, 1.1),
        19.0 to inks("2b1a20 a9372b f3923a ffe196 f1b871", 1.0, 2.3, 1.3, 0.56, 0.0, 0.12, 1.0, 12.0, 2.3, 2.4, 1.2),
        20.3 to inks("141c2e 30506f e07a66 ffd9a2 c98873", 0.7, 2.35, 1.7, 0.42, 0.0, 0.08, 0.6, 14.0, 1.6, 2.0, 0.9),
        21.5 to inks("0b1628 193b60 5f94ad f9e6b2 172e47", 0.08, 2.0, 1.75, 0.62, 0.0, 0.06, 0.0, 10.0, 1.2, 1.5, 1.0),
        24.0 to inks(NIGHT_HEX, 0.04, 1.95, 1.75, 0.62, 0.0, 0.06, 0.0, 10.0, 1.1, 1.4, 1.0)
    )

    private val OVERCAST = inks("17394a 2b7293 86b9bb fbf0d4 d9d5b9", 1.0, 2.3, 1.5, 0.92, 0.05, 0.2, 0.7, 10.0, 2.8, 2.5, 0.8)
    private val WET = inks("13222b 35575f 82a39b eae7c8 93a79c", 0.8, 1.92, 1.0, 0.66, 0.05, 0.3, 0.3, 10.0, 1.9, 2.0, 0.3)
    private val DRYING = inks("14272c 36625e 9bae86 f3eabd aeb78f", 0.85, 2.3, 1.0, 0.72, 0.05, 0.25, 0.5, 12.0, 2.0, 2.0, 0.5)
    private val SNOWY = inks("1a2c40 4b6d8c a9c4d3 fbf8ee cddae2", 0.8, 2.1, 1.1, 0.8, 0.12, 0.3, 0.3, 10.0, 2.2, 2.4, 0.3)
    private val FOGGY = inks("22313a 5a757f b3c1bd f4f0df c8cfc8", 0.9, 2.2, 1.1, 0.7, 0.12, 0.4, 0.3, 12.0, 2.2, 2.4, 0.3)

    /* ---- Day curves ---- */
    fun levelsOf(hour: PixelWeatherHour): Levels {
        val c = hour.condition
        val i = clamp(hour.intensity ?: if (c == WeatherCondition.RAIN || c == WeatherCondition.SNOW) 0.75 else 1.0)
        return when (c) {
            WeatherCondition.PARTLY_CLOUDY -> Levels(storm = 0.18 * i)
            WeatherCondition.CLOUDY -> Levels(storm = 0.82 * i)
            WeatherCondition.RAIN -> Levels(storm = lerp(0.75, 1.0, i), rain = i)
            WeatherCondition.STORM -> Levels(storm = 1.0, rain = i, bolt = 1.0)
            WeatherCondition.SNOW -> Levels(storm = lerp(0.6, 0.9, i), snow = i)
            WeatherCondition.FOG -> Levels(fog = i)
            WeatherCondition.WIND -> Levels(storm = 0.12 * i, wind = i)
            WeatherCondition.CLEAR -> Levels()
        }
    }

    class PixelWeatherDay(
        val hours: List<PixelWeatherHour>,
        val sunrise: Double,
        val sunset: Double,
        val unitIsFahrenheit: Boolean
    ) {
        val last: Int = hours.size - 1
        val bars: Int = min(24, hours.size)
        private val hourLevels: List<Levels> = hours.map { levelsOf(it) }
        private val lowTemp: Double = hours.minOf { it.temp }
        private val tempRange: Double = max(if (unitIsFahrenheit) 25.2 else 14.0, hours.maxOf { it.temp } - lowTemp)
        private val marks = arrayOf(
            doubleArrayOf(0.0, 0.0),
            doubleArrayOf(sunrise, 6.0),
            doubleArrayOf(sunset, 20.0 + 2.0 / 60.0),
            doubleArrayOf(24.0, 24.0)
        )

        val stops: List<Stop> = buildStops()

        private fun span(h: Double): Triple<Int, Int, Double> {
            val a = clampInt(floor(h).toInt(), 0, max(0, last - 1))
            val b = min(last, a + 1)
            val f = clamp(h - a, 0.0, 1.0)
            return Triple(a, b, f)
        }

        fun temp(h: Double): Double {
            val (a, b, f) = span(h)
            return lerp(hours[a].temp, hours[b].temp, f)
        }

        fun levels(h: Double): Levels {
            val (a, b, f) = span(h)
            val k = smooth(0.25, 1.0, f)
            val la = hourLevels[a]
            val lb = hourLevels[b]
            return Levels(
                storm = lerp(la.storm, lb.storm, k),
                rain = lerp(la.rain, lb.rain, k),
                bolt = lerp(la.bolt, lb.bolt, k),
                snow = lerp(la.snow, lb.snow, k),
                fog = lerp(la.fog, lb.fog, k),
                wind = lerp(la.wind, lb.wind, k)
            )
        }

        fun settled(h: Double): Double {
            var sum = 0.0
            hourLevels.forEachIndexed { idx, l ->
                if (l.snow > 0 && idx <= h) {
                    sum += l.snow * if (idx == 0) 1.5 else min(1.0, h - idx)
                }
            }
            return clamp(sum / 1.5)
        }

        private fun warp(from: Int, to: Int, v: Double): Double {
            var i = 0
            while (i < 2 && v > marks[i + 1][from]) i++
            val p = marks[i]
            val q = marks[i + 1]
            return p[to] + ((v - p[from]) / (q[from] - p[from])) * (q[to] - p[to])
        }

        fun solar(h: Double): Double = warp(0, 1, h)
        private fun clock(h: Double): Double = warp(1, 0, h)

        fun rise(h: Double): Double = ((temp(h) - lowTemp) / tempRange) * 12.04

        private fun buildStops(): List<Stop> {
            var stops = CLEAR_DAY.map { (h, set) -> Stop(clock(h), set) }.toMutableList()
            stops = stops.filter { s ->
                val H = solar(s.h)
                val edge = abs(H - 5.6) < 0.05 || abs(H - 20.3) < 0.05
                !edge || levels(s.h).storm < 0.55
            }.toMutableList()

            fun cover(from: Double, to: Double, add: List<Stop>) {
                stops = stops.filter { s -> s.h < from || s.h > to || s.h == 0.0 || s.h == 24.0 }.toMutableList()
                stops.addAll(add.filter { s -> s.h > 0.1 && s.h < 23.9 })
            }

            fun byDay(h: Double): Boolean = solar(h) > 6.6 && solar(h) < 19.6
            val falls = hourLevels.mapIndexed { h, l -> byDay(h.toDouble()) && max(l.rain, l.snow) > 0.1 }

            fun each(on: List<Boolean>, done: (Int, Int) -> Unit) {
                var s = 0
                while (s < on.size) {
                    if (!on[s]) { s++; continue }
                    var e = s
                    while ((e + 1 < on.size && on[e + 1]) || (e + 2 < on.size && on[e + 2])) e++
                    done(s, e)
                    s = e + 1
                }
            }

            fun hold(set: Inks): (Int, Int) -> Unit = { s, e ->
                val hs = if (s == e) listOf(s.toDouble()) else listOf(s.toDouble(), e.toDouble())
                cover(s - 0.7, e + 0.7, hs.map { Stop(it, set) })
            }

            each(hourLevels.mapIndexed { h, l ->
                byDay(h.toDouble()) && l.storm > 0.6 &&
                    !(h > 0 && falls[h - 1]) && !falls[h] && !(h + 1 < falls.size && falls[h + 1])
            }, hold(OVERCAST))

            each(hourLevels.mapIndexed { h, l ->
                byDay(h.toDouble()) && solar(h.toDouble()) > 8.6 && l.fog > 0.5
            }, hold(FOGGY))

            each(falls) { s, e ->
                val from = s - 1.4
                val to = if (e > s) e + 0.5 else e + 1.2
                fun kind(h: Int): Inks =
                    if ((hourLevels.getOrNull(h)?.snow ?: 0.0) > (hourLevels.getOrNull(h)?.rain ?: 0.0)) SNOWY else WET
                val add = mutableListOf<Stop>()
                if (byDay(from)) add.add(Stop(from, OVERCAST))
                val end = max(s, e - 1)
                for (h in s..end) {
                    if (h == s || h == end || kind(h) != kind(h - 1)) add.add(Stop(h.toDouble(), kind(h)))
                }
                if (byDay(to)) add.add(Stop(to, if (kind(end) == SNOWY) OVERCAST else DRYING))
                cover(from - 0.3, to + 0.3, add)
            }

            stops.sortBy { it.h }
            val dedup = mutableListOf<Stop>()
            for (s in stops) {
                if (dedup.isEmpty() || s.h - dedup.last().h > 0.05) dedup.add(s)
            }
            return dedup
        }
    }

    private fun parseTime(v: String?, fallback: Double): Double {
        if (v.isNullOrBlank()) return fallback
        val m = Regex("(\\d{1,2}):(\\d{2})").find(v) ?: return fallback
        return m.groupValues[1].toDouble() + m.groupValues[2].toDouble() / 60.0
    }

    fun createDay(
        hourly: List<PixelWeatherHour>,
        sunrise: String? = null,
        sunset: String? = null,
        unitIsFahrenheit: Boolean = false
    ): PixelWeatherDay {
        var before = hourly.firstOrNull { it.temp.isFinite() }?.temp ?: 0.0
        val clean = hourly.take(25).map {
            if (it.temp.isFinite()) before = it.temp
            it.copy(temp = before)
        }.ifEmpty { listOf(PixelWeatherHour(0.0)) }

        val sr = clamp(parseTime(sunrise, 6.0), 0.5, 21.0)
        val rawSet = parseTime(sunset, 20.0 + 2.0 / 60.0)
        val ss = clamp(if (rawSet < sr) rawSet + 24.0 else rawSet, sr + 2.0, 23.5)
        return PixelWeatherDay(clean, sr, ss, unitIsFahrenheit)
    }

    fun paletteAt(day: PixelWeatherDay, h: Double): Palette {
        val stops = day.stops
        var i = 0
        while (i < stops.size - 2 && h > stops[i + 1].h) i++
        val a = stops[i]
        val b = stops[min(i + 1, stops.size - 1)]
        val span = max(1e-6, b.h - a.h)
        val k = clamp((h - a.h) / span, 0.0, 1.0)
        val t = smooth(0.0, 1.0, k)
        val mix = IntArray(5) { n -> labToArgb(mixLab(a.inks.lab[n], b.inks.lab[n], t)) }
        val tone = DoubleArray(11) { n -> lerp(a.inks.tone[n], b.inks.tone[n], t) }
        return Palette(a.inks.argb, b.inks.argb, smooth(0.16, 0.84, k), mix, tone)
    }

    /* ---- Sun & Moon ---- */
    private val fairAt = keyed(doubleArrayOf(
        0.0, 0.0, 6.0, 0.2, 8.0, 0.4, 10.0, 0.85, 12.0, 1.0,
        14.0, 1.0, 17.0, 0.9, 19.5, 0.75, 21.0, 0.12, 24.0, 0.0
    ))

    fun nightAt(H: Double): Double = 1.0 - smooth(4.6, 6.4, H) * (1.0 - smooth(19.4, 21.0, H))

    private fun lampAt(H: Double, gloom: Double): Double =
        clamp(1.0 - smooth(5.8, 6.6, H) + smooth(0.05, 0.9, gloom) + smooth(18.4, 19.2, H))

    fun sunAt(H: Double): Body {
        val t = (H - 6.0) / 14.0
        return Body(
            x = lerp(8.0, 90.0, t) + 10.0 * sin(PI * clamp(t)),
            y = 62.0 - 43.0 * sin(PI * clamp(t, -0.2, 1.2)),
            up = t > -0.1 && t < 1.1
        )
    }

    fun moonAt(H: Double): Body {
        val t = ((if (H < 12.0) H + 24.0 else H) - 18.6) / 11.4
        return Body(
            x = lerp(14.0, 88.0, t),
            y = 64.0 - 40.0 * sin(PI * clamp(t, -0.2, 1.2)),
            up = t > -0.05 && t < 1.05
        )
    }

    fun lightAt(H: Double): Body = if (H > 5.0 && H < 20.6) sunAt(H) else moonAt(H)

    /* ---- Static Land & Bank ---- */
    private const val M_SKY = 0
    private const val M_FAR = 1
    private const val M_MID = 2
    private const val M_NEAR = 3
    private const val M_TREE = 4
    private const val M_WALL = 6
    private const val M_SIDE = 7
    private const val M_ROOF = 8
    private const val M_GLASS = 9
    private const val M_WOOD = 10
    private const val M_WATER = 12

    private val FAR = ridge(doubleArrayOf(
        -10.0, 60.0, 8.0, 59.0, 20.0, 58.0, 28.0, 52.5, 35.0, 44.0, 41.0, 37.5,
        47.0, 31.0, 54.0, 37.0, 61.0, 46.0, 70.0, 53.0, 82.0, 59.0, 94.0, 59.0,
        106.0, 52.0, 119.0, 45.0, 130.0, 50.0, 150.0, 57.0
    ))
    private val MID = ridge(doubleArrayOf(
        -10.0, 58.0, 6.0, 60.5, 20.0, 63.5, 36.0, 65.0, 52.0, 67.5, 70.0, 67.5,
        88.0, 65.0, 104.0, 61.0, 120.0, 56.0, 150.0, 50.0
    ))
    private val NEAR = ridge(doubleArrayOf(
        40.0, 90.0, 72.0, 72.5, 82.0, 70.6, 96.0, 69.0, 112.0, 66.0, 124.0, 62.0, 150.0, 53.0
    ))

    private const val HOUSE_X = 89
    private const val HOUSE_Y = SHORE - 15

    private fun spires(x: Double, pitch: Double, lo: Double, hi: Double, seed: Int): Double {
        var best = 0.0
        val n0 = floor(x / pitch).toInt()
        for (n in (n0 - 1)..(n0 + 1)) {
            val c = (n + 0.5 + (hash(n, seed) - 0.5) * 0.7) * pitch
            val ht = lerp(lo, hi, hash(n, seed + 7).pow(1.6))
            best = max(best, ht * (1.0 - abs(x - c) / (pitch * 0.85)))
        }
        return best
    }

    private val PINES = doubleArrayOf(
        113.0, 68.0, 17.0, 4.0, 119.0, 67.0, 21.0, 5.0, 126.0, 67.0, 18.0, 4.4,
        132.0, 66.0, 24.0, 5.6, 137.0, 67.0, 19.0, 5.0, 84.0, 70.0, 12.0, 3.0,
        80.0, 71.0, 8.0, 2.4, 109.0, 69.0, 11.0, 2.8, 122.0, 69.0, 12.0, 3.0,
        129.0, 70.0, 11.0, 3.0, 116.0, 70.0, 9.0, 2.6, 77.5, 71.0, 5.0, 1.7,
        135.0, 71.0, 10.0, 3.0
    )
    private val SMALL_PINES = doubleArrayOf(
        1.0, 69.0, 7.0, 2.0, 5.0, 70.0, 5.0, 1.6, 8.0, 70.0, 3.5, 1.2,
        23.5, 70.0, 4.0, 1.3, 26.0, 70.0, 6.0, 1.8, 30.0, 70.0, 9.0, 2.4,
        35.0, 70.0, 7.0, 2.0, 39.0, 70.0, 4.0, 1.4, 41.5, 70.0, 3.0, 1.0,
        58.0, 70.0, 4.0, 1.2, 60.5, 70.0, 3.0, 1.0
    )

    private fun cottage(i: Int, j: Int): Pair<Int, Double>? {
        val a = (i + 0.5) / 2.0
        val b = (j + 0.5) / 2.0
        if (i in 29..32 && j in 19..25) return M_WOOD to (if (i == 32 && j == 22) 2.4 else 0.5)
        if (hypot(i - 9.5, j - 12.0) < 1.6) return M_GLASS to 0.4
        for (wx in intArrayOf(7, 22, 35)) {
            if (i in wx until (wx + 5) && j in 18..22) {
                return if (i == wx + 2 || j == 20) M_SIDE to 1.6 else M_GLASS to 0.4
            }
        }
        if (b >= 13.0) return if (a > 0.4 && a < 20.8) M_ROOF to 0.1 else null
        if (b >= 8.0) {
            if (a > 1.0 && a < 9.0) return M_WALL to (if (j % 3 == 1) 2.5 else 2.85)
            if (a >= 9.0 && a < 20.0) return M_SIDE to (if (j == 16) 1.3 else if (j % 3 == 1) 1.85 else 2.25)
            return null
        }
        val gable = (b - 1.6) * 0.8 - abs(a - 5.0)
        if (gable > 0.0) return if (gable < 1.0) M_ROOF to 0.12 else M_WALL to 2.75
        if (b >= 2.0 && a >= 5.0 + (b - 1.6) * 0.8 && a < 18.2 + (b - 2.0) * 0.55) {
            if (b > 7.4) return M_ROOF to 0.1
            if (b < 2.6) return M_ROOF to 1.3
            if (j % 3 == 0) return M_ROOF to 0.3
            if ((i + ((j / 3) % 2) * 3) % 6 == 0) return M_ROOF to 0.35
            return M_ROOF to (0.82 + (hash(i shr 1, j) - 0.5) * 0.4)
        }
        if (b < 1.0 && a > 14.5 && a < 18.0) return M_ROOF to 0.35
        if (b < 4.0 && a > 15.0 && a < 17.5) {
            return M_SIDE to ((if (a < 16.2) 2.0 else 1.2) - (if (j % 3 == 2) 0.35 else 0.0))
        }
        return null
    }

    private class LandData(val mat: ByteArray, val base: FloatArray, val turn: FloatArray, val bank: ByteArray)

    private val sharedLand: LandData by lazy {
        val mat = ByteArray(CW * SH)
        val base = FloatArray(CW * SH)
        val turn = FloatArray(CW * SH)

        fun put(x: Int, y: Int, m: Int, b: Double, n: Double = 0.0) {
            if (x < 0 || y < 0 || x >= CW || y >= SH) return
            val i = y * CW + x
            mat[i] = m.toByte()
            base[i] = b.toFloat()
            turn[i] = n.toFloat()
        }

        for (x in 0 until CW) {
            val ux = unit(x)
            val far = FAR(ux) + (noise(ux / 3.2, 7.0) - 0.5) * 3.0 + (noise(ux / 1.1, 19.0) - 0.5) * 1.3
            val mid = MID(ux) - spires(ux, 1.7, 0.6, 3.4, 91)
            val near = NEAR(ux) + (noise(ux / 4.0, 33.0) - 0.5) * 1.4 - spires(ux, 1.3, 0.1, 1.3, 41)
            val slope = (MID(ux + 3.0) - MID(ux - 3.0)) / 6.0

            for (y in 0 until SH) {
                val uy = unit(y)
                if (y >= WATER) {
                    put(x, y, M_WATER, 1.0)
                    continue
                }
                if (uy >= far) {
                    val d = uy - far
                    val p = if (abs(ux - 119.0) < abs(ux - 47.0)) 119.0 else 47.0
                    val zig = (noise(uy / 4.5, p) - 0.5) * 13.0 +
                        (noise(ux / 7.0, uy / 9.0 + p) - 0.5) * 16.0 +
                        (noise(uy / 1.4, p + 3.0) - 0.5) * 2.6
                    val side = clamp((ux - p + zig - d * 0.15) / 1.8, -1.0, 1.0)
                    val gully = (fbm(ux / 5.0 + uy / 7.0, uy / 11.0) - 0.5) * 0.8
                    val lean = if (ux < p) 0.55 else -0.55
                    val rib = (noise((ux + uy * lean) / 1.25, uy / 6.0 + p) - 0.5) * 0.75
                    val cap = 7.5 + (noise(ux / 2.1, 51.0) - 0.5) * 9.0 +
                        (noise((ux + uy * lean) / 0.9, 12.0) - 0.5) * 5.0 + side * 1.5
                    val snow = p == 47.0 && d < cap
                    put(
                        x, y, M_FAR,
                        if (snow) 2.45 + rib * 0.35 else 1.5 + d * 0.014 + gully * 0.4 + rib * 0.45,
                        side * (if (snow) 1.15 else 0.75) + gully * 0.9 + rib * 0.6
                    )
                }
                if (uy >= mid) {
                    val d = uy - mid
                    val tex = (noise(ux / 1.1, uy * 1.1) - 0.5) * 0.7 +
                        (noise(ux * 1.7, uy * 1.4) - 0.5) * 0.4 + (if (d < 1.6) -0.25 else 0.0)
                    val face = slope * 1.6 + (fbm(ux / 5.0, uy / 3.0) - 0.5) * 1.7
                    put(x, y, M_MID, 1.1 + clamp(d * 0.03, 0.0, 0.35) + tex * 0.7, clamp(face, -1.0, 1.0))
                }
                if (uy >= near) {
                    val d = uy - near
                    val tex = (noise(ux / 1.6, uy / 0.9) - 0.5) * 0.9 + (noise(ux * 1.6, uy * 1.6) - 0.5) * 0.4
                    val face = 0.25 + (fbm(ux / 6.0, uy / 3.0 + 9.0) - 0.5) * 1.7
                    put(x, y, M_NEAR, 1.15 - d * 0.035 + tex * 0.6, clamp(face, -1.0, 1.0))
                }
                if (y >= WATER - 1 && mat[y * CW + x].toInt() != M_SKY) {
                    put(x, y, mat[y * CW + x].toInt(), 0.15)
                }
            }
        }

        fun pine(ux: Double, foot: Double, uh: Double, uw: Double, dark: Double) {
            val px = (ux * K).roundToInt()
            val by = (foot * K).roundToInt()
            val h = (uh * K).roundToInt()
            val w = uw * K
            val r = Mulberry32(px * 131 + h * 17)
            val T = if (h > 26) 6 else 4
            for (j in 0 until h) {
                val t = j.toDouble() / max(1, h - 1)
                val tier = (j % T).toDouble() / T
                val reach = max(0.0, (t * 0.8 + tier * 0.27 - 0.03) * w)
                val l = (reach * (0.82 + r.next() * 0.28)).roundToInt()
                val q = (reach * (0.82 + r.next() * 0.28)).roundToInt()
                for (k in -l..q) {
                    val e = if (k < 0) k.toDouble() / max(1, l) else k.toDouble() / max(1, q)
                    val droop = (tier * T - abs(e) * 1.6 + T) % T
                    val b = 0.2 - dark + (if (droop < 1.2) 0.34 else 0.0) + (r.next() - 0.5) * 0.34
                    put(px + k, by - h + j, M_TREE, b, e)
                }
            }
            for (j in 0 until 3) for (k in 0 until 2) put(px + k, by + j - 1, M_TREE, 0.0)
        }

        fun plant(list: DoubleArray, dark: Double) {
            var i = 0
            while (i < list.size) {
                pine(list[i], list[i + 1], list[i + 2], list[i + 3], dark)
                i += 4
            }
        }
        plant(PINES, 0.0)
        plant(SMALL_PINES, 0.1)

        for (j in 0 until 28) {
            for (i in 0 until 43) {
                val c = cottage(i, j)
                if (c != null) put(HOUSE_X * K + i, HOUSE_Y * K + j, c.first, c.second)
            }
        }
        for (x in (74 * K) until (90 * K)) {
            put(x, WATER, M_WOOD, if (x % 4 == 0) 0.5 else 1.6)
            put(x, WATER + 1, M_WOOD, 0.3)
        }
        for (u in doubleArrayOf(74.5, 78.0, 81.5, 85.0, 88.5)) {
            for (j in 2 until 6) put((u * K).roundToInt(), WATER + j, M_WOOD, 0.0)
        }

        // Foreground bank & reeds
        val bank = ByteArray(CW * SH)
        fun top(u: Double): Double =
            105.2 - smooth(40.0, -8.0, u) * 9.0 - smooth(100.0, 150.0, u) * 4.0 +
                (noise(u / 5.0, 3.0) - 0.5) * 2.4 + (noise(u / 1.2, 5.0) - 0.5) * 0.9

        fun setBank(x: Int, y: Int) {
            if (x in 0 until CW && y in 0 until SH) bank[y * CW + x] = 1
        }
        for (x in 0 until CW) {
            val yStart = max(0, (top(unit(x)) * K).roundToInt())
            for (y in yStart until SH) bank[y * CW + x] = 1
        }
        val r = Mulberry32(8)
        fun reed(u: Double, uh: Double, lean: Double, thick: Double = 0.0): Pair<Int, Int> {
            val y0 = (top(u) * K).roundToInt()
            val h = (uh * K).roundToInt()
            for (j in -1 until h) {
                val frac = max(0, j).toDouble() / max(1, h)
                val xx = ((u + lean * frac * frac) * K).roundToInt()
                setBank(xx, y0 - j)
                if (j < h * thick) setBank(xx + 1, y0 - j)
            }
            return ((u + lean) * K).roundToInt() to (y0 - h)
        }
        repeat(64) { reed(r.next() * 46.0, 2.5 + r.next() * 7.5, (r.next() - 0.5) * 6.0, 0.45) }
        repeat(26) { reed(44.0 + r.next() * 54.0, 0.8 + r.next() * 2.0, (r.next() - 0.5) * 2.0) }
        repeat(42) { reed(97.0 + r.next() * 41.0, 1.5 + r.next() * 5.5, (r.next() - 0.5) * 5.0, 0.4) }
        val rushes = doubleArrayOf(9.0, 18.0, 2.0, 14.0, 23.0, 3.0, 20.0, 16.0, -2.0, 27.0, 12.0, 2.0, 5.0, 14.0, -1.5, 128.0, 13.0, -2.0, 133.0, 10.0, 2.0)
        var ri = 0
        while (ri < rushes.size) {
            val (tx, ty) = reed(rushes[ri], rushes[ri + 1], rushes[ri + 2], 0.6)
            for (j in 0 until 10) for (k in -1..1) if (k == 0 || (j in 1..8)) setBank(tx + k, ty + j)
            for (j in 1 until 4) setBank(tx, ty - j)
            ri += 3
        }

        LandData(mat, base, turn, bank)
    }

    /* ---- Clouds, Birds, Boat, Bolt ---- */
    private data class Puff(val x: Double, val y: Double, val r: Double)
    private data class Cloud(val x: Double, val y: Double, val drift: Double, val s: Double, val seed: Int, val puffs: List<Puff>)

    private val CLOUDS: List<Cloud> by lazy {
        val specs = arrayOf(
            doubleArrayOf(6.0, 45.0, 5.5, 1.15, 3.0),
            doubleArrayOf(62.0, 42.0, 1.6, 0.8, 5.0),
            doubleArrayOf(100.0, 51.0, 3.2, 0.9, 9.0),
            doubleArrayOf(130.0, 49.0, 5.0, 1.0, 12.0),
            doubleArrayOf(-34.0, 43.0, 4.6, 1.0, 21.0),
            doubleArrayOf(-74.0, 47.0, 4.0, 0.9, 27.0)
        )
        specs.map { sp ->
            val x = sp[0]; val y = sp[1]; val drift = sp[2]; val s = sp[3]; val seed = sp[4].toInt()
            val r = Mulberry32(seed)
            val n = 7
            val puffs = mutableListOf<Puff>()
            val top = 0.3 + r.next() * 0.4
            for (i in 0 until n) {
                val u = i.toDouble() / (n - 1)
                val hump = max(0.0, 1.0 - abs(u - top) * 2.1)
                puffs.add(Puff(
                    (u - 0.5) * 36.0 * s + (r.next() - 0.5) * 3.0,
                    -(hump * 5.5 + r.next() * 1.5) * s,
                    (2.4 + hump * 3.6 + r.next() * 2.0) * s
                ))
            }
            for (i in 0 until 12) {
                val p = puffs[floor(r.next() * n).toInt()]
                val an = -PI * (0.1 + r.next() * 0.8)
                puffs.add(Puff(
                    p.x + cos(an) * p.r * 0.8,
                    p.y + sin(an) * p.r * 0.8,
                    p.r * (0.28 + r.next() * 0.2)
                ))
            }
            Cloud(x, y, drift, s, seed, puffs)
        }
    }

    private val BIRDS = intArrayOf(70, 34, 63, 31, 59, 36, 52, 33, 47, 38)
    private val WINGS_UP = intArrayOf(-4, -3, -3, -2, -2, -1, -1, -1, 0, 0, 1, -1, 2, -1, 3, -2, 4, -3, 0, 1)
    private val WINGS_DOWN = intArrayOf(-4, 2, -3, 1, -2, 0, -1, 0, 0, 0, 1, 0, 2, 0, 3, 1, 4, 2, 0, 1)

    private val BOLT: IntArray by lazy {
        val out = mutableListOf<Int>()
        fun line(p: DoubleArray, w0: Double, w1: Double) {
            val n = p.size / 2 - 1
            for (k in 0 until n) {
                val x0 = p[k * 2] * K; val y0 = p[k * 2 + 1] * K
                val x1 = p[k * 2 + 2] * K; val y1 = p[k * 2 + 3] * K
                val steps = ceil(max(abs(y1 - y0), abs(x1 - x0))).toInt().coerceAtLeast(1)
                for (j in 0..steps) {
                    val f = j.toDouble() / steps
                    val w = lerp(w0, w1, (k + f) / n).roundToInt()
                    out.add(lerp(x0, x1, f).roundToInt())
                    out.add(lerp(y0, y1, f).roundToInt())
                    out.add(max(1, w))
                }
            }
        }
        line(doubleArrayOf(67.0, 12.0, 60.0, 21.0, 58.0, 25.0, 65.0, 25.5, 58.0, 34.0, 54.0, 39.0, 61.0, 39.5, 54.0, 50.0, 49.0, 57.0), 7.0, 1.0)
        line(doubleArrayOf(57.0, 40.0, 66.0, 51.0, 64.0, 51.5, 68.0, 57.0), 3.0, 1.0)
        line(doubleArrayOf(60.0, 22.0, 50.0, 30.0, 51.0, 31.0, 43.0, 37.0), 2.0, 1.0)
        out.toIntArray()
    }

    private val BOAT = arrayOf(
        "LL......................RR",
        "LLh....ss......ss.....hhRR",
        ".hhhhhhhhhhhhhhhhhhhhhhhh.",
        "..mmmmmmmmmmmmmmmmmmmmmm..",
        "...hhhhhhhhhhhhhhhhhhhh...",
        "....kkkkkkkkkkkkkkkkkk...."
    )
    private const val SMOKE = 12

    /* ---- Scene Renderer (reusable buffers, zero GC churn) ---- */
    private data class Star(val x: Int, val y: Int, val m: Double, val ph: Double)
    private data class Drop(val x: Double, val y: Double, val v: Double, val near: Boolean)
    private data class Ring(val x: Double, val y: Double, val ph: Double, val per: Double)
    private data class Flake(val x: Double, val y: Double, val v: Double, val sway: Double, val size: Double)

    class SceneRenderer {
        val idx = ByteArray(CW * CH)
        private val tone = FloatArray(CW * SH)
        private val still = FloatArray(CW * SH)
        private val moved = FloatArray(CW * SH)
        private var keptDay: PixelWeatherDay? = null
        private var keptH = -999.0
        private var keptFlash = -1.0
        private var keptT = -1.0

        private val stars: List<Star>
        private val drops: List<Drop>
        private val rings: List<Ring>
        private val flakes: List<Flake>

        init {
            val r = Mulberry32(77)
            stars = List(190) {
                Star(floor(r.next() * CW).toInt(), floor(r.next() * 52 * K).toInt(), r.next(), r.next())
            }
            drops = List(400) { i ->
                Drop(((i * 0.61803) % 1.0) * (CW + 40 * K), r.next() * SH, (74.0 + r.next() * 24.0) * K, r.next() > 0.55)
            }
            rings = List(32) { i ->
                Ring(4.0 + ((i * 0.61803) % 1.0) * (UNITS - 8), SHORE + 3.0 + ((i + r.next()) / 32.0) * 31.0, r.next(), 0.6 + r.next() * 0.3)
            }
            flakes = List(420) { i ->
                Flake(((i * 0.61803) % 1.0) * CW, r.next() * SH, (7.0 + r.next() * 9.0) * K, r.next() * 6.28, r.next())
            }
        }

        fun render(day: PixelWeatherDay, P: Palette, state: SceneState) {
            val land = sharedLand
            val mat = land.mat; val base = land.base; val turn = land.turn; val bank = land.bank
            val h = state.h; val t = state.t; val rainT = state.rainT; val flash = state.flash; val bolt = state.bolt
            val H = day.solar(h)
            val pt = P.tone
            val top = pt[0]; val horizon = pt[1]; val curve = pt[2]; val gain = pt[3]
            val lift = pt[4]; val haze = pt[5]; val glow = pt[6]; val halo = pt[7]
            val cloudTone = pt[8]; val mistTone = pt[9]; val glitter = pt[10]

            val lv = day.levels(h)
            val sto = lv.storm; val rain = lv.rain; val snow = lv.snow; val wind = lv.wind; val fog = lv.fog

            val sunRaw = sunAt(H)
            val moonRaw = moonAt(H)
            val sun = Body((sunRaw.x * K).roundToInt().toDouble() / K, (sunRaw.y * K).roundToInt().toDouble() / K, sunRaw.up)
            val moon = Body((moonRaw.x * K).roundToInt().toDouble() / K, (moonRaw.y * K).roundToInt().toDouble() / K, moonRaw.up)
            val night = nightAt(H)
            val mist = max(fog, 0.15 * (if (H > 8.4) smooth(8.4, 24.0, H) else 1.0 - smooth(4.6, 6.4, H)))
            val murk = fog * smooth(8.4, 9.6, H) * (1.0 - smooth(18.4, 20.0, H))
            val lamp = lampAt(H, max(rain, max(snow, murk)))
            val fair = fairAt(H) * (1.0 - smooth(0.55, 1.0, sto)) * (1.0 - murk)
            val daylight = 1.0 - night
            val lit = daylight * (1.0 - sto * 0.85) * (1.0 - murk * 0.7)
            val lx = clamp((sun.x - 66.0) / 40.0, -1.0, 1.0)
            val mlx = clamp((moon.x - 66.0) / 40.0, -1.0, 1.0)
            val sunR = 8.2 + (1.0 - clamp((58.0 - sun.y) / 34.0)) * 2.4
            val moonR = 7.45
            val skyOn = (1.0 - sto) * (1.0 - murk * 0.8)
            val low = 1.0 - night * 0.62
            val dim = max(night, smooth(18.3, 19.0, H))
            val settled = day.settled(h)
            val white = settled * (1.0 - night * 0.45)

            val same = keptDay === day && keptH == h && keptFlash == flash
            if (same && keptT == t) {
                System.arraycopy(moved, 0, tone, 0, tone.size)
            } else {
                if (same) {
                    System.arraycopy(still, 0, tone, 0, tone.size)
                } else {
                    for (y in 0 until WATER) {
                        val uy = unit(y)
                        val v = clamp((uy - 21.0) / 45.0)
                        val sky = lerp(top, horizon, v.pow(curve * 0.82))
                        for (x in 0 until CW) {
                            val ux = unit(x)
                            val i = y * CW + x
                            val m = mat[i].toInt()
                            val b = base[i].toDouble()
                            val n = turn[i].toDouble()
                            var o = sky

                            if (m <= M_FAR && sun.up && skyOn > 0.0) {
                                val d = hypot(ux - sun.x, uy - sun.y)
                                if (d < sunR) o = lerp(o, 3.2, smooth(0.0, 0.6, skyOn))
                                else {
                                    val ring = exp(-(d - sunR) / halo) * glow * skyOn * clamp(2.22 - o)
                                    o += ring * smooth(4.0, 26.0, uy + if (ux < 48.0) 0.0 else 14.0)
                                }
                            }
                            when (m) {
                                M_SKY -> {
                                    if (night > 0.02) {
                                        val band = exp(-(((ux * 0.62 + uy * 1.1 - 78.0) / 13.0).let { it * it }))
                                        o += band * (fbm(ux / 7.0, uy / 5.0) - 0.28) * 1.15 * night * (1.0 - v * 0.6)
                                        if (moon.up) {
                                            val dx = ux - moon.x
                                            val dy = uy - moon.y
                                            val d = hypot(dx, dy)
                                            if (d < moonR) {
                                                val sea = hypot(dx + 2.2, dy + 1.8) < 2.3 ||
                                                    hypot(dx + 0.2, dy + 3.0) < 1.5 ||
                                                    hypot(dx - 2.6, dy - 1.6) < 1.7 ||
                                                    hypot(dx - 1.6, dy + 3.6) < 1.0 ||
                                                    hypot(dx + 1.6, dy - 3.6) < 0.9 ||
                                                    hypot(dx - 4.6, dy + 1.4) < 0.7
                                                val face = if (sea) 2.05 + (fbm(dx + 20.0, dy + 20.0) - 0.5) * 0.7 else 3.2
                                                o = lerp(o, face, smooth(0.15, 0.7, night))
                                            } else o += exp(-(d - moonR) / 8.0) * 0.95 * night
                                        }
                                    }
                                }
                                M_FAR -> {
                                    val behind = min(o, 2.4)
                                    o = (b + n * lx * 0.62 * lit + n * mlx * 0.35 * night) * gain + lift
                                    if (b > 2.2) o = lerp(o, 1.5 * gain, sto * 0.8 * (1.0 - settled))
                                    else o = min(o, behind - 0.42 - sto * 0.25)
                                    if (white > 0.0) o += white * (0.75 + n * 0.45)
                                    o = lerp(o, lerp(sky, horizon, 0.4), haze * (0.45 + 0.55 * smooth(34.0, 68.0, uy)))
                                }
                                M_MID -> {
                                    o = (b + n * lx * 0.5 * lit) * gain * low + lift * 0.7
                                    o = lerp(o, horizon * 0.8, haze * 0.34)
                                    if (white > 0.0) o += white * (0.55 + n * 0.5)
                                }
                                M_NEAR -> {
                                    o = (b + n * lx * 0.45 * lit + lit * 0.12) * gain * low + lift * 0.35
                                    if (white > 0.0) o += white * (1.25 + n * 0.35)
                                }
                                M_TREE -> {
                                    o = b + n * lx * 0.55 * lit + (lit - 0.6) * 0.12
                                    if (white > 0.0) o += white * (if (b > 0.4) 1.9 else if (b > 0.27) 0.5 else 0.0)
                                }
                                M_WALL -> o = lerp(b - max(0.0, lx) * 0.6 * lit - sto * 0.35, 1.0, dim)
                                M_SIDE -> o = lerp(b + max(0.0, lx) * 0.5 * lit - sto * 0.35, 0.8, dim)
                                M_GLASS -> o = lerp(0.3, 3.2, lamp)
                                else -> {
                                    o = b * lerp(1.0, 0.6, night)
                                    if (white > 0.0 && m == M_ROOF && b > 0.25) {
                                        o = lerp(o, if (b < 0.36) 2.25 else 2.75, white)
                                    }
                                }
                            }
                            if (murk > 0.0) {
                                val deep = when (m) {
                                    M_SKY -> 0.62
                                    M_FAR -> 0.86
                                    M_MID -> 0.66
                                    else -> 0.3
                                }
                                val drifts = 0.72 + 0.5 * fbm((ux + h * 5.0) / 16.0, uy / 5.0)
                                o = lerp(o, mistTone, clamp(murk * deep * drifts * smooth(18.0, 46.0, uy), 0.0, 0.92))
                            }
                            if (flash > 0.0) o += flash * (if (m == M_SKY) 0.9 else 0.35 + max(0.0, -n) * 0.9)
                            tone[i] = o.toFloat()
                        }
                    }

                    // Fair-weather clouds
                    if (fair > 0.01) {
                        for (c in CLOUDS) {
                            val ox = c.x + (h - 13.0) * c.drift
                            val x0 = max(0, floor((ox - 25.0 * c.s) * K).toInt())
                            val x1 = min(CW - 1, ceil((ox + 25.0 * c.s) * K).toInt())
                            val y0 = max(0, floor((c.y - 18.0 * c.s) * K).toInt())
                            val y1 = min(WATER - 1, (c.y * K).roundToInt())
                            val topLit = lerp(cloudTone, cloudTone - 0.9, sto)
                            for (y in y0..y1) {
                                val ly = unit(y) - c.y
                                for (x in x0..x1) {
                                    val i = y * CW + x
                                    if (mat[i].toInt() != M_SKY) continue
                                    val px = unit(x) - ox
                                    var best = 0.0
                                    var shade = 0.0
                                    for (p in c.puffs) {
                                        val dx = (px - p.x) / p.r
                                        val dy = (ly - p.y) / p.r
                                        val q = 1.0 - dx * dx - dy * dy
                                        if (q > best) {
                                            best = q
                                            shade = -dy * 0.62 + dx * lx * 0.55
                                        }
                                    }
                                    if (best <= 0.0) continue
                                    if (fair * (0.35 + min(1.0, best * 2.2)) < screen(x + 5, y + 3)) continue
                                    val under = smooth(-5.0 * c.s, 0.5, ly) * lerp(0.95, 0.35, sto)
                                    val wisp = (fbm(px / 2.6 + c.seed, ly / 1.5) - 0.5) * 0.7
                                    tone[i] = (clamp(topLit + shade * 0.75 + wisp - under, 0.0, 3.1) + flash * 0.6).toFloat()
                                }
                            }
                        }
                    }

                    // Storm cloud bank
                    if (sto > 0.01) {
                        for (k in 0 until 3) {
                            val bot0 = lerp(-18.0 - k * 4.0, if (k == 0) 45.0 else if (k == 1) 32.0 else 18.0, sto)
                            val dark = if (k == 0) 1.0 else if (k == 1) 0.62 else 0.22
                            val w = if (k == 0) 7.2 else if (k == 1) 10.5 else 14.0
                            val drift = h * (3.0 + k * 3.0)
                            for (x in 0 until CW) {
                                val ux = unit(x)
                                val q = (ux + drift) / w + k * 1.7
                                val belly = sqrt(abs(sin(q + sin(q * 0.37) * 1.2))) * (3.0 + k * 1.2)
                                val rag = (noise((ux + drift) / 20.0, 2.0 + k) - 0.5) * 12.0 +
                                    (noise((ux + drift) / 1.8, 8.0 + k) - 0.5) * 1.6
                                val bottom = bot0 + belly + rag
                                val yMax = min(WATER, (bottom * K).toInt())
                                for (y in 0 until yMax) {
                                    val i = y * CW + x
                                    if (mat[i].toInt() != M_SKY) continue
                                    val uy = unit(y)
                                    val roll = fbm((ux + drift) / 10.0, uy / 4.0 + k * 5.0)
                                    var o = dark + (roll - 0.45) * 0.75 + smooth(9.0, 0.0, bottom - uy) * 0.62
                                    o += flash * (0.5 + roll * 0.9)
                                    tone[i] = lerp(tone[i].toDouble(), o, smooth(0.0, 0.3, sto)).toFloat()
                                }
                            }
                        }
                        if (rain > 0.02) {
                            for (y in (42 * K) until WATER) {
                                for (x in 0 until CW) {
                                    val i = y * CW + x
                                    if (mat[i].toInt() != M_SKY) continue
                                    val q = sin((unit(x) + unit(y) * 0.5 + h * 9.0) / 8.5)
                                    if (q > 0.1) {
                                        val cur = tone[i].toDouble()
                                        tone[i] = (cur + min(1.95 - cur, (q - 0.1) * 0.6) * rain).toFloat()
                                    }
                                }
                            }
                        }
                    }
                    System.arraycopy(tone, 0, still, 0, tone.size)
                }

                // Stars
                val starry = night * clamp(1.0 - sto * 1.3) * (1.0 - fog * 0.6)
                if (starry > 0.02) {
                    for (s in stars) {
                        val ux = unit(s.x); val uy = unit(s.y)
                        if (uy < 25.0 && ux < 46.0) continue
                        val i = s.y * CW + s.x
                        if (mat[i].toInt() != M_SKY || s.m > starry * 1.15 - 0.1) continue
                        if (hypot(ux - moon.x, uy - moon.y) < moonR + 3.0) continue
                        val twinkle = (s.ph + t / 2.4) % 1.0
                        tone[i] = (if (s.m < 0.22) 3.2 else if (twinkle < 0.16) 1.4 else if (s.m < 0.6) 2.9 else 2.1).toFloat()
                        if (s.m >= 0.1) continue
                        val arm = if (s.m < 0.04) 2 else 1
                        for (a in 1..arm) {
                            for (q in 0 until 4) {
                                val x = s.x + if (q == 0) a else if (q == 1) -a else 0
                                val y = s.y + if (q == 2) a else if (q == 3) -a else 0
                                if (x !in 0 until CW || y !in 0 until WATER) continue
                                val j = y * CW + x
                                if (mat[j].toInt() == M_SKY) {
                                    tone[j] = max(tone[j], if (a < arm) 3f else 2f)
                                }
                            }
                        }
                    }
                }

                // Birds
                val early = smooth(5.8, 6.8, H) * (1.0 - smooth(8.4, 9.6, H))
                val late = smooth(17.4, 18.4, H) * (1.0 - smooth(20.0, 20.6, H))
                if (lit * (1.0 - snow) * (early + late) > 0.4) {
                    for (n in 0 until BIRDS.size / 2) {
                        val px = floor((((BIRDS[n * 2] + t * 16.25) % 156.0) - 9.0) * K).toInt()
                        val py = ((BIRDS[n * 2 + 1] + sin(t * 2.618 + n) * 1.2) * K).roundToInt()
                        val wings = if (floor(t * 6.0 + n * 1.7).toInt() % 4 < 2) WINGS_UP else WINGS_DOWN
                        var q = 0
                        while (q < wings.size) {
                            val x = px + wings[q]; val y = py + wings[q + 1]
                            if (x in 0 until CW && y in 0 until WATER && mat[y * CW + x].toInt() == M_SKY) {
                                tone[y * CW + x] = 0f
                            }
                            q += 2
                        }
                    }
                }

                // Chimney smoke
                val smoke = clamp(lamp * (1.0 - rain * 0.6) + mist * 0.5)
                if (smoke > 0.05) {
                    for (n in 0 until SMOKE) {
                        val a = (n.toDouble() / SMOKE + t / 2.4) % 1.0
                        val px = (HOUSE_X + 16.2 + sin(a * 5.0 + n) * (0.6 + a * 1.5) + a * (7.0 + wind * 14.0)) * K
                        val py = (HOUSE_Y - 0.6 - a * 17.0 * (1.0 - wind * 0.55)) * K
                        val rad = (0.5 + a * 2.5) * K
                        val x0 = max(0, floor(px - rad).toInt())
                        val x1 = min(CW - 1, ceil(px + rad).toInt())
                        val y0 = max(0, floor(py - rad).toInt())
                        val y1 = min(WATER - 1, ceil(py + rad).toInt())
                        for (y in y0..y1) {
                            for (x in x0..x1) {
                                if ((x - px) * (x - px) + (y - py) * (y - py) > rad * rad) continue
                                val i = y * CW + x
                                if (mat[i].toInt() < M_WALL) tone[i] += ((1.0 - a) * 0.6 * smoke).toFloat()
                            }
                        }
                    }
                }

                // Shore mist
                if (mist > 0.02) {
                    for (y in (52 * K) until WATER) {
                        val uy = unit(y)
                        for (x in 0 until CW) {
                            val i = y * CW + x
                            if (mat[i].toInt() > M_TREE) continue
                            val ux = unit(x)
                            val shore = exp(-(((uy - 67.0) / 3.2).let { it * it })) * 0.85
                            val above = exp(-(((uy - 60.0 - sin(ux / 17.0) * 1.5) / 2.0).let { it * it })) * 0.5
                            val nVal = 0.55 + 0.6 * fbm((ux + h * 5.0) / 12.0, uy / 2.5)
                            val lie = (shore + above * smooth(90.0, 40.0, ux)) * nVal * mist
                            tone[i] = lerp(tone[i].toDouble(), mistTone, clamp(lie, 0.0, 0.9)).toFloat()
                        }
                    }
                }

                // Lake reflection & glints
                val bySun = sun.up && daylight > 0.3
                val lightX = if (bySun) sun.x else moon.x
                val lightK = if (bySun) daylight * skyOn * glitter else if (moon.up) night * 0.95 * (1.0 - sto) else 0.0
                for (y in WATER until SH) {
                    val n = y - WATER
                    val d = n.toDouble() / K
                    val u = n.toDouble() / (SH - WATER)
                    val amp = (0.4 + d * 0.085) * (1.0 + wind * 0.9)
                    val row = n + (floor(t * 2.5 + 1e-6).toInt() % 24)
                    val wob = sin(d * 1.15 + t * 5.235) * 0.6 +
                        sin(d * 0.47 - t * 2.618 + 1.0) * 0.9 +
                        sin(n * 1.9 + t * 5.235) * 0.45
                    val sy = clampInt(WATER - 1 - (n * 1.55).roundToInt(), 0, WATER - 1)
                    for (x in 0 until CW) {
                        val i = y * CW + x
                        if (mat[i].toInt() != M_WATER) {
                            tone[i] = (base[i].toDouble() * lerp(1.0, 0.6, night)).toFloat()
                            continue
                        }
                        val ux = unit(x)
                        val chop = sin(ux * 0.33 + d * 0.9 + t * 2.618) * 0.5 +
                            sin(ux * 0.17 - d * 0.6 - t * 5.235) * 0.5
                        val sx = clampInt((x + (wob + chop * 0.9) * amp * K).roundToInt(), 0, CW - 1)
                        var o = tone[sy * CW + sx].toDouble()
                        o = lerp(o, lerp(horizon, top, u), 0.16 + u * 0.14) - 0.22 - u * 0.2
                        val glint = noise(ux / (5.0 + u * 4.0) + row * 3.7, n * (0.8 - u * 0.35)) +
                            sin(d * 2.1 + ux * 0.05 + t * 2.618) * 0.12
                        if (glint > 0.76 - wind * 0.1) o += 0.42 * (1.0 - rain * 0.7)
                        else if (glint < 0.2) o -= 0.27 * (1.0 - rain * 0.7)
                        if (lightK > 0.02) {
                            val dx = abs(ux - lightX + wob * 1.2) / (2.2 + d * 0.4)
                            if (dx < 1.5) {
                                val band = sin(n * (1.9 - u * 0.5) - t * 5.235 + sin(ux * 0.8 + d) * 1.2)
                                val kk = (1.35 - dx) * lightK
                                if ((band * 0.5 + 0.5) * kk > 0.36) o = max(o, 2.1 + kk * 1.1)
                            }
                        }
                        tone[i] = (o + flash * 0.5).toFloat()
                    }
                }
                System.arraycopy(tone, 0, moved, 0, tone.size)
                keptDay = day; keptH = h; keptFlash = flash; keptT = t
            }

            // Rain rings on water
            if (rain > 0.02) {
                val count = (rings.size * rain).roundToInt().coerceAtMost(rings.size)
                for (ri in 0 until count) {
                    val p = rings[ri]
                    val raw = rainT / p.per + p.ph
                    val cycle = floor(raw).toInt()
                    val a = raw - cycle
                    val cx = (p.x + cycle * 37.0) % UNITS
                    val near = (p.y - SHORE) / 34.0
                    val rx = (0.8 + a * (2.2 + near * 6.0)) * K
                    val ry = rx * (0.26 + near * 0.1)
                    val steps = ceil(rx * 5.0).toInt().coerceAtLeast(1)
                    for (q in 0 until steps) {
                        val an = (q.toDouble() / steps) * PI * 2.0
                        val x = (cx * K + cos(an) * rx).roundToInt()
                        val y = (p.y * K + sin(an) * ry).roundToInt()
                        if (x !in 0 until CW || y !in (WATER + 2) until SH) continue
                        val i = y * CW + x
                        if (mat[i].toInt() == M_WATER) tone[i] = max(tone[i], (3.2 - a * 1.5).toFloat())
                    }
                    if (a < 0.2) {
                        val x = clampInt((cx * K).roundToInt(), 1, CW - 2)
                        val y = clampInt((p.y * K).roundToInt() - (if (a < 0.1) 4 else 2), 0, SH - 2)
                        tone[y * CW + x] = 3f
                        tone[(y + 1) * CW + x] = 3f
                        tone[(y + 1) * CW + x + (if (a < 0.1) 1 else -1)] = 2.6f
                    }
                }
            }

            // Rowing boat
            val by = WATER + 8 * K + (if (max(rain, wind) > 0.4 && sin(t * 5.235) > 0.0) 1 else 0)
            val bx = 51 * K
            val wood = lerp(2.9, 1.5, max(night, sto * 0.6))
            val oar = lerp(2.6, 1.3, night)
            BOAT.forEachIndexed { j, line ->
                for (k in line.indices) {
                    val v = when (line[k]) {
                        'h' -> wood
                        'm' -> wood * 0.55
                        's' -> wood * 0.75
                        'k' -> 0.2
                        'L', 'R' -> oar
                        else -> continue
                    }
                    val yy = by + j; val xx = bx + k
                    if (yy in 0 until SH && xx in 0 until CW) tone[yy * CW + xx] = v.toFloat()
                }
            }
            for (j in 0 until 3) {
                for (k in (4 + j) until (22 - j)) {
                    val sway = (sin(t * 5.235 + k * 0.5 + j) * 1.2).roundToInt()
                    val yy = by + 6 + j; val xx = bx + k + sway
                    if (yy in 0 until SH && xx in 0 until CW && (j < 2 || k % 3 != 0)) {
                        val i = yy * CW + xx
                        tone[i] = min(tone[i], (0.5 + j * 0.3).toFloat())
                    }
                }
            }

            // Dither tone -> 4-ink index (0..3)
            for (y in 0 until SH) {
                for (x in 0 until CW) {
                    val i = y * CW + x
                    if (bank[i].toInt() != 0) {
                        val open = settled > 0.0 && y > 0 && bank[i - CW].toInt() == 0
                        idx[i] = (if (open && settled * 0.9 > screen(x, y)) (if (night > 0.5) 2 else 3) else 0).toByte()
                        continue
                    }
                    val v = clamp(tone[i].toDouble(), 0.0, 3.0)
                    val f = floor(v).toInt()
                    val fr = clamp((v - f - 0.06) / 0.88)
                    idx[i] = min(3, f + if (fr > screen(x, y)) 1 else 0).toByte()
                }
            }

            // Falling rain & snow (cleared over top typography zone)
            fun clearY(x: Int) = (if (x > 74 * K) 41 else 25) * K
            if (rain > 0.02) {
                val count = (drops.size * rain).roundToInt().coerceAtMost(drops.size)
                for (di in 0 until count) {
                    val p = drops[di]
                    val y = floor((p.y + rainT * p.v) % SH).toInt()
                    val len = if (p.near) 11 else 6
                    for (j in 0 until len) {
                        val yy = y - j
                        val xx = (p.x - 14 * K - yy * 0.34).roundToInt()
                        if (yy < clearY(xx) || yy >= SH - 1 || xx !in 0 until CW) continue
                        val i = yy * CW + xx
                        if (bank[i].toInt() == 0) {
                            idx[i] = min(3, idx[i].toInt() + if (p.near) 2 else 1).toByte()
                        }
                    }
                }
            }
            if (snow > 0.02) {
                val count = (flakes.size * snow).roundToInt().coerceAtMost(flakes.size)
                for (fi in 0 until count) {
                    val p = flakes[fi]
                    val y = floor((p.y + t * p.v) % SH).toInt()
                    val x = ((p.x + sin(t * 1.3 + p.sway) * 5.0 + CW) % CW).roundToInt()
                    if (y < clearY(x)) continue
                    val size = if (p.size > 0.86) 3 else if (p.size > 0.5) 2 else 1
                    for (j in 0 until size) {
                        for (k in 0 until size) {
                            if (size == 3 && j != 1 && k != 1) continue
                            if (y + j < SH - 1 && x + k in 0 until CW) {
                                idx[(y + j) * CW + x + k] = (if (size == 1) 2 else 3).toByte()
                            }
                        }
                    }
                }
            }

            // Lightning bolt
            if (bolt) {
                var q = 0
                while (q < BOLT.size) {
                    val bx0 = BOLT[q]; val by0 = BOLT[q + 1]; val bw = BOLT[q + 2]
                    for (k in 0 until bw) {
                        val xx = bx0 + k
                        if (xx in 0 until CW && by0 in 0 until SH) idx[by0 * CW + xx] = 3
                    }
                    q += 3
                }
            }

            // Clear bottom strip to ink 0
            idx.fill(0, SH * CW, CH * CW)
        }
    }

    /* ---- Pixel Numerals & Degree ---- */
    const val DIGIT_W = 16 * K
    const val DIGIT_H = 31 * K
    const val DEGREE_W = 11 * K

    private fun dots(rows: List<String>, from: Int = 0): List<Pair<Double, Double>> {
        val out = mutableListOf<Pair<Double, Double>>()
        rows.forEachIndexed { y, r ->
            r.forEachIndexed { x, c -> if (c == '#') out.add(x.toDouble() to (y + from).toDouble()) }
        }
        return out
    }

    private fun slant(x0: Double, y0: Int, x1: Double, y1: Int): List<Pair<Double, Double>> =
        (0..(y1 - y0)).map { i ->
            val x = (lerp(x0, x1, i.toDouble() / (y1 - y0)) * 100.0).roundToInt() / 100.0
            x to (y0 + i).toDouble()
        }

    val DIGITS: Array<ByteArray> by lazy {
        val O = "#...#"
        val glyphs = listOf(
            dots(listOf(".###.", O, O, O, "#.#.#", "#.#.#", O, O, O, ".###.")),
            dots(listOf("..#..", ".##..", "..#..", "..#..", "..#..", "..#..", "..#..", "..#..", "..#..", "#####")),
            dots(listOf(".###.", O, O, "....#")) + slant(3.67, 4, 1.0, 8) + dots(listOf("#####"), 9),
            dots(listOf(".###.", O, "....#", "....#", "..##.", "....#", "....#", "....#", O, ".###.")),
            slant(2.67, 0, 1.0, 5) + listOf(0.33 to 6.0, 0.67 to 6.0) + dots(listOf("...#.", "...#.", "#####", "...#.", "...#."), 5),
            dots(listOf("#####", "#....", "#....", "#....", "####.", "....#", "....#", "....#", O, ".###.")),
            dots(listOf(".###.", O, "#....", "#....", "####.", O, O, O, O, ".###.")),
            dots(listOf("#####", O, "....#")) + slant(3.67, 3, 1.67, 9),
            dots(listOf(".###.", O, O, O, ".###.", O, O, O, O, ".###.")),
            dots(listOf(".###.", O, O, O, O, ".####", "....#", "....#", O, ".###."))
        )
        glyphs.map { glyph ->
            val E = 4 * K
            val b = ByteArray(DIGIT_W * DIGIT_H)
            for ((mx, my) in glyph) {
                val x0 = (mx * 3.0 * K).roundToInt()
                val y0 = (my * 3.0 * K).roundToInt()
                for (y in y0 until min(DIGIT_H, y0 + E)) {
                    for (x in x0 until min(DIGIT_W, x0 + E)) {
                        if (x >= 0 && y >= 0) b[y * DIGIT_W + x] = 1
                    }
                }
            }
            fun on(x: Int, y: Int) = x in 0 until DIGIT_W && y in 0 until DIGIT_H && b[y * DIGIT_W + x].toInt() == 1
            val cut = mutableListOf<Int>()
            for (y in 0 until DIGIT_H) {
                for (x in 0 until DIGIT_W) {
                    for (dx in intArrayOf(1, -1)) {
                        for (dy in intArrayOf(1, -1)) {
                            var ok = on(x, y)
                            var n = 0
                            while (n < 5 && ok) {
                                ok = on(x + dx * n, y) && on(x, y + dy * n) && !on(x + dx * n, y - dy) && !on(x - dx, y + dy * n)
                                n++
                            }
                            if (ok) {
                                cut.add(y * DIGIT_W + x)
                                cut.add(y * DIGIT_W + x + dx)
                                cut.add((y + dy) * DIGIT_W + x)
                            }
                        }
                    }
                }
            }
            for (i in cut) b[i] = 0
            b
        }.toTypedArray()
    }

    val DEGREE: ByteArray by lazy {
        val c = (DEGREE_W - 1) / 2.0
        ByteArray(DEGREE_W * DEGREE_W) { i ->
            val d = hypot((i % DEGREE_W) - c, (i / DEGREE_W) - c)
            if (d < DEGREE_W / 2.0 && d > DEGREE_W / 2.0 - 6.0) 1 else 0
        }
    }

    fun drawTemperature(idx: ByteArray, value: Double) {
        val v = abs(value)
        val ones = v % 10.0
        val tens = floor(v / 10.0) + clamp(ones - 9.0)
        val hundreds = floor(v / 100.0) + clamp((v % 100.0) - 99.0)
        val below = value.roundToInt() < 0

        fun paint(set: (Int, Int) -> Unit) {
            fun roll(x0: Int, pos: Double, blank: Boolean) {
                val off = (pos * NUM_ROLL).roundToInt()
                for (pass in 0 until 2) {
                    val shift = if (pass != 0) 0 else DROP
                    for (y in (1 - FEATHER) until (DIGIT_H + FEATHER)) {
                        val row = y + off - shift
                        val n = floor(row.toDouble() / NUM_ROLL).toInt()
                        val gy = row - n * NUM_ROLL
                        if (gy !in 0 until DIGIT_H || n < 0 || (blank && n == 0)) continue
                        val digit = DIGITS[n % 10]
                        val edge = when {
                            y < 0 -> (FEATHER + y).toDouble() / FEATHER
                            y >= DIGIT_H -> (DIGIT_H + FEATHER - y).toDouble() / FEATHER
                            else -> 1.0
                        }
                        for (x in 0 until DIGIT_W) {
                            if (digit[gy * DIGIT_W + x].toInt() == 0) continue
                            val cx = x0 + x + shift
                            val cy = NUM_Y + y
                            if (cx in 0 until CW && cy in 0 until CH && (edge == 1.0 || screen(cx, cy) <= edge * 0.8)) {
                                set(cy * CW + cx, pass * 3)
                            }
                        }
                    }
                }
            }
            if (hundreds > 0.0) roll(NUM_X - NUM_STEP, hundreds, true)
            roll(NUM_X, tens, true)
            roll(NUM_X + NUM_STEP, ones, false)

            fun stamp(x0: Int, y0: Int, w: Int, h: Int, mask: ByteArray? = null) {
                for (pass in 0 until 2) {
                    val shift = if (pass != 0) 0 else DROP
                    for (i in 0 until w * h) {
                        if (mask != null && mask[i].toInt() == 0) continue
                        val cx = x0 + (i % w) + shift
                        val cy = y0 + (i / w) + shift
                        if (cx in 0 until CW && cy in 0 until CH) set(cy * CW + cx, pass * 3)
                    }
                }
            }
            stamp(NUM_X + DIGIT_W * 2 + 7 * K, NUM_Y, DEGREE_W, DEGREE_W, DEGREE)
            if (below) {
                val lead = if (v >= 99.5) -1 else if (v >= 9.5) 0 else 1
                stamp(NUM_X + NUM_STEP * lead - 15 * K, NUM_Y + 14 * K, 11 * K, 4 * K)
            }
        }

        if (hundreds > 0.0 || below) {
            paint { i, ink ->
                if (ink == 0) return@paint
                val cx = i % CW; val cy = i / CW
                for (y in -4..4) {
                    for (x in -4..4) {
                        if (x * x + y * y < 18) {
                            val nx = cx + x; val ny = cy + y
                            if (nx in 0 until CW && ny in 0 until CH && idx[ny * CW + nx].toInt() == 3) {
                                idx[ny * CW + nx] = 1
                            }
                        }
                    }
                }
            }
        }
        paint { i, ink -> idx[i] = ink.toByte() }
    }

    fun drawStrip(idx: ByteArray, day: PixelWeatherDay, h: Double, press: Double = 0.0, sinceMs: Double = 2000.0) {
        fun put(x: Int, y: Int, k: Int) {
            if (x in 0 until CW && y in (SH - 4 * K) until CH) idx[y * CW + x] = k.toByte()
        }
        val thumb = hourToCell(h)
        for (i in 0 until day.bars) {
            val c = TICK0 + PITCH * i
            val dist = (c + BAR / 2.0 - thumb) / PITCH
            val far = abs(dist)
            val swell = exp(-dist * dist * 0.42) * 2.2
            val rumble = if (sinceMs < 1100.0) {
                sin(sinceMs / 46.0 - far * 1.5) * 2.6 * exp(-sinceMs / 260.0) * exp(-far * 0.13)
            } else 0.0
            val duck = clamp((far - 0.95) / 0.6)
            val tall = (max(2.0, 2.6 + day.rise(i.toDouble()) + swell + rumble) * duck * K).roundToInt()
            val nowLv = day.levels(i.toDouble())
            val falls = max(nowLv.rain, nowLv.snow) > 0.3
            for (j in 0 until tall) {
                for (k in 0 until BAR) {
                    if (!falls || ((j + k) and 1) == 0 || j == tall - 1) {
                        put(c + k, TICK_BASE - j, if (i < h) 2 else 1)
                    }
                }
            }
        }

        val lv = day.levels(h)
        val rain = lv.rain; val snow = lv.snow
        val night = nightAt(day.solar(h))
        val R = (4.6 + press * 0.9 - rain * 0.1) * K
        val cx = (thumb - 0.5).roundToInt()

        fun half(dy: Double, r: Double): Double {
            val circle = if (abs(dy) > r) -1.0 else sqrt(r * r - dy * dy)
            if (dy >= 0.0) return circle
            val tip = r * 1.56
            val drop = if (dy < -tip) -1.0 else r * (1.0 - (-dy / tip).pow(1.45))
            return lerp(circle, drop, max(rain, min(0.9, rain * 2.2)))
        }

        fun flake(x: Int, y: Int): Boolean {
            if (hypot(x.toDouble(), y.toDouble()) > R * 1.12) return false
            for (a in 0 until 3) {
                val an = (a * PI) / 3.0 + PI / 2.0
                val along = abs(x * cos(an) + y * sin(an))
                val side = abs(y * cos(an) - x * sin(an))
                if (side < 0.45 * K || (along > R * 0.5 && abs(along - R * 0.5 - side) < 0.42 * K && side < R * 0.36)) {
                    return true
                }
            }
            return false
        }

        for (y in (-11 * K)..(8 * K)) {
            for (x in (-9 * K)..(9 * K)) {
                if (abs(x) > half(y.toDouble(), R + 1.4 * K)) continue
                var k = if (abs(x) <= half(y.toDouble(), R)) 3 else 0
                if (snow > 0.15) k = if (flake(x, y)) 3 else 0
                else if (k != 0 && night > 0.5 && rain < 0.15 && hypot(x - 2.6 * K, y + 1.8 * K) < R * 0.82) k = 0
                put(cx + x, THUMB_Y + y, k)
            }
        }
    }

    /** Maps indexed cells (0..3) into ARGB pixels with the dithered front rolling out from the sun/moon. */
    fun colorizeCard(
        idx: ByteArray,
        day: PixelWeatherDay,
        h: Double,
        P: Palette,
        invert: Boolean = false,
        outPixels: IntArray = IntArray(CW * CH)
    ): IntArray {
        val light = lightAt(day.solar(h))
        val lx = light.x * K
        val ly = light.y * K
        val reach = P.wave * 1.4
        val wholeA = P.wave <= 0.0
        val wholeB = P.wave >= 1.0

        for (y in 0 until CH) {
            for (x in 0 until CW) {
                val i = y * CW + x
                val k = idx[i].toInt() and 3
                val inkIdx = if (invert) 3 - k else k
                val set = when {
                    wholeA -> P.a
                    wholeB -> P.b
                    else -> {
                        val arrived = reach - hypot(x - lx, (y - ly) * 1.1) / (170.0 * K) > screenFast(x shr 1, y shr 1).toDouble() * 0.4
                        if (arrived) P.b else P.a
                    }
                }
                outPixels[i] = set[inkIdx]
            }
        }
        return outPixels
    }

    /* ---- Labels & WMO mapping ---- */
    fun hourLabel(h: Double, use24h: Boolean): String {
        val n = ((h.roundToInt() % 24) + 24) % 24
        if (use24h) return "%02d:00".format(n)
        if (n == 0) return "Midnight"
        if (n == 12) return "Noon"
        return if (n < 12) "$n am" else "${n - 12} pm"
    }

    fun shortHourLabel(h: Int, use24h: Boolean): String {
        val n = ((h % 24) + 24) % 24
        if (use24h) return "%02d".format(n)
        return when {
            n == 0 -> "12a"
            n < 12 -> "${n}a"
            n == 12 -> "12p"
            else -> "${n - 12}p"
        }
    }

    fun timeLabel(v: Double, use24h: Boolean): String {
        val m = (v * 60.0).roundToInt()
        val h = (m / 60) % 24
        val mm = "%02d".format(m % 60)
        if (use24h) return "%02d:%s".format(h, mm)
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "$h12:$mm ${if (h < 12) "am" else "pm"}"
    }

    fun conditionLabel(day: PixelWeatherDay, hour: Double, use24h: Boolean): String {
        val h = clampInt(hour.roundToInt(), 0, day.last)
        val entry = day.hours[h]
        if (!entry.label.isNullOrBlank()) return entry.label
        val i = entry.intensity ?: 0.75
        return when (entry.condition) {
            WeatherCondition.STORM -> "Thunderstorm"
            WeatherCondition.RAIN -> if (i < 0.45) "Light rain" else if (i > 0.85) "Heavy rain" else "Rain"
            WeatherCondition.SNOW -> if (i < 0.45) "Light snow" else if (i > 0.85) "Heavy snow" else "Snow"
            WeatherCondition.FOG -> if (h in 4..9) "Morning mist" else if (i < 0.5) "Mist" else "Fog"
            WeatherCondition.CLOUDY -> "Cloudy"
            WeatherCondition.WIND -> "Windy"
            WeatherCondition.PARTLY_CLOUDY -> {
                if (h <= day.sunset && h > day.sunset - 1.6) "Sunset ${timeLabel(day.sunset, use24h)}"
                else "Partly cloudy"
            }
            WeatherCondition.CLEAR -> {
                if (h <= day.sunset && h > day.sunset - 1.6) "Sunset ${timeLabel(day.sunset, use24h)}"
                else if (nightAt(day.solar(h.toDouble())) > 0.55) "Clear night"
                else if (h < day.sunrise || h > day.sunset) "Clear" else "Sunny"
            }
        }
    }

    fun fromWeatherCode(code: Int): Pair<WeatherCondition, Double> = when {
        code >= 95 -> WeatherCondition.STORM to (if (code == 95) 0.8 else 1.0)
        code >= 85 -> WeatherCondition.SNOW to (if (code == 85) 0.5 else 1.0)
        code >= 80 -> WeatherCondition.RAIN to (if (code == 80) 0.5 else if (code == 81) 0.75 else 1.0)
        code >= 71 -> WeatherCondition.SNOW to (if (code == 73) 0.7 else if (code == 75) 1.0 else 0.4)
        code >= 61 -> WeatherCondition.RAIN to (if (code == 65 || code == 67) 1.0 else if (code == 63) 0.7 else 0.4)
        code >= 51 -> WeatherCondition.RAIN to (if (code == 55 || code == 57) 0.4 else if (code == 53) 0.3 else 0.2)
        code >= 45 -> WeatherCondition.FOG to 1.0
        code == 3 -> WeatherCondition.CLOUDY to 1.0
        code == 2 -> WeatherCondition.PARTLY_CLOUDY to 1.0
        else -> WeatherCondition.CLEAR to 1.0
    }
}
