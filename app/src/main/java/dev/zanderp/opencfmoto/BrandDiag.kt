// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.ScanResult as WifiScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * «Diagnóstico de marca» — sonda SOLO LECTURA, sin proyección y sin escribir en la moto.
 *
 * Privacidad: no se registran nombres ni direcciones completas de los dispositivos cercanos; de cada
 * uno se guarda una dirección enmascarada (`AA:BB:**:**:**:EE`) y el total. El tester identifica su
 * moto por el SSID de la red. No se escribe en GATT ni se empareja nada. Sin contraseñas ni PIN.
 *
 * Sin información obtenida de software de terceros.
 */
@SuppressLint("MissingPermission")
object BrandDiag {
    enum class Brand(val id: String, val label: String) {
        BMW("bmw", "BMW Motorrad"),
        YAMAHA_LINKBOX("yamaha-linkbox", "Yamaha (LinkBox)"),
        YAMAHA_YCONNECT("yamaha-yconnect", "Yamaha (Y-Connect)"),
        YAMAHA_OTHER("yamaha-other", "Yamaha (otro modelo / no sé)"),
    }

    private const val TAG = "[BRAND]"
    private val running = AtomicBoolean(false)
    private var startRealtime = 0L
    private var bleCount = 0
    private var btCount = 0
    private var wifiCount = 0
    private var usbCount = 0

    private fun log(msg: String) = LogBus.log("$TAG $msg")
    private fun ts(): String = "+" + java.lang.String.format(
        java.util.Locale.US, "%.1f", (SystemClock.elapsedRealtime() - startRealtime) / 1000.0,
    ) + "s"

    fun start(ctx: Context, brand: Brand, profile: YamahaDiag.Profile?, log: (String) -> Unit) {
        if (!running.compareAndSet(false, true)) return
        startRealtime = SystemClock.elapsedRealtime()
        bleCount = 0; btCount = 0; wifiCount = 0; usbCount = 0
        val app = ctx.applicationContext
        log("=== Diagnóstico de marca: ${brand.label}${profile?.let { " · " + it.summary } ?: ""} ===")
        log("Android=${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT}) device=${Build.MANUFACTURER} ${Build.MODEL}")
        log("Solo lectura: no se escribe ni se empareja nada. Sin contraseñas.")
        Thread({ scanBle(app) }, "branddiag-ble").start()
        Thread({ classicBt(app) }, "branddiag-bt").start()
        Thread({ scanWifi(app) }, "branddiag-wifi").start()
        Thread({ scanMdns(app) }, "branddiag-mdns").start()
        Thread({ pollUsb(app) }, "branddiag-usb").start()
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        log("=== Resumen ===")
        log("BLE cercanos: $bleCount · BT clásicos: $btCount · redes Wi-Fi: $wifiCount · USB: $usbCount")
        log("Si tu moto apareció, dime su SSID (Wi-Fi) o la dirección enmascarada para identificarla.")
        log("=== Fin del diagnóstico ===")
    }

