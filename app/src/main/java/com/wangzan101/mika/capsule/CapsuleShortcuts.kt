package com.wangzan101.mika.capsule

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class CapsuleShortcut(val icon: ImageVector, val title: Int) {
    Status(MikaIcons.Chats, R.string.shike_capsule_status),
    Continue(MikaIcons.Chats, R.string.shike_capsule_chat),
    New(MikaIcons.New, R.string.shike_capsule_new_chat),
    Screenshot(MikaIcons.Camera, R.string.shike_capsule_capture),
    Voice(MikaIcons.Mic, R.string.shike_capsule_voice),
    Result(MikaIcons.Chats, R.string.shike_capsule_result),
}

/** Keep urgent states one tap away, including notices that open their own conversation. */
internal val CapsuleKind.opensDirectly: Boolean
    get() = needsYou || this == CapsuleKind.HandedOver || this == CapsuleKind.Notice

private const val BUTTON = 48
private const val LABEL = 62

/** Calculates the mirrored fan and its touch window in screen pixels. */
internal data class CapsuleShortcutLayout(val bounds: IntRect, val origin: IntOffset, val spots: List<IntOffset>, val side: DockSide) {
    companion object {
        fun fit(area: DockArea, anchor: IntOffset, side: DockSide, count: Int, density: Float): CapsuleShortcutLayout? {
            if (count < 2) return null
            val half = (BUTTON * density / 2f).roundToInt()
            val label = (LABEL * density).roundToInt()
            val direction = if (side == DockSide.Left) 1 else -1
            val radius = 106 * density
            val points = List(count) { index ->
                val angle = Math.toRadians(-62.0 + 124.0 * index / (count - 1))
                IntOffset(anchor.x + direction * (cos(angle) * radius).roundToInt(), anchor.y + (sin(angle) * radius).roundToInt())
            }
            val top = points.first().y - half
            val bottom = points.last().y + half
            if (bottom - top > area.bottom - area.top) return null
            val shift = 0.coerceIn(area.top - top, area.bottom - bottom)
            val spots = points.map { it.copy(y = it.y + shift) }
            // A label sits inward from each icon. The close button stays centered on the docked capsule.
            val left = minOf(anchor.x - half, spots.minOf { it.x } - half - if (direction < 0) label else 0)
            val right = maxOf(anchor.x + half, spots.maxOf { it.x } + half + if (direction > 0) label else 0)
            if (left < 0 || right > area.width) return null
            val bounds = IntRect(left, minOf(anchor.y - half, top + shift), right, maxOf(anchor.y + half, bottom + shift))
            val offset = IntOffset(bounds.left, bounds.top)
            return CapsuleShortcutLayout(bounds, anchor - offset, spots.map { it - offset }, side)
        }
    }
}

@Composable
internal fun CapsuleShortcuts(
    layout: CapsuleShortcutLayout,
    shortcuts: List<CapsuleShortcut>,
    onClose: () -> Unit,
    onSelect: (CapsuleShortcut) -> Unit,
) {
    val density = LocalDensity.current
    val dockLeft = layout.side == DockSide.Left
    val labelFirst = (LocalLayoutDirection.current == LayoutDirection.Ltr) != dockLeft
    val c = MikaTheme.colors
    val size = with(density) { Modifier.size(layout.bounds.width.toDp(), layout.bounds.height.toDp()) }
    Box(size.testTag("capsule-shortcuts").pointerInput(onClose) { detectTapGestures { onClose() } }) {
        OverlayMotion(open = true, origin = { area: Size ->
            TransformOrigin((layout.origin.x / area.width).coerceIn(0f, 1f), (layout.origin.y / area.height).coerceIn(0f, 1f))
        }, onClosed = {}) {
            Box(size) {
                shortcuts.zip(layout.spots).forEach { (item, spot) ->
                    val label = stringResource(item.title)
                    val half = with(density) { (BUTTON.dp / 2).roundToPx() }
                    val labelPx = with(density) { LABEL.dp.roundToPx() }
                    Row(
                        Modifier.absoluteOffset { IntOffset(spot.x - half - if (dockLeft) 0 else labelPx, spot.y - half) }
                            .size((BUTTON + LABEL).dp, BUTTON.dp).clip(RoundedCornerShape(24.dp))
                            .background(c.surface).clickable(role = Role.Button) { onSelect(item) }
                            .testTag("capsule-shortcut-${item.name}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (labelFirst) ShortcutLabel(label)
                        Box(Modifier.size(BUTTON.dp), contentAlignment = Alignment.Center) {
                            Icon(item.icon, null, Modifier.size(20.dp), tint = c.accent)
                        }
                        if (!labelFirst) ShortcutLabel(label)
                    }
                }
                CloseShortcut(layout.origin, onClose)
            }
        }
    }
}

@Composable
private fun ShortcutLabel(label: String) {
    Box(Modifier.size(LABEL.dp, BUTTON.dp), contentAlignment = Alignment.Center) {
        Text(label, style = MikaType.Hint, color = MikaTheme.colors.ink, textAlign = TextAlign.Center)
    }
}

@Composable
private fun BoxScope.CloseShortcut(point: IntOffset, onClose: () -> Unit) {
    val c = MikaTheme.colors
    Box(
        Modifier.absoluteOffset {
            val half = (BUTTON.dp / 2).roundToPx()
            IntOffset(point.x - half, point.y - half)
        }.size(BUTTON.dp).clip(CircleShape).background(c.accentSoft)
            .clickable(role = Role.Button, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Icon(MikaIcons.Close, stringResource(R.string.shike_capsule_close_shortcuts), Modifier.size(20.dp), tint = c.accent)
    }
}
