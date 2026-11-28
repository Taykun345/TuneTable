package com.darkvoidz.tunetable.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction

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
        if (s > 0f) drawRect(Accent.Fill.copy(alpha = PRESS_ALPHA * s))
        drawContent()
    }

    private companion object {
        const val MIN_SHOWN_MS = 140L
        const val PRESS_ALPHA = 0.16f
    }
}

