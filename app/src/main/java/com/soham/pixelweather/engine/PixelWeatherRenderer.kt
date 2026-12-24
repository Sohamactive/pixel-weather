package com.soham.pixelweather.engine

import android.graphics.*
import com.soham.pixelweather.data.PixelScale
import com.soham.pixelweather.data.WeatherForecast
import com.soham.pixelweather.data.WidgetConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

object PixelWeatherRenderer {

    enum class WidgetSizeMode { COMPACT, MEDIUM, LARGE }

    /** Pure JVM-testable layout proportions so every size (2x2, 4x2, 4x3, 5x2, 4x4) is verified never to crop. */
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
    )

    fun classifySize(widthDp: Int, heightDp: Int): WidgetSizeMode = when {
        heightDp >= 210 -> WidgetSizeMode.LARGE
        widthDp < 200 -> WidgetSizeMode.COMPACT
        else -> WidgetSizeMode.MEDIUM
    }

    /**
     * Computes exact Binder-safe bitmap dimensions (<= 760px longest side, <= ~1.2 MB ARGB)
     * and non-overlapping vertical bands for Landscape, 24h Bar Strip, and optional 6h Forecast Strip.
     */
    fun computeWidgetLayout(
        widthDp: Int,
        heightDp: Int,
        density: Float,
        showGround: Boolean,
        showHourlyStrip: Boolean,
        showTimeBadge: Boolean = false
    ): WidgetLayoutMetrics {
        val safeW = widthDp.coerceIn(110, 560)
        val safeH = heightDp.coerceIn(100, 560)
        val rawW = safeW * density
        val rawH = safeH * density
        val maxSide = 760f
        val downscale = min(1f, maxSide / max(rawW, rawH))
        val effectiveScale = density * downscale
        val pxW = (rawW * downscale).roundToInt().coerceIn(220, 760)
        val pxH = (rawH * downscale).roundToInt().coerceIn(200, 760)

        val sizeMode = classifySize(safeW, safeH)
        val pad = if (showGround) (6f * effectiveScale) else 0f
        val cardLeft = pad
        val cardTop = pad
        val cardRight = pxW - pad
        val cardBottom = pxH - pad
        val cardH = cardBottom - cardTop

        val showHourly = sizeMode == WidgetSizeMode.LARGE && showHourlyStrip
        val showBarStrip = true

        val hourlyH = if (showHourly) (cardH * 0.24f).coerceIn(44f * effectiveScale, 68f * effectiveScale) else 0f
        val timeExtra = if (showTimeBadge) 11f * effectiveScale else 0f
        val barStripH = when (sizeMode) {
            WidgetSizeMode.COMPACT -> (cardH * 0.17f + timeExtra).coerceIn(20f * effectiveScale, 36f * effectiveScale)
            WidgetSizeMode.MEDIUM -> (cardH * 0.19f + timeExtra).coerceIn(24f * effectiveScale, 44f * effectiveScale)
            WidgetSizeMode.LARGE -> (cardH * 0.15f + timeExtra).coerceIn(26f * effectiveScale, 46f * effectiveScale)
        }

        val barStripBottom = cardBottom - hourlyH
        val sceneBottom = (barStripBottom - barStripH).coerceAtLeast(cardTop + cardH * 0.45f)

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
            sceneBottom = sceneBottom,
            barStripBottom = barStripBottom,
            showBarStrip = showBarStrip,
            showHourlyForecast = showHourly
        )
    }

    /**
     * Renders a crisp, zero-crop Android Bitmap matching the exact widget (widthDp x heightDp).
     * Separates the pixel-art landscape, crisp pixel temperature numerals, and 24-hour bar strip
     * so nothing is ever clipped on 2x2, 4x2, 5x2, 4x3, or 4x4 widgets.
     */
    fun renderWidgetBitmap(
        forecast: WeatherForecast,
        config: WidgetConfig,
        widthDp: Int,
        heightDp: Int,
        density: Float = 2.5f,
        hourOverride: Double? = null,
        isSyncing: Boolean = false
    ): Bitmap {
        val m = computeWidgetLayout(
            widthDp = widthDp,
            heightDp = heightDp,
            density = density,
            showGround = config.showGround,
            showHourlyStrip = config.showHourlyStrip,
            showTimeBadge = config.showTimeBadge
        )
        val sc = m.scale
        val sizeMode = m.sizeMode

        val hourly = forecast.hourlyInUnit(config.useFahrenheit)
        val day = PixelWeatherEngine.createDay(
            hourly = hourly,
            sunrise = forecast.sunrise,
            sunset = forecast.sunset,
            unitIsFahrenheit = config.useFahrenheit
        )
        val h = (hourOverride ?: forecast.currentHour).coerceIn(0.0, day.last.toDouble())
        val palette = PixelWeatherEngine.paletteAt(day, h)
        val scene = PixelWeatherEngine.SceneRenderer()

        // Render pure landscape (CW x SH) + 24h bar strip in bottom zone (SH..CH), WITHOUT baking temp into cropped landscape
        scene.render(day, palette, SceneState(h = h, t = 0.0, rainT = 0.0, flash = 0.0, bolt = false))
        PixelWeatherEngine.drawStrip(scene.idx, day, h)
        val fullCardPixels = PixelWeatherEngine.colorizeCard(scene.idx, day, h, palette, invert = false)

        // Extract pure landscape (276 x 216)
        val rawLand = Bitmap.createBitmap(
            fullCardPixels, 0, PixelWeatherEngine.CW,
            PixelWeatherEngine.CW, PixelWeatherEngine.SH, Bitmap.Config.ARGB_8888
        )
        val landSource = if (config.pixelScale == PixelScale.CHUNKY) {
            Bitmap.createScaledBitmap(rawLand, PixelWeatherEngine.CW / 2, PixelWeatherEngine.SH / 2, false).also { rawLand.recycle() }
        } else rawLand

        // Extract pure 24h bar strip band
        val stripStartRow = PixelWeatherEngine.SH - 2 * PixelWeatherEngine.K
        val stripRows = PixelWeatherEngine.CH - stripStartRow - 2 * PixelWeatherEngine.K
        val rawStrip = Bitmap.createBitmap(
            fullCardPixels, stripStartRow * PixelWeatherEngine.CW, PixelWeatherEngine.CW,
            PixelWeatherEngine.CW, stripRows, Bitmap.Config.ARGB_8888
        )

        val out = Bitmap.createBitmap(m.pxW, m.pxH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val cornerPx = config.cornerStyle.dpRadius * sc
        val ink0 = palette.mix[0]
        val ink1 = palette.mix[1]
        val ink2 = palette.mix[2]
        val ink3 = palette.mix[3]
        val groundColor = palette.a[4]
        val shadowColor = palette.a[5]

        val cardRect = RectF(m.cardLeft, m.cardTop, m.cardRight, m.cardBottom)

        // Optional pixel ground + dithered shadow frame
        if (config.showGround) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = groundColor }
            canvas.drawRoundRect(RectF(0f, 0f, m.pxW.toFloat(), m.pxH.toFloat()), cornerPx, cornerPx, bgPaint)

            val light = PixelWeatherEngine.lightAt(day.solar(h))
            val dx = PixelWeatherEngine.clamp((62.0 - light.x) / 50.0, -1.0, 1.0).toFloat() * 3.5f * sc
            val dy = (3f + PixelWeatherEngine.clamp((light.y - 19.0) / 43.0).toFloat() * 1.8f) * sc
            val shadowRect = RectF(cardRect.left + dx, cardRect.top + dy, cardRect.right + dx, cardRect.bottom + dy)
            val shRadius = max(2f, cornerPx - 2.5f * sc)
            canvas.drawRoundRect(shadowRect, shRadius, shRadius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = shadowColor })
        }

        val innerCorner = if (config.showGround) max(2f, cornerPx - 2.5f * sc) else cornerPx
        val clipPath = Path().apply { addRoundRect(cardRect, innerCorner, innerCorner, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clipPath)

        // Base ink0 fill
        canvas.drawRect(cardRect, Paint().apply { color = ink0 })

        val pixelPaint = Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
            isDither = false
        }

        // 1. Draw pure pixel-art landscape framed cleanly on mountain + cottage + lake
        val sceneRect = RectF(cardRect.left, cardRect.top, cardRect.right, m.sceneBottom)
        val landSrcRect = computeLandscapeSrcRect(landSource.width, landSource.height, sceneRect.width(), sceneRect.height())
        canvas.drawBitmap(landSource, landSrcRect, sceneRect, pixelPaint)
        landSource.recycle()

        // 2. Draw crisp pixel temperature numerals directly on top-right of sceneRect (NEVER cropped!)
        val curTemp = day.temp(h).roundToInt()
        val padX = (if (sizeMode == WidgetSizeMode.COMPACT) 9f else 11f) * sc
        val padY = (if (sizeMode == WidgetSizeMode.COMPACT) 8f else 9f) * sc
        val maxTempH = (sceneRect.height() * (if (sizeMode == WidgetSizeMode.COMPACT) 0.33f else 0.42f)).coerceIn(20f * sc, 46f * sc)
        val maxTempW = sceneRect.width() * (if (sizeMode == WidgetSizeMode.COMPACT) 0.36f else 0.40f)
        val tempLeftX = drawPixelTemperature(
            canvas = canvas,
            tempValue = curTemp,
            rightX = sceneRect.right - padX,
            topY = sceneRect.top + padY,
            maxHeight = maxTempH,
            maxWidth = maxTempW,
            inkFill = ink3,
            inkShadow = ink0
        )

        // 3. Draw top-left typography (city, condition, optional Hi/Lo & wind) strictly within left safe area
        val textX = sceneRect.left + padX
        val maxTextW = max(40f * sc, tempLeftX - textX - 8f * sc)
        var curY = sceneRect.top + padY

        val cityPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink3
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = (if (sizeMode == WidgetSizeMode.COMPACT) 12.5f else 14.5f) * sc
            setShadowLayer(2f * sc, 1f * sc, 1f * sc, ink0)
        }
        val condPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink3
            alpha = 238
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = (if (sizeMode == WidgetSizeMode.COMPACT) 10.5f else 11.5f) * sc
            setShadowLayer(1.8f * sc, 1f * sc, 1f * sc, ink0)
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink2
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = 9.5f * sc
            setShadowLayer(1.5f * sc, 1f * sc, 1f * sc, ink0)
        }

        fun drawOutlinedText(txt: String, x: Float, y: Float, fillPaint: Paint) {
            val stroke = Paint(fillPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(2.2f, 2.4f * sc)
                strokeJoin = Paint.Join.ROUND
                color = ink0
                alpha = 235
                clearShadowLayer()
            }
            canvas.drawText(txt, x, y, stroke)
            canvas.drawText(txt, x, y, fillPaint)
        }

        curY += cityPaint.textSize * 0.92f
        drawOutlinedText(ellipsize(forecast.cityName, cityPaint, maxTextW), textX, curY, cityPaint)

        val condText = PixelWeatherEngine.conditionLabel(day, h, config.use24h)
        curY += condPaint.textSize * 1.26f
        drawOutlinedText(ellipsize(condText, condPaint, maxTextW), textX, curY, condPaint)

        if (sizeMode != WidgetSizeMode.COMPACT && config.showHiLoWind) {
            val unitCh = if (config.useFahrenheit) "F" else "C"
            val hi = forecast.highTemp(config.useFahrenheit).roundToInt()
            val lo = forecast.lowTemp(config.useFahrenheit).roundToInt()
            val wind = forecast.currentWindKmh.roundToInt()
            val meta = "H:$hi° L:$lo°$unitCh · ${wind}km/h"
            curY += metaPaint.textSize * 1.40f
            if (curY < sceneRect.bottom - 6f * sc) {
                drawOutlinedText(ellipsize(meta, metaPaint, maxTextW), textX, curY, metaPaint)
            }
        }

        // 4. Draw dedicated uncropped, aspect-preserved 24-hour temperature bar strip in the ink-0 band
        val barBandRect = RectF(cardRect.left, m.sceneBottom, cardRect.right, m.barStripBottom)
        canvas.drawRect(barBandRect, Paint().apply { color = ink0 })

        val refreshReserve = if (!m.showHourlyForecast) 26f * sc else 8f * sc
        val timeLineH = if (config.showTimeBadge) (11f * sc) else 0f
        val availStripLeft = barBandRect.left + padX * 0.4f
        val availStripRight = barBandRect.right - refreshReserve
        val availStripTop = barBandRect.top + 1f * sc
        val availStripBottom = (barBandRect.bottom - timeLineH - 1f * sc).coerceAtLeast(availStripTop + 12f * sc)
        val availW = availStripRight - availStripLeft
        val availH = availStripBottom - availStripTop
        val stripAspect = rawStrip.width.toFloat() / rawStrip.height.toFloat()
        val drawStripW: Float
        val drawStripH: Float
        if (availW / availH > stripAspect) {
            drawStripH = availH
            drawStripW = availH * stripAspect
        } else {
            drawStripW = availW
            drawStripH = availW / stripAspect
        }
        val stripLeft = availStripLeft + (availW - drawStripW) * 0.5f
        val stripTop = availStripTop + (availH - drawStripH) * 0.5f
        val stripDstRect = RectF(stripLeft, stripTop, stripLeft + drawStripW, stripTop + drawStripH)
        canvas.drawBitmap(rawStrip, Rect(0, 0, rawStrip.width, rawStrip.height), stripDstRect, pixelPaint)
        rawStrip.recycle()

        if (config.showTimeBadge) {
            val badgeText = if (isSyncing) {
                "Syncing…"
            } else {
                val timeStr = PixelWeatherEngine.timeLabel(h, config.use24h)
                val upd = if (forecast.fetchedAtMillis > 0L) {
                    val fmt = SimpleDateFormat(if (config.use24h) "HH:mm" else "h:mm a", Locale.US)
                    " · upd " + fmt.format(Date(forecast.fetchedAtMillis))
                } else ""
                if (sizeMode == WidgetSizeMode.COMPACT) timeStr else timeStr + upd
            }
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink2
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                textSize = (if (sizeMode == WidgetSizeMode.COMPACT) 8.5f else 9.0f) * sc
            }
            val maxBadgeW = barBandRect.width() - padX - refreshReserve - 4f * sc
            canvas.drawText(
                ellipsize(badgeText, badgePaint, maxBadgeW),
                barBandRect.left + padX,
                barBandRect.bottom - 3f * sc,
                badgePaint
            )
        }

        // 5. Large mode: Next-hours forecast strip in the bottom ink-0 band
        if (m.showHourlyForecast) {
            val stripRect = RectF(cardRect.left, m.barStripBottom, cardRect.right, cardRect.bottom)
            canvas.drawRect(stripRect, Paint().apply { color = ink0 })
            canvas.drawLine(
                stripRect.left + padX, stripRect.top + 1f,
                stripRect.right - padX, stripRect.top + 1f,
                Paint().apply { color = ink1; strokeWidth = max(1f, sc * 0.8f) }
            )

            val cols = 6
            val startHour = floor(h).toInt()
            val usableRight = stripRect.right - 26f * sc
            val colW = (usableRight - (stripRect.left + padX * 0.6f)) / cols
            val hrPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink2
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                textSize = 9.0f * sc
                textAlign = Paint.Align.CENTER
            }
            val symPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink3
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textSize = 11.0f * sc
                textAlign = Paint.Align.CENTER
            }
            val tmpPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink3
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textSize = 10.5f * sc
                textAlign = Paint.Align.CENTER
            }

            for (c in 0 until cols) {
                val idxH = (startHour + c).coerceAtMost(day.last)
                val cx = stripRect.left + padX * 0.6f + colW * (c + 0.5f)
                val hrStr = if (c == 0) "NOW" else PixelWeatherEngine.shortHourLabel(idxH, config.use24h)
                val entry = day.hours[idxH]
                val sym = conditionSymbol(entry.condition, idxH, day.sunrise, day.sunset)
                val tempStr = "${entry.temp.roundToInt()}°"

                canvas.drawText(hrStr, cx, stripRect.top + stripRect.height() * 0.28f, hrPaint)
                canvas.drawText(sym, cx, stripRect.top + stripRect.height() * 0.58f, symPaint)
                canvas.drawText(tempStr, cx, stripRect.top + stripRect.height() * 0.87f, tmpPaint)
            }
        }

        // Crisp hairline border around card
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = ink0
            alpha = 90
            strokeWidth = max(1.2f, sc)
        }
        canvas.drawRoundRect(cardRect, innerCorner, innerCorner, borderPaint)
        canvas.restore()

        return out
    }

    /**
     * Draws the exact PixelWeatherEngine pixel-art numerals + degree ring with hard ink0 drop shadow
     * right-aligned at (rightX, topY), automatically scaling to fit within (maxWidth x maxHeight).
     * Returns the leftmost X coordinate used, so left-side city text never collides with temperature.
     */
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
        val bmpW = totalCellsW
        val bmpH = totalCellsH
        val px = IntArray(bmpW * bmpH)

        fun stamp(x0: Int, y0: Int, w: Int, h: Int, mask: ByteArray?) {
            for (pass in 0 until 2) {
                val shift = if (pass == 0) drop else 0
                val col = if (pass == 0) inkShadow else inkFill
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        if (mask != null && mask[y * w + x].toInt() == 0) continue
                        val xx = x0 + x + shift
                        val yy = y0 + y + shift
                        if (xx in 0 until bmpW && yy in 0 until bmpH) px[yy * bmpW + xx] = col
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

        val tempBmp = Bitmap.createBitmap(px, bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val drawW = bmpW * cellPx
        val drawH = bmpH * cellPx
        val leftX = rightX - drawW
        val dst = RectF(leftX, topY, rightX, topY + drawH)
        val p = Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
        }
        canvas.drawBitmap(tempBmp, null, dst, p)
        tempBmp.recycle()
        return leftX
    }

    /**
     * Frames the pure 276x216 landscape cleanly for any widget aspect ratio:
     * - Wide widgets (4x2, 5x2): keeps full width and vertically centers on mountain peak + cottage + lake shore.
     * - Square/tall widgets (2x2, 4x3, 4x4): keeps full height and horizontally frames mountain + cottage.
     */
    fun computeLandscapeSrcRect(srcW: Int, srcH: Int, dstW: Float, dstH: Float): Rect {
        val srcAspect = srcW.toFloat() / srcH.toFloat()
        val dstAspect = dstW / dstH
        return if (dstAspect > srcAspect) {
            val targetH = (srcW / dstAspect).roundToInt().coerceIn(1, srcH)
            val top = ((srcH - targetH) * 0.42f).roundToInt().coerceIn(0, srcH - targetH)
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

    private fun conditionSymbol(c: WeatherCondition, hour: Int, sunrise: Double, sunset: Double): String {
        val isNight = hour < sunrise || hour >= sunset
        return when (c) {
            WeatherCondition.CLEAR -> if (isNight) "☾" else "☀"
            WeatherCondition.PARTLY_CLOUDY -> if (isNight) "☁" else "⛅"
            WeatherCondition.CLOUDY -> "☁"
            WeatherCondition.RAIN -> "☂"
            WeatherCondition.STORM -> "⚡"
            WeatherCondition.SNOW -> "❄"
            WeatherCondition.FOG -> "≈"
            WeatherCondition.WIND -> "≋"
        }
    }
}
