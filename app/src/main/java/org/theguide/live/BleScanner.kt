package org.theguide.live

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import live.BEACON_COMPANY_ID
import live.Beacon
import live.decodeBeacon
import org.theguide.App

/**
 * Hears hosts' read-along beacons over Bluetooth LE (see live/LiveBeacon.kt): no pairing, no network. Scans only while
 * the Live screen is open or a service is being followed, to spare the battery.
 */
object BleScanner {
    private val ctx get() = App.context.applicationContext
    private val adapter get() = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private var callback: ScanCallback? = null

    /** False on devices without Bluetooth LE, where the option is hidden. */
    val supported get() = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) && adapter != null

    /** What to ask for before scanning: Android 12+ has its own permission, older versions tie scanning to location. */
    val permissions: Array<String> get() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_SCAN)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    val granted get() = permissions.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    val radioOn get() = adapter?.isEnabled == true

    val scanning get() = callback != null

    /** Starts hearing beacons; [onBeacon] runs on a Bluetooth thread. False when it can't (no permission, radio off). */
    @SuppressLint("MissingPermission")
    @Synchronized fun start(onBeacon: (Beacon) -> Unit): Boolean {
        if (callback != null) return true
        if (!supported || !granted || !radioOn) return false
        val scanner = adapter?.bluetoothLeScanner ?: return false
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                result.scanRecord?.getManufacturerSpecificData(BEACON_COMPANY_ID)?.let(::decodeBeacon)?.let(onBeacon)
            }
            override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { onScanResult(0, it) } }
            override fun onScanFailed(errorCode: Int) { synchronized(this@BleScanner) { callback = null } }
        }
        // only our beacons: the test company id with 'G' as the first data byte
        val filter = ScanFilter.Builder().setManufacturerData(BEACON_COMPANY_ID, byteArrayOf('G'.code.toByte()), byteArrayOf(0xFF.toByte())).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES).setReportDelay(0).build()
        return runCatching { scanner.startScan(listOf(filter), settings, cb); callback = cb; true }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    @Synchronized fun stop() {
        val cb = callback ?: return
        callback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(cb) }
    }
}
