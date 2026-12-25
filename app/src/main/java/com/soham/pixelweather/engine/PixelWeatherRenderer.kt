package com.soham.pixelweather.engine

import android.graphics.*
import com.soham.pixelweather.data.PixelScale
import com.soham.pixelweather.data.WeatherForecast
import com.soham.pixelweather.data.WidgetConfig
import com.soham.pixelweather.data.withTheme
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.*

object PixelWeatherRenderer {

    enum class WidgetSizeMode { COMPACT, MEDIUM, LARGE }

    /**
     * 12-frame seamless loop. Period 2.4s matches star twinkle, chimney smoke,
     * and the water sine terms (2.618 / 5.235), so frame 11 steps back to frame 0
     * with the same phase delta as every other frame.
     */
    const val ANIM_FRAME_COUNT = 12
    const val ANIM_LOOP_PERIOD_SEC = 2.4
    val ANIM_FRAME_T = DoubleArray(ANIM_FRAME_COUNT) { it * ANIM_LOOP_PERIOD_SEC / ANIM_FRAME_COUNT }
    val ANIM_FRAME_RAIN_T = DoubleArray(ANIM_FRAME_COUNT) { it * ANIM_LOOP_PERIOD_SEC / ANIM_FRAME_COUNT }

    /**
     * Animated widgets ship 12 RGB_565 frames through Binder.
     * 12 x ~31,500 px x 2 bytes ≈ 756 KB, safely under the 1.05 MB RemoteViews cap.
     * RGB_565 has no alpha, so bitmaps are filled opaque and the widget XML clips
     * rounded corners via a rounded container + clipToOutline.
     */
    const val ANIM_MAX_PIXELS_PER_FRAME = 31_500
    const val ANIM_MAX_SIDE_PX = 220f
    const val STATIC_MAX_SIDE_PX = 720f
    const val STATIC_MAX_PIXELS = 240_000
    const val BINDER_BUDGET_BYTES = 1_050_000

    data class WidgetLayoutMetrics(
        val sizeMode: WidgetSizeMode,
        val pxW: Int,
        val pxH: Int,
        val scale: Float,
        val pad: Float,
        val cardLeft: Float,
        val cardTop: Float,
        val cardRight: Float,
        val cardBottom: Float,
        val sceneBottom: Float,
        val barStripBottom: Float,
        val showBarStrip: Boolean,
        val showHourlyForecast: Boolean
    ) {
        val estimatedBytesArgb: Int get() = pxW * pxH * 4
        val estimatedBytesRgb565: Int get() = pxW * pxH * 2
    }

    fun classifySize(widthDp: Int, heightDp: Int): WidgetSizeMode = when {
        heightDp >= 210 -> WidgetSizeMode.LARGE
        widthDp < 200 -> WidgetSizeMode.COMPACT
        else -> WidgetSizeMode.MEDIUM
    }

