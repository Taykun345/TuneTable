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
        if (s > 0f) {
            // A soft pill rather than a hard band: set in from the row's ends,
            // rounded, and fading out towards them, so it never runs past the
            // rounded corners of a card the row sits in.
            val inset = INSET_DP * density
            val radius = RADIUS_DP * density
            val colour = Accent.Fill.copy(alpha = PRESS_ALPHA * s)
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    0f to colour.copy(alpha = 0f),
                    0.18f to colour,
                    0.82f to colour,
                    1f to colour.copy(alpha = 0f),
                    startX = inset,
                    endX = size.width - inset,
                ),
                topLeft = Offset(inset, inset / 2f),
                size = Size(size.width - inset * 2, size.height - inset),
                cornerRadius = CornerRadius(radius),
            )
        }
        drawContent()
    }

    private companion object {
        const val MIN_SHOWN_MS = 140L
        const val PRESS_ALPHA = 0.20f
        const val INSET_DP = 6f
        const val RADIUS_DP = 16f
    }
}

