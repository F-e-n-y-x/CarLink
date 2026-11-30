package com.carlink.app.ui.premium

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import com.carlink.app.ui.flow.FlowMaterial
import com.carlink.app.ui.flow.flowFocus
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.app.ui.theme.UiProfile
import com.carlink.app.ui.theme.WidthClass

/**
 * A secondary screen on the atmosphere: the canvas runs behind the system bars, the content is
 * inset from them, and a header with the Back arrow and the title sits on top, in Concept E. [content] gets the area under the header and its horizontal margin.
 */
@Composable
fun PremiumScreen(
    title: String,
    onBack: () -> Unit,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable BoxWithConstraintsScope.(margin: Dp) -> Unit,
) = FlowMaterial {
    val dimens = CarLinkTokens.dimens
    val margin = if (CarLinkTokens.layout.width == WidthClass.COMPACT) dimens.compactMargin else dimens.screenMargin
    val car = CarLinkTokens.profile == UiProfile.CAR
    Atmosphere(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = dimens.topBar + if (car) 16.dp else 8.dp).padding(horizontal = margin),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Concept E's way back: a plain arrow with the focus ring, no glass disc.
                val shape = RoundedCornerShape(flowSizes.radius)
                Icon(painterResource(R.drawable.carlink_ic_arrow_back), stringResource(R.string.carlink_back),
                    Modifier.flowFocus(shape).clickable(role = Role.Button, onClick = onBack).padding(if (car) 18.dp else 12.dp)
                        .size(flowSizes.icon), tint = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(if (car) 12.dp else 8.dp))
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (trailing != null) {
                    Spacer(Modifier.width(dimens.gutter))
                    trailing()
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) { content(margin) }
        }
    }
}