    /**
     * Pure JVM-testable layout & Binder-safe size calculator.
     * Landscape always fills 100% of the card; stats float as outlined overlays.
     */
    fun computeWidgetLayout(
        widthDp: Int,
        heightDp: Int,
        density: Float,
        showGround: Boolean,
        showHourlyStrip: Boolean = false,
        showTimeBadge: Boolean = false,
        showBarStrip: Boolean = false,
        forAnimation: Boolean = false
    ): WidgetLayoutMetrics {
        val safeW = widthDp.coerceIn(110, 560)
        val safeH = heightDp.coerceIn(100, 560)
        val rawW = safeW * density
        val rawH = safeH * density

        val maxSide = if (forAnimation) ANIM_MAX_SIDE_PX else STATIC_MAX_SIDE_PX
        val maxPixels = if (forAnimation) ANIM_MAX_PIXELS_PER_FRAME else STATIC_MAX_PIXELS
        var downscale = min(1f, maxSide / max(rawW, rawH))
        val estPixels = (rawW * downscale) * (rawH * downscale)
        if (estPixels > maxPixels) {
            downscale *= sqrt(maxPixels / estPixels)
        }
        val effectiveScale = density * downscale
        val minW = if (forAnimation) 120 else 220
        val minH = if (forAnimation) 100 else 200
        var pxW = (rawW * downscale).roundToInt().coerceIn(minW, maxSide.toInt())
        var pxH = (rawH * downscale).roundToInt().coerceIn(minH, maxSide.toInt())
        var pixelCount = pxW.toLong() * pxH.toLong()
        if (pixelCount > maxPixels) {
            val fix = sqrt(maxPixels.toDouble() / pixelCount.toDouble()).toFloat()
            pxW = (pxW * fix).roundToInt().coerceAtLeast(1)
            pxH = (pxH * fix).roundToInt().coerceAtLeast(1)
        }
        while (pxW.toLong() * pxH.toLong() > maxPixels && (pxW > 1 || pxH > 1)) {
            if (pxW >= pxH) pxW-- else pxH--
        }

        val sizeMode = classifySize(safeW, safeH)
        val pad = if (showGround) (6f * effectiveScale) else 0f
        val cardLeft = pad
        val cardTop = pad
        val cardRight = pxW - pad
        val cardBottom = pxH - pad

        return WidgetLayoutMetrics(
            sizeMode = sizeMode,
            pxW = pxW,
            pxH = pxH,
            scale = effectiveScale,
            pad = pad,
            cardLeft = cardLeft,
            cardTop = cardTop,
            cardRight = cardRight,
            cardBottom = cardBottom,
            sceneBottom = cardBottom,
            barStripBottom = cardBottom,
            showBarStrip = false,
            showHourlyForecast = false
        )
    }

    /** Renders 12 Binder-safe RGB_565 animated frames for Android's ViewFlipper. */
    fun renderAnimatedWidgetFrames(
        forecast: WeatherForecast,
        config: WidgetConfig,
        widthDp: Int,
        heightDp: Int,
        density: Float = 2.5f,
        hourOverride: Double? = null,
        isSyncing: Boolean = false
    ): List<Bitmap> {
        val sharedScene = PixelWeatherEngine.SceneRenderer()
        val sharedPixels = IntArray(PixelWeatherEngine.CW * PixelWeatherEngine.CH)
        return List(ANIM_FRAME_COUNT) { idx ->
            renderWidgetBitmap(
                forecast = forecast,
                config = config,
                widthDp = widthDp,
                heightDp = heightDp,
                density = density,
                hourOverride = hourOverride,
                isSyncing = isSyncing,
                sceneTimeSec = ANIM_FRAME_T[idx],
                rainTimeSec = ANIM_FRAME_RAIN_T[idx],
                forAnimation = true,
                reusableScene = sharedScene,
                reusablePixels = sharedPixels
            )
        }
    }

