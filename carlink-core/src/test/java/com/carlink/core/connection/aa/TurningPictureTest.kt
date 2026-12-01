package com.carlink.core.connection.aa

import com.carlink.core.settings.VehicleProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurningPictureTest {
    @Test fun aBydUnitThatLooksLikeATabletDrawsAsACarDisplay() =
        assertFalse(AaEngineHooks.turningPicture(handheld = true, forcedHandheld = null, bydCarDisplay = true))

    @Test fun otherHandheldsStillTurn() =
        assertTrue(AaEngineHooks.turningPicture(handheld = true, forcedHandheld = null, bydCarDisplay = false))

    @Test fun theDriversScreenTypeWinsOverTheBydRule() {
        assertTrue(AaEngineHooks.turningPicture(handheld = false, forcedHandheld = true, bydCarDisplay = true))
        assertFalse(AaEngineHooks.turningPicture(handheld = true, forcedHandheld = false, bydCarDisplay = false))
    }

    @Test fun theTangIsRecognisedByModelOrFingerprint() {
        assertTrue(VehicleProfile.bydBuild("BYD AUTO", "qti/x/y"))
        assertTrue(VehicleProfile.bydBuild("DiLink", "BYD-AUTO/DiLink/x"))
        assertFalse(VehicleProfile.bydBuild("Redmi Pad", "Xiaomi/x"))
        assertFalse(VehicleProfile.bydBuild("BYD Seal 10.1 Android stereo", "alps/x/y"))
        assertFalse(VehicleProfile.bydBuild(null, null))
    }
}
