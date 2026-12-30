package com.carlink.app.ui.settings

import android.content.Context
import com.carlink.app.ui.UiPreferences
import com.carlink.app.ui.theme.RenderingMode
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfileMode
import com.carlink.core.connection.aa.AaSessionSettings
import com.carlink.core.settings.AdvancedSettings
import com.carlink.core.settings.AudioDelay
import com.carlink.core.settings.AudioLevels
import com.carlink.core.settings.CarBrand
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.Control
import com.carlink.core.settings.DayNight
import com.carlink.core.settings.InterfaceSize
import com.carlink.core.settings.Picture
import com.carlink.core.settings.SameWifiNetworks
import org.json.JSONObject

/**
 * Settings › General › Back up / Restore: CarLink's own settings as one JSON file (the unified
 * settings with the wheel keys, CarLink's screen and start preferences, the car brand and the
 * engine values CarLink edits under Advanced). Nothing else leaves the device: no phones, no
 * history, no device grants (root mode, the car hotspot switch); Wi-Fi passwords only when the
 * driver says so. A restore checks every value before anything is written.
 */
object SettingsBackup {
    const val FORMAT = "carlink-settings"
    const val VERSION = 1

    /**
     * Which fields a backup was made with, written as `"fields"`. 1 (no marker) is the list before the audio
     * levels, audio delay and the rest of [Field.since] 2 were added; 3 added "Turn on Bluetooth". A restore resets a field the backup lacks
     * only when the backup was made with it, so an older backup leaves the newer settings as they are. Kept
     * apart from [VERSION]: an older CarLink refuses a higher version but ignores keys it does not know.
     */
    const val FIELDS = 3

    private enum class Type { BOOL, INT, FLOAT, STRING }

    /** One stored value: its preferences file, key and type, and what it may hold. */
    private class Field(val file: String, val key: String, val type: Type, val allowed: Set<String>? = null,
                        val range: ClosedFloatingPointRange<Double>? = null, val secret: Boolean = false,
                        val since: Int = 1)

    private inline fun <reified T : Enum<T>> names() = enumValues<T>().map { it.name }.toSet()
    private fun levels(db: List<Int>) = db.map { it.toString() }.toSet()

    private const val UNIFIED = "carlink_unified"
    private const val CARLINK = "carlink"
    private val minutes = 0.0..(24 * 60 - 1).toDouble()

    // The keys of UnifiedSettingsStore, UiPreferences and CarLinkPreferences (SettingsBackupTest round-trips them).
    private val fields = listOf(
        Field(UNIFIED, "connection_method", Type.STRING, names<ConnectionMethod>()),
        Field(UNIFIED, "car_hotspot_ssid", Type.STRING),
        Field(UNIFIED, "car_hotspot_password", Type.STRING, secret = true),
        Field(UNIFIED, "home_wifi_ssid", Type.STRING),
        Field(UNIFIED, "home_wifi_password", Type.STRING, secret = true),
        // Every saved Same Wi-Fi network (home_wifi_* above is the first); only with passwords.
        Field(UNIFIED, "home_wifis", Type.STRING, secret = true),
        Field(UNIFIED, "picture", Type.STRING, names<Picture>()),
        Field(UNIFIED, "interface_size", Type.STRING, names<InterfaceSize>()),
        // Not since = 3: a backup without it has one size for both engines, and an absent key reads as that one.
        Field(UNIFIED, "android_auto_size", Type.STRING, names<InterfaceSize>()),
        Field(UNIFIED, "day_night", Type.STRING, names<DayNight>()),
        Field(UNIFIED, "night_start", Type.INT, range = minutes),
        Field(UNIFIED, "night_end", Type.INT, range = minutes),
        Field(UNIFIED, "right_hand_drive", Type.BOOL),
        // Without it a restored left-hand side would give way to the side the stereo reports.
        Field(UNIFIED, "drive_side_chosen", Type.BOOL, since = 2),
        Field(UNIFIED, "sound_car_bluetooth", Type.BOOL),
        Field(UNIFIED, "audio_delay", Type.STRING, names<AudioDelay>(), since = 2),
        Field(UNIFIED, "media_level_db", Type.INT, levels(AudioLevels.PLAYBACK_DB), since = 2),
        Field(UNIFIED, "navigation_level_db", Type.INT, levels(AudioLevels.NAVIGATION_DB), since = 2),
        Field(UNIFIED, "call_level_db", Type.INT, levels(AudioLevels.PLAYBACK_DB), since = 2),
        Field(UNIFIED, "mic_gain_db", Type.INT, levels(AudioLevels.MIC_DB), since = 2),
        Field(UNIFIED, "call_audio_as_media", Type.BOOL, since = 2),
        Field(UNIFIED, "resume_music", Type.BOOL, since = 2),
        Field(UNIFIED, "custom_size_percent", Type.INT, range = AaSessionSettings.CUSTOM_PERCENT_RANGE.let {
            it.first.toDouble()..it.last.toDouble() }, since = 2),
        Field(UNIFIED, "send_location", Type.BOOL),
        Field(UNIFIED, "byd_directions", Type.BOOL),
        Field(UNIFIED, "duck_music_directions", Type.BOOL),
        Field(UNIFIED, "same_wifi_wired", Type.BOOL),
        Field(UNIFIED, "show_advanced", Type.BOOL),
        Field(UNIFIED, "lab_unlocked", Type.BOOL),
        Field(UNIFIED, "wheel_keys", Type.STRING),
        Field(UNIFIED, "wheel_keys_ignored", Type.STRING),
        Field(UNIFIED, "android_auto_back", Type.BOOL),
        Field(UNIFIED, "share_battery", Type.BOOL),
        Field(UNIFIED, "ev_model", Type.STRING),
        Field(UNIFIED, "charging_plugs", Type.STRING),
        Field(CARLINK, "auto_connect_usb", Type.BOOL),
        Field(CARLINK, "auto_connect_bluetooth", Type.BOOL),
        Field(CARLINK, "start_on_boot", Type.BOOL),
        Field(CARLINK, "turn_bluetooth_on", Type.BOOL, since = 3),
        Field(CARLINK, "wireless_on_external_bluetooth", Type.BOOL),
        Field(CARLINK, "use_android_bluetooth", Type.BOOL),
        Field(CARLINK, "android_auto_on_screen", Type.BOOL),
        Field(CARLINK, "floating_switcher", Type.BOOL),
        Field(CARLINK, "update_auto_check", Type.BOOL),
        Field(CARLINK, "theme_mode", Type.STRING, names<ThemeMode>()),
        Field(CARLINK, "ui_profile_mode", Type.STRING, names<UiProfileMode>()),
        Field(CARLINK, "rendering_mode", Type.STRING, names<RenderingMode>()),
        Field(CARLINK, "interface_scale", Type.FLOAT,
            range = UiPreferences.INTERFACE_SCALES.min().toDouble()..UiPreferences.INTERFACE_SCALES.max().toDouble()),
    )

