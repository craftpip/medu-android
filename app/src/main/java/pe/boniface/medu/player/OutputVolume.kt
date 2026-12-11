package pe.boniface.medu.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.pow

/**
 * The volume of the output music plays through when the user picked one that isn't where Android
 * sends media (the phone speaker while Bluetooth is connected, say). Android's media volume, and
 * the volume keys, then belong to the other output, which plays nothing; so this phone turns its
 * own sound up and down instead, in as many steps as the media volume has.
 *
 * On the output Android picks itself, nothing changes: the media volume works as always.
 */
class OutputVolume(
    context: Context,
    private val picked: StateFlow<AudioDeviceInfo?>,
    scope: CoroutineScope,
) {
    private val am = context.getSystemService(AudioManager::class.java)
    val steps: Int = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    private val _offRoute = MutableStateFlow(false)
    /** The picked output isn't Android's media output: [level] is the volume, not the media volume. */
    val offRoute: StateFlow<Boolean> = _offRoute.asStateFlow()

    /** Each output keeps its own level (by kind), full until turned down. */
    private val levels = HashMap<Int, Int>()
    private val _level = MutableStateFlow(steps)
    val level: StateFlow<Int> = _level.asStateFlow()

    private val _gain = MutableStateFlow(1f)
    /** What every sound this phone plays is multiplied by. */
    val gain: StateFlow<Float> = _gain.asStateFlow()

    init {
        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = check()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = check()
        }, android.os.Handler(android.os.Looper.getMainLooper()))
        scope.launch { picked.collect { check() } }
    }

    /** The name of the output in use, for the note shown as the keys are pressed. */
    val name: String get() = when (picked.value?.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
        null -> "This phone"
        else -> picked.value?.productName?.toString()?.takeIf { it.isNotBlank() } ?: "This phone"
    }

    /** Up or down [by] steps; the new level as a percentage. */
    fun step(by: Int): Int {
        set(_level.value + by)
        return percent()
    }

    fun set(level: Int) {
        val l = level.coerceIn(0, steps)
        picked.value?.let { levels[it.type] = l }
        _level.value = l
        apply()
    }

    fun percent(): Int = _level.value * 100 / steps

    private fun check() {
        val p = picked.value
        val off = p != null && !isMediaOutput(p)
        _offRoute.value = off
        _level.value = p?.let { levels[it.type] } ?: steps
        apply()
    }

    private fun apply() {
        _gain.value = if (_offRoute.value) gainFor(_level.value, steps) else 1f
    }

    /** Whether Android sends media to [d] by itself. */
    private fun isMediaOutput(d: AudioDeviceInfo): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val route = runCatching { am.getAudioDevicesForAttributes(media) }.getOrNull()
            if (!route.isNullOrEmpty()) return route.any { it.type == d.type && (it.address.isEmpty() || d.address.isEmpty() || it.address == d.address) }
        }
        // Older Android: the newest external output, else the speaker (as the output picker shows it).
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in MUSIC_OUTPUTS }
        val media = outs.lastOrNull { it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        return media == null || media.id == d.id
    }

    companion object {
        private val MUSIC_OUTPUTS = buildSet {
            addAll(listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_HDMI,
            ))
            if (Build.VERSION.SDK_INT >= 31) addAll(listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }

        /** Steps are even in loudness, as the media volume's are: 40 dB from the first to the last, silent at 0. */
        fun gainFor(level: Int, steps: Int): Float =
            if (level <= 0) 0f else 10.0.pow((level.toDouble() / steps - 1.0) * RANGE_DB / 20.0).toFloat()

        private const val RANGE_DB = 40.0
    }
}
