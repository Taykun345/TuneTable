package com.darkvoidz.tunetable.data.settings

import android.content.Context
import android.content.SharedPreferences
import com.darkvoidz.tunetable.playback.VinylSound
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The ready-made sounds on the Vinyl sound page. */
enum class VinylPreset { OFF, LIGHT, CLASSIC, WORN, LOFI, CUSTOM }

/** Every amount the vinyl effect has, 0 to 1, and Lo-fi's speed (0.7 to 1). */
data class VinylAmounts(
    val crackle: Float = 0f,
    val warmth: Float = 0f,
    val wobble: Float = 0f,
    val muffle: Float = 0f,
    val echo: Float = 0f,
    val grit: Float = 0f,
    val speed: Float = 1f,
)

/**
 * Vinyl sound's settings: which preset, and the amounts it is set to. Kept in
 * its own preferences file and pushed straight to [VinylSound], which the
 * audio thread reads.
 */
/** How fast Lo-fi plays a song: slowed, and as much lower in pitch. */
const val LOFI_SPEED = 0.9f

object VinylSettings {
    val preset = MutableStateFlow(VinylPreset.OFF)
    val amounts = MutableStateFlow(VinylAmounts())

    /** The preset to go back to when Lo-fi is switched off from the player. */
    private var beforeLofi = VinylPreset.OFF

    /**
     * The listener's own Custom sound, kept apart from [amounts] so that going
     * to a preset or Lo-fi and back to Custom brings it back, instead of
     * calling whatever was last playing "Custom".
     */
    private var customAmounts = VinylAmounts()
    private lateinit var prefs: SharedPreferences
    private var appContext: Context? = null

    /**
     * Raised when Vinyl sound or Lo-fi is switched on with earphones or
     * headphones in, unless the listener has said not to show it again.
     * Read by [HeadphoneWarning].
     */
    val headphoneWarning = MutableStateFlow(false)

    val lofiOn: Boolean get() = preset.value == VinylPreset.LOFI

    fun presetAmounts(p: VinylPreset): VinylAmounts = when (p) {
        VinylPreset.OFF -> VinylAmounts()
        VinylPreset.LIGHT -> VinylAmounts(crackle = 0.15f, warmth = 0.3f, wobble = 0.05f)
        // A record in a room: crackle and warmth with a light, small-room
        // reverb around it — a breath of the space, far short of Lo-fi's.
        VinylPreset.CLASSIC -> VinylAmounts(crackle = 0.35f, warmth = 0.55f, wobble = 0.15f, echo = 0.22f)
        VinylPreset.WORN -> VinylAmounts(crackle = 0.7f, warmth = 0.75f, wobble = 0.35f, muffle = 0.25f, grit = 0.1f)
        // Slowed + reverb: 0.9x and as much lower (about 1.8 semitones), a big
        // soft room, the highs eased off to about 8 kHz, a touch of warmth
        // and tape drift, a whisper of crackle and no grit — the smoothness
        // is the point.
        VinylPreset.LOFI -> VinylAmounts(crackle = 0.12f, warmth = 0.35f, wobble = 0.12f, muffle = 0.45f, echo = 0.65f, grit = 0f, speed = LOFI_SPEED)
        VinylPreset.CUSTOM -> customAmounts
    }

    fun init(context: Context) {
        prefs = context.getSharedPreferences("tunetable_vinyl", Context.MODE_PRIVATE)
        appContext = context.applicationContext
        preset.value = runCatching { VinylPreset.valueOf(prefs.getString("preset", null).orEmpty()) }
            .getOrDefault(VinylPreset.OFF)
        beforeLofi = runCatching { VinylPreset.valueOf(prefs.getString("before_lofi", null).orEmpty()) }
            .getOrDefault(VinylPreset.OFF)
        amounts.value = VinylAmounts(
            crackle = prefs.getFloat("crackle", 0f),
            warmth = prefs.getFloat("warmth", 0f),
            wobble = prefs.getFloat("wobble", 0f),
            muffle = prefs.getFloat("muffle", 0f),
            echo = prefs.getFloat("echo", 0f),
            grit = prefs.getFloat("grit", 0f),
            speed = prefs.getFloat("speed", 1f),
        )
        // Presets retuned since they were saved: a sound still exactly as an
        // earlier version's preset made it follows the preset to its new
        // settings. One the listener has adjusted is left alone.
        when (preset.value) {
            VinylPreset.LIGHT, VinylPreset.CLASSIC, VinylPreset.WORN -> amounts.value = presetAmounts(preset.value)
            VinylPreset.LOFI -> if (amounts.value.speed == 0.85f && amounts.value.echo == 0.65f) {
                amounts.value = presetAmounts(VinylPreset.LOFI)
            }
            else -> Unit
        }
        customAmounts = if (prefs.contains("custom_crackle")) {
            VinylAmounts(
                crackle = prefs.getFloat("custom_crackle", 0f),
                warmth = prefs.getFloat("custom_warmth", 0f),
                wobble = prefs.getFloat("custom_wobble", 0f),
                muffle = prefs.getFloat("custom_muffle", 0f),
                echo = prefs.getFloat("custom_echo", 0f),
                grit = prefs.getFloat("custom_grit", 0f),
                speed = prefs.getFloat("custom_speed", 1f),
            )
        } else if (preset.value == VinylPreset.CUSTOM) {
            amounts.value
        } else {
            presetAmounts(VinylPreset.CLASSIC)
        }
        push()
    }

