package dev.yuxinqiao.kumone.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.provider.Settings
import android.view.Surface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import dev.yuxinqiao.kumone.data.AppSettings
import kotlin.math.abs
import kotlin.math.cos
import kotlin.random.Random

/**
 * 冬季特别版 (Android port of iOS WinterSnowfallView.swift, same
 * numbers): full-screen falling snow + settled snow on card top
 * edges. Pure display layer, never intercepts touches.
 *
 * Falling and settled snow are the same particles in one simulation
 * (user spec, iOS verbatim): a flake falls from the top, some flakes
 * stop on a card's top edge as the same dot at the same size/alpha,
 * hold a while, then fade out; the rest keep falling. Nothing is
 * pre-accumulated — a card top starts clean, leaving the page clears
 * settled grains, coming back waits for snow to land again.
 *
 * Layers mirror iOS: the main layer sits over the content/bottom bar;
 * full-screen covers (player, comments, changelog) pause the main
 * layer and run their own sheet layer, so snow never accumulates
 * where it cannot be seen. Landscape Cover Flow snow is gated by the
 * caller (master + cover-flow switches) and never tilts there.
 */

enum class SnowLayer { MAIN, SHEET }

internal class SettledSnowGrain(
    val dx: Float,
    val radius: Float,
    val alpha: Float,
    val landedAtMs: Long,
    val holdMs: Long,
    val fadeMs: Long,
) {
    fun opacityAt(nowMs: Long): Float {
        val age = nowMs - landedAtMs
        if (age <= holdMs) return alpha
        val fade = (age - holdMs).toFloat() / fadeMs.toFloat()
        if (fade >= 1f) return 0f
        return alpha * (1f - fade)
    }

    fun isGone(nowMs: Long): Boolean = nowMs - landedAtMs >= holdMs + fadeMs
}

internal class SnowLandingSurfaceBox(val layer: SnowLayer) {
    // Frame in window px; written from layout, read every tick.
    var left = 0f
    var top = 0f
    var width = 0f
    var height = 0f
    var isVisible = false
    var isEnabled = true
    var isFullWidthCard = false

    val grains = mutableListOf<SettledSnowGrain>()

    // Accumulated sideways slide from phone tilt (left negative).
    // Grains keep the position they slid to; no spring back.
    var slideOffset = 0f

    /** Capacity by card width (iOS grainCapacity, dp-based). */
    fun grainCapacity(density: Float): Int {
        val widthDp = (if (isFullWidthCard) maxOf(width, 320f * density) else width) / density
        return minOf(16, maxOf(3, (widthDp / 22f).toInt()))
    }

    fun canAccept(dx: Float, nowMs: Long, density: Float): Boolean {
        val alive = grains.filter { !it.isGone(nowMs) }
        if (alive.size >= grainCapacity(density)) return false
        // Never stack on an already-settled grain (7dp apart, iOS).
        return alive.all { abs(it.dx + slideOffset - dx) >= 7f * density }
    }

    fun add(grain: SettledSnowGrain) {
        grains.removeAll { it.isGone(grain.landedAtMs) }
        grains.add(
            SettledSnowGrain(
                dx = grain.dx - slideOffset,
                radius = grain.radius,
                alpha = grain.alpha,
                landedAtMs = grain.landedAtMs,
                holdMs = grain.holdMs,
                fadeMs = grain.fadeMs,
            ),
        )
    }

    fun applySlide(delta: Float, minDx: Float, maxDx: Float) {
        if (delta == 0f || grains.isEmpty()) return
        slideOffset += delta
        grains.removeAll {
            val x = it.dx + slideOffset
            x < minDx || x > maxDx
        }
    }

    fun prune(nowMs: Long) {
        if (grains.any { it.isGone(nowMs) }) {
            grains.removeAll { it.isGone(nowMs) }
        }
    }

    fun clear() {
        grains.clear()
        slideOffset = 0f
    }
}

internal object SnowLandingRegistry {
    val boxes = mutableSetOf<SnowLandingSurfaceBox>()

    fun register(box: SnowLandingSurfaceBox) {
        boxes.add(box)
    }

    fun unregister(box: SnowLandingSurfaceBox) {
        boxes.remove(box)
    }
}

/**
 * Register a card's top edge as a snow-landing surface. Attach to the
 * card body (cover art, grouped card, mini player bar, centred cover
 * flow cover). Settled grains are drawn by the snowfall canvas at the
 * registered frame, so they follow the card as it scrolls/moves.
 */