    private fun scanBle(ctx: Context) {
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: run {
            log("${ts()} BLE: no disponible"); return
        }
        val scanner = bm.adapter?.bluetoothLeScanner ?: run { log("${ts()} BLE: sin scanner"); return }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            log("${ts()} BLE: permiso BLUETOOTH_SCAN no concedido"); return
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val seen = HashSet<String>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = result.device
                if (seen.add(d.address)) {
                    bleCount++
                    val cls = try { d.bluetoothClass?.deviceClass ?: -1 } catch (_: Exception) { -1 }
                    log("${ts()} BLE ${YamahaDiag.maskAddress(d.address)} rssi=${result.rssi} class=0x${Integer.toHexString(cls)}")
                }
            }
            override fun onScanFailed(errorCode: Int) { log("${ts()} BLE: scan fallido code=$errorCode") }
        }
        scanner.startScan(null, settings, cb)
        for (i in 0 until 45) {
            try { Thread.sleep(2_000) } catch (_: InterruptedException) { break }
            if (!running.get()) break
        }
        try { scanner.stopScan(cb) } catch (_: Exception) {}
        log("${ts()} BLE: escaneo terminado ($bleCount dispositivos)")
    }

    private fun classicBt(ctx: Context) {
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = bm.adapter ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            log("${ts()} BT: permiso BLUETOOTH_CONNECT no concedido"); return
        }
        val bonded = try { adapter.bondedDevices?.toList().orEmpty() } catch (_: Exception) { emptyList() }
        for (d in bonded) {
            btCount++
            val cls = try { d.bluetoothClass?.deviceClass ?: -1 } catch (_: Exception) { -1 }
            log("${ts()} BT emparejado ${YamahaDiag.maskAddress(d.address)} bondState=${d.bondState} class=0x${Integer.toHexString(cls)}")
        }
        val recv = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_FOUND) return
                val d = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                btCount++
                log("${ts()} BT ${YamahaDiag.maskAddress(d.address)} rssi=$rssi")
            }
        }
        ctx.registerReceiver(recv, IntentFilter(BluetoothDevice.ACTION_FOUND))
        try { adapter.startDiscovery() } catch (_: Exception) {}
        for (i in 0 until 8) { try { Thread.sleep(2_000) } catch (_: InterruptedException) { break } }
        try { adapter.cancelDiscovery() } catch (_: Exception) {}
        try { ctx.unregisterReceiver(recv) } catch (_: Exception) {}
    }

    private fun scanWifi(ctx: Context) {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        try {
            if (wm.startScan()) {
                Thread.sleep(4_000)
                @Suppress("DEPRECATION")
                val results: List<WifiScanResult> = wm.scanResults ?: emptyList()
                for (r in results.distinctBy { it.BSSID }) {
                    wifiCount++
                    val band = if (r.frequency >= 5000) "5G" else "2.4G"
                    log("${ts()} Wi-Fi ssid=${r.SSID} bssid=${YamahaDiag.maskAddress(r.BSSID)} band=$band rssi=${r.level}")
                }
            }
        } catch (e: Exception) { log("${ts()} Wi-Fi: error: ${e.message}") }
        try {
            val info = wm.connectionInfo
            val gw = wm.dhcpInfo?.gateway ?: 0
            log("${ts()} Wi-Fi actual ssid=${info.ssid} ip=${intToIp(info.ipAddress)} gateway=${intToIp(gw)}")
            if (info.ipAddress != 0) Thread({ tcpScan(intToIp(gw)) }, "branddiag-tcp").start()
        } catch (_: Exception) {}
    }

    private fun intToIp(v: Int): String = InetAddress.getByAddress(
        byteArrayOf((v and 0xff).toByte(), (v shr 8 and 0xff).toByte(), (v shr 16 and 0xff).toByte(), (v shr 24 and 0xff).toByte()),
    ).hostAddress ?: "0.0.0.0"

    private fun tcpScan(host: String) {
        val ports = intArrayOf(80, 443, 8000, 8080, 8888, 10920, 10921, 10922, 10930, 5000, 23, 22, 2323, 9000, 12345)
        log("${ts()} TCP: escaneando $host (solo lectura)…")
        for (p in ports) {
            val ok = try { Socket().use { s -> s.connect(InetSocketAddress(host, p), 1200); true } } catch (_: Exception) { false }
            if (ok) log("${ts()} TCP: $host:$p ABIERTO")
        }
    }

    private fun scanMdns(ctx: Context) {
        val m = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val seen = HashSet<String>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                if (seen.add(info.serviceType + "|" + info.serviceName)) {
                    log("${ts()} mDNS service type=${info.serviceType} name=${info.serviceName}")
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        try { m.discoverServices("_services._dns-sd._udp", NsdManager.PROTOCOL_DNS_SD, listener) } catch (_: Exception) {}
        for (i in 0 until 5) { try { Thread.sleep(2_000) } catch (_: InterruptedException) { break } }
        try { m.stopServiceDiscovery(listener) } catch (_: Exception) {}
    }

    private fun pollUsb(ctx: Context) {
        val um = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        for (i in 0 until 20) {
            try { Thread.sleep(3_000) } catch (_: InterruptedException) { return }
            if (!running.get()) return
            for ((name, d) in um.deviceList) {
                usbCount++
                log("${ts()} USB device name=$name vid=0x${Integer.toHexString(d.vendorId)} pid=0x${Integer.toHexString(d.productId)}")
            }
            for (acc in um.accessoryList ?: emptyArray()) {
                usbCount++
                log("${ts()} USB accessory manufacturer=${acc.manufacturer} model=${acc.model}")
            }
        }
    }
}
