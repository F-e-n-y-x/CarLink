package com.carlink.app.ui.setup

import androidx.annotation.DrawableRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.theme.CarMotion
import com.carlink.app.ui.theme.LocalLiteRendering
import com.carlink.app.ui.theme.LocalReduceMotion
import com.carlink.core.core.PhoneKind

/** One piece of hero art: the render (feathered into the dark canvas) and the line icon that stands in for it. */
private enum class HeroArt(@param:DrawableRes val render: Int, @param:DrawableRes val icon: Int) {
    CAR(R.drawable.carlink_setup_hero_car, R.drawable.carlink_ic_setup_car),
    SCOOTER(R.drawable.carlink_setup_hero_scooter, R.drawable.carlink_ic_setup_two_wheeler),
    TABLET(R.drawable.carlink_setup_hero_tablet, R.drawable.carlink_ic_setup_tablet),
    PHONE(R.drawable.carlink_setup_hero_phone, R.drawable.carlink_ic_setup_mobile),
    IPHONE(R.drawable.carlink_setup_hero_phone, R.drawable.carlink_ic_setup_iphone),
    ANDROID(R.drawable.carlink_setup_hero_phone, R.drawable.carlink_ic_setup_android),
}

private fun deviceArt(type: DeviceType) = when (type) {
    DeviceType.CAR -> HeroArt.CAR
    DeviceType.TWO_WHEELER -> HeroArt.SCOOTER
    DeviceType.TABLET -> HeroArt.TABLET
    DeviceType.MOBILE -> HeroArt.PHONE
}

/** The art a step shows: this screen until the phone questions, then a phone of the chosen kind. */
private fun artFor(step: SetupStep, device: DeviceType, phone: PhoneKind) = when (step) {
    SetupStep.LANGUAGE, SetupStep.HELLO, SetupStep.DEVICE, SetupStep.ALLOW, SetupStep.DONE -> deviceArt(device)
    SetupStep.PHONE, SetupStep.PAIR, SetupStep.CONNECT -> when (phone) {
        PhoneKind.IPHONE -> HeroArt.IPHONE
        PhoneKind.ANDROID -> HeroArt.ANDROID
        PhoneKind.UNKNOWN -> HeroArt.PHONE
    }
}

/**
 * The picture beside a step's words. It sits straight on the screen with no frame, card or outline
 * (the renders fade into the canvas themselves) and crossfades when the art changes, or swaps at
 * once with "Remove animations". Without room for the bitmaps (lite rendering, or a light theme the
 * dark renders would show a box on) it shows the line icon instead.
 */
@Composable
internal fun SetupHero(step: SetupStep, device: DeviceType, phone: PhoneKind, modifier: Modifier = Modifier) {
    val art = artFor(step, device, phone)
    val lite = LocalLiteRendering.current
    val still = LocalReduceMotion.current || lite
    val c = flowColors
    Crossfade(art, modifier, animationSpec = if (still) snap() else tween(CarMotion.SHORT), label = "setup-hero") { shown ->
        // "Remove animations" only stops the crossfade; the render stays (it was swapped for the icon too).
        if (lite || !c.dark) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(painterResource(shown.icon), null, Modifier.size(144.dp), tint = c.dim)
            }
        } else {
            Image(painterResource(shown.render), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}
