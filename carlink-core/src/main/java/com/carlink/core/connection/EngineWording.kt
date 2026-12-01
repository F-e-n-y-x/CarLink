package com.carlink.core.connection

/**
 * The engines' own failure sentences, made safe for CarLink's screens and issue reports: the driver
 * never sees DiPlay, DiAuto or OpenHeadunit, and cannot "choose it again in DiPlay" (#92).
 */
object EngineWording {
    private val CHOOSE_AGAIN = Regex("Choose it again in DiPlay\\.?", RegexOption.IGNORE_CASE)
    private val ENGINE_NAMES = Regex("\\b(DiPlay|DiAuto|Open ?Headunit)\\b")

    fun clean(text: String?): String? = text?.replace(CHOOSE_AGAIN, "Pair it again with this screen.")?.replace(ENGINE_NAMES, "CarLink")
}
