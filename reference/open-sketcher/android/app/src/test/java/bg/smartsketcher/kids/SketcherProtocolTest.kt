package bg.smartsketcher.kids

import bg.smartsketcher.kids.ble.SketcherProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SketcherProtocolTest {

    @Test(expected = IllegalArgumentException::class)
    fun refusesDestructiveSdResetCommand() {
        SketcherProtocol.buildCommand(0x15)
    }

    @Test
    fun buildsEsp32FastAndCompatibilitySendImageHeaders() {
        val fast = SketcherProtocol.buildSendImageCommand(
            negotiatedMtu = 256,
            chipset = SketcherProtocol.Chipset.ESP32,
            compatibilityMode = false,
        )
        assertArrayEquals(
            byteArrayOf(0x01, 0x00, 0x00, 0x00, 0xA0.toByte(), 0x00, 0x02, 0x00),
            fast,
        )

        val compat = SketcherProtocol.buildSendImageCommand(
            negotiatedMtu = 256,
            chipset = SketcherProtocol.Chipset.ESP32,
            compatibilityMode = true,
        )
        assertArrayEquals(
            byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x50, 0x00, 0x01, 0x00),
            compat,
        )
    }

    @Test
    fun buildsPartialImageHeaderAndZeroPadded80ByteChunks() {
        val rect = SketcherProtocol.PixelRect(x = 10, y = 20, width = 30, height = 5)
        val cmd = SketcherProtocol.buildPartialImageCommand(rect)
        assertArrayEquals(
            byteArrayOf(0x17, 0x00, 0x02, 0x00, 10, 20, 30, 5),
            cmd,
        )

        val pixels = IntArray(SketcherProtocol.WIDTH * SketcherProtocol.HEIGHT) { 0xFFFFFFFF.toInt() }
        val slices = SketcherProtocol.encodePartialRectSlices(pixels, rect)
        assertEquals(5, slices.size)
        // 30 pixels * 2 bytes = 60 bytes -> padded to 1 chunk of 80 bytes
        assertEquals(1, slices[0].size)
        assertEquals(80, slices[0][0].size)
        assertEquals(0.toByte(), slices[0][0][79])
    }

    @Test
    fun encodesRgb565PreservingRedGreenAndBlue() {
        val buf = ByteArray(6)
        SketcherProtocol.argbToRgb565BigEndian(0xFFFF0000.toInt(), buf, 0) // Pure Red   -> F8 00
        SketcherProtocol.argbToRgb565BigEndian(0xFF00FF00.toInt(), buf, 2) // Pure Green -> 07 E0
        SketcherProtocol.argbToRgb565BigEndian(0xFF0000FF.toInt(), buf, 4) // Pure Blue  -> 00 1F
        assertArrayEquals(
            byteArrayOf(0xF8.toByte(), 0x00, 0x07, 0xE0.toByte(), 0x00, 0x1F),
            buf,
        )
    }

    @Test
    fun clampsBrightnessToVerified34To99Range() {
        val low = SketcherProtocol.buildBrightnessCommand(5)
        assertEquals(34.toByte(), low[6])
        val high = SketcherProtocol.buildBrightnessCommand(150)
        assertEquals(99.toByte(), high[6])
    }

    @Test
    fun computesTightDiffRectForPartialUpdates() {
        val prev = IntArray(SketcherProtocol.WIDTH * SketcherProtocol.HEIGHT) { 0xFFFFFFFF.toInt() }
        val next = prev.copyOf()
        next[40 * SketcherProtocol.WIDTH + 50] = 0xFF000000.toInt()
        next[45 * SketcherProtocol.WIDTH + 60] = 0xFF000000.toInt()

        val rect = SketcherProtocol.computeDiffRect(prev, next, pad = 2)
        assertNotNull(rect)
        assertEquals(SketcherProtocol.PixelRect(48, 38, 15, 10), rect)
        assertNull(SketcherProtocol.computeDiffRect(prev, prev))
    }

    @Test
    fun parsesCoalescedOkDoneAndPhysicalProjectorButtons() {
        assertEquals(
            listOf(SketcherProtocol.IncomingEvent.SendImageAck),
            SketcherProtocol.parseNotification("OK_01"),
        )
        assertEquals(
            listOf(SketcherProtocol.IncomingEvent.PartialImageAck),
            SketcherProtocol.parseNotification("OK_23"),
        )
        assertEquals(
            listOf(SketcherProtocol.IncomingEvent.SliceOk(2)),
            SketcherProtocol.parseNotification("OKOK"),
        )
        assertEquals(
            listOf(SketcherProtocol.IncomingEvent.TransferDone),
            SketcherProtocol.parseNotification("Done"),
        )
        assertEquals(
            listOf(
                SketcherProtocol.IncomingEvent.PhysicalButton(
                    SketcherProtocol.ButtonAction.NEXT,
                    "UserInterrupted_00_04",
                )
            ),
            SketcherProtocol.parseNotification("UserInterrupted_00_04"),
        )
        assertEquals(
            listOf(
                SketcherProtocol.IncomingEvent.PhysicalButton(
                    SketcherProtocol.ButtonAction.PREV,
                    "UserInterrupted_00_02",
                )
            ),
            SketcherProtocol.parseNotification("UserInterrupted_00_02"),
        )
        assertEquals(
            listOf(
                SketcherProtocol.IncomingEvent.PhysicalButton(
                    SketcherProtocol.ButtonAction.NEXT,
                    "UserInterrupted_00_10",
                )
            ),
            SketcherProtocol.parseNotification("UserInterrupted_00_10"),
        )
        assertEquals(
            listOf(
                SketcherProtocol.IncomingEvent.PhysicalButton(
                    SketcherProtocol.ButtonAction.PREV,
                    "UserInterrupted_00_08",
                )
            ),
            SketcherProtocol.parseNotification("UserInterrupted_00_08"),
        )
        // Coalesced ESP32 brightness + SD status should NOT emit a button press
        val brEvents = SketcherProtocol.parseNotification("UserInterrupted_BR_50OK_SD_1_00_45")
        assertTrue(brEvents.any { it == SketcherProtocol.IncomingEvent.BrightnessChanged(50) })
        assertFalse(brEvents.any { it is SketcherProtocol.IncomingEvent.PhysicalButton })
    }

    @Test
    fun matchesProjectorNamesAndExcludesAiModel() {
        assertTrue(SketcherProtocol.isMatchingDeviceName("smART_sketcher2.0"))
        assertTrue(SketcherProtocol.isMatchingDeviceName("Smart Sketcher 2.0"))
        assertTrue(SketcherProtocol.isMatchingDeviceName("Tv500u-1234"))
        assertFalse(SketcherProtocol.isMatchingDeviceName("smART_sketcherAI"))
        assertFalse(SketcherProtocol.isMatchingDeviceName("RandomDevice"))
    }

    @Test
    fun parsesRawBleAdvertisement16BitServiceUuids() {
        // AD1: len=2, type=0x01 (Flags), val=0x06
        // AD2: len=3, type=0x03 (Complete 16-bit Service UUIDs), val=0xE0 0xFF (0xFFE0 little-endian)
        val advBytes = byteArrayOf(0x02, 0x01, 0x06, 0x03, 0x03, 0xE0.toByte(), 0xFF.toByte())
        assertTrue(SketcherProtocol.containsServiceUuid16(advBytes, 0xFFE0))
        assertFalse(SketcherProtocol.containsServiceUuid16(advBytes, 0xFFF0))
        assertFalse(SketcherProtocol.containsServiceUuid16(null, 0xFFE0))
    }
}
