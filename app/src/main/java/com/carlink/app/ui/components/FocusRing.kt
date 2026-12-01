package com.carlink.app.ui.components

import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.carlink.app.ui.theme.CarLinkTokens

/**
 * The D-pad/rotary focus ring (DESIGN_SPEC §7.2): a stroke ([color], `primary` by default) drawn
 * while the element after this modifier, or one of its children, has focus. With a [gap] the ring
 * sits that far outside the element (Home's Concept E ring); a parent must not clip it. Touch
 * never focuses clickables, so the ring stays hidden for touch.
 */
fun Modifier.focusRing(shape: Shape, color: Color? = null, gap: Dp = 0.dp): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val width = CarLinkTokens.dimens.focusRing
    val ring = color ?: if (com.carlink.app.ui.flow.LocalFlow.current) com.carlink.app.ui.flow.flowColors.fg else MaterialTheme.colorScheme.primary
    onFocusChanged { focused = it.hasFocus }
        .then(when {
            !focused -> Modifier
            gap == 0.dp -> Modifier.border(width, ring, shape)
            else -> Modifier.drawWithContent {
                drawContent()
                val out = (gap + width / 2).toPx()
                val outline = shape.createOutline(Size(size.width + out * 2, size.height + out * 2), layoutDirection, this)
                translate(-out, -out) { drawOutline(outline, ring, style = Stroke(width.toPx())) }
            }
        })
}