    fun choose(p: VinylPreset) {
        if (p != VinylPreset.OFF && preset.value == VinylPreset.OFF) maybeWarnAboutHeadphones()
        if (p != VinylPreset.LOFI) beforeLofi = p
        preset.value = p
        amounts.value = presetAmounts(p)
        save()
    }

    /** A slider moved: the sound is the listener's own from here. Lo-fi keeps its name. */
    fun adjust(change: (VinylAmounts) -> VinylAmounts) {
        if (preset.value == VinylPreset.OFF) maybeWarnAboutHeadphones()
        amounts.value = change(amounts.value)
        if (preset.value != VinylPreset.LOFI) preset.value = VinylPreset.CUSTOM
        if (preset.value == VinylPreset.CUSTOM) customAmounts = amounts.value
        save()
    }

    /** The listener ticked "Don't show this again". */
    fun stopHeadphoneWarnings() {
        if (::prefs.isInitialized) prefs.edit().putBoolean("skip_headphone_warning", true).apply()
        headphoneWarning.value = false
    }

    private fun maybeWarnAboutHeadphones() {
        if (::prefs.isInitialized && prefs.getBoolean("skip_headphone_warning", false)) return
        val context = appContext ?: return
        if (headphonesConnected(context)) headphoneWarning.value = true
    }

    /** Whether sound is going to something worn on or in the ears. */
    private fun headphonesConnected(context: Context): Boolean {
        val audio = context.getSystemService(android.media.AudioManager::class.java) ?: return false
        val worn = setOf(
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
        ) + if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            setOf(android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)
        } else {
            emptySet()
        }
        return runCatching {
            audio.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any { it.type in worn }
        }.getOrDefault(false)
    }

    /** The player's ☕: Lo-fi on, or back to whatever was set before it. */
    fun toggleLofi() {
        if (lofiOn) choose(beforeLofi) else {
            beforeLofi = preset.value
            choose(VinylPreset.LOFI)
        }
    }

    private fun save() {
        if (::prefs.isInitialized) {
            val a = amounts.value
            prefs.edit()
                .putString("preset", preset.value.name)
                .putString("before_lofi", beforeLofi.name)
                .putFloat("crackle", a.crackle).putFloat("warmth", a.warmth).putFloat("wobble", a.wobble)
                .putFloat("muffle", a.muffle).putFloat("echo", a.echo).putFloat("grit", a.grit)
                .putFloat("speed", a.speed)
                .putFloat("custom_crackle", customAmounts.crackle).putFloat("custom_warmth", customAmounts.warmth)
                .putFloat("custom_wobble", customAmounts.wobble).putFloat("custom_muffle", customAmounts.muffle)
                .putFloat("custom_echo", customAmounts.echo).putFloat("custom_grit", customAmounts.grit)
                .putFloat("custom_speed", customAmounts.speed)
                .apply()
        }
        push()
    }

    private fun push() {
        val a = amounts.value
        val on = preset.value != VinylPreset.OFF
        VinylSound.crackle = a.crackle
        VinylSound.warmth = a.warmth
        VinylSound.wobble = a.wobble
        VinylSound.muffle = a.muffle
        VinylSound.echo = a.echo
        VinylSound.grit = a.grit
        VinylSound.enabled = on && (a.crackle + a.warmth + a.wobble + a.muffle + a.echo + a.grit) > 0f
        refreshSpeed()
    }

    /** The playback speed Lo-fi asks for; 1 whenever it is off. */
    val speed: StateFlow<Float> get() = speedFlow
    private val speedFlow = MutableStateFlow(1f)
    internal fun refreshSpeed() {
        speedFlow.value = if (preset.value != VinylPreset.OFF) amounts.value.speed.coerceIn(0.7f, 1f) else 1f
    }

    /** The speed the players should run at: the listener's own, slowed further by Lo-fi. */
    fun effectiveSpeed(): Float = AppSettings.playbackSpeed.value * speedFlow.value

    /** The pitch Lo-fi asks for: as low as it is slow, the "slowed" sound. */
    val pitch: Float get() = speedFlow.value
}