    /**
     * Renders a crisp, zero-crop Android Bitmap matching the exact widget (widthDp x heightDp).
     * The pixel landscape is always full-bleed; optional stats float over it with ink-0 outlines.
     */
    fun renderWidgetBitmap(
        forecast: WeatherForecast,
        config: WidgetConfig,
        widthDp: Int,
        heightDp: Int,
        density: Float = 2.5f,
        hourOverride: Double? = null,
        isSyncing: Boolean = false,
        sceneTimeSec: Double = 0.0,
        rainTimeSec: Double = 0.0,
        forAnimation: Boolean = false,
        reusableScene: PixelWeatherEngine.SceneRenderer? = null,
        reusablePixels: IntArray? = null
    ): Bitmap {
        val m = computeWidgetLayout(
            widthDp = widthDp,
            heightDp = heightDp,
            density = density,
            showGround = config.showGround,
            forAnimation = forAnimation
        )
        val sc = m.scale
        val sizeMode = m.sizeMode

        val live = forecast.liveScene(
            useFahrenheit = config.useFahrenheit,
            hourOverride = hourOverride
        )
        val day = PixelWeatherEngine.createDay(
            hourly = live.hours,
            sunrise = live.sunrise,
            sunset = live.sunset,
            unitIsFahrenheit = config.useFahrenheit
        )
        val h = live.hour.coerceIn(0.0, day.last.toDouble())
        val palette = PixelWeatherEngine.paletteAt(day, h).withTheme(config.paletteTheme)
        val scene = reusableScene ?: PixelWeatherEngine.SceneRenderer()

        scene.render(day, palette, SceneState(h = h, t = sceneTimeSec, rainT = rainTimeSec, flash = 0.0, bolt = false))
        val pixels = reusablePixels ?: IntArray(PixelWeatherEngine.CW * PixelWeatherEngine.CH)
        PixelWeatherEngine.colorizeCard(scene.idx, day, h, palette, invert = false, outPixels = pixels)

        val rawLand = Bitmap.createBitmap(
            pixels, PixelWeatherEngine.CW, PixelWeatherEngine.CH, Bitmap.Config.ARGB_8888
        )
        val landSource = if (config.pixelScale == PixelScale.CHUNKY) {
            Bitmap.createScaledBitmap(rawLand, PixelWeatherEngine.CW / 2, PixelWeatherEngine.SH / 2, false).also { rawLand.recycle() }
        } else rawLand

        val bmpConfig = if (forAnimation) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        val out = Bitmap.createBitmap(m.pxW, m.pxH, bmpConfig)
        val canvas = Canvas(out)

        val cornerPx = config.cornerStyle.dpRadius * sc
        val ink0 = palette.mix[0]
        val ink2 = palette.mix[2]
        val ink3 = palette.mix[3]
        val groundColor = palette.a[4]
        val shadowColor = palette.a[5]

        val cardRect = RectF(m.cardLeft, m.cardTop, m.cardRight, m.cardBottom)

        // Opaque fill: RGB_565 cannot store transparency, XML clips the rounded silhouette.
        canvas.drawColor(if (config.showGround) groundColor else ink0)

        if (config.showGround) {
            val light = PixelWeatherEngine.lightAt(day.solar(h))
            val dx = PixelWeatherEngine.clamp((62.0 - light.x) / 50.0, -1.0, 1.0).toFloat() * 3.5f * sc
            val dy = (3f + PixelWeatherEngine.clamp((light.y - 19.0) / 43.0).toFloat() * 1.8f) * sc
            val shadowRect = RectF(cardRect.left + dx, cardRect.top + dy, cardRect.right + dx, cardRect.bottom + dy)
            val shRadius = max(2f, cornerPx - 2.5f * sc)
            canvas.drawRoundRect(shadowRect, shRadius, shRadius, Paint().apply { color = shadowColor; isAntiAlias = false })
        }

        val innerCorner = if (config.showGround) max(2f, cornerPx - 2.5f * sc) else cornerPx
        val clipPath = Path().apply { addRoundRect(cardRect, innerCorner, innerCorner, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clipPath)

        canvas.drawRect(cardRect, Paint().apply { color = ink0 })

        val pixelPaint = Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
            isDither = false
        }

        val sceneRect = RectF(cardRect.left, cardRect.top, cardRect.right, m.sceneBottom)
        val landSrcRect = computeLandscapeSrcRect(landSource.width, landSource.height, sceneRect.width(), sceneRect.height())
        canvas.drawBitmap(landSource, landSrcRect, sceneRect, pixelPaint)
        if (!landSource.isRecycled) landSource.recycle()
        if (rawLand !== landSource && !rawLand.isRecycled) rawLand.recycle()

        val padX = (if (sizeMode == WidgetSizeMode.COMPACT) 9f else 11f) * sc
        val padY = (if (sizeMode == WidgetSizeMode.COMPACT) 8f else 9f) * sc
        var tempLeftX = sceneRect.right - padX

        if (config.showTemperature) {
            val curTemp = day.temp(h).roundToInt()
            val maxTempH = (sceneRect.height() * (if (sizeMode == WidgetSizeMode.COMPACT) 0.30f else 0.36f)).coerceIn(20f * sc, 46f * sc)
            val maxTempW = sceneRect.width() * (if (sizeMode == WidgetSizeMode.COMPACT) 0.36f else 0.40f)
            tempLeftX = drawPixelTemperature(
                canvas = canvas,
                tempValue = curTemp,
                rightX = sceneRect.right - padX,
                topY = sceneRect.top + padY,
                maxHeight = maxTempH,
                maxWidth = maxTempW,
                inkFill = ink3,
                inkShadow = ink0
            )
        }

        val textX = sceneRect.left + padX
        val maxTextW = max(40f * sc, tempLeftX - textX - 8f * sc)
        var curY = sceneRect.top + padY

        val cityPaint = Paint().apply {
            isAntiAlias = false
            color = ink3
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = (if (sizeMode == WidgetSizeMode.COMPACT) 12.5f else 14.5f) * sc
        }
        val condPaint = Paint().apply {
            isAntiAlias = false
            color = ink3
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = (if (sizeMode == WidgetSizeMode.COMPACT) 10.5f else 11.5f) * sc
        }
        val chipPaint = Paint().apply {
            isAntiAlias = false
            color = ink3
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = (if (sizeMode == WidgetSizeMode.COMPACT) 8.5f else 9.5f) * sc
        }

        fun drawOutlinedText(txt: String, x: Float, y: Float, fillPaint: Paint) {
            val stroke = Paint(fillPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(2.0f, 2.4f * sc)
                strokeJoin = Paint.Join.MITER
                color = ink0
            }
            canvas.drawText(txt, x, y, stroke)
            canvas.drawText(txt, x, y, fillPaint)
        }

        if (config.showCityCondition) {
            curY += cityPaint.textSize * 0.92f
            drawOutlinedText(ellipsize(forecast.cityName, cityPaint, maxTextW), textX, curY, cityPaint)
            val condText = PixelWeatherEngine.conditionLabel(day, h, config.use24h)
            curY += condPaint.textSize * 1.26f
            drawOutlinedText(ellipsize(condText, condPaint, maxTextW), textX, curY, condPaint)
        }

        val chips = floatingStatChips(forecast, config, day, h, live.hours, isSyncing)
        if (chips.isNotEmpty()) {
            val chipH = chipPaint.textSize * 1.35f
            val gapX = 8f * sc
            val maxClusterW = sceneRect.width() - padX * 2f
            var chipX = textX
            var chipY = if (config.showCityCondition) curY + chipH else sceneRect.top + padY + chipPaint.textSize
            val bottomLimit = sceneRect.bottom - 6f * sc
            for (chip in chips) {
                val label = ellipsize(chip, chipPaint, maxClusterW)
                val w = chipPaint.measureText(label)
                if (chipX > textX && chipX + w > textX + maxClusterW) {
                    chipX = textX
                    chipY += chipH
                }
                if (chipY > bottomLimit) break
                drawOutlinedText(label, chipX, chipY, chipPaint)
                chipX += w + gapX
            }
        }

        val borderPaint = Paint().apply {
            style = Paint.Style.STROKE
            color = ink0
            alpha = 90
            strokeWidth = max(1.2f, sc)
            isAntiAlias = false
        }
        canvas.drawRoundRect(cardRect, innerCorner, innerCorner, borderPaint)
        canvas.restore()

        return out
    }

