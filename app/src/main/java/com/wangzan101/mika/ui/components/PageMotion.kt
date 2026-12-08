package com.wangzan101.mika.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.ui.theme.MikaMotion
import com.wangzan101.mika.ui.theme.MikaTheme

/** Only compose the active destination so old back handlers and screen effects leave immediately. */
@Composable
internal fun PageEnter(destination: Any, content: @Composable () -> Unit) {
    val reduced = MikaTheme.reduceMotion
    key(destination) {
        val progress = remember { Animatable(if (reduced) 1f else 0f) }
        LaunchedEffect(reduced) {
            if (reduced) progress.snapTo(1f)
            else progress.animateTo(1f, MikaMotion.page(false))
        }
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = 0.86f + 0.14f * progress.value
            translationY = 8.dp.toPx() * (1f - progress.value)
        }) { content() }
    }
}

@Composable
internal fun FoldContent(expanded: Boolean, content: @Composable ColumnScope.() -> Unit) {
    if (MikaTheme.reduceMotion) {
        if (expanded) Column(Modifier.fillMaxWidth(), content = content)
    } else {
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(220, easing = MikaMotion.Decelerate)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180, easing = MikaMotion.Decelerate)) + fadeOut(tween(120)),
        ) { Column(Modifier.fillMaxWidth(), content = content) }
    }
}