@Composable
fun Modifier.snowLandingSurface(
    enabled: Boolean = true,
    layer: SnowLayer = SnowLayer.MAIN,
    fullWidthCard: Boolean = false,
): Modifier {
    val box = remember(layer) { SnowLandingSurfaceBox(layer) }
    DisposableEffect(box) {
        box.isVisible = true
        SnowLandingRegistry.register(box)
        onDispose {
            box.isVisible = false
            box.clear()
            SnowLandingRegistry.unregister(box)
        }
    }
    box.isEnabled = enabled
    box.isFullWidthCard = fullWidthCard
    if (!enabled) box.clear()
    return this.onGloballyPositioned { coordinates ->
        val position = coordinates.positionInWindow()
        box.left = position.x
        box.top = position.y
        box.width = coordinates.size.width.toFloat()
        box.height = coordinates.size.height.toFloat()
    }
}

/**
 * Phone tilt (gravity): left tilt blows snow left, right tilt right,
 * settled grains slide along top edges. One shared monitor; consumers
 * register while their layer is snowing (iOS SnowTiltMonitor).
 */
internal object SnowTiltMonitor : SensorEventListener {
    private var sensorManager: SensorManager? = null
    private val consumers = mutableSetOf<Any>()

    // Smoothed gravity in device coords, normalised to ~[-1, 1]
    // (iOS CMMotion gravity scale).
    @Volatile var gravityX = 0f
        private set
    @Volatile var gravityY = 0f
        private set

    fun setConsumer(context: Context, consumer: Any, enabled: Boolean) {
        if (enabled) {
            consumers.add(consumer)
            startIfNeeded(context)
        } else {
            consumers.remove(consumer)
            if (consumers.isEmpty()) stop()
        }
    }

    private fun startIfNeeded(context: Context) {
        if (sensorManager != null) return
        val manager = context.applicationContext
            .getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = manager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return
        sensorManager = manager
        // ~30 Hz like iOS deviceMotionUpdateInterval 1/30.
        manager.registerListener(this, sensor, 33_333)
    }

    private fun stop() {
        sensorManager?.unregisterListener(this)
        sensorManager = null
        gravityX = 0f
        gravityY = 0f
    }

