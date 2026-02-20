package com.example.mazepuzzle

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.isActive
import kotlin.math.sqrt
import kotlin.random.Random

// ----------------------
// Data Classes & Config
// ----------------------

enum class GameState { Menu, Playing, LevelComplete, GameOver }

data class Ball(var position: Offset, var velocity: Offset, val radius: Float = 22f)
data class Wall(val rect: Rect)
data class Hole(val center: Offset, val radius: Float)
data class Level(val id: Int, val name: String, val startPos: Offset, val goalRect: Rect, val walls: List<Wall>, val holes: List<Hole>)
data class Particle(val position: Offset, val velocity: Offset, val color: Color, val radius: Float, var life: Float = 1.0f)
// Pre-calculate Scaled Wall avoid per-frame allocation
data class ScaledLevel(val walls: List<Rect>, val holes: List<Pair<Offset, Float>>, val goal: Rect, val start: Offset)

data class ThemePalette(
    val background: Color,
    val grid: Color,
    val wall: Color,
    val ball: Color,
    val goal: Color
)

val Palettes = listOf(
    ThemePalette(Color(0xFF050510), Color(0xFF1F1F3D), Color(0xFF00E5FF), Color(0xFFFF00FF), Color(0xFF00E676)),
    ThemePalette(Color(0xFF000000), Color(0xFF1A1A1A), Color(0xFFFFD600), Color(0xFF2962FF), Color(0xFFFF1744)),
    ThemePalette(Color(0xFF0A0010), Color(0xFF2D0036), Color(0xFFE040FB), Color(0xFF00E5FF), Color(0xFF76FF03)),
    ThemePalette(Color(0xFF001005), Color(0xFF002910), Color(0xFF00E676), Color(0xFFFF5252), Color(0xFF2979FF))
)

const val FRICTION = 0.96f
const val VELOCITY_DAMPING = -0.6f 
const val SENSOR_SENSITIVITY = 85.0f
const val MAX_VELOCITY = 2000f
const val SUBSTEPS = 6