    /**
     * A checked backup, ready to apply. [values] is keyed by preferences file, then key. [skipped] names the
     * values left out (preference keys, the car brand or Advanced ids): settings this version does not have, or
     * values it cannot take. A skipped preference keeps the value stored now. [fields] is the backup's [FIELDS].
     */
    class Backup internal constructor(
        internal val values: Map<String, Map<String, Any>>,
        val carBrand: CarBrand?,
        val advanced: Map<String, String>,
        val withPasswords: Boolean,
        val createdMillis: Long?,
        val skipped: List<String> = emptyList(),
        internal val fields: Int = FIELDS,
        internal val skippedKeys: Set<String> = emptySet(),
    ) {
        val count: Int get() = values.values.sumOf { it.size } + advanced.size + (if (carBrand != null) 1 else 0)
    }

    /** The current settings as JSON. [advanced] is the engines' Advanced/Lab values by id, when read. */
    fun export(context: Context, carBrand: CarBrand?, advanced: Map<String, String>?, withPasswords: Boolean,
               nowMillis: Long = System.currentTimeMillis()): String {
        val settings = JSONObject()
        fields.groupBy { it.file }.forEach { (file, list) ->
            val stored = context.getSharedPreferences(file, Context.MODE_PRIVATE).all
            val out = JSONObject()
            list.filter { withPasswords || !it.secret }.forEach { f -> stored[f.key]?.let { out.put(f.key, it) } }
            settings.put(file, out)
        }
        return JSONObject()
            .put("format", FORMAT).put("version", VERSION).put("fields", FIELDS).put("created", nowMillis).put("passwords", withPasswords)
            .put("settings", settings)
            .apply { carBrand?.let { put("carBrand", it.name) } }
            .put("advanced", JSONObject(advanced.orEmpty().filterKeys { id -> AdvancedSettings.all.any { it.id == id } }
                // What CarLink switched on by itself belongs to this stereo, not to the driver's choices.
                .filterValues { it != Control.Toggle.AUTOMATIC }))
            .toString(2)
    }

    /** Why a file is not a backup this version can read; the dialog puts it in words. */
    enum class Problem { NOT_JSON, NOT_CARLINK, NEWER, BAD_SECTION, TOO_LARGE }

    /** [detail]: the backup's version for [Problem.NEWER], the section's name for [Problem.BAD_SECTION]. */
    class NotABackup(val problem: Problem, val detail: String = "") : IllegalArgumentException("$problem $detail".trim())

