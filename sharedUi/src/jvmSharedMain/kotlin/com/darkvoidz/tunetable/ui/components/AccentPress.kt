package com.darkvoidz.tunetable.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.Modifier
import com.darkvoidz.tunetable.ui.theme.Accent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The press feedback on a song row: a light wash of the accent, as the
 * Style draws its fills, over the whole row while a finger is on it.
 *
 * In place of the platform ripple, which is grey and on these dark pages
 * all but invisible. A quick tap still shows: the wash comes up at once and
 * holds for a moment before it fades, rather than vanishing with the finger.
 */
object AccentPress : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = AccentPressNode(interactionSource)
    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = javaClass.hashCode()
}

private class AccentPressNode(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode {
    private val strength = Animatable(0f)
    private var fade: Job? = null
    private var pressedAt = 0L

    override fun onAttach() {
        coroutineScope.launch {
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        fade?.cancel()
                        pressedAt = System.currentTimeMillis()
                        launch { strength.animateTo(1f, tween(60)) }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        fade?.cancel()
                        fade = launch {
                            val held = System.currentTimeMillis() - pressedAt
                            if (held < MIN_SHOWN_MS) delay(MIN_SHOWN_MS - held)
                            strength.animateTo(0f, tween(260))
                        }
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val s = strength.value
        if (s > 0f) drawRowHighlight(Accent.Fill.copy(alpha = PRESS_ALPHA * s))
        drawContent()
    }

    private companion object {
        const val MIN_SHOWN_MS = 140L
        const val PRESS_ALPHA = 0.26f
    }
}


/**
 * How a song row is highlighted — pressed, playing, or selected: a soft glow
 * of [color], strongest in the middle of the row and fading out towards every
 * edge, so it has no outline of its own and sits inside a card's corners
 * without ever meeting them.
 */
fun DrawScope.drawRowHighlight(color: Color) {
    if (size.width <= 0f || size.height <= 0f) return
    val centre = Offset(size.width / 2f, size.height / 2f)
    // An ellipse: a circle as wide as the row, squashed to the row's height.
    scale(scaleX = 1f, scaleY = size.height / size.width, pivot = centre) {
        drawCircle(
            brush = Brush.radialGradient(
                0f to color,
                0.45f to color.copy(alpha = color.alpha * 0.75f),
                0.8f to color.copy(alpha = color.alpha * 0.25f),
                1f to color.copy(alpha = 0f),
                center = centre,
                radius = size.width / 2f,
            ),
            radius = size.width / 2f,
            center = centre,
        )
    }
}

/** [drawRowHighlight] behind a row; nothing when [color] is clear. */
fun Modifier.rowHighlight(color: Color): Modifier =
    drawBehind { if (color.alpha > 0f) drawRowHighlight(color) }

/**
 * The swipe-to-queue panel behind a row: a rounded plate set in a little from
 * the row's edges, so it sits inside a card's corners.
 */
fun Modifier.rowPanel(color: Color): Modifier = drawBehind {
    val insetX = 6f * density
    val insetY = 3f * density
    drawRoundRect(
        color = color,
        topLeft = Offset(insetX, insetY),
        size = Size(size.width - insetX * 2, size.height - insetY * 2),
        cornerRadius = CornerRadius(14f * density),
    )
}
