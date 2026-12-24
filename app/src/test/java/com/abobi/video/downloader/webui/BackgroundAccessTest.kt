package com.abobi.video.downloader.webui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundAccessTest {
    @Test
    fun `reconhece as marcas da Xiaomi`() {
        listOf("Xiaomi", "Redmi", "POCO").forEach { assertTrue(BackgroundAccess.isXiaomi(it)) }
        listOf("samsung", "motorola", "", null).forEach { assertFalse(BackgroundAccess.isXiaomi(it)) }
    }

    @Test
    fun `bateria vem primeiro e inicio automatico so na Xiaomi uma vez`() {
        assertEquals("battery", BackgroundAccess.next(batteryFree = false, xiaomi = true, autostartShown = false))
        assertEquals("autostart", BackgroundAccess.next(batteryFree = true, xiaomi = true, autostartShown = false))
        assertEquals("", BackgroundAccess.next(batteryFree = true, xiaomi = true, autostartShown = true))
        assertEquals("", BackgroundAccess.next(batteryFree = true, xiaomi = false, autostartShown = false))
    }
}
