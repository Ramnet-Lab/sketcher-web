package bg.smartsketcher.kids.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.graphics.Bitmap
import android.location.LocationManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ScannedBleDevice(
    val address: String,
    val name: String?,
    val rssi: Int,
    val matchesProjector: Boolean,
    val advertisedUuids: List<String> = emptyList(),
)

/**
 * Serialized Android BLE GATT client for smART sketcher 2.0 (matching the verified handshake
 * and timings of the hardware protocol, hardened for Android 13 / API 33+ GATT status codes).
 *
 * - Two-stage scan: Stage 1 filters on 0xFFE0 / 0xFFF0 (Android 13 neverForLocation friendly),
 *   Stage 2 runs unfiltered low-latency scan + raw AD 16-bit UUID inspection.
 * - Retries transient GATT status 133 connect errors automatically.
 * - Follows hardware-verified settle delays: CONNECTION_PRIORITY_HIGH -> 1000ms -> discoverServices ->
 *   MTU 256 -> 300ms -> setCharacteristicNotification -> 250ms -> CCCD write (with Android 13 BUSY=201 retry).
 * - Uses fast 0x17 partial-rectangle updates between consecutive steps of the same drawing,
 *   falling back to full 0x01 frames cleanly when needed.
 * - Emits physical projector button events (Next / Prev / Repeat) on [buttonEvents].
 */
@SuppressLint("MissingPermission")
class BleProjectorClient(private val context: Context) {

    sealed class ConnectionState {
        data object Disconnected : ConnectionState()
        data object Scanning : ConnectionState()
        data class Connecting(val deviceName: String) : ConnectionState()
        data class Reconnecting(val deviceName: String, val attempt: Int, val maxAttempts: Int) : ConnectionState()
        data class Connected(
            val deviceName: String,
            val chipset: SketcherProtocol.Chipset,
            val mtu: Int,
        ) : ConnectionState()
        data class Error(val messageBg: String) : ConnectionState()
    }