    private fun floatingStatChips(
        forecast: WeatherForecast,
        config: WidgetConfig,
        day: PixelWeatherEngine.PixelWeatherDay,
        h: Double,
        hours: List<PixelWeatherHour>,
        isSyncing: Boolean
    ): List<String> {
        val idx = h.roundToInt().coerceIn(0, day.last)
        val hr = hours.getOrNull(idx) ?: day.hours[idx]
        val unit = if (config.useFahrenheit) "F" else "C"
        val chips = mutableListOf<String>()
        if (config.showFeelsLike) chips += "FL ${hr.feelsLike.roundToInt()}°$unit"
        if (config.showHiLo) {
            val hi = forecast.highTemp(config.useFahrenheit).roundToInt()
            val lo = forecast.lowTemp(config.useFahrenheit).roundToInt()
            chips += "H$hi L$lo"
        }
        if (config.showWind) chips += "W ${hr.windKmh.roundToInt()}km/h"
        if (config.showHumidity) chips += "RH ${hr.humidity}%"
        if (config.showRainChance) chips += "RN ${hr.precipProb}%"
        if (config.showAqi) {
            val aq = forecast.airQuality
            val n = aq?.usAqi ?: aq?.europeanAqi
            chips += if (n != null) "AQI $n" else "AQI --"
        }
        if (config.showLocalTime) {
            chips += if (isSyncing) "SYNC" else localTimeLabel(forecast, config.use24h)
        }
        return chips
    }