    /**
     * Parses and checks [text]; throws [NotABackup] naming the problem when it is not a backup this
     * version can read. A value it cannot take (another version's level, choice or car brand) is skipped, not
     * fatal. Writes nothing.
     */
    fun parse(text: String): Backup {
        val root = runCatching { JSONObject(text) }.getOrElse { throw NotABackup(Problem.NOT_JSON) }
        if (root.optString("format") != FORMAT) throw NotABackup(Problem.NOT_CARLINK)
        val version = root.optInt("version", -1)
        if (version !in 1..VERSION) throw NotABackup(Problem.NEWER, version.toString())
        val settings = root.optJSONObject("settings") ?: JSONObject()
        // Values are skipped one by one, never the whole file: a backup from another version may hold a level,
        // choice or brand this one lacks, or name a setting this one dropped. A skipped value is not written.
        val skipped = mutableListOf<String>()
        val skippedKeys = mutableSetOf<String>()
        // Only the files the backup carries; an empty one still means "all defaults".
        val values = fields.groupBy { it.file }.filterKeys { settings.has(it) }.mapValues { (file, list) ->
            val obj = settings.optJSONObject(file) ?: throw NotABackup(Problem.BAD_SECTION, file)
            list.filter { obj.has(it.key) }.mapNotNull { f ->
                check(f, obj.get(f.key))?.let { f.key to it } ?: null.also { skipped += f.key; skippedKeys += f.key }
            }.toMap()
        }
        val brand = root.optString("carBrand", "").ifEmpty { null }?.let { name ->
            CarBrand.entries.firstOrNull { it.name == name } ?: null.also { skipped += "carBrand" }
        }
        val advancedObj = root.optJSONObject("advanced") ?: JSONObject()
        val advanced = advancedObj.keys().asSequence().mapNotNull { id ->
            val value = advancedObj.get(id).toString()
            val ok = when (val c = AdvancedSettings.all.firstOrNull { it.id == id }?.control) {
                null -> false
                is Control.Toggle -> value == "true" || value == "false"
                is Control.Choice -> c.labelOf(value) != null
            }
            if (ok) id to value else null.also { skipped += id }
        }.toMap()
        return Backup(values, brand, advanced, root.optBoolean("passwords", false), root.optLong("created").takeIf { it > 0 },
            skipped, fields = root.optInt("fields", 1), skippedKeys = skippedKeys)
    }

    /** [raw] as [f] stores it, or null when it is not a value [f] can hold. */
    private fun check(f: Field, raw: Any): Any? {
        val value: Any = when (f.type) {
            Type.BOOL -> raw as? Boolean
            Type.INT -> (raw as? Number)?.takeIf { it.toDouble() == it.toInt().toDouble() }?.toInt()
            Type.FLOAT -> (raw as? Number)?.toFloat()?.takeIf { it.isFinite() }
            Type.STRING -> raw as? String
        } ?: return null
        if (f.allowed != null && value.toString() !in f.allowed) return null
        if (f.range != null && (value as Number).toDouble() !in f.range) return null
        return value
    }

    /**
     * Writes [backup]'s preferences: each file it carries is replaced field by field (a field it
     * lacks goes back to its default), except Wi-Fi passwords when it was made without them, fields
     * newer than the backup ([Field.since] above its [Backup.fields]) and values it skipped: those
     * keep what is stored now. The car brand and the engine values are the caller's (they go through
     * their own setters). Disk writes: call it off the main thread.
     */
    fun applyPreferences(context: Context, backup: Backup) {
        fields.groupBy { it.file }.forEach { (file, list) ->
            val incoming = backup.values[file] ?: return@forEach
            val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
            val edit = prefs.edit()
            if (!backup.withPasswords && file == UNIFIED) keepPasswordsWithTheirNetworks(prefs, incoming, backup.skippedKeys, edit)
            list.forEach { f ->
                when (val v = incoming[f.key]) {
                    null -> if ((!f.secret || backup.withPasswords) && f.since <= backup.fields && f.key !in backup.skippedKeys) {
                        edit.remove(f.key)
                    }
                    is Boolean -> edit.putBoolean(f.key, v)
                    is Int -> edit.putInt(f.key, v)
                    is Float -> edit.putFloat(f.key, v)
                    is String -> edit.putString(f.key, v)
                }
            }
            edit.commit()
        }
    }

    /**
     * A backup without passwords still names the car hotspot and the first Same Wi-Fi network. The kept
     * password belongs to the network this device had saved, so a network the backup changes never gets it:
     * the Same Wi-Fi one takes the password this device saved for that name, if any; otherwise none.
     */
    private fun keepPasswordsWithTheirNetworks(prefs: android.content.SharedPreferences, incoming: Map<String, Any>,
                                               skippedKeys: Set<String>, edit: android.content.SharedPreferences.Editor) {
        listOf("car_hotspot_ssid" to "car_hotspot_password", "home_wifi_ssid" to "home_wifi_password").forEach { (ssidKey, passwordKey) ->
            if (ssidKey in skippedKeys) return@forEach // the name stays, so its password does too
            val ssid = incoming[ssidKey] as? String ?: ""
            if (ssid == (prefs.getString(ssidKey, "") ?: "")) return@forEach
            val known = if (ssidKey == "home_wifi_ssid") SameWifiNetworks.savedPassword(prefs.getString("home_wifis", null), ssid) else null
            edit.putString(passwordKey, known ?: "")
        }
    }
}
