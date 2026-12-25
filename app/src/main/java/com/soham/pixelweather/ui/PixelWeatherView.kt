package com.soham.pixelweather.ui

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.soham.pixelweather.R
import com.soham.pixelweather.data.PaletteTheme
import com.soham.pixelweather.data.WeatherForecast
import com.soham.pixelweather.data.withTheme
import com.soham.pixelweather.engine.PixelWeatherEngine
import com.soham.pixelweather.engine.SceneState
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

/**
 * Ultra-light, lag-free Pixel Weather View.
 * - Runs all PixelWeatherEngine rendering off the UI thread on a single background executor.
 * - Double-buffered Bitmaps: UI-thread onDraw() ONLY blits the pre-rendered Bitmap.
 * - Choreographer-paced ~30–60 FPS (16–33 ms) so rain, clouds, lake, smoke, and rolling
 *   temperature stay continuous. Busy frames drop instead of blocking UI scrolling.
 * - Auto-pauses when detached, hidden, or when MainActivity pauses.
 */
class PixelWeatherView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private fun newExecutor() = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PixelWeatherRender").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }

    private var renderExecutor = newExecutor()
    private val renderInFlight = AtomicBoolean(false)
    private val swapLock = Any()
    private val stateLock = Any()

    private val scene = PixelWeatherEngine.SceneRenderer()
    private val pixels = IntArray(PixelWeatherEngine.CW * PixelWeatherEngine.CH)
    private var frontBitmap = Bitmap.createBitmap(PixelWeatherEngine.CW, PixelWeatherEngine.CH, Bitmap.Config.ARGB_8888)
    private var backBitmap = Bitmap.createBitmap(PixelWeatherEngine.CW, PixelWeatherEngine.CH, Bitmap.Config.ARGB_8888)

    @Volatile private var hasRenderedFrame = false
    @Volatile private var lastPalette: PixelWeatherEngine.Palette? = null
    @Volatile private var lastInvert = false
    @Volatile private var lastRenderedH = 12.0

    @Volatile private var forecast: WeatherForecast? = null
    @Volatile private var day: PixelWeatherEngine.PixelWeatherDay? = null
    @Volatile private var useFahrenheit = false
    @Volatile private var use24h = false
    @Volatile private var showGround = true
    @Volatile private var paletteTheme = PaletteTheme.DYNAMIC_SKY

    @Volatile private var targetH = 12.0
    @Volatile private var isDragging = false
    private var currentH = 12.0
    private var velH = 0.0
    private var displayTemp = 20.0
    private var velTemp = 0.0
    private var press = 0.0
    private var pendingSnapHour: Double? = null
    private var pendingReset = false

    private val startTimeMs = SystemClock.uptimeMillis()
    private var lastStepMs = startTimeMs
    private var calmSinceMs = startTimeMs
    private var lastStrikeMs = -10_000L

    private var running = false
    private var attached = false
    private var activityResumed = true

    var onHourScrubbed: ((Double) -> Unit)? = null

    private val pixelPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
    }
    private val bgPaint = Paint()
    private val shPaint = Paint()
    private val borderPaint = Paint().apply { style = Paint.Style.STROKE }
    private val cityPaint = Paint()
    private val condPaint = Paint()
    private val strokePaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.MITER
    }
    private val axisPaint = Paint().apply { textAlign = Paint.Align.CENTER }
    private val cardRect = RectF()
    private val shadowRect = RectF()
    private val fullRect = RectF()
    private val clipPath = Path()

    private val silkBold: Typeface = ResourcesCompat.getFont(context, R.font.silkscreen_bold)
        ?: Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val silkReg: Typeface = ResourcesCompat.getFont(context, R.font.silkscreen_regular)
        ?: Typeface.MONOSPACE

    private val choreographer = Choreographer.getInstance()
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            requestBackgroundRender()
            choreographer.postFrameCallback(this)
        }
    }

    fun setWeatherData(
        fc: WeatherForecast,
        fahrenheit: Boolean,
        clock24h: Boolean,
        ground: Boolean,
        theme: PaletteTheme = PaletteTheme.DYNAMIC_SKY,
        snapHour: Double? = null
    ) {
        val live = fc.liveScene(fahrenheit, hourOverride = snapHour)
        val changedCity = forecast?.cityId != fc.cityId || useFahrenheit != fahrenheit
        forecast = fc
        useFahrenheit = fahrenheit
        use24h = clock24h
        showGround = ground
        paletteTheme = theme
        val newDay = PixelWeatherEngine.createDay(
            hourly = live.hours,
            sunrise = live.sunrise,
            sunset = live.sunset,
            unitIsFahrenheit = fahrenheit
        )
        day = newDay
        val hToSet = (snapHour ?: if (changedCity) live.hour else targetH)
            .coerceIn(0.0, newDay.last.toDouble())
        targetH = hToSet
        synchronized(stateLock) {
            pendingSnapHour = hToSet
            pendingReset = changedCity || snapHour != null
        }
        requestBackgroundRender()
    }

    fun setTargetHour(h: Double) {
        val d = day ?: return
        targetH = h.coerceIn(0.0, d.last.toDouble())
        requestBackgroundRender()
    }

    fun pauseAnimation() {
        activityResumed = false
        updateRunningState()
    }

    fun resumeAnimation() {
        activityResumed = true
        updateRunningState()
    }

    private fun updateRunningState() {
        val shouldRun = attached && activityResumed && windowVisibility == VISIBLE && visibility == VISIBLE
        if (shouldRun && !running) {
            running = true
            lastStepMs = SystemClock.uptimeMillis()
            choreographer.removeFrameCallback(frameCallback)
            choreographer.postFrameCallback(frameCallback)
        } else if (!shouldRun && running) {
            running = false
            choreographer.removeFrameCallback(frameCallback)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (renderExecutor.isShutdown) renderExecutor = newExecutor()
        attached = true
        updateRunningState()
    }

    override fun onDetachedFromWindow() {
        attached = false
        updateRunningState()
        renderExecutor.shutdownNow()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateRunningState()
    }

    private fun requestBackgroundRender() {
        if (day == null) return
        if (renderExecutor.isShutdown) return
        if (!renderInFlight.compareAndSet(false, true)) return
        try {
            renderExecutor.execute {
                try {
                    renderFrameOffUiThread()
                } finally {
                    renderInFlight.set(false)
                }
            }
        } catch (_: Exception) {
            renderInFlight.set(false)
        }
    }

    private fun renderFrameOffUiThread() {
        val d = day ?: return
        val now = SystemClock.uptimeMillis()
        val dtTotal = ((now - lastStepMs) / 1000.0).coerceIn(0.0, 0.12)
        lastStepMs = now

        synchronized(stateLock) {
            if (pendingReset) {
                val snap = pendingSnapHour ?: targetH
                currentH = snap
                velH = 0.0
                displayTemp = d.temp(currentH)
                velTemp = 0.0
                pendingReset = false
                pendingSnapHour = null
            }
        }

        val dt = 1.0 / 60.0
        var rem = dtTotal
        val tgt = targetH
        val dragging = isDragging
        while (rem >= dt) {
            val k = if (dragging) 380.0 else 48.0
            val c = if (dragging) 34.0 else 11.5
            velH += (-k * (currentH - tgt) - c * velH) * dt
            currentH = (currentH + velH * dt).coerceIn(0.0, d.last.toDouble())

            val desiredTemp = d.temp(currentH).roundToInt().toDouble()
            velTemp += (-200.0 * (displayTemp - desiredTemp) - 24.0 * velTemp) * dt
            displayTemp += velTemp * dt

            press += ((if (dragging) 1.0 else 0.0) - press) * min(1.0, dt * 16.0)
            rem -= dt
        }
        if (abs(currentH - tgt) < 0.01 && abs(velH) < 0.05) {
            currentH = tgt; velH = 0.0
        }

        val h = currentH.coerceIn(0.0, 23.999)
        val lv = d.levels(h)
        if (lv.bolt < 0.8 || lv.rain <= 0.5 || abs(velH) > 1.5) {
            calmSinceMs = now
        } else if (now - calmSinceMs > 380 && now - lastStrikeMs > 4600) {
            lastStrikeMs = now
        }

        val seconds = (now - startTimeMs) / 1000.0
        val t = seconds
        val rainT = if (lv.rain > 0.02) seconds else 0.0

        val sinceStrike = (now - lastStrikeMs).toDouble()
        val invert = sinceStrike in 0.0..85.0 || sinceStrike in 150.0..270.0
        val flash = if (sinceStrike in 0.0..270.0) 0.9
        else max(0.0, 0.9 * exp((270.0 - sinceStrike) / 190.0) - 0.02)

        val P = PixelWeatherEngine.paletteAt(d, h).withTheme(paletteTheme)
        scene.render(d, P, SceneState(h = h, t = t, rainT = rainT, flash = flash, bolt = sinceStrike in 0.0..400.0))
        PixelWeatherEngine.drawTemperature(scene.idx, displayTemp)
        PixelWeatherEngine.drawStrip(scene.idx, d, h, press = press, sinceMs = sinceStrike.coerceIn(0.0, 2000.0))
        PixelWeatherEngine.colorizeCard(scene.idx, d, h, P, invert = invert, outPixels = pixels)

        backBitmap.setPixels(pixels, 0, PixelWeatherEngine.CW, 0, 0, PixelWeatherEngine.CW, PixelWeatherEngine.CH)
        synchronized(swapLock) {
            val tmp = frontBitmap
            frontBitmap = backBitmap
            backBitmap = tmp
            lastPalette = P
            lastInvert = invert
            lastRenderedH = h
            hasRenderedFrame = true
        }
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!hasRenderedFrame || width <= 0 || height <= 0) return
        val d = day ?: return
        val fc = forecast ?: return

        val density = resources.displayMetrics.density
        val pad = if (showGround) 10f * density else 0f
        val availW = width - pad * 2f
        val availH = height - pad * 2f
        val aspect = PixelWeatherEngine.CW.toFloat() / PixelWeatherEngine.CH.toFloat()
        val drawW: Float
        val drawH: Float
        if (availW / availH > aspect) {
            drawH = availH; drawW = availH * aspect
        } else {
            drawW = availW; drawH = availW / aspect
        }
        val left = (width - drawW) / 2f
        val top = (height - drawH) / 2f
        cardRect.set(left, top, left + drawW, top + drawH)

        synchronized(swapLock) {
            val P = lastPalette ?: return
            val invert = lastInvert
            val h = lastRenderedH

            if (showGround) {
                fullRect.set(0f, 0f, width.toFloat(), height.toFloat())
                bgPaint.color = if (invert) P.a[0] else P.a[4]
                canvas.drawRect(fullRect, bgPaint)

                val light = PixelWeatherEngine.lightAt(d.solar(h))
                val dx = PixelWeatherEngine.clamp((62.0 - light.x) / 50.0, -1.0, 1.0).toFloat() * 4f * density
                val dy = (3.5f + PixelWeatherEngine.clamp((light.y - 19.0) / 43.0).toFloat() * 2f) * density
                shadowRect.set(cardRect.left + dx, cardRect.top + dy, cardRect.right + dx, cardRect.bottom + dy)
                shPaint.color = if (invert) P.a[1] else P.a[5]
                canvas.drawRect(shadowRect, shPaint)
            }

            clipPath.reset()
            clipPath.addRect(cardRect, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawBitmap(frontBitmap, null, cardRect, pixelPaint)

            val ink0 = P.mix[0]; val ink2 = P.mix[2]; val ink3 = P.mix[3]
            cityPaint.color = ink3
            cityPaint.typeface = silkBold
            cityPaint.textSize = 15f * density
            cityPaint.isAntiAlias = false
            condPaint.color = ink3
            condPaint.typeface = silkReg
            condPaint.textSize = 12f * density
            condPaint.isAntiAlias = false

            fun drawOutlined(txt: String, x: Float, y: Float, fill: Paint) {
                strokePaint.set(fill)
                strokePaint.style = Paint.Style.STROKE
                strokePaint.strokeWidth = 2.4f * density
                strokePaint.color = ink0
                canvas.drawText(txt, x, y, strokePaint)
                canvas.drawText(txt, x, y, fill)
            }

            val lx = cardRect.left + 12f * density
            drawOutlined(fc.cityName, lx, cardRect.top + 24f * density, cityPaint)
            drawOutlined(PixelWeatherEngine.conditionLabel(d, h, use24h), lx, cardRect.top + 40f * density, condPaint)

            axisPaint.color = ink2
            axisPaint.typeface = silkReg
            axisPaint.textSize = 9.5f * density
            axisPaint.isAntiAlias = false
            val axisY = cardRect.bottom - 4.5f * density
            for (ah in intArrayOf(0, 6, 12, 18)) {
                val cellX = PixelWeatherEngine.hourToCell(ah.toDouble())
                val x = cardRect.left + (cellX / PixelWeatherEngine.CW).toFloat() * cardRect.width()
                val lbl = if (ah == 0 && !use24h) "12 am" else PixelWeatherEngine.hourLabel(ah.toDouble(), use24h)
                canvas.drawText(lbl, x, axisY, axisPaint)
            }

            borderPaint.color = ink0
            borderPaint.alpha = 120
            borderPaint.strokeWidth = 2f * density
            canvas.drawRect(cardRect, borderPaint)
            canvas.restore()
        }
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
                requestBackgroundRender()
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
        requestBackgroundRender()
    }
}
