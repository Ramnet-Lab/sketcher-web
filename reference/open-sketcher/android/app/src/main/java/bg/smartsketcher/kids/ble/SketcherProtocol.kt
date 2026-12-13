package bg.smartsketcher.kids.ble

import android.graphics.Bitmap
import android.graphics.Color
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pure, hardware-verified BLE protocol codec for smART sketcher 2.0 (ESP32) and v1 modules.
 *
 * Verified against physical smART sketcher 2.0 hardware and community BLE documentation:
 * - Service 0xFFE0 / Characteristic 0xFFE3 (ESP32), WRITE_TYPE_NO_RESPONSE + NOTIFY.
 * - Full image 0x01:
 *   * ESP32 fast mode: b[4]=0xA0 (160B chunks), b[6]=0x02 (2 scanlines / 640B per OK ACK)
 *   * Compatibility mode: b[4]=0x50 (80B chunks), b[6]=0x01 (1 scanline / 320B per OK ACK)
 * - Partial rectangle diff 0x17:
 *   * [0x17, 0x00, 0x02, 0x00, x, y, w, h] -> ACK "OK_23"
 *   * Each scanline (w*2 bytes) right-zero-padded to a multiple of 80 bytes, 1 scanline per OK.
 * - Brightness 0x0F: valid range 34..99 (0x22..0x63), LE short in b[6..7].
 * - Destructive 0x15 (Reset SD Card) is strictly refused.
 * - Physical buttons emit UserInterrupted_00_04 (Next), UserInterrupted_00_02 (Prev),
 *   UserInterrupted_00_01 (Repeat), and UserInterrupted_BR_XX (Brightness).
 */
object SketcherProtocol {
    const val WIDTH = 160
    const val HEIGHT = 128

    const val CMD_SEND_IMAGE = 0x01
    const val CMD_GET_SD_ID = 0x08
    const val CMD_GET_SYS_VERSION = 0x09
    const val CMD_SET_BRIGHTNESS = 0x0F
    const val CMD_GET_BRIGHTNESS = 0x10
    const val CMD_RESET_SD_FORBIDDEN = 0x15
    const val CMD_SEND_PARTIAL_IMAGE = 0x17
    const val CMD_GET_LCD_VERSION = 0x20

    const val MIN_BRIGHTNESS = 34
    const val MAX_BRIGHTNESS = 99

    val SERVICE_FFE0: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
    val SERVICE_FFF0: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    val CHAR_ESP32_FFE3: UUID = UUID.fromString("0000ffe3-0000-1000-8000-00805f9b34fb")
    val CHAR_CYPRESS_FFE2: UUID = UUID.fromString("0000ffe2-0000-1000-8000-00805f9b34fb")
    val CHAR_HM17_FFE1: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
    val CHAR_RFSTAR_NOTIFY_FFE4: UUID = UUID.fromString("0000ffe4-0000-1000-8000-00805f9b34fb")
    val CHAR_RFSTAR_WRITE_FFE9: UUID = UUID.fromString("0000ffe9-0000-1000-8000-00805f9b34fb")

    enum class Chipset { ESP32, CYPRESS, HM_17, RF_STAR }

    data class PixelRect(val x: Int, val y: Int, val width: Int, val height: Int) {
        val area: Int get() = width * height
    }

    sealed class IncomingEvent {
        data object SendImageAck : IncomingEvent()          // OK_01
        data object PartialImageAck : IncomingEvent()       // OK_23
        data class SliceOk(val credits: Int) : IncomingEvent() // OK / OKOK
        data object TransferDone : IncomingEvent()          // Done
        data object TransferInterrupted : IncomingEvent()   // Interrupted
        data class PhysicalButton(val action: ButtonAction, val raw: String) : IncomingEvent()
        data class BrightnessChanged(val value: Int) : IncomingEvent()
        data class InfoResponse(val raw: String) : IncomingEvent()
    }

    enum class ButtonAction { NEXT, PREV, REPEAT }