@Composable
fun GyroMazeGame() {
    val context = LocalContext.current
    val sensorManager = remember { context.getSystemService(Context.SENSOR_SERVICE) as SensorManager }

    val levels = remember {
        val list = mutableListOf<Level>()
        list.add(Level(1, "NEON DAWN", Offset(100f, 100f), Rect(900f, 1750f, 1000f, 1850f),
            listOf(Wall(Rect(260f, 0f, 300f, 1600f)), Wall(Rect(780f, 0f, 820f, 1600f)), Wall(Rect(0f, 600f, 150f, 640f))),
            listOf(Hole(Offset(410f, 500f), 55f), Hole(Offset(670f, 800f), 55f))))
        for (i in 2..30) {
            val walls = mutableListOf<Wall>(); val holes = mutableListOf<Hole>()
            var start = Offset(100f, 100f); var goal = Rect(900f, 1700f, 1000f, 1800f)
            when (i % 4) {
                0 -> { for (x in 200..800 step 200) { walls.add(Wall(Rect(x.toFloat(), 150f, x+30f, 1750f))) }; holes.add(Hole(Offset(540f, 950f), 60f)); holes.add(Hole(Offset(340f, 400f), 50f)) }
                1 -> { for (x in 200..1000 step 300) for (y in 200..1600 step 300) if((x+y)%500!=0) holes.add(Hole(Offset(x.toFloat(),y.toFloat()), 45f)); walls.add(Wall(Rect(400f, 800f, 680f, 840f))) }
                2 -> {
                    // Create a central crossroads gap by splitting the walls into segments
                    walls.add(Wall(Rect(0f, 900f, 400f, 940f)))
                    walls.add(Wall(Rect(630f, 900f, 1080f, 940f)))
                    walls.add(Wall(Rect(520f, 0f, 560f, 750f)))
                    walls.add(Wall(Rect(520f, 1050f, 560f, 1920f)))
                    holes.add(Hole(Offset(250f, 450f), 70f)); holes.add(Hole(Offset(830f, 1450f), 70f))
                }
                3 -> { walls.add(Wall(Rect(200f, 200f, 880f, 240f))); walls.add(Wall(Rect(880f, 200f, 920f, 1500f))); walls.add(Wall(Rect(200f, 1460f, 920f, 1500f))); walls.add(Wall(Rect(200f, 400f, 240f, 1460f))); holes.add(Hole(Offset(540f, 850f), 80f)) }
            }
            list.add(Level(i, "SECTOR $i", start, goal, walls, holes))
        }
        list
    }

    var currentLevelIndex by remember { mutableIntStateOf(0) }
    var gameState by remember { mutableStateOf(GameState.Menu) }
    var timeElapsed by remember { mutableFloatStateOf(0f) }
    
    val currentLevel = levels[currentLevelIndex.coerceIn(0, levels.size -1)]
    val currentPalette = Palettes[currentLevelIndex % Palettes.size]

    // Animations
    val infiniteTransition = rememberInfiniteTransition(label = "GameAnim")
    val pulse by infiniteTransition.animateFloat(0.85f, 1.15f, infiniteRepeatable(tween(1000), RepeatMode.Reverse), label = "Pulse")
    val vortexRotation by infiniteTransition.animateFloat(0f, 360f, infiniteRepeatable(tween(3000, easing = LinearEasing), RepeatMode.Restart), label = "Vortex")
    val backgroundScroll by infiniteTransition.animateFloat(0f, 100f, infiniteRepeatable(tween(5000, easing = LinearEasing), RepeatMode.Restart), label = "GridScroll")

    // Sensor
    val sensorReading = remember { floatArrayOf(0f, 0f) }
    DisposableEffect(Unit) {
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                event?.let { if (it.sensor.type == Sensor.TYPE_GRAVITY || it.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                    val a = 0.2f; sensorReading[0] += (-it.values[0] - sensorReading[0]) * a; sensorReading[1] += (it.values[1] - sensorReading[1]) * a
                }}
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sensorManager.registerListener(listener, sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), SensorManager.SENSOR_DELAY_GAME)
        onDispose { sensorManager.unregisterListener(listener) }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(currentPalette.background)) {
        val screenW = constraints.maxWidth.toFloat(); val screenH = constraints.maxHeight.toFloat()
        val scale = screenW / 1080f
        
        // --- OPTIMIZATION: Pre-calculate Scaled Objects ---
        val scaledLevel = remember(currentLevel, scale) {
             ScaledLevel(
                 walls = currentLevel.walls.map { w -> Rect(w.rect.left*scale, w.rect.top*scale, w.rect.right*scale, w.rect.bottom*scale) },
                 holes = currentLevel.holes.map { h -> Pair(h.center*scale, h.radius*scale) },
                 goal = Rect(currentLevel.goalRect.left*scale, currentLevel.goalRect.top*scale, currentLevel.goalRect.right*scale, currentLevel.goalRect.bottom*scale),
                 start = currentLevel.startPos * scale
             )
        }
        
        // Physics Objects
        var ballPos by remember { mutableStateOf(scaledLevel.start) }
        var ballVel by remember { mutableStateOf(Offset.Zero) }
        val particles = remember { mutableStateListOf<Particle>() }
        var shakeOffset by remember { mutableStateOf(Offset.Zero) }
        var lastFrameTime by remember { mutableLongStateOf(0L) }
        
        LaunchedEffect(gameState, currentLevelIndex) {
            if (gameState == GameState.Playing) {
                 ballPos = scaledLevel.start; ballVel = Offset.Zero
            }
            while (isActive && gameState == GameState.Playing) {
                withFrameMillis { frameTime ->
                    if (lastFrameTime == 0L) lastFrameTime = frameTime
                    val dt = ((frameTime - lastFrameTime).coerceAtMost(60) / 1000f)
                    lastFrameTime = frameTime
                    if (dt > 0) {
                        timeElapsed += dt
                        if (shakeOffset != Offset.Zero) { shakeOffset *= 0.85f; if (shakeOffset.getDistance() < 0.5f) shakeOffset = Offset.Zero }
                        
                        // Optimized Particle Loop
                        val iter = particles.iterator()
                        while(iter.hasNext()){
                            val p = iter.next()
                            if(p.life <= 0f) iter.remove()
                            else {
                                p.life -= dt * 2.5f
                                // Cannot modify struct in place easily in immutable list, need replacement
                                // But efficiently, we just iterate indices or replace list if small.
                                // For performance here, we will just use a mutable list logic if possible or rebuild
                                // Compose state list is tricky. Let's do simple indexed set.
                            }
                        }
                        // Re-travers list for update/copy is safer
                        for (i in particles.indices) {
                            val p = particles[i]
                            particles[i] = p.copy(position = p.position + p.velocity * dt)
                        }
                        
                        // Spawning
                         if (Random.nextFloat() < 0.7f && ballVel.getDistance() > 150f) {
                            particles.add(Particle(ballPos, -ballVel * 0.15f + Offset(Random.nextFloat()*20-10, Random.nextFloat()*20-10), currentPalette.ball.copy(alpha=0.6f), 22f * scale * 0.4f))
                        }

                        val subDt = dt / SUBSTEPS
                        repeat(SUBSTEPS) {
                            var vx = ballVel.x + sensorReading[0] * SENSOR_SENSITIVITY * 15f * subDt
                            var vy = ballVel.y + sensorReading[1] * SENSOR_SENSITIVITY * 15f * subDt
                            vx *= FRICTION; vy *= FRICTION
                            
                            var nextX = ballPos.x + vx * subDt; var nextY = ballPos.y + vy * subDt
                            val r = 22f * scale // Scaled Radius
                            
                            // Bounds
                            if (nextX - r < 0) { nextX = r; vx *= VELOCITY_DAMPING }
                            if (nextX + r > screenW) { nextX = screenW - r; vx *= VELOCITY_DAMPING }
                            if (nextY - r < 0) { nextY = r; vy *= VELOCITY_DAMPING }
                            if (nextY + r > screenH) { nextY = screenH - r; vy *= VELOCITY_DAMPING }

                            repeat(2) {
                                scaledLevel.walls.forEach { wr ->
                                    val cx = nextX.coerceIn(wr.left, wr.right); val cy = nextY.coerceIn(wr.top, wr.bottom)
                                    val d2 = (nextX-cx)*(nextX-cx) + (nextY-cy)*(nextY-cy)
                                    if (d2 < r*r && d2 > 0.0001f) {
                                        val d = sqrt(d2); val nx = (nextX-cx)/d; val ny = (nextY-cy)/d
                                        val overlap = (r - d) + 1.0f
                                        nextX += nx * overlap; nextY += ny * overlap
                                        val vDotN = vx*nx + vy*ny
                                        if (vDotN < 0) { 
                                            vx -= 1.2f * vDotN * nx; vy -= 1.2f * vDotN * ny 
                                            if(sqrt(vx*vx+vy*vy) > 1200f) shakeOffset = Offset((Random.nextFloat()-0.5f)*30f, (Random.nextFloat()-0.5f)*30f)
                                        }
                                    }
                                }
                            }
                            ballPos = Offset(nextX, nextY); ballVel = Offset(vx, vy)
                        }
                        
                        // Game Over Check
                        val bPos = ballPos
                        val r = 22f * scale
                        for((c, rad) in scaledLevel.holes) {
                             if ((bPos - c).getDistance() < rad * 0.7f) gameState = GameState.GameOver
                        }
                        if (scaledLevel.goal.contains(ballPos)) gameState = GameState.LevelComplete
                    }
                }
            }
        }

        Canvas(modifier = Modifier.fillMaxSize().offset(shakeOffset.x.dp, shakeOffset.y.dp)) {
            val r = 22f * scale
            // Moving Grid
            val gs = 120f * scale; val off = backgroundScroll * scale
            val cols = (size.width/gs).toInt()+2; val rows = (size.height/gs).toInt()+2
            for (i in -1..cols) drawLine(currentPalette.grid, Offset(i*gs + (off % gs), 0f), Offset(i*gs + (off % gs), size.height), 2f)
            for (j in -1..rows) drawLine(currentPalette.grid, Offset(0f, j*gs + (off % gs)), Offset(size.width, j*gs + (off % gs)), 2f)

            // Scaled Holes
            scaledLevel.holes.forEach { (c, rad) ->
                drawCircle(color = Color.Black, radius = rad, center = c)
                rotate(vortexRotation, c) {
                     drawCircle(brush = Brush.sweepGradient(listOf(Color.Transparent, Color(0xFFFF3D00), Color.Transparent), center = c), radius = rad, center = c, style = Stroke(6f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(20f, 20f), 0f)))
                }
                drawCircle(color = Color(0xFFFF3D00).copy(alpha=0.3f), radius = rad * 1.2f, center = c, style = Stroke(2f))
            }

            // Scaled Walls
            scaledLevel.walls.forEach { wr ->
                drawRoundRect(currentPalette.wall.copy(alpha=0.3f), wr.topLeft-Offset(6f,6f), Size(wr.width+12f, wr.height+12f), CornerRadius(8f*scale), style=Stroke(12f))
                drawRoundRect(currentPalette.background, wr.topLeft, wr.size, CornerRadius(8f*scale))
                drawRoundRect(currentPalette.wall, wr.topLeft, wr.size, CornerRadius(8f*scale), style=Stroke(3f*scale))
                drawLine(currentPalette.wall.copy(alpha=0.5f), wr.topLeft + Offset(10f, 0f), wr.bottomLeft + Offset(10f, 0f), 2f)
                drawLine(currentPalette.wall.copy(alpha=0.5f), wr.topRight - Offset(10f, 0f), wr.bottomRight - Offset(10f, 0f), 2f)
            }
            
            // Goal
            val gc = scaledLevel.goal.center; val gr = scaledLevel.goal.width / 2
            drawCircle(color = currentPalette.goal.copy(alpha=0.2f), radius = gr * pulse, center = gc)
            drawCircle(color = currentPalette.goal, radius = gr, center = gc, style = Stroke(4f*scale))
            drawCircle(color = currentPalette.goal, radius = gr * (2f - pulse), center = gc, style = Stroke(2f*scale))

            particles.forEach { p -> drawCircle(color = p.color.copy(alpha=p.life), radius = p.radius*p.life, center = p.position) }
            drawCircle(brush = Brush.radialGradient(listOf(currentPalette.ball, Color.Transparent), ballPos, r*3f), radius = r*3f, center = ballPos)
            drawCircle(color = Color.White, radius = r, center = ballPos)
        }

        // HUD
        Row(Modifier.fillMaxWidth().padding(16.dp).padding(top=24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.background(Color.Black.copy(0.6f), androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).padding(8.dp)) {
                Text(currentLevel.name, color = currentPalette.wall, fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
            }
            Box(Modifier.background(Color.Black.copy(0.6f), androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).padding(8.dp)) {
                Text("TIME: ${String.format("%.1f", timeElapsed)}", color = currentPalette.ball, fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
            }
        }
        
        if (gameState != GameState.Playing) {
             val overlayState = when(gameState) {
                 GameState.Menu -> OverlayState("SYSTEM READY", "LVL ${currentLevel.id}: ${currentLevel.name}", currentPalette.wall) { gameState = GameState.Playing; timeElapsed = 0f; ballVel = Offset.Zero; ballPos = scaledLevel.start; particles.clear() }
                 GameState.GameOver -> OverlayState("SIGNAL LOST", "RETRY SECTOR", Color(0xFFFF1744)) { gameState = GameState.Playing; ballVel = Offset.Zero; ballPos = scaledLevel.start; particles.clear() }
                 GameState.LevelComplete -> OverlayState("SYNC COMPLETE", if(currentLevelIndex==levels.lastIndex) "ALL SYSTEMS GO" else "NEXT SECTOR", currentPalette.goal) { 
                     if(currentLevelIndex==levels.lastIndex) { currentLevelIndex=0; gameState=GameState.Menu } 
                     else { currentLevelIndex++; gameState = GameState.Playing; ballVel = Offset.Zero; particles.clear() }
                 }
                 else -> OverlayState("","",Color.White){}
             }
             val (t, s, c, a) = overlayState
             Box(Modifier.fillMaxSize().background(Color.Black.copy(0.85f)), Alignment.Center) {
                 Column(horizontalAlignment = Alignment.CenterHorizontally) {
                     Text(t, fontSize = 42.sp, color = c, fontWeight = FontWeight.Black, letterSpacing = 6.sp)
                     Spacer(Modifier.height(16.dp))
                     Text(s, fontSize = 20.sp, color = Color.White, letterSpacing = 2.sp)
                     Spacer(Modifier.height(48.dp))
                     Button(onClick = a, colors = ButtonDefaults.buttonColors(containerColor = c.copy(alpha=0.2f)), border = androidx.compose.foundation.BorderStroke(2.dp, c), modifier = Modifier.size(200.dp, 60.dp)) {
                         Text("INITIALIZE", color = c, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                     }
                 }
             }
        }
    }
}