    data class TransferProgress(
        val active: Boolean = false,
        val currentSlice: Int = 0,
        val totalSlices: Int = 0,
        val isPartialUpdate: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transferMutex = Mutex()
    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _transferProgress = MutableStateFlow(TransferProgress())
    val transferProgress: StateFlow<TransferProgress> = _transferProgress.asStateFlow()

    private val _buttonEvents = MutableSharedFlow<SketcherProtocol.ButtonAction>(extraBufferCapacity = 8)
    val buttonEvents: SharedFlow<SketcherProtocol.ButtonAction> = _buttonEvents.asSharedFlow()

    private val _brightness = MutableStateFlow(80)
    val brightness: StateFlow<Int> = _brightness.asStateFlow()

    private val _lastRawNotification = MutableStateFlow("")
    val lastRawNotification: StateFlow<String> = _lastRawNotification.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<ScannedBleDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<ScannedBleDevice>> = _discoveredDevices.asStateFlow()

    private val _debugLog = MutableStateFlow<List<String>>(emptyList())
    val debugLog: StateFlow<List<String>> = _debugLog.asStateFlow()

    @Volatile var swapNextPrevButtons: Boolean = false
    @Volatile var fastModeEnabled: Boolean = true
    @Volatile var autoReconnectEnabled: Boolean = true
    @Volatile var savedDeviceAddress: String? = null
    var onDeviceConnected: ((address: String, name: String) -> Unit)? = null

    private val reassemblyLock = Any()
    private val pendingFragment = StringBuilder()
    private var pendingFragmentAtMs: Long = 0L

    private var gatt: BluetoothGatt? = null
    private var lastDevice: BluetoothDevice? = null
    private var lastDeviceName: String = "smART_sketcher2.0"
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var chipset: SketcherProtocol.Chipset = SketcherProtocol.Chipset.ESP32
    private var negotiatedMtu: Int = 23
    private var lastProjectedPixels: IntArray? = null
    @Volatile private var isSending: Boolean = false
    @Volatile private var userInitiatedDisconnect: Boolean = false
    private var reconnectJob: Job? = null

    private var connectDeferred: CompletableDeferred<Int>? = null
    private var servicesDeferred: CompletableDeferred<Int>? = null
    private var mtuDeferred: CompletableDeferred<Int>? = null
    private var writeDeferred: CompletableDeferred<Int>? = null
    private var descriptorDeferred: CompletableDeferred<Int>? = null

    private val ackChannel = Channel<SketcherProtocol.IncomingEvent>(capacity = Channel.UNLIMITED)

    private val btManager: BluetoothManager?
        get() = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val adapter: BluetoothAdapter?
        get() = btManager?.adapter

    private fun logEvent(msg: String) {
        Log.d("SketcherBLE", msg)
        val line = "${timeFmt.format(Date())} $msg"
        synchronized(logLock) {
            logBuffer.addLast(line)
            while (logBuffer.size > 40) logBuffer.removeFirst()
            _debugLog.value = logBuffer.toList()
        }
    }

    private fun isLocationServicesEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { lm.isLocationEnabled }.getOrDefault(true)
        } else {
            true
        }
    }

    suspend fun connectByAddress(address: String, displayName: String? = null): Boolean {
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            _connectionState.value = ConnectionState.Error("Bluetooth is off / Включи Bluetooth.")
            return false
        }
        reconnectJob?.cancel()
        closeGattInternal()
        userInitiatedDisconnect = false
        val device = runCatching { bt.getRemoteDevice(address) }.getOrNull() ?: run {
            _connectionState.value = ConnectionState.Error("Invalid BLE address: $address")
            return false
        }
        logEvent("Manual connect -> ${displayName ?: device.name ?: address} ($address)")
        return connectDeviceWithRetry(device, preferredName = displayName)
    }

    suspend fun scanNearbyDevices(durationMs: Long = 6_000L) {
        val bt = adapter ?: return
        if (!bt.isEnabled) return
        val scanner = bt.bluetoothLeScanner ?: return
        val seen = LinkedHashMap<String, ScannedBleDevice>()
        _discoveredDevices.value = emptyList()
        logEvent("Manual BLE discovery (${durationMs / 1000}s)...")

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val item = parseScanResult(result)
                seen[item.address] = item
                _discoveredDevices.value = seen.values.sortedWith(
                    compareByDescending<ScannedBleDevice> { it.matchesProjector }.thenByDescending { it.rssi }
                )
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (r in results) onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, r)
            }

            override fun onScanFailed(errorCode: Int) {
                logEvent("Manual scan failed: code=$errorCode")
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        runCatching { scanner.startScan(null, settings, cb) }
        delay(durationMs)
        runCatching { scanner.stopScan(cb) }
        logEvent("Manual discovery found ${seen.size} BLE device(s)")
    }

    suspend fun scanAndConnect(timeoutMs: Long = 10_000L): Boolean {
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            _connectionState.value = ConnectionState.Error("Bluetooth is off / Включи Bluetooth.")
            return false
        }

        reconnectJob?.cancel()
        closeGattInternal()
        userInitiatedDisconnect = false
        _discoveredDevices.value = emptyList()
        logEvent("Start connect (API ${Build.VERSION.SDK_INT}, loc=${isLocationServicesEnabled()})")

        // 1. Check already-connected GATT devices (ESP32 stops advertising if already held by Android)
        val alreadyConnected = runCatching {
            btManager?.getConnectedDevices(BluetoothProfile.GATT)
                ?.firstOrNull { SketcherProtocol.isMatchingDeviceName(it.name) }
        }.getOrNull()
        if (alreadyConnected != null) {
            logEvent("Found already-connected GATT: ${alreadyConnected.name} (${alreadyConnected.address})")
            if (connectDeviceWithRetry(alreadyConnected, connectTimeoutMs = 7_000L, silentFailure = true)) {
                return true
            }
            delay(300)
        }

        // 2. Fast-path: try remembered projector MAC first (up to 4s) before full BLE scan
        val remembered = savedDeviceAddress
        if (!remembered.isNullOrBlank()) {
            val remote = runCatching { bt.getRemoteDevice(remembered) }.getOrNull()
            if (remote != null) {
                logEvent("Fast reconnect to saved MAC $remembered...")
                if (connectDevice(remote, connectTimeoutMs = 4_000L, silentFailure = true)) {
                    return true
                }
                closeGattInternal()
                delay(250)
            }
        }

        // 3. Two-stage BLE scan:
        //    Stage A (4.5s): Service UUID ScanFilters (0xFFE0 & 0xFFF0) — matches official app & Android 13 neverForLocation
        //    Stage B (5.5s): Unfiltered low-latency scan — catches firmwares omitting UUID from initial ADV packet
        _connectionState.value = ConnectionState.Scanning
        val scanner = bt.bluetoothLeScanner
        if (scanner == null) {
            _connectionState.value = ConnectionState.Error("BLE scanner unavailable.")
            return false
        }

        val seen = LinkedHashMap<String, ScannedBleDevice>()
        val stage1Ms = (timeoutMs * 45L / 100L).coerceAtLeast(3_500L)
        val stage2Ms = (timeoutMs - stage1Ms).coerceAtLeast(4_000L)

        val uuidFilters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(SketcherProtocol.SERVICE_FFE0)).build(),
            ScanFilter.Builder().setServiceUuid(ParcelUuid(SketcherProtocol.SERVICE_FFF0)).build(),
        )
        logEvent("Scan stage 1: filtered 0xFFE0/0xFFF0 (${stage1Ms}ms)")
        var matched: Pair<BluetoothDevice, String?>? = runScanPass(scanner, uuidFilters, stage1Ms, seen)

        if (matched == null) {
            logEvent("Scan stage 2: unfiltered low-latency (${stage2Ms}ms)")
            matched = runScanPass(scanner, null, stage2Ms, seen)
        }

        // 4. Fallback: check bonded Bluetooth devices if user paired it in Android Settings
        val resolvedPair: Pair<BluetoothDevice, String?>? = matched ?: runCatching {
            bt.bondedDevices?.firstOrNull { SketcherProtocol.isMatchingDeviceName(it.name) }
                ?.let { it to it.name }
        }.getOrNull()

        if (resolvedPair == null) {
            val locOff = !isLocationServicesEnabled()
            val hint = when {
                seen.isEmpty() && locOff ->
                    "smART sketcher 2.0 not found (0 BLE devices — turn ON Location/GPS toggle on Android 13 & retry)."
                seen.isEmpty() ->
                    "smART sketcher 2.0 not found (0 BLE devices seen — check Bluetooth & Location are ON, projector powered on)."
                else ->
                    "smART sketcher 2.0 not found (saw ${seen.size} other BLE devices — power it on, close official app, or tap 🔍 to pick)."
            }
            logEvent("Not found: $hint")
            _connectionState.value = ConnectionState.Error(hint)
            return false
        }

        logEvent("Matched projector: ${resolvedPair.second ?: resolvedPair.first.name} (${resolvedPair.first.address})")
        return connectDeviceWithRetry(resolvedPair.first, preferredName = resolvedPair.second)
    }

    private suspend fun runScanPass(
        scanner: android.bluetooth.le.BluetoothLeScanner,
        filters: List<ScanFilter>?,
        durationMs: Long,
        seen: LinkedHashMap<String, ScannedBleDevice>,
    ): Pair<BluetoothDevice, String?>? {
        val found = CompletableDeferred<Pair<BluetoothDevice, String?>?>()
        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val parsed = parseScanResult(result)
                val isNew = !seen.containsKey(parsed.address)
                seen[parsed.address] = parsed
                if (isNew) {
                    logEvent("Saw BLE: name=${parsed.name ?: "?"} addr=${parsed.address} rssi=${parsed.rssi} uuids=${parsed.advertisedUuids}")
                }
                _discoveredDevices.value = seen.values.sortedWith(
                    compareByDescending<ScannedBleDevice> { it.matchesProjector }.thenByDescending { it.rssi }
                )
                if (parsed.matchesProjector && !found.isCompleted) {
                    found.complete(result.device to parsed.name)
                }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (r in results) onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, r)
            }

            override fun onScanFailed(errorCode: Int) {
                logEvent("BLE scan failed: errorCode=$errorCode")
                if (!found.isCompleted) found.complete(null)
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val started = runCatching {
            if (filters != null) {
                scanner.startScan(filters, settings, scanCallback)
            } else {
                scanner.startScan(null, settings, scanCallback)
            }
            true
        }.getOrElse { err ->
            logEvent("startScan exception: ${err.message}")
            false
        }
        if (!started) return null

        val res = withTimeoutOrNull(durationMs) { found.await() }
        runCatching { scanner.stopScan(scanCallback) }
        return res
    }

    private fun parseScanResult(result: ScanResult): ScannedBleDevice {
        val dev = result.device
        val record = result.scanRecord
        val name = record?.deviceName?.takeIf { it.isNotBlank() } ?: dev.name?.takeIf { it.isNotBlank() }
        val uuids = record?.serviceUuids?.map { it.uuid.toString().substring(4, 8).uppercase(Locale.US) }.orEmpty()
        val hasTargetUuid = record?.serviceUuids?.any {
            it.uuid == SketcherProtocol.SERVICE_FFE0 || it.uuid == SketcherProtocol.SERVICE_FFF0
        } == true ||
            SketcherProtocol.containsServiceUuid16(record?.bytes, 0xFFE0) ||
            SketcherProtocol.containsServiceUuid16(record?.bytes, 0xFFF0)

        val nameMatches = SketcherProtocol.isMatchingDeviceName(name)
        val uuidMatches = hasTargetUuid && (
            name.isNullOrBlank() ||
                name.contains("smart", ignoreCase = true) ||
                name.contains("sketch", ignoreCase = true) ||
                name.contains("flycatcher", ignoreCase = true) ||
                name.contains("hm", ignoreCase = true) ||
                name.startsWith("tv500", ignoreCase = true)
            )
        return ScannedBleDevice(
            address = dev.address,
            name = name,
            rssi = result.rssi,
            matchesProjector = nameMatches || uuidMatches,
            advertisedUuids = uuids,
        )
    }

    private suspend fun connectDeviceWithRetry(
        device: BluetoothDevice,
        preferredName: String? = null,
        connectTimeoutMs: Long = 12_000L,
        silentFailure: Boolean = false,
    ): Boolean {
        for (attempt in 1..2) {
            val ok = connectDevice(
                device = device,
                preferredName = preferredName,
                connectTimeoutMs = connectTimeoutMs,
                silentFailure = silentFailure || attempt < 2,
            )
            if (ok) return true
            if (attempt < 2) {
                logEvent("Connect attempt $attempt failed; cooling down 650ms and retrying...")
                closeGattInternal()
                delay(650)
            }
        }
        return false
    }

    private suspend fun connectDevice(
        device: BluetoothDevice,
        preferredName: String? = null,
        connectTimeoutMs: Long = 12_000L,
        silentFailure: Boolean = false,
    ): Boolean {
        val devName = preferredName?.takeIf { it.isNotBlank() } ?: device.name ?: "smART_sketcher2.0"
        lastDevice = device
        lastDeviceName = devName
        if (!silentFailure) {
            _connectionState.value = ConnectionState.Connecting(devName)
        }

        connectDeferred = CompletableDeferred()
        servicesDeferred = CompletableDeferred()
        mtuDeferred = CompletableDeferred()

        logEvent("connectGatt($devName, ${device.address}, TRANSPORT_LE)...")
        val g = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        gatt = g

        val connStatus = withTimeoutOrNull(connectTimeoutMs) { connectDeferred?.await() }
        if (connStatus != BluetoothGatt.GATT_SUCCESS) {
            logEvent("GATT connect failed: status=${connStatus ?: "TIMEOUT"}")
            closeGattInternal()
            if (!silentFailure) {
                _connectionState.value = ConnectionState.Error(
                    "Failed to connect to $devName (GATT=${connStatus ?: "timeout"}). Close official app & retry."
                )
            }
            return false
        }
        logEvent("GATT connected! Requesting HIGH priority & waiting 1000ms...")

        // Match verified original-app timing: CONNECTION_PRIORITY_HIGH + 1000ms settle before discoverServices
        runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
        delay(1_000)

        var bound = false
        for (discAttempt in 1..2) {
            servicesDeferred = CompletableDeferred()
            val started = g.discoverServices()
            val discStatus = if (started) {
                withTimeoutOrNull(10_000L) { servicesDeferred?.await() }
            } else {
                null
            }
            logEvent("discoverServices(#$discAttempt): status=${discStatus ?: "TIMEOUT"}, services=${g.services.size}")
            if (discStatus == BluetoothGatt.GATT_SUCCESS && bindCharacteristics(g)) {
                bound = true
                break
            }
            if (discAttempt < 2) delay(450)
        }

        if (!bound) {
            val svcList = g.services.joinToString(",") { it.uuid.toString().substring(4, 8) }
            logEvent("No smART characteristic found in services=[$svcList]")
            closeGattInternal()
            if (!silentFailure) {
                _connectionState.value = ConnectionState.Error(
                    "Expected BLE characteristic (FFE3/FFE2/FFE1/FFE4) not found (services: $svcList)."
                )
            }
            return false
        }
        logEvent("Bound chipset=$chipset write=${writeChar?.uuid} notify=${notifyChar?.uuid}")

        // Request MTU 256 and let Android 13 GATT queue settle 300ms before CCCD write
        mtuDeferred = CompletableDeferred()
        val mtuRequested = runCatching { g.requestMtu(256) }.getOrDefault(false)
        negotiatedMtu = if (mtuRequested) {
            withTimeoutOrNull(3_000L) { mtuDeferred?.await() } ?: 23
        } else {
            23
        }
        logEvent("Negotiated MTU=$negotiatedMtu; settling 300ms before notifications...")
        delay(300)

        val notifEnabled = enableNotifications(g, notifyChar!!)
        if (!notifEnabled) {
            logEvent("enableNotifications failed!")
            closeGattInternal()
            if (!silentFailure) {
                _connectionState.value = ConnectionState.Error("Failed to enable BLE notifications (CCCD). Retry.")
            }
            return false
        }

        // Original app settles before initial query commands so ESP32 finishes subscription setup
        delay(800)
        lastProjectedPixels = null
        savedDeviceAddress = device.address
        onDeviceConnected?.invoke(device.address, devName)
        _connectionState.value = ConnectionState.Connected(devName, chipset, negotiatedMtu)
        logEvent("Connected & ready: $devName ($chipset, MTU=$negotiatedMtu)")

        // Safe read-only handshake probes (matching official app's initial 0x09 + 0x10 queries)
        runCatching { writePacket(SketcherProtocol.buildCommand(SketcherProtocol.CMD_GET_SYS_VERSION)) }
        delay(120)
        runCatching { writePacket(SketcherProtocol.buildCommand(SketcherProtocol.CMD_GET_BRIGHTNESS)) }
        return true
    }

    private fun bindCharacteristics(g: BluetoothGatt): Boolean {
        writeChar = null
        notifyChar = null

        val allChars = g.services.flatMap { it.characteristics }
        fun find(uuid: java.util.UUID) = allChars.firstOrNull { it.uuid == uuid }

        find(SketcherProtocol.CHAR_ESP32_FFE3)?.let {
            chipset = SketcherProtocol.Chipset.ESP32
            writeChar = it
            notifyChar = it
            return true
        }
        find(SketcherProtocol.CHAR_CYPRESS_FFE2)?.let {
            chipset = SketcherProtocol.Chipset.CYPRESS
            writeChar = it
            notifyChar = it
            return true
        }
        find(SketcherProtocol.CHAR_HM17_FFE1)?.let {
            chipset = SketcherProtocol.Chipset.HM_17
            writeChar = it
            notifyChar = it
            return true
        }
        val rfNotify = find(SketcherProtocol.CHAR_RFSTAR_NOTIFY_FFE4)
        val rfWrite = find(SketcherProtocol.CHAR_RFSTAR_WRITE_FFE9)
        if (rfNotify != null && rfWrite != null) {
            chipset = SketcherProtocol.Chipset.RF_STAR
            notifyChar = rfNotify
            writeChar = rfWrite
            return true
        }
        return false
    }

    private suspend fun enableNotifications(g: BluetoothGatt, ch: BluetoothGattCharacteristic): Boolean {
        if (!g.setCharacteristicNotification(ch, true)) {
            logEvent("setCharacteristicNotification returned false")
            return false
        }
        val cccd = ch.getDescriptor(SketcherProtocol.CCCD_UUID) ?: run {
            logEvent("No CCCD 0x2902 descriptor; assuming notifications active")
            return true
        }
        // Match verified original-app 250ms delay between setCharacteristicNotification and CCCD write
        delay(250)

        val value = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }

        // Retry up to 4 times on Android 13 ERROR_GATT_WRITE_REQUEST_BUSY (201)
        for (attempt in 1..4) {
            descriptorDeferred = CompletableDeferred()
            val startCode: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, value)
            } else {
                @Suppress("DEPRECATION")
                cccd.value = value
                @Suppress("DEPRECATION")
                if (g.writeDescriptor(cccd)) 0 else -1
            }
            if (startCode == 0) {
                val cbStatus = withTimeoutOrNull(4_000L) { descriptorDeferred?.await() }
                logEvent("CCCD write(#$attempt): cbStatus=${cbStatus ?: "TIMEOUT"}")
                if (cbStatus == BluetoothGatt.GATT_SUCCESS) return true
            } else {
                logEvent("CCCD writeDescriptor(#$attempt) returned code=$startCode")
            }
            delay(250L * attempt)
        }
        return false
    }

    suspend fun setBrightness(value: Int) {
        if (_connectionState.value !is ConnectionState.Connected) return
        val clamped = value.coerceIn(SketcherProtocol.MIN_BRIGHTNESS, SketcherProtocol.MAX_BRIGHTNESS)
        _brightness.value = clamped
        transferMutex.withLock {
            writePacket(SketcherProtocol.buildBrightnessCommand(clamped))
        }
    }

    /**
     * Send a 160x128 Bitmap to the projector.
     * Uses fast 0x17 partial-rectangle updates automatically when [allowPartialDiff] is true
     * and the diff area covers < 65% of the screen.
     */
    suspend fun sendBitmap(bitmap: Bitmap, allowPartialDiff: Boolean = true): Result<Unit> =
        transferMutex.withLock {
            if (_connectionState.value !is ConnectionState.Connected || gatt == null || writeChar == null) {
                return@withLock Result.failure(IllegalStateException("Проекторът не е свързан."))
            }

            val pixels = SketcherProtocol.bitmapToPixels160x128(bitmap)
            val prev = lastProjectedPixels
            val diffRect = if (allowPartialDiff && prev != null) {
                SketcherProtocol.computeDiffRect(prev, pixels)
            } else {
                null
            }
            val usePartial = diffRect != null &&
                diffRect.area < (SketcherProtocol.WIDTH * SketcherProtocol.HEIGHT * 0.65).toInt()

            drainAcks()
            isSending = true
            try {
                val cmd: ByteArray
                val slices: List<List<ByteArray>>
                val expectedAck: SketcherProtocol.IncomingEvent

                if (usePartial && diffRect != null) {
                    cmd = SketcherProtocol.buildPartialImageCommand(diffRect)
                    slices = SketcherProtocol.encodePartialRectSlices(pixels, diffRect)
                    expectedAck = SketcherProtocol.IncomingEvent.PartialImageAck
                } else {
                    val compatMode = !fastModeEnabled
                    cmd = SketcherProtocol.buildSendImageCommand(negotiatedMtu, chipset, compatMode)
                    slices = SketcherProtocol.encodeFullFrameSlices(pixels, negotiatedMtu, compatMode)
                    expectedAck = SketcherProtocol.IncomingEvent.SendImageAck
                }

                _transferProgress.value = TransferProgress(
                    active = true,
                    currentSlice = 0,
                    totalSlices = slices.size,
                    isPartialUpdate = usePartial,
                )

                writePacket(cmd)
                waitForCommandAck(expectedAck, timeoutMs = 2_500L)

                var okCredits = 0
                var doneReceived = false

                for ((index, chunks) in slices.withIndex()) {
                    for (chunk in chunks) {
                        writePacket(chunk)
                    }
                    if (okCredits > 0) {
                        okCredits--
                    } else {
                        val ev = withTimeoutOrNull(2_500L) { ackChannel.receive() }
                        when (ev) {
                            is SketcherProtocol.IncomingEvent.SliceOk -> okCredits += (ev.credits - 1).coerceAtLeast(0)
                            SketcherProtocol.IncomingEvent.TransferDone -> doneReceived = true
                            SketcherProtocol.IncomingEvent.TransferInterrupted -> {
                                return@withLock Result.failure(IllegalStateException("Прекъснато от проектора."))
                            }
                            else -> Unit // bounded timeout tolerance; proceed with next slice
                        }
                    }
                    _transferProgress.value = TransferProgress(
                        active = true,
                        currentSlice = index + 1,
                        totalSlices = slices.size,
                        isPartialUpdate = usePartial,
                    )
                    if (doneReceived) break
                }

                if (!doneReceived) {
                    withTimeoutOrNull(800L) {
                        while (true) {
                            val ev = ackChannel.receive()
                            if (ev == SketcherProtocol.IncomingEvent.TransferDone) break
                        }
                    }
                }

                lastProjectedPixels = pixels
                Result.success(Unit)
            } catch (t: Throwable) {
                lastProjectedPixels = null
                Result.failure(t)
            } finally {
                isSending = false
                _transferProgress.value = TransferProgress(active = false)
            }
        }

    fun clearDiffCache() {
        lastProjectedPixels = null
    }

    private suspend fun waitForCommandAck(expected: SketcherProtocol.IncomingEvent, timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) {
            while (true) {
                val ev = ackChannel.receive()
                if (ev == expected || ev is SketcherProtocol.IncomingEvent.SliceOk) break
            }
        }
    }

    private fun drainAcks() {
        while (ackChannel.tryReceive().isSuccess) {
            // discard stale notifications before starting a new transfer
        }
    }

    private suspend fun writePacket(payload: ByteArray) {
        val g = gatt ?: throw IllegalStateException("BLE disconnected")
        val ch = writeChar ?: throw IllegalStateException("Write characteristic missing")

        val writeType = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }

        // Retry cleanly on Android 13 ERROR_GATT_WRITE_REQUEST_BUSY (201)
        var lastCode = -1
        for (attempt in 1..6) {
            val done = CompletableDeferred<Int>()
            writeDeferred = done

            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(ch, payload, writeType)
            } else {
                @Suppress("DEPRECATION")
                ch.writeType = writeType
                @Suppress("DEPRECATION")
                ch.value = payload
                @Suppress("DEPRECATION")
                if (g.writeCharacteristic(ch)) 0 else -1
            }
            lastCode = code
            if (code == 0) {
                withTimeout(2_000L) { done.await() }
                return
            }
            if (code == 201 || code == -1) {
                delay(25L * attempt)
                continue
            }
            throw IllegalStateException("GATT writeCharacteristic failed (code=$code)")
        }
        throw IllegalStateException("GATT writeCharacteristic busy after retries (code=$lastCode)")
    }

    private fun closeGattInternal() {
        isSending = false
        lastProjectedPixels = null
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
        writeChar = null
        notifyChar = null
        _transferProgress.value = TransferProgress(active = false)
    }

    fun disconnect() {
        userInitiatedDisconnect = true
        reconnectJob?.cancel()
        reconnectJob = null
        closeGattInternal()
        _connectionState.value = ConnectionState.Disconnected
        logEvent("Disconnected by user")
    }

    private fun scheduleAutoReconnect() {
        val device = lastDevice ?: return
        if (userInitiatedDisconnect || !autoReconnectEnabled) return
        if (reconnectJob?.isActive == true) return
        val delaysMs = longArrayOf(1_500L, 3_000L, 5_000L)
        reconnectJob = scope.launch {
            for (i in delaysMs.indices) {
                if (userInitiatedDisconnect || !autoReconnectEnabled) return@launch
                _connectionState.value = ConnectionState.Reconnecting(lastDeviceName, i + 1, delaysMs.size)
                delay(delaysMs[i])
                if (userInitiatedDisconnect || !autoReconnectEnabled) return@launch
                closeGattInternal()
                val ok = connectDevice(device, connectTimeoutMs = 8_000L, silentFailure = true)
                if (ok) return@launch
            }
            if (!userInitiatedDisconnect) {
                _connectionState.value = ConnectionState.Disconnected
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            logEvent("onConnectionStateChange: status=$status state=$newState")
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                connectDeferred?.complete(BluetoothGatt.GATT_SUCCESS)
            } else {
                connectDeferred?.complete(if (status == BluetoothGatt.GATT_SUCCESS) -1 else status)
                if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    val wasConnected = _connectionState.value is ConnectionState.Connected
                    isSending = false
                    lastProjectedPixels = null
                    if (wasConnected && !userInitiatedDisconnect && autoReconnectEnabled) {
                        scheduleAutoReconnect()
                    } else if (_connectionState.value !is ConnectionState.Reconnecting &&
                        _connectionState.value !is ConnectionState.Connecting &&
                        _connectionState.value !is ConnectionState.Error
                    ) {
                        _connectionState.value = ConnectionState.Disconnected
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            servicesDeferred?.complete(status)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            logEvent("onMtuChanged: mtu=$mtu status=$status")
            mtuDeferred?.complete(if (status == BluetoothGatt.GATT_SUCCESS) mtu else 23)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            descriptorDeferred?.complete(status)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            writeDeferred?.complete(status)
        }

        @Deprecated("Deprecated in Android 13")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            handleIncomingBytes(characteristic.value ?: return)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleIncomingBytes(value)
        }
    }

    private fun handleIncomingBytes(bytes: ByteArray) {
        val rawChunk = bytes.toString(Charsets.US_ASCII).replace("\u0000", "")
        if (rawChunk.isEmpty()) return
        Log.d("SketcherBLE", "NOTIFY (${bytes.size}B): $rawChunk")

        // Reassemble BLE packets split across 20-byte ATT frames (e.g. "UserInterrupted_00_0" + "4")
        val textToParse: String = synchronized(reassemblyLock) {
            val now = System.currentTimeMillis()
            if (pendingFragment.isNotEmpty() && now - pendingFragmentAtMs > 600L) {
                pendingFragment.clear()
            }
            if (pendingFragment.isNotEmpty()) {
                pendingFragment.append(rawChunk)
                val combined = pendingFragment.toString()
                if (combined.length >= 21 || combined.contains("OK") || combined.contains("Done")) {
                    pendingFragment.clear()
                    combined
                } else {
                    pendingFragmentAtMs = now
                    return
                }
            } else if (rawChunk.startsWith("UserInterrupted", ignoreCase = true) && rawChunk.length < 21) {
                pendingFragment.append(rawChunk)
                pendingFragmentAtMs = now
                return
            } else {
                rawChunk
            }
        }

        _lastRawNotification.value = textToParse.trim()
        val parsed = SketcherProtocol.parseNotification(textToParse, swapNextPrev = swapNextPrevButtons)
        for (ev in parsed) {
            when (ev) {
                is SketcherProtocol.IncomingEvent.PhysicalButton -> {
                    Log.d("SketcherBLE", "Button event: ${ev.action} (${ev.raw}) isSending=$isSending")
                    if (!isSending) {
                        // A hardware button press switches the projector to its own buffer, so invalidate partial diff cache
                        lastProjectedPixels = null
                        _buttonEvents.tryEmit(ev.action)
                    }
                }
                is SketcherProtocol.IncomingEvent.BrightnessChanged -> {
                    _brightness.value = ev.value.coerceIn(
                        SketcherProtocol.MIN_BRIGHTNESS,
                        SketcherProtocol.MAX_BRIGHTNESS,
                    )
                }
                else -> ackChannel.trySend(ev)
            }
        }
    }
}
