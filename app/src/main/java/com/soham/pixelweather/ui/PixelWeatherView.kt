package com.soham.pixelweather.ui

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.soham.pixelweather.data.WeatherForecast
import com.soham.pixelweather.engine.PixelWeatherEngine
import com.soham.pixelweather.engine.SceneState
import kotlin.math.*

/**
 * Live 30–60fps animated Pixel Weather View for the main app.
 * Faithfully implements spring-damped hour scrubbing, rolling temperature digits,
 * 12fps world steps + 24fps rain, lightning strikes, and direct touch dragging on the bar strip.
 */
class PixelWeatherView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val scene = PixelWeatherEngine.SceneRenderer()
    private val pixels = IntArray(PixelWeatherEngine.CW * PixelWeatherEngine.CH)
    private val cellBitmap = Bitmap.createBitmap(
        PixelWeatherEngine.CW,
        PixelWeatherEngine.CH,
        Bitmap.Config.ARGB_8888
    )

    private var forecast: WeatherForecast? = null
    private var day: PixelWeatherEngine.PixelWeatherDay? = null
    private var useFahrenheit = false
    private var use24h = false
    private var showGround = true

    // Spring physics state
    private var currentH = 12.0
    private var targetH = 12.0
    private var velH = 0.0
    private var displayTemp = 20.0
    private var velTemp = 0.0
    private var press = 0.0
    private var isDragging = false

    // Animation timing
    private val startTimeMs = SystemClock.uptimeMillis()
    private var lastFrameMs = startTimeMs
    private var calmSinceMs = startTimeMs
    private var lastStrikeMs = -10_000L
    private var running = false

    var onHourScrubbed: ((Double) -> Unit)? = null

    private val pixelPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }
    private val cardRect = RectF()
    private val clipPath = Path()

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            stepPhysics()
            invalidate()
            postOnAnimation(this)
        }
    }

    fun setWeatherData(
        fc: WeatherForecast,
        fahrenheit: Boolean,
        clock24h: Boolean,
        ground: Boolean,
        snapHour: Double? = null
    ) {
        val changedCity = forecast?.cityId != fc.cityId || useFahrenheit != fahrenheit
        forecast = fc
        useFahrenheit = fahrenheit
        use24h = clock24h
        showGround = ground
        val newDay = PixelWeatherEngine.createDay(
            hourly = fc.hourlyInUnit(fahrenheit),
            sunrise = fc.sunrise,
            sunset = fc.sunset,
            unitIsFahrenheit = fahrenheit
        )
        day = newDay
        if (snapHour != null) {
            targetH = snapHour.coerceIn(0.0, newDay.last.toDouble())
            if (changedCity) {
                currentH = targetH
                velH = 0.0
                displayTemp = newDay.temp(currentH)
                velTemp = 0.0
            }
        } else if (changedCity) {
            targetH = fc.currentHour.coerceIn(0.0, newDay.last.toDouble())
            currentH = targetH
            velH = 0.0
            displayTemp = newDay.temp(currentH)
            velTemp = 0.0
        }
        invalidate()
    }

    fun setTargetHour(h: Double) {
        val d = day ?: return
        targetH = h.coerceIn(0.0, d.last.toDouble())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        lastFrameMs = SystemClock.uptimeMillis()
        postOnAnimation(frameRunnable)
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }

    private fun stepPhysics() {
        val d = day ?: return
        val now = SystemClock.uptimeMillis()
        val dtTotal = ((now - lastFrameMs) / 1000.0).coerceIn(0.0, 0.06)
        lastFrameMs = now

        val dt = 1.0 / 120.0
        var rem = dtTotal
        while (rem >= dt) {
            val k = if (isDragging) 420.0 else 42.0
            val c = if (isDragging) 36.0 else 10.5
            val acc = -k * (currentH - targetH) - c * velH
            velH += acc * dt
            currentH = (currentH + velH * dt).coerceIn(0.0, d.last.toDouble())

            val desiredTemp = d.temp(currentH).roundToInt().toDouble()
            val accT = -210.0 * (displayTemp - desiredTemp) - 24.0 * velTemp
            velTemp += accT * dt
            displayTemp += velTemp * dt

            press += ((if (isDragging) 1.0 else 0.0) - press) * min(1.0, dt * 18.0)
            rem -= dt
        }

        val levels = d.levels(currentH)
        if (levels.bolt < 0.8 || levels.rain <= 0.5 || abs(velH) > 1.5) {
            calmSinceMs = now
        } else if (now - calmSinceMs > 380 && now - lastStrikeMs > 4600) {
            lastStrikeMs = now
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = day ?: return
        val fc = forecast ?: return
        if (width <= 0 || height <= 0) return

        val now = SystemClock.uptimeMillis()
        val seconds = (now - startTimeMs) / 1000.0
        val h = currentH.coerceIn(0.0, 23.999)
        val lv = d.levels(h)
        val t = floor(seconds * 12.0 + 0.001) / 12.0
        val rainT = if (lv.rain > 0.02) floor(seconds * 24.0 + 0.001) / 24.0 else 0.0

        val sinceStrike = (now - lastStrikeMs).toDouble()
        val invert = sinceStrike in 0.0..85.0 || sinceStrike in 150.0..270.0
        val flash = if (sinceStrike < 270.0 && sinceStrike >= 0.0) 0.9
        else max(0.0, 0.9 * exp((270.0 - sinceStrike) / 190.0) - 0.02)

        val P = PixelWeatherEngine.paletteAt(d, h)
        scene.render(d, P, SceneState(h = h, t = t, rainT = rainT, flash = flash, bolt = sinceStrike in 0.0..400.0))
        PixelWeatherEngine.drawTemperature(scene.idx, displayTemp)
        PixelWeatherEngine.drawStrip(scene.idx, d, h, press = press, sinceMs = sinceStrike.coerceIn(0.0, 2000.0))
        PixelWeatherEngine.colorizeCard(scene.idx, d, h, P, invert = invert, outPixels = pixels)
        cellBitmap.setPixels(pixels, 0, PixelWeatherEngine.CW, 0, 0, PixelWeatherEngine.CW, PixelWeatherEngine.CH)

        val density = resources.displayMetrics.density
        val pad = if (showGround) 12f * density else 0f
        val corner = 18f * density

        // Fit card with original CW:CH aspect ratio inside view
        val availW = width - pad * 2f
        val availH = height - pad * 2f
        val aspect = PixelWeatherEngine.CW.toFloat() / PixelWeatherEngine.CH.toFloat()
        val drawW: Float
        val drawH: Float
        if (availW / availH > aspect) {
            drawH = availH
            drawW = availH * aspect
        } else {
            drawW = availW
            drawH = availW / aspect
        }
        val left = (width - drawW) / 2f
        val top = (height - drawH) / 2f
        cardRect.set(left, top, left + drawW, top + drawH)

        if (showGround) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (invert) P.a[0] else P.a[4] }
            canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), corner, corner, bgPaint)

            val light = PixelWeatherEngine.lightAt(d.solar(h))
            val dx = PixelWeatherEngine.clamp((62.0 - light.x) / 50.0, -1.0, 1.0).toFloat() * 5f * density
            val dy = (4f + PixelWeatherEngine.clamp((light.y - 19.0) / 43.0).toFloat() * 2.5f) * density
            val shPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (invert) P.a[1] else P.a[5] }
            canvas.drawRoundRect(
                RectF(cardRect.left + dx, cardRect.top + dy, cardRect.right + dx, cardRect.bottom + dy),
                14f * density, 14f * density, shPaint
            )
        }

        clipPath.reset()
        clipPath.addRoundRect(cardRect, 14f * density, 14f * density, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawBitmap(cellBitmap, null, cardRect, pixelPaint)

        // Overlay crisp location + condition text on top-left & axis labels along bottom strip
        val ink0 = P.mix[0]
        val ink2 = P.mix[2]
        val ink3 = P.mix[3]
        val cityPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink3
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = 15.5f * density
            setShadowLayer(2f * density, 1f * density, 1f * density, ink0)
        }
        val condPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink3
            alpha = 235
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = 12f * density
            setShadowLayer(2f * density, 1f * density, 1f * density, ink0)
        }
        val lx = cardRect.left + 12f * density
        canvas.drawText(fc.cityName, lx, cardRect.top + 24f * density, cityPaint)
        canvas.drawText(PixelWeatherEngine.conditionLabel(d, h, use24h), lx, cardRect.top + 40f * density, condPaint)

        // Axis labels along bottom strip (0, 6, 12, 18)
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink2
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = 9.5f * density
            textAlign = Paint.Align.CENTER
        }
        val axisY = cardRect.bottom - 4.5f * density
        for (ah in intArrayOf(0, 6, 12, 18)) {
            val cellX = PixelWeatherEngine.hourToCell(ah.toDouble())
            val x = cardRect.left + (cellX / PixelWeatherEngine.CW).toFloat() * cardRect.width()
            val lbl = if (ah == 0 && !use24h) "12 am" else PixelWeatherEngine.hourLabel(ah.toDouble(), use24h)
            canvas.drawText(lbl, x, axisY, axisPaint)
        }

        // Inset hairline border
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = ink0
            alpha = 80
            strokeWidth = max(1.5f, density)
        }
        canvas.drawRoundRect(cardRect, 14f * density, 14f * density, border)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val d = day ?: return super.onTouchEvent(event)
        if (cardRect.width() <= 0f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                scrubAtX(event.x, d.last)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                scrubAtX(event.x, d.last)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                targetH = targetH.roundToInt().toDouble().coerceIn(0.0, d.last.toDouble())
                onHourScrubbed?.invoke(targetH)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun scrubAtX(x: Float, last: Int) {
        val frac = ((x - cardRect.left) / cardRect.width()).coerceIn(0f, 1f)
        val cellX = frac * PixelWeatherEngine.CW
        val h = ((cellX - (PixelWeatherEngine.TICK0 + PixelWeatherEngine.BAR / 2.0)) / PixelWeatherEngine.PITCH)
            .coerceIn(0.0, last.toDouble())
        targetH = h
        onHourScrubbed?.invoke(h)
    }
}
