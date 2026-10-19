package com.music.bitchord.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DesktopMultiAudioOutputTest {

    @Before
    fun setUp() {
        // Reset state before tests
        DesktopAudioDevices.select(DesktopAudioDevices.SYSTEM_DEFAULT)
        val secondaries = DesktopAudioDevices.secondarySelected.value
        secondaries.forEach { DesktopAudioDevices.removeSecondary(it) }
    }

    @Test
    fun primaryDeviceSelection() {
        DesktopAudioDevices.select("TestDAC-1")
        assertEquals("TestDAC-1", DesktopAudioDevices.selected.value)

        // Switching to system default
        DesktopAudioDevices.select(DesktopAudioDevices.SYSTEM_DEFAULT)
        assertEquals(DesktopAudioDevices.SYSTEM_DEFAULT, DesktopAudioDevices.selected.value)
    }

    @Test
    fun secondaryDeviceToggleAndLimit() {
        DesktopAudioDevices.select("PrimarySpeaker")

        // Primary cannot be toggled as secondary
        val cannotAddPrimary = DesktopAudioDevices.toggleSecondary("PrimarySpeaker")
        assertFalse(cannotAddPrimary)
        assertFalse(DesktopAudioDevices.isSecondary("PrimarySpeaker"))

        // Add first secondary
        val addedFirst = DesktopAudioDevices.toggleSecondary("SecondaryDevice-1")
        assertTrue(addedFirst)
        assertTrue(DesktopAudioDevices.isSecondary("SecondaryDevice-1"))
        assertEquals(1, DesktopAudioDevices.secondarySelected.value.size)

        // Add second secondary (total 3 devices: 1 primary + 2 secondary)
        val addedSecond = DesktopAudioDevices.toggleSecondary("SecondaryDevice-2")
        assertTrue(addedSecond)
        assertTrue(DesktopAudioDevices.isSecondary("SecondaryDevice-2"))
        assertEquals(2, DesktopAudioDevices.secondarySelected.value.size)

        // Attempting to add a 3rd secondary must fail (max 2 secondary devices)
        val addedThird = DesktopAudioDevices.toggleSecondary("SecondaryDevice-3")
        assertFalse(addedThird)
        assertFalse(DesktopAudioDevices.isSecondary("SecondaryDevice-3"))
        assertEquals(2, DesktopAudioDevices.secondarySelected.value.size)

        // Toggling off removes it
        DesktopAudioDevices.toggleSecondary("SecondaryDevice-1")
        assertFalse(DesktopAudioDevices.isSecondary("SecondaryDevice-1"))
        assertEquals(1, DesktopAudioDevices.secondarySelected.value.size)
    }

    @Test
    fun primarySelectionClearsFromSecondary() {
        DesktopAudioDevices.select("DeviceA")
        DesktopAudioDevices.toggleSecondary("DeviceB")
        assertTrue(DesktopAudioDevices.isSecondary("DeviceB"))

        // Switching primary to DeviceB should automatically remove DeviceB from secondary
        DesktopAudioDevices.select("DeviceB")
        assertEquals("DeviceB", DesktopAudioDevices.selected.value)
        assertFalse(DesktopAudioDevices.isSecondary("DeviceB"))
    }

    @Test
    fun perDeviceVolumeClamping() {
        DesktopAudioDevices.setDeviceVolume("DeviceVolTest", 0.75f)
        assertEquals(0.75f, DesktopAudioDevices.getDeviceVolume("DeviceVolTest"), 0.001f)

        // Clamp negative to 0
        DesktopAudioDevices.setDeviceVolume("DeviceVolTest", -0.5f)
        assertEquals(0.0f, DesktopAudioDevices.getDeviceVolume("DeviceVolTest"), 0.001f)

        // Clamp above 1.0 to 1.0
        DesktopAudioDevices.setDeviceVolume("DeviceVolTest", 1.8f)
        assertEquals(1.0f, DesktopAudioDevices.getDeviceVolume("DeviceVolTest"), 0.001f)
    }

    @Test
    fun perDeviceDelayCompensationClamping() {
        DesktopAudioDevices.setDeviceDelay("DeviceDelayTest", 120L)
        assertEquals(120L, DesktopAudioDevices.getDeviceDelay("DeviceDelayTest"))

        // Clamp negative to 0ms
        DesktopAudioDevices.setDeviceDelay("DeviceDelayTest", -25L)
        assertEquals(0L, DesktopAudioDevices.getDeviceDelay("DeviceDelayTest"))

        // Clamp above 500ms to 500ms
        DesktopAudioDevices.setDeviceDelay("DeviceDelayTest", 800L)
        assertEquals(500L, DesktopAudioDevices.getDeviceDelay("DeviceDelayTest"))
    }

    @Test
    fun deviceStatusTracking() {
        DesktopAudioDevices.setDeviceStatus("StatusDev", DeviceOutputStatus.CONNECTING)
        assertEquals(DeviceOutputStatus.CONNECTING, DesktopAudioDevices.getDeviceStatus("StatusDev"))

        DesktopAudioDevices.setDeviceStatus("StatusDev", DeviceOutputStatus.ACTIVE)
        assertEquals(DeviceOutputStatus.ACTIVE, DesktopAudioDevices.getDeviceStatus("StatusDev"))

        DesktopAudioDevices.setDeviceStatus("StatusDev", DeviceOutputStatus.ERROR)
        assertEquals(DeviceOutputStatus.ERROR, DesktopAudioDevices.getDeviceStatus("StatusDev"))
    }
}
