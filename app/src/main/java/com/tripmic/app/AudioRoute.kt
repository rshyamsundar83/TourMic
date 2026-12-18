package com.tripmic.app

import android.Manifest
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

enum class OutKind { HEADPHONES, SPEAKER, UNKNOWN }

data class OutDev(val key: String, val label: String)

object AudioRoute {
    fun findInput(am: AudioManager, src: MicSource): AudioDeviceInfo? {
        val types = when (src) {
            MicSource.PHONE -> intArrayOf(AudioDeviceInfo.TYPE_BUILTIN_MIC)
            MicSource.HEADSET -> intArrayOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE)
            MicSource.BLUETOOTH ->
                if (Build.VERSION.SDK_INT >= 31) intArrayOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
                else intArrayOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        }
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type in types }
    }

    /** Switches Android into call mode so the Bluetooth headset mic works (music quality drops). */
    @Suppress("DEPRECATION")
    fun beginBluetoothMic(am: AudioManager): Boolean {
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        return try {
            if (Build.VERSION.SDK_INT >= 31) {
                val d = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                d != null && am.setCommunicationDevice(d)
            } else {
                am.startBluetoothSco(); am.isBluetoothScoOn = true; true
            }
        } catch (e: Exception) { false }
    }

    @Suppress("DEPRECATION")
    fun endBluetoothMic(am: AudioManager) {
        try {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else { am.isBluetoothScoOn = false; am.stopBluetoothSco() }
        } catch (e: Exception) { }
        am.mode = AudioManager.MODE_NORMAL
    }

    /**
     * Android normally moves all sound to the wired jack when a wired mic/headset is plugged in,
     * which silences the Bluetooth speaker. If a Bluetooth speaker is still connected, return it so
     * our own audio (voice and announcements) can be sent there on purpose.
     */
    fun bluetoothOutWhenWired(ctx: Context): AudioDeviceInfo? {
        val am = ctx.getSystemService(AudioManager::class.java)
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val wired = outs.any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (!wired) return null
        return outs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= 31 && (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
    }

    private val outTypes = setOf(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID, 26, 27, 30,
    )

    fun keyOf(d: AudioDeviceInfo) = "${d.type}|${d.productName}|${if (Build.VERSION.SDK_INT >= 28) d.address else ""}"

    private fun typeName(t: Int) = when (t) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> tr("Phone speaker", "போன் ஸ்பீக்கர்")
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> tr("Wired", "வயர்")
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> tr("Bluetooth (call)", "புளூடூத் (அழைப்பு)")
        else -> tr("Output", "வெளியீடு")
    }

    /** Every output Android currently offers (it may list only one Bluetooth device at a time). */
    fun listOutputs(ctx: Context): List<OutDev> {
        val am = ctx.getSystemService(AudioManager::class.java)
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in outTypes }
            .map { OutDev(keyOf(it), (it.productName?.toString() ?: "") + " - " + typeName(it.type)) }.distinctBy { it.key }
    }

    fun find(ctx: Context, key: String): AudioDeviceInfo? {
        if (key.isBlank()) return null
        val am = ctx.getSystemService(AudioManager::class.java)
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { keyOf(it) == key }
    }

    /** The output chosen by the user, or (if a wired mic took over) the Bluetooth speaker, or automatic. */
    fun outputFor(ctx: Context, key: String, keepBt: Boolean): AudioDeviceInfo? =
        find(ctx, key) ?: if (keepBt) bluetoothOutWhenWired(ctx) else null

    /** Best guess at where sound is going: headphones (low feedback risk) or a speaker (high). */
    fun outputInfo(ctx: Context): Pair<OutKind, String> {
        val am = ctx.getSystemService(AudioManager::class.java)
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        fun has(vararg t: Int) = outs.firstOrNull { it.type in t }
        has(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)
            ?.let { return OutKind.HEADPHONES to tr("Wired headphones", "வயர் ஹெட்போன்") }
        if (Build.VERSION.SDK_INT >= 31) {
            has(AudioDeviceInfo.TYPE_BLE_HEADSET)?.let { return OutKind.HEADPHONES to (it.productName?.toString() ?: "Bluetooth LE") }
            has(AudioDeviceInfo.TYPE_BLE_SPEAKER)?.let { return OutKind.SPEAKER to (it.productName?.toString() ?: "Bluetooth speaker") }
        }
        has(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)?.let { d ->
            val name = d.productName?.toString() ?: "Bluetooth"
            var kind = OutKind.UNKNOWN
            try {
                val ok = Build.VERSION.SDK_INT < 31 ||
                    ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                if (ok) {
                    val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
                    val cls = adapter?.getRemoteDevice(d.address)?.bluetoothClass?.deviceClass
                    kind = when (cls) {
                        BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER, BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
                        BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO, BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> OutKind.SPEAKER
                        BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES, BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
                        BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE -> OutKind.HEADPHONES
                        else -> OutKind.UNKNOWN
                    }
                }
            } catch (e: Exception) { }
            return kind to name
        }
        return OutKind.SPEAKER to tr("Phone speaker", "போன் ஸ்பீக்கர்")
    }
}
