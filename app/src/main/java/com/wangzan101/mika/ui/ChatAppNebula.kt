package com.wangzan101.mika.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.wangzan101.mika.ui.components.rememberMikaLogoPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.wangzan101.mika.cap.phone.a11y.launchableApps
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Installed apps decorate the orbit. A starter uses its matching app icon when available. */
@Composable
internal fun ChatAppNebula(
    tasks: List<RecommendedTask>,
    active: Int,
    onSelect: (Int) -> Unit,
    animate: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val apps by produceState(emptyList<NebulaIcon>(), context, tasks) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            fun matches(name: String, pkg: String, task: RecommendedTask): Boolean =
                task.prompt.contains(pkg, ignoreCase = true) ||
                    (name.length >= 2 && task.prompt.contains(name, ignoreCase = true))

            runCatching { launchableApps(pm, context.packageName) }.getOrDefault(emptyList())
                .sortedByDescending { (pkg, name) -> tasks.any { matches(name, pkg, it) } }
                .take(12)
                .mapNotNull { (pkg, name) ->
                    runCatching {
                        NebulaIcon(
                            pm.getApplicationIcon(pkg).toBitmap(72, 72).asImageBitmap(),
                            tasks.indexOfFirst { matches(name, pkg, it) },
                        )
                    }.getOrNull()
                }
        }
    }
    val phase = if (animate) {
        val orbit = rememberInfiniteTransition(label = "app-nebula")
        orbit.animateFloat(
            0f, (2 * PI).toFloat(), infiniteRepeatable(tween(48_000, easing = LinearEasing), RepeatMode.Restart),
            label = "orbit",
        )
    } else remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val c = MikaTheme.colors
    val stars = remember { Random(72).let { rng -> List(42) { Offset(rng.nextFloat(), rng.nextFloat()) } } }
    val decorations = remember(apps) { apps.filter { it.starter < 0 }.take(8) }
    val fallbackIcons = remember { listOf(MikaIcons.Apps, MikaIcons.Clock, MikaIcons.Paperclip) }

    BoxWithConstraints(modifier.testTag("empty-nebula"), contentAlignment = Alignment.Center) {
        val orbitX = minOf(102.dp, maxWidth * 0.38f)
        val orbitY = minOf(47.dp, maxHeight / 2 - 24.dp)
        Canvas(Modifier.fillMaxSize()) {
            val center = this.center
            val radius = size.minDimension * 0.55f
            if (radius <= 0f) return@Canvas
            drawCircle(Brush.radialGradient(listOf(c.accent.copy(alpha = 0.17f), Color.Transparent), center, radius), radius, center)
            stars.forEachIndexed { i, point ->
                drawCircle(c.accent.copy(alpha = if (i % 3 == 0) 0.34f else 0.16f),
                    radius = if (i % 3 == 0) 1.2.dp.toPx() else 0.7.dp.toPx(),
                    center = Offset(size.width * (0.12f + point.x * 0.76f), size.height * point.y))
            }
            val rx = orbitX.toPx()
            val ry = orbitY.toPx()
            drawOval(c.accent.copy(alpha = 0.16f), Offset(center.x - rx, center.y - ry), Size(rx * 2, ry * 2), style = Stroke(1.dp.toPx()))
            if (active in tasks.indices) {
                val angle = starterAngle(active, tasks.size)
                val target = center + Offset(cos(angle) * rx, sin(angle) * ry)
                drawLine(Brush.linearGradient(listOf(Color.Transparent, c.accent.copy(alpha = 0.7f)), center, target),
                    center, target, strokeWidth = 1.dp.toPx())
            }
        }
        decorations.forEachIndexed { index, app ->
            Image(app.image, null, Modifier.offset {
                val angle = phase.value + index * 2.4f
                IntOffset((cos(angle) * (77 + index % 3 * 10).dp.toPx()).roundToInt(),
                    (sin(angle) * (33 + index % 3 * 5).dp.toPx()).roundToInt())
            }.size(21.dp).clip(MikaNebulaIconShape), alpha = 0.46f)
        }
        Image(rememberMikaLogoPainter(), null, Modifier.size(54.dp).clip(MikaNebulaIconShape))
        tasks.forEachIndexed { index, task ->
            val angle = starterAngle(index, tasks.size)
            val selected = index == active
            Box(
                Modifier.align(Alignment.Center).offset {
                    IntOffset((cos(angle) * orbitX.toPx()).roundToInt(), (sin(angle) * orbitY.toPx()).roundToInt())
                }.size(48.dp).clip(CircleShape)
                    .selectable(selected, role = Role.Tab) { onSelect(index) }
                    .semantics { contentDescription = task.title },
                contentAlignment = Alignment.Center,
            ) {
                val icon = apps.firstOrNull { it.starter == index }?.image
                Box(
                    Modifier.size(38.dp).clip(MikaNebulaIconShape)
                        .background(if (selected) c.accentSoft else c.surface)
                        .border(1.dp, if (selected) c.accent else c.edge, MikaNebulaIconShape)
                        .padding(6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (icon != null) Image(icon, null, Modifier.fillMaxSize().clip(MikaNebulaIconShape))
                    else Icon(fallbackIcons[index % fallbackIcons.size], null, Modifier.size(22.dp), tint = if (selected) c.accent else c.ink2)
                }
            }
        }
    }
}

private data class NebulaIcon(val image: ImageBitmap, val starter: Int)
private val MikaNebulaIconShape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
private fun starterAngle(index: Int, count: Int) = (PI * (0.08 + 2.0 * index / count)).toFloat()

@Composable
internal fun NebulaStarter(
    tasks: List<RecommendedTask>,
    active: Int,
    cycleKey: Int,
    animate: Boolean,
    onSelect: (Int) -> Unit,
    content: @Composable (RecommendedTask) -> Unit,
) {
    LaunchedEffect(tasks, active, cycleKey, animate) {
        if (animate && tasks.size > 1) {
            delay(5_500)
            onSelect((active + 1) % tasks.size)
        }
    }
    if (animate) {
        Crossfade(tasks.getOrNull(active), animationSpec = tween(220), label = "nebula-starter") {
            if (it != null) content(it)
        }
    } else tasks.getOrNull(active)?.let { content(it) }
}
