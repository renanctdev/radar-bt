package dev.renanct.btradar

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Sample(val t: Long, val rssi: Int)

class DevInfo(val address: String) {
    var name: String? = null
    var rssi: Int? = null
    var lastSeen = 0L
    val sources = linkedSetOf<String>()
    var txPower: Int? = null
    var xiaomi = false
    var fastPair = false
    var bonded = false
    var connected = false
    var audio = false
    val history = ArrayDeque<Sample>()

    fun add(value: Int, src: String, now: Long) {
        rssi = value
        lastSeen = now
        sources.add(src)
        history.addLast(Sample(now, value))
        while (history.isNotEmpty() && now - history.first().t > 120_000) history.removeFirst()
    }

    fun label(): String = name?.takeIf { it.isNotBlank() } ?: "(sem nome)"

    fun looksLikeHeadphone(): Boolean {
        val n = (name ?: "").lowercase(Locale.ROOT)
        if (audio || xiaomi || fastPair || bonded) return true
        return listOf("bud", "fone", "ear", "pod", "headset", "head", "airdots", "redmi", "xiaomi", "mi ")
            .any { n.contains(it) }
    }
}

/**
 * Coleta RSSI de todas as fontes possiveis:
 *  - scan BLE continuo (anuncios)
 *  - GATT readRemoteRssi no alvo pareado (tenta BR/EDR, LE e AUTO)
 *  - busca classica (opcional)
 * Tudo que muda estado roda na main thread.
 */
@SuppressLint("MissingPermission")
class BtTracker(private val ctx: Context) {

    private val main = Handler(Looper.getMainLooper())
    private val manager = ctx.getSystemService(BluetoothManager::class.java)
    val adapter: BluetoothAdapter? = manager?.adapter

    val devices = HashMap<String, DevInfo>()
    var targetAddress: String? = null
        private set

    var scanStatus = "parado"
        private set
    var gattStatus = "—"
        private set
    var classicEnabled = false
        private set
    val events = ArrayDeque<String>()

    private var running = false
    private var scanning = false
    private var scanStartedAt = 0L
    private var lastScanAttempt = 0L
    private var a2dp: BluetoothProfile? = null
    private var headset: BluetoothProfile? = null

    // GATT
    private var gatt: BluetoothGatt? = null
    private var gattToken = 0
    private var gattAttempt = 0
    private var gattConnected = false
    private var gattConnectedAt = 0L
    private var lastGattRssiAt = 0L
    private var gattTransportName = ""

    private val transports = intArrayOf(
        BluetoothDevice.TRANSPORT_BREDR,
        BluetoothDevice.TRANSPORT_LE,
        BluetoothDevice.TRANSPORT_AUTO
    )
    private val transportNames = arrayOf("BR/EDR", "LE", "AUTO")

    private fun now() = SystemClock.elapsedRealtime()

    fun dev(addr: String): DevInfo = devices.getOrPut(addr) { DevInfo(addr) }

    fun log(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        events.addFirst("$ts  $msg")
        while (events.size > 30) events.removeLast()
    }

    // ---------------------------------------------------------------- lifecycle