    override fun onSensorChanged(event: SensorEvent) {
        // Android gravity/accelerometer report the opposite sign of
        // the gravity direction iOS reports (upright portrait reads
        // y=+9.8 here, y=-1 in CoreMotion); negate to match iOS axes.
        val k = 0.18f
        gravityX += (-event.values[0] / 9.81f - gravityX) * k
        gravityY += (-event.values[1] / 9.81f - gravityY) * k
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

private class Flake(
    var x: Float,
    var y: Float,
    val radius: Float,
    val alpha: Float,
    val fallSpeed: Float,
    val swayPhase: Float,
    val swayFrequency: Float,
)

private class SnowSimulation {
    val flakes = mutableListOf<Flake>()
    var seeded = false
    var lastTickMs: Long? = null
    var canvasSize = IntSize.Zero
    var canvasLeft = 0f
    var canvasTop = 0f
}

/**
 * One snowfall layer. Caller gates visibility (master switch, cover
 * flow switch for the main layer in landscape cover flow); [paused]
 * freezes the main layer under a full-screen cover (iOS covered
 * main layer). [tiltEnabled] is already resolved by the caller —
 * landscape cover flow passes false so gravity has no effect there.
 */
@Composable
fun WinterSnowfall(
    settings: AppSettings,
    layer: SnowLayer,
    tiltEnabled: Boolean,
    paused: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (!settings.winterSnowfall) return
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current.density
    // iOS accessibilityReduceMotion: no snow at all.
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
    if (reduceMotion) return

    val sizeMultiplier = settings.winterSnowfallSize
    val countMultiplier = settings.winterSnowfallCount
    val speedMultiplier = settings.winterSnowfallSpeed
    val tiltIntensity = settings.winterSnowfallTiltIntensity
    val simulation = remember(layer) { SnowSimulation() }
    var frame by remember(layer) { mutableLongStateOf(0L) }
    val consumer = remember(layer) { Any() }

    DisposableEffect(consumer, tiltEnabled, paused) {
        SnowTiltMonitor.setConsumer(context, consumer, tiltEnabled && !paused)
        onDispose { SnowTiltMonitor.setConsumer(context, consumer, false) }
    }

    LaunchedEffect(
        layer, paused, sizeMultiplier, countMultiplier,
        speedMultiplier, tiltEnabled, tiltIntensity,
    ) {
        if (paused) return@LaunchedEffect
        var lastFrameMs = 0L
        while (true) {
            withFrameMillis { nowMs ->
                // Snow falls slowly; 30 fps is plenty (iOS CADisplayLink
                // preferred 30) and does not steal scroll/playback frames.
                if (nowMs - lastFrameMs < 33L) return@withFrameMillis
                lastFrameMs = nowMs
                tickSnow(
                    simulation = simulation,
                    layer = layer,
                    nowMs = nowMs,
                    density = density,
                    sizeMultiplier = sizeMultiplier,
                    countMultiplier = countMultiplier,
                    speedMultiplier = speedMultiplier,
                    tiltEnabled = tiltEnabled,
                    tiltIntensity = tiltIntensity,
                    displayRotation = view.display?.rotation ?: Surface.ROTATION_0,
                )
                frame = nowMs
            }
        }
    }

    Canvas(
        modifier = modifier
            .clearAndSetSemantics { }
            .onGloballyPositioned { coordinates ->
                simulation.canvasSize = coordinates.size
                val position = coordinates.positionInWindow()
                simulation.canvasLeft = position.x
                simulation.canvasTop = position.y
            },
    ) {
        // Reading frame subscribes the canvas to the 30 fps tick.
        @Suppress("UNUSED_EXPRESSION")
        frame
        for (flake in simulation.flakes) {
            val r = flake.radius * sizeMultiplier
            drawCircle(
                color = Color.White.copy(alpha = flake.alpha),
                radius = r,
                center = Offset(flake.x, flake.y),
            )
        }
        // Settled grains: whole grain above the top edge, bottom
        // touching it, same size as when it fell (iOS).
        val nowMs = System.currentTimeMillis()
        for (box in SnowLandingRegistry.boxes) {
            if (box.layer != layer || !box.isVisible || !box.isEnabled) continue
            if (box.grains.isEmpty()) continue
            val topY = box.top - simulation.canvasTop
            if (topY <= 0f || topY >= size.height) continue
            for (grain in box.grains) {
                val opacity = grain.opacityAt(nowMs)
                if (opacity <= 0.01f) continue
                drawCircle(
                    color = Color.White.copy(alpha = opacity),
                    radius = grain.radius,
                    center = Offset(
                        x = box.left - simulation.canvasLeft +
                            grain.dx + box.slideOffset,
                        y = topY - grain.radius,
                    ),
                )
            }
        }
    }
}

private fun makeFlake(
    width: Float,
    height: Float,
    density: Float,
    spawnAtTop: Boolean,
): Flake {
    // Two depth layers: far flakes smaller/fainter/slower (iOS).
    val isNear = Random.nextFloat() < 0.45f
    val diameterDp = if (isNear) {
        Random.nextFloat() * (2.5f - 1.2f) + 1.2f
    } else {
        Random.nextFloat() * (1.3f - 0.7f) + 0.7f
    }
    val fallSpeedDp = if (isNear) {
        Random.nextFloat() * (58f - 38f) + 38f
    } else {
        Random.nextFloat() * (38f - 22f) + 22f
    }
    return Flake(
        x = Random.nextFloat() * maxOf(width, 1f),
        y = if (spawnAtTop) {
            -(Random.nextFloat() * 20f + 4f) * density
        } else {
            Random.nextFloat() * maxOf(height, 1f)
        },
        radius = diameterDp / 2f * density,
        alpha = if (isNear) {
            Random.nextFloat() * (0.9f - 0.6f) + 0.6f
        } else {
            Random.nextFloat() * (0.55f - 0.3f) + 0.3f
        },
        fallSpeed = fallSpeedDp * density,
        swayPhase = Random.nextFloat() * (2f * Math.PI.toFloat()),
        swayFrequency = Random.nextFloat() * (0.9f - 0.4f) + 0.4f,
    )
}

private class LandingSurface(
    val box: SnowLandingSurfaceBox,
    val frameLeft: Float,
    val frameTop: Float,
    val acceptMinX: Float,
    val acceptMaxX: Float,
)

private fun tickSnow(
    simulation: SnowSimulation,
    layer: SnowLayer,
    nowMs: Long,
    density: Float,
    sizeMultiplier: Float,
    countMultiplier: Float,
    speedMultiplier: Float,
    tiltEnabled: Boolean,
    tiltIntensity: Float,
    displayRotation: Int,
) {
    val width = simulation.canvasSize.width.toFloat()
    val height = simulation.canvasSize.height.toFloat()
    val last = simulation.lastTickMs
    simulation.lastTickMs = nowMs
    if (width <= 0f || height <= 0f) return
    val dt = if (last == null) {
        0f
    } else {
        ((nowMs - last) / 1000f).coerceIn(0f, 0.1f)
    }
    if (dt <= 0f) return

    // Default ~140 flakes on screen (base = old 50% effect), scaled
    // by the count setting (iOS targetFlakeCount).
    val targetCount = Math.round(140f * countMultiplier)
    if (!simulation.seeded) {
        // Snow is already in the air on entry; card tops start clean
        // and only collect what actually lands.
        simulation.seeded = true
        repeat(targetCount) {
            simulation.flakes.add(makeFlake(width, height, density, spawnAtTop = false))
        }
    }
    if (simulation.flakes.size < targetCount) {
        repeat(minOf(targetCount - simulation.flakes.size, 4)) {
            simulation.flakes.add(makeFlake(width, height, density, spawnAtTop = true))
        }
    } else if (simulation.flakes.size > targetCount) {
        repeat(minOf(simulation.flakes.size - targetCount, 4)) {
            simulation.flakes.removeAt(simulation.flakes.lastIndex)
        }
    }

    // Card top edges currently on screen, in canvas coordinates,
    // highest first (first one crossed wins).
    val surfaces = SnowLandingRegistry.boxes
        .filter { it.layer == layer && it.isVisible && it.isEnabled }
        .map { box ->
            val frameLeft = box.left - simulation.canvasLeft
            val frameTop = box.top - simulation.canvasTop
            val frameRight = frameLeft + box.width
            // Full-width section cards accept across the whole top
            // edge; normal cards stay inside their width, clear of
            // the rounded corners (iOS accept range).
            val expands = box.isFullWidthCard && frameLeft < 60f * density
            LandingSurface(
                box = box,
                frameLeft = frameLeft,
                frameTop = frameTop,
                acceptMinX = if (expands) 26f * density else frameLeft + 10f * density,
                acceptMaxX = if (expands) width - 26f * density else frameRight - 10f * density,
            )
        }
        .filter {
            it.box.width >= 40f * density &&
                it.frameTop > 0f && it.frameTop < height &&
                it.acceptMaxX > it.acceptMinX
        }
        .sortedBy { it.frameTop }

    // Tilt wind (dp/s): left tilt negative, right positive. Gravity
    // is in device coords, so remap by display rotation to screen
    // x (iOS does the same by interface orientation). Dead zone
    // against hand jitter, clamped so snow never flies sideways.
    val windDp: Float = if (!tiltEnabled) {
        0f
    } else {
        val screenGravityX = when (displayRotation) {
            Surface.ROTATION_90 -> SnowTiltMonitor.gravityY
            Surface.ROTATION_180 -> -SnowTiltMonitor.gravityX
            Surface.ROTATION_270 -> -SnowTiltMonitor.gravityY
            else -> SnowTiltMonitor.gravityX
        }
        val magnitude = minOf(maxOf(abs(screenGravityX) - 0.04f, 0f), 0.55f)
        (if (screenGravityX < 0f) -magnitude else magnitude) * 110f * tiltIntensity
    }
    val wind = windDp * density
    // Settled grains slide with the tilt, slower than falling snow
    // (friction); sliding off either end drops them.
    if (wind != 0f) {
        val slide = wind * dt * 0.45f
        for (surface in surfaces) {
            surface.box.applySlide(
                slide,
                minDx = surface.acceptMinX - surface.frameLeft,
                maxDx = surface.acceptMaxX - surface.frameLeft,
            )
        }
    }

    val wallNowMs = System.currentTimeMillis()
    val landedIndices = mutableListOf<Int>()
    val nowSeconds = nowMs / 1000f
    for (index in simulation.flakes.indices) {
        val flake = simulation.flakes[index]
        val previousY = flake.y
        flake.y += flake.fallSpeed * speedMultiplier * dt
        val sway = cos(nowSeconds * flake.swayFrequency + flake.swayPhase)
        flake.x += (sway * 7f * density + wind) * dt
        if (flake.x < -6f * density) flake.x = width + 6f * density
        if (flake.x > width + 6f * density) flake.x = -6f * density

        val surface = surfaces.firstOrNull {
            previousY < it.frameTop &&
                flake.y >= it.frameTop &&
                flake.x >= it.acceptMinX &&
                flake.x <= it.acceptMaxX
        }
        if (surface != null) {
            val dx = flake.x - surface.frameLeft
            if (Random.nextFloat() < 0.35f &&
                surface.box.canAccept(dx, wallNowMs, density)
            ) {
                surface.box.add(
                    SettledSnowGrain(
                        dx = dx,
                        radius = flake.radius * sizeMultiplier,
                        alpha = flake.alpha,
                        landedAtMs = wallNowMs,
                        holdMs = ((Random.nextFloat() * 8f + 6f) * 1000f).toLong(),
                        fadeMs = ((Random.nextFloat() * 4f + 4f) * 1000f).toLong(),
                    ),
                )
                landedIndices.add(index)
                continue
            }
        }
        if (flake.y > height + 8f * density) {
            simulation.flakes[index] = makeFlake(width, height, density, spawnAtTop = true)
        }
    }
    // Landed flakes leave the air (they are sitting on the card top
    // now); a fresh one spawns at the top so snow keeps falling.
    for (index in landedIndices.asReversed()) {
        simulation.flakes[index] = makeFlake(width, height, density, spawnAtTop = true)
    }
    for (surface in surfaces) {
        surface.box.prune(wallNowMs)
    }
}
