package com.smartprompter.app

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VoiceFollowerBtRoutingTest {

    @Test
    fun selectCommunicationDeviceIndex_prefersMediaMatchedBtDevice() {
        val types = intArrayOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            26, // TYPE_BLE_HEADSET
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        )
        val addrs = arrayOf<String?>(
            "",
            "AA:BB:CC:DD:EE:01",
            "AA:BB:CC:DD:EE:02",
            "AA:BB:CC:DD:EE:03"
        )
        assertEquals(
            "Should select media-matched SCO device over unmatched BLE device",
            3,
            VoiceFollower.selectCommunicationDeviceIndex(types, addrs, "aa:bb:cc:dd:ee:03")
        )
    }

    @Test
    fun selectCommunicationDeviceIndex_prefersBleOverScoWhenTiedOrUnmatched() {
        val types = intArrayOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            26 // TYPE_BLE_HEADSET
        )
        val sameAddrs = arrayOf<String?>("", "11:22:33:44:55:66", "11:22:33:44:55:66")
        assertEquals(
            "Should prefer BLE headset over SCO when same address matches",
            2,
            VoiceFollower.selectCommunicationDeviceIndex(types, sameAddrs, "11:22:33:44:55:66")
        )

        val diffAddrs = arrayOf<String?>("", "AA:00:00:00:00:01", "BB:00:00:00:00:02")
        assertEquals(
            "Should prefer BLE headset over SCO when no media address matches",
            2,
            VoiceFollower.selectCommunicationDeviceIndex(types, diffAddrs, "CC:00:00:00:00:03")
        )
    }

    @Test
    fun selectCommunicationDeviceIndex_fallsBackToScoAndIgnoresNonBt() {
        val scoOnly = intArrayOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        )
        val addrs = arrayOf<String?>("", "", "", "DD:EE:FF:00:11:22")
        assertEquals(3, VoiceFollower.selectCommunicationDeviceIndex(scoOnly, addrs, null))

        val noBt = intArrayOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADSET
        )
        assertEquals(-1, VoiceFollower.selectCommunicationDeviceIndex(noBt, arrayOf<String?>("", "", ""), "AA:BB:CC:DD:EE:FF"))
    }

    @Test
    fun manifest_declaresRequiredBluetoothAndAudioSettingsPermissions() {
        val ctx = RuntimeEnvironment.getApplication()
        val pkgInfo = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
        val perms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        assertTrue("Missing MODIFY_AUDIO_SETTINGS in manifest", perms.contains(Manifest.permission.MODIFY_AUDIO_SETTINGS))
        assertTrue("Missing BLUETOOTH_CONNECT in manifest", perms.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertTrue("Missing RECORD_AUDIO in manifest", perms.contains(Manifest.permission.RECORD_AUDIO))
    }

    @Test
    fun silentMediaKeepAlive_acceptsNoStaticDataAndTracksLifecycleStates() {
        assertTrue(
            "MODE_STATIC AudioTrack starts in STATE_NO_STATIC_DATA until write()",
            SilentMediaKeepAlive.isStaticTrackReadyForWrite(android.media.AudioTrack.STATE_NO_STATIC_DATA)
        )
        assertTrue(
            "STATE_INITIALIZED must be ready for write",
            SilentMediaKeepAlive.isStaticTrackReadyForWrite(android.media.AudioTrack.STATE_INITIALIZED)
        )
        org.junit.Assert.assertFalse(
            "STATE_UNINITIALIZED must NOT be written",
            SilentMediaKeepAlive.isStaticTrackReadyForWrite(android.media.AudioTrack.STATE_UNINITIALIZED)
        )

        val keepAlive = SilentMediaKeepAlive("TestKeepAlive")
        org.junit.Assert.assertFalse(keepAlive.isDesiredActive)
        org.junit.Assert.assertFalse(keepAlive.isSuppressedForVoiceComm)

        keepAlive.start()
        assertTrue(keepAlive.isDesiredActive)

        keepAlive.setSuppressedForVoiceComm(true)
        assertTrue(keepAlive.isSuppressedForVoiceComm)
        assertTrue(keepAlive.isDesiredActive)

        keepAlive.setSuppressedForVoiceComm(false)
        org.junit.Assert.assertFalse(keepAlive.isSuppressedForVoiceComm)

        keepAlive.stop()
        org.junit.Assert.assertFalse(keepAlive.isDesiredActive)

        keepAlive.release()
        org.junit.Assert.assertFalse(keepAlive.isDesiredActive)
    }
}