    fun isMatchingDeviceName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val trimmed = name.trim()
        if (trimmed.startsWith("smART_sketcherAI", ignoreCase = true) ||
            trimmed.contains("sketcherAI", ignoreCase = true)
        ) return false
        return trimmed.startsWith("smART_s", ignoreCase = true) ||
            trimmed.contains("sketcher", ignoreCase = true) ||
            trimmed.startsWith("Tv500u-", ignoreCase = true)
    }

    /**
     * Parses raw BLE Advertisement Data (AD) structures for 16-bit Service UUIDs (AD types 0x02, 0x03)
     * in little-endian order, catching 0xFFE0 / 0xFFF0 even if Android ScanRecord omits them.
     */
    fun containsServiceUuid16(scanRecordBytes: ByteArray?, uuid16: Int): Boolean {
        if (scanRecordBytes == null || scanRecordBytes.size < 4) return false
        val lo = (uuid16 and 0xFF).toByte()
        val hi = ((uuid16 ushr 8) and 0xFF).toByte()
        var idx = 0
        while (idx < scanRecordBytes.size) {
            val len = scanRecordBytes[idx].toInt() and 0xFF
            if (len == 0) break
            val nextIdx = idx + 1 + len
            if (nextIdx > scanRecordBytes.size) break
            val adType = scanRecordBytes[idx + 1].toInt() and 0xFF
            if (adType == 0x02 || adType == 0x03) {
                var p = idx + 2
                while (p + 1 < nextIdx) {
                    if (scanRecordBytes[p] == lo && scanRecordBytes[p + 1] == hi) {
                        return true
                    }
                    p += 2
                }
            }
            idx = nextIdx
        }
        return false
    }

    fun buildCommand(cmdId: Int, params: ByteArray = ByteArray(0)): ByteArray {
        require(cmdId != CMD_RESET_SD_FORBIDDEN) {
            "Refusing to build destructive SD card reset command (0x15)."
        }
        require(params.size <= 6) { "Command params must be <= 6 bytes." }
        val out = ByteArray(8)
        out[0] = (cmdId and 0xFF).toByte()
        out[1] = ((cmdId shr 8) and 0xFF).toByte()
        params.copyInto(out, destinationOffset = 2)
        return out
    }

    fun buildSendImageCommand(
        negotiatedMtu: Int,
        chipset: Chipset = Chipset.ESP32,
        compatibilityMode: Boolean = false,
    ): ByteArray {
        val chunkParam: Byte = if (negotiatedMtu >= 160 && !compatibilityMode) 0xA0.toByte() else 0x50.toByte()
        val modeFlag: Byte = when {
            compatibilityMode -> 0x01
            chipset == Chipset.HM_17 -> 0x80.toByte()
            else -> 0x02
        }
        return buildCommand(
            CMD_SEND_IMAGE,
            byteArrayOf(0x00, 0x00, chunkParam, 0x00, modeFlag, 0x00),
        )
    }

    fun buildPartialImageCommand(rect: PixelRect): ByteArray {
        require(rect.x in 0 until WIDTH && rect.y in 0 until HEIGHT) { "Invalid rect origin: $rect" }
        require(rect.width in 1..(WIDTH - rect.x) && rect.height in 1..(HEIGHT - rect.y)) {
            "Invalid rect dimensions: $rect"
        }
        return buildCommand(
            CMD_SEND_PARTIAL_IMAGE,
            byteArrayOf(
                0x02,
                0x00,
                (rect.x and 0xFF).toByte(),
                (rect.y and 0xFF).toByte(),
                (rect.width and 0xFF).toByte(),
                (rect.height and 0xFF).toByte(),
            ),
        )
    }

    fun buildBrightnessCommand(brightness: Int): ByteArray {
        val clamped = brightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        return buildCommand(
            CMD_SET_BRIGHTNESS,
            byteArrayOf(0x00, 0x00, 0x00, 0x00, (clamped and 0xFF).toByte(), ((clamped shr 8) and 0xFF).toByte()),
        )
    }

    /** Encode an ARGB pixel into big-endian RGB565 (R5 G6 B5, preserving blue channel). */
    fun argbToRgb565BigEndian(argb: Int, out: ByteArray, offset: Int) {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val v = ((r and 0xF8) shl 8) or ((g and 0xFC) shl 3) or (b ushr 3)
        out[offset] = ((v ushr 8) and 0xFF).toByte()
        out[offset + 1] = (v and 0xFF).toByte()
    }

    /** Encode a 160x128 ARGB pixel array into slices of BLE chunks ready for 0x01 streaming. */
    fun encodeFullFrameSlices(
        pixels: IntArray,
        negotiatedMtu: Int,
        compatibilityMode: Boolean = false,
    ): List<List<ByteArray>> {
        require(pixels.size == WIDTH * HEIGHT) { "Expected ${WIDTH * HEIGHT} pixels" }
        val chunkSize = if (negotiatedMtu >= 160 && !compatibilityMode) 160 else 80
        val linesPerSlice = if (compatibilityMode) 1 else 2

        val slices = ArrayList<List<ByteArray>>(HEIGHT / linesPerSlice)
        var y = 0
        while (y < HEIGHT) {
            val endY = min(HEIGHT, y + linesPerSlice)
            val sliceBytes = ByteArray((endY - y) * WIDTH * 2)
            var outIdx = 0
            for (row in y until endY) {
                val rowBase = row * WIDTH
                for (x in 0 until WIDTH) {
                    argbToRgb565BigEndian(pixels[rowBase + x], sliceBytes, outIdx)
                    outIdx += 2
                }
            }
            val chunks = ArrayList<ByteArray>(ceil(sliceBytes.size.toDouble() / chunkSize).toInt())
            var pos = 0
            while (pos < sliceBytes.size) {
                val len = min(chunkSize, sliceBytes.size - pos)
                chunks.add(sliceBytes.copyOfRange(pos, pos + len))
                pos += len
            }
            slices.add(chunks)
            y = endY
        }
        return slices
    }

    /**
     * Encode a cropped rectangle into 1-scanline slices of fixed 80-byte right-zero-padded chunks
     * as required by COMMAND_SEND_PARTIAL_IMAGE (0x17).
     */
    fun encodePartialRectSlices(pixels: IntArray, rect: PixelRect): List<List<ByteArray>> {
        require(pixels.size == WIDTH * HEIGHT) { "Expected ${WIDTH * HEIGHT} pixels" }
        val rowBytes = rect.width * 2
        val chunksPerRow = max(1, ceil(rowBytes / 80.0).toInt())
        val paddedRowBytes = chunksPerRow * 80

        val slices = ArrayList<List<ByteArray>>(rect.height)
        for (dy in 0 until rect.height) {
            val rowBuf = ByteArray(paddedRowBytes) // right-zero-padded automatically
            val srcRow = (rect.y + dy) * WIDTH + rect.x
            var outIdx = 0
            for (dx in 0 until rect.width) {
                argbToRgb565BigEndian(pixels[srcRow + dx], rowBuf, outIdx)
                outIdx += 2
            }
            val chunks = ArrayList<ByteArray>(chunksPerRow)
            for (c in 0 until chunksPerRow) {
                chunks.add(rowBuf.copyOfRange(c * 80, (c + 1) * 80))
            }
            slices.add(chunks)
        }
        return slices
    }

    /** Compute tightest bounding rectangle of changed pixels between two 160x128 frames. */
    fun computeDiffRect(prevPixels: IntArray, nextPixels: IntArray, pad: Int = 2): PixelRect? {
        require(prevPixels.size == WIDTH * HEIGHT && nextPixels.size == WIDTH * HEIGHT)
        var minX = WIDTH
        var minY = HEIGHT
        var maxX = -1
        var maxY = -1
        for (y in 0 until HEIGHT) {
            val row = y * WIDTH
            for (x in 0 until WIDTH) {
                if (prevPixels[row + x] != nextPixels[row + x]) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return null
        val rx = max(0, minX - pad)
        val ry = max(0, minY - pad)
        val rx2 = min(WIDTH - 1, maxX + pad)
        val ry2 = min(HEIGHT - 1, maxY + pad)
        return PixelRect(rx, ry, rx2 - rx + 1, ry2 - ry + 1)
    }

    fun bitmapToPixels160x128(bitmap: Bitmap): IntArray {
        val scaled = if (bitmap.width == WIDTH && bitmap.height == HEIGHT) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, WIDTH, HEIGHT, true)
        }
        val out = IntArray(WIDTH * HEIGHT)
        scaled.getPixels(out, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
        // Flatten alpha against white background
        for (i in out.indices) {
            val a = Color.alpha(out[i])
            if (a < 255) {
                out[i] = Color.WHITE
            }
        }
        if (scaled !== bitmap) scaled.recycle()
        return out
    }

    /** Parse ASCII notifications including coalesced OKOK and ESP32 UserInterrupted_* payloads. */
    fun parseNotification(rawText: String, swapNextPrev: Boolean = false): List<IncomingEvent> {
        val text = rawText.trim()
        if (text.isEmpty()) return emptyList()
        val events = mutableListOf<IncomingEvent>()

        // Handle ESP32 34-byte coalesced brightness + OK_SD notifications
        if (text.startsWith("UserInterrupted_BR")) {
            val match = Regex("UserInterrupted_BR_(\\d{1,3})").find(text)
            val brVal = match?.groupValues?.get(1)?.toIntOrNull()
            if (brVal != null) {
                events.add(IncomingEvent.BrightnessChanged(brVal))
            }
            if (text.length > 21) {
                events.addAll(parseNotification(text.substring(21), swapNextPrev))
            }
            return events
        }

        if (text.contains("UserInterrupted_", ignoreCase = true)) {
            val idx = text.indexOf("UserInterrupted_", ignoreCase = true)
            val sub = text.substring(idx)
            val codeMatch = Regex("UserInterrupted_[0-9A-Za-z]{2}_([0-9A-Za-z]{2})", RegexOption.IGNORE_CASE).find(sub)
            val code = codeMatch?.groupValues?.get(1)?.uppercase()
            val action = when (code) {
                "04", "10" -> if (swapNextPrev) ButtonAction.PREV else ButtonAction.NEXT
                "02", "08" -> if (swapNextPrev) ButtonAction.NEXT else ButtonAction.PREV
                "01", "20" -> ButtonAction.REPEAT
                else -> null
            }
            if (action != null) {
                events.add(IncomingEvent.PhysicalButton(action, sub.take(21)))
            } else {
                events.add(IncomingEvent.InfoResponse(sub))
            }
            return events
        }

        if (text.contains("Done", ignoreCase = true)) {
            events.add(IncomingEvent.TransferDone)
        }
        if (text.contains("Interrupted", ignoreCase = true) && !text.startsWith("UserInterrupted")) {
            events.add(IncomingEvent.TransferInterrupted)
        }
        when {
            text.startsWith("OK_01") -> events.add(IncomingEvent.SendImageAck)
            text.startsWith("OK_23") -> events.add(IncomingEvent.PartialImageAck)
            text.startsWith("OK_16_") -> {
                val parts = text.split("_")
                parts.getOrNull(2)?.toIntOrNull()?.let { events.add(IncomingEvent.BrightnessChanged(it)) }
                events.add(IncomingEvent.InfoResponse(text))
            }
            text.startsWith("OK_") -> events.add(IncomingEvent.InfoResponse(text))
            text.contains("OK") -> {
                val count = Regex("OK").findAll(text).count()
                if (count > 0) events.add(IncomingEvent.SliceOk(count))
            }
            else -> if (events.isEmpty()) events.add(IncomingEvent.InfoResponse(text))
        }
        return events
    }
}