    fun start() {
        if (running) return
        running = true
        registerReceivers()
        setupProfiles()
        refreshBonded()
        autoPickTarget()
        startScan()
        main.post(tick)
    }

    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacksAndMessages(null)
        stopScan()
        closeGatt()
        try { adapter?.cancelDiscovery() } catch (_: Throwable) {}
        try { ctx.unregisterReceiver(receiver) } catch (_: Throwable) {}
        try { a2dp?.let { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) } } catch (_: Throwable) {}
        try { headset?.let { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) } } catch (_: Throwable) {}
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            refreshBonded()
            val n = now()
            // Android rebaixa scans com mais de 30 min; reinicia antes disso.
            if (scanning && n - scanStartedAt > 25 * 60_000) {
                stopScan(); startScan()
            } else if (!scanning && n - lastScanAttempt > 8_000) {
                startScan()
            }
            prune(n)
            main.postDelayed(this, 1000)
        }
    }

    private fun prune(n: Long) {
        val it = devices.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val d = e.value
            if (d.bonded || d.address == targetAddress) continue
            if (n - d.lastSeen > 180_000) it.remove()
        }
    }

    // ---------------------------------------------------------------- target

    fun setTarget(addr: String) {
        if (addr == targetAddress) return
        targetAddress = addr
        val d = devices[addr]
        log("Alvo: ${d?.label() ?: addr}")
        closeGatt()
        gattAttempt = 0
        startGatt()
    }

    private fun autoPickTarget() {
        if (targetAddress != null) return
        val bonded = devices.values.filter { it.bonded }
        val pick = bonded.firstOrNull { it.connected && it.label().lowercase().contains("buds") }
            ?: bonded.firstOrNull { it.connected && it.audio }
            ?: bonded.firstOrNull { it.connected }
            ?: bonded.firstOrNull { it.label().lowercase().contains("buds") }
        if (pick != null) setTarget(pick.address)
    }

    // ---------------------------------------------------------------- BLE scan

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            main.post { handleScan(result) }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            main.post { results.forEach { handleScan(it) } }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                scanning = false
                scanStatus = "falhou ($errorCode)"
                log("Scan BLE falhou: código $errorCode")
            }
        }
    }

    private fun startScan() {
        lastScanAttempt = now()
        val a = adapter ?: run { scanStatus = "sem Bluetooth"; return }
        if (!a.isEnabled) { scanStatus = "Bluetooth desligado"; return }
        val scanner = a.bluetoothLeScanner ?: run { scanStatus = "indisponível"; return }
        try {
            val b = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
                .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            if (a.isLeExtendedAdvertisingSupported) {
                b.setLegacy(false)
                b.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
            }
            scanner.startScan(null, b.build(), scanCb)
            scanning = true
            scanStartedAt = now()
            scanStatus = "escaneando"
        } catch (t: Throwable) {
            scanning = false
            scanStatus = "erro: ${t.javaClass.simpleName}"
            log("Erro ao iniciar scan: ${t.message}")
        }
    }

    private fun stopScan() {
        try { adapter?.bluetoothLeScanner?.stopScan(scanCb) } catch (_: Throwable) {}
        scanning = false
        scanStatus = "parado"
    }

    private val UUID_FASTPAIR = ParcelUuid.fromString("0000fe2c-0000-1000-8000-00805f9b34fb")
    private val UUID_MIBEACON = ParcelUuid.fromString("0000fe95-0000-1000-8000-00805f9b34fb")
    private val XIAOMI_COMPANY_ID = 0x038F

    private fun handleScan(r: ScanResult) {
        val n = now()
        val d = dev(r.device.address)
        val rec = r.scanRecord
        val advName = rec?.deviceName
        val sysName = try { r.device.name } catch (_: Throwable) { null }
        val nm = advName?.takeIf { it.isNotBlank() } ?: sysName
        if (!nm.isNullOrBlank()) d.name = nm
        if (rec != null) {
            if (rec.getManufacturerSpecificData(XIAOMI_COMPANY_ID) != null) d.xiaomi = true
            val sd = rec.serviceData
            val su = rec.serviceUuids
            if (sd?.containsKey(UUID_MIBEACON) == true || su?.contains(UUID_MIBEACON) == true) d.xiaomi = true
            if (sd?.containsKey(UUID_FASTPAIR) == true || su?.contains(UUID_FASTPAIR) == true) d.fastPair = true
            if (rec.txPowerLevel != Int.MIN_VALUE) d.txPower = rec.txPowerLevel
        }
        if (r.txPower != ScanResult.TX_POWER_NOT_PRESENT) d.txPower = r.txPower
        val ln = (d.name ?: "").lowercase(Locale.ROOT)
        if (ln.contains("xiaomi") || ln.contains("redmi")) d.xiaomi = true
        d.add(r.rssi, "BLE", n)
    }

    // ---------------------------------------------------------------- classic discovery

    fun toggleClassic(): Boolean {
        classicEnabled = !classicEnabled
        val a = adapter ?: return classicEnabled
        try {
            if (classicEnabled) {
                a.startDiscovery()
                log("Busca clássica LIGADA")
            } else {
                a.cancelDiscovery()
                log("Busca clássica desligada")
            }
        } catch (t: Throwable) {
            log("Busca clássica erro: ${t.message}")
        }
        return classicEnabled
    }

    // ---------------------------------------------------------------- bonded / connection state

    private fun setupProfiles() {
        val a = adapter ?: return
        val l = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                main.post {
                    if (profile == BluetoothProfile.A2DP) a2dp = proxy
                    if (profile == BluetoothProfile.HEADSET) headset = proxy
                    refreshBonded()
                    autoPickTarget()
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                main.post {
                    if (profile == BluetoothProfile.A2DP) a2dp = null
                    if (profile == BluetoothProfile.HEADSET) headset = null
                }
            }
        }
        try {
            a.getProfileProxy(ctx, l, BluetoothProfile.A2DP)
            a.getProfileProxy(ctx, l, BluetoothProfile.HEADSET)
        } catch (_: Throwable) {}
    }

    private fun isConnectedReflect(d: BluetoothDevice): Boolean = try {
        d.javaClass.getMethod("isConnected").invoke(d) as Boolean
    } catch (_: Throwable) {
        false
    }

    private fun refreshBonded() {
        val a = adapter ?: return
        val bonded = try { a.bondedDevices } catch (_: Throwable) { null } ?: return
        val connectedSet = HashSet<String>()
        try { a2dp?.connectedDevices?.forEach { connectedSet.add(it.address) } } catch (_: Throwable) {}
        try { headset?.connectedDevices?.forEach { connectedSet.add(it.address) } } catch (_: Throwable) {}
        for (b in bonded) {
            val d = dev(b.address)
            d.bonded = true
            try { b.name?.let { if (it.isNotBlank()) d.name = it } } catch (_: Throwable) {}
            try {
                d.audio = b.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
            } catch (_: Throwable) {}
            val was = d.connected
            d.connected = connectedSet.contains(b.address) || isConnectedReflect(b)
            if (was != d.connected && d.address == targetAddress) {
                log(if (d.connected) "ALVO RECONECTOU — está no alcance (~10-20 m)" else "ALVO DESCONECTOU — você saiu do alcance, volte")
                if (d.connected && !gattConnected) { closeGatt(); gattAttempt = 0; startGatt() }
            }
        }
    }

    // ---------------------------------------------------------------- GATT RSSI

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (g !== gatt) { try { g.close() } catch (_: Throwable) {}; return@post }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    gattConnected = true
                    gattConnectedAt = now()
                    gattStatus = "conectado $gattTransportName"
                    log("GATT conectado via $gattTransportName")
                    main.removeCallbacks(pollRssi)
                    main.post(pollRssi)
                } else {
                    val wasConnected = gattConnected
                    gattStatus = "falhou $gattTransportName ($status)"
                    closeGatt()
                    gattAttempt++
                    scheduleGatt(if (wasConnected) 1500 else 2500)
                }
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return
            main.post {
                if (g !== gatt) return@post
                val addr = targetAddress ?: return@post
                lastGattRssiAt = now()
                gattStatus = "RSSI ao vivo ($gattTransportName)"
                dev(addr).add(rssi, "GATT", lastGattRssiAt)
            }
        }
    }

    private val pollRssi = object : Runnable {
        override fun run() {
            val g = gatt ?: return
            if (!gattConnected) return
            val n = now()
            // conectado mas sem RSSI ha 6s: tenta o proximo transporte
            if (n - gattConnectedAt > 6000 && n - lastGattRssiAt > 6000) {
                gattStatus = "sem RSSI em $gattTransportName"
                closeGatt()
                gattAttempt++
                scheduleGatt(1000)
                return
            }
            try { g.readRemoteRssi() } catch (_: Throwable) {}
            main.postDelayed(this, 350)
        }
    }

    private fun scheduleGatt(delay: Long) {
        val token = gattToken
        val extra = if (gattAttempt > 0 && gattAttempt % transports.size == 0) 6000L else 0L
        main.postDelayed({ if (token == gattToken && gatt == null) startGatt() }, delay + extra)
    }

    private fun startGatt() {
        if (!running) return
        val addr = targetAddress ?: return
        val d = devices[addr] ?: return
        if (!d.bonded) { gattStatus = "n/a (alvo só BLE)"; return }
        val a = adapter ?: return
        if (!a.isEnabled) return
        val idx = gattAttempt % transports.size
        gattTransportName = transportNames[idx]
        gattStatus = "tentando $gattTransportName…"
        val token = ++gattToken
        try {
            gatt = a.getRemoteDevice(addr).connectGatt(ctx, false, gattCb, transports[idx])
        } catch (t: Throwable) {
            gatt = null
            gattStatus = "erro GATT"
        }
        // timeout de conexao
        main.postDelayed({
            if (token == gattToken && !gattConnected) {
                gattStatus = "timeout $gattTransportName"
                closeGatt()
                gattAttempt++
                scheduleGatt(500)
            }
        }, 12_000)
    }

    private fun closeGatt() {
        main.removeCallbacks(pollRssi)
        gattToken++
        gattConnected = false
        val g = gatt
        gatt = null
        if (g != null) {
            try { g.disconnect() } catch (_: Throwable) {}
            try { g.close() } catch (_: Throwable) {}
        }
    }

    // ---------------------------------------------------------------- broadcasts

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val bd = i.btDevice() ?: return
                    val rssi = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                    val d = dev(bd.address)
                    i.getStringExtra(BluetoothDevice.EXTRA_NAME)?.let { if (it.isNotBlank()) d.name = it }
                    if (d.name == null) try { bd.name?.let { d.name = it } } catch (_: Throwable) {}
                    val cls = i.btClass()
                    if (cls?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO) d.audio = true
                    if (rssi != Short.MIN_VALUE) d.add(rssi.toInt(), "CLÁSSICO", now())
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    if (classicEnabled && running) {
                        main.postDelayed({
                            if (classicEnabled && running) try { adapter?.startDiscovery() } catch (_: Throwable) {}
                        }, 400)
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    main.post { refreshBonded() }
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val st = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                    if (st == BluetoothAdapter.STATE_ON) {
                        log("Bluetooth ligado")
                        main.postDelayed({ startScan(); closeGatt(); gattAttempt = 0; startGatt() }, 800)
                    } else if (st == BluetoothAdapter.STATE_OFF) {
                        log("Bluetooth DESLIGADO")
                        scanning = false
                        scanStatus = "Bluetooth desligado"
                        closeGatt()
                    }
                }
            }
        }
    }

    private fun registerReceivers() {
        val f = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, f)
        }
    }
}

@Suppress("DEPRECATION")
private fun Intent.btDevice(): BluetoothDevice? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
    else getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)

@Suppress("DEPRECATION")
private fun Intent.btClass(): BluetoothClass? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(BluetoothDevice.EXTRA_CLASS, BluetoothClass::class.java)
    else getParcelableExtra(BluetoothDevice.EXTRA_CLASS)