    private fun localTimeLabel(forecast: WeatherForecast, use24h: Boolean): String {
        val tz = try {
            TimeZone.getTimeZone(forecast.timezone.ifBlank { TimeZone.getDefault().id })
        } catch (_: Exception) {
            TimeZone.getDefault()
        }
        val cal = Calendar.getInstance(tz)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        return if (use24h) {
            String.format(Locale.US, "%02d:%02d", hour, minute)
        } else {
            val h12 = if (hour % 12 == 0) 12 else hour % 12
            val ampm = if (hour < 12) "AM" else "PM"
            String.format(Locale.US, "%d:%02d %s", h12, minute, ampm)
        }
    }

    private fun drawPixelTemperature(
        canvas: Canvas,
        tempValue: Int,
        rightX: Float,
        topY: Float,
        maxHeight: Float,
        maxWidth: Float,
        inkFill: Int,
        inkShadow: Int
    ): Float {
        val negative = tempValue < 0
        val digitsStr = abs(tempValue).toString()
        val dw = PixelWeatherEngine.DIGIT_W
        val dh = PixelWeatherEngine.DIGIT_H
        val degW = PixelWeatherEngine.DEGREE_W
        val step = PixelWeatherEngine.NUM_STEP
        val drop = PixelWeatherEngine.DROP
        val minusW = 11 * PixelWeatherEngine.K
        val minusGap = 4 * PixelWeatherEngine.K

        val totalCellsW = (if (negative) minusW + minusGap else 0) +
            (digitsStr.length - 1) * step + dw + 4 * PixelWeatherEngine.K + degW + drop
        val totalCellsH = dh + drop
        val cellPx = min(maxHeight / totalCellsH, maxWidth / totalCellsW)
        val px = IntArray(totalCellsW * totalCellsH)

        fun stamp(x0: Int, y0: Int, w: Int, h: Int, mask: ByteArray?) {
            for (pass in 0 until 2) {
                val shift = if (pass == 0) drop else 0
                val col = if (pass == 0) inkShadow else inkFill
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        if (mask != null && mask[y * w + x].toInt() == 0) continue
                        val xx = x0 + x + shift
                        val yy = y0 + y + shift
                        if (xx in 0 until totalCellsW && yy in 0 until totalCellsH) px[yy * totalCellsW + xx] = col
                    }
                }
            }
        }

        var cursorX = 0
        if (negative) {
            stamp(0, 14 * PixelWeatherEngine.K, minusW, 4 * PixelWeatherEngine.K, null)
            cursorX += minusW + minusGap
        }
        for (idx in digitsStr.indices) {
            val d = digitsStr[idx] - '0'
            stamp(cursorX, 0, dw, dh, PixelWeatherEngine.DIGITS[d.coerceIn(0, 9)])
            cursorX += if (idx < digitsStr.lastIndex) step else dw
        }
        stamp(cursorX + 4 * PixelWeatherEngine.K, 0, degW, degW, PixelWeatherEngine.DEGREE)

        val tempBmp = Bitmap.createBitmap(px, totalCellsW, totalCellsH, Bitmap.Config.ARGB_8888)
        val drawW = totalCellsW * cellPx
        val drawH = totalCellsH * cellPx
        val leftX = rightX - drawW
        canvas.drawBitmap(tempBmp, null, RectF(leftX, topY, rightX, topY + drawH), Paint().apply { isAntiAlias = false; isFilterBitmap = false })
        tempBmp.recycle()
        return leftX
    }

    fun computeLandscapeSrcRect(srcW: Int, srcH: Int, dstW: Float, dstH: Float): Rect {
        val srcAspect = srcW.toFloat() / srcH.toFloat()
        val dstAspect = dstW / dstH
        return if (dstAspect > srcAspect) {
            val targetH = (srcW / dstAspect).roundToInt().coerceIn(1, srcH)
            val top = ((srcH - targetH) * 0.44f).roundToInt().coerceIn(0, srcH - targetH)
            Rect(0, top, srcW, top + targetH)
        } else {
            val targetW = (srcH * dstAspect).roundToInt().coerceIn(1, srcW)
            val left = ((srcW - targetW) * 0.52f).roundToInt().coerceIn(0, srcW - targetW)
            Rect(left, 0, left + targetW, srcH)
        }
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }
}
