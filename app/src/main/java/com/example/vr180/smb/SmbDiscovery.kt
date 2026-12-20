package com.example.vr180.smb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Finds SMB hosts broadcasting on the local network via mDNS (DNS-SD, _smb._tcp). Synology and QNAP usually broadcast by default;
 * Windows shares usually do not, so those must be entered by hand. Results are delivered to the main-thread callback, and each IP is reported only once.
 *
 * All versions use discoverServices + resolveService (marked deprecated since API 34 but still usable),
 * so there is no separate path for new and old systems; old systems can resolve only one service at a time, so resolution is queued one by one.
 */
class SmbDiscovery(context: Context, private val onFound: (Found) -> Unit) {
    data class Found(val name: String, val ip: String)

    private val nsd = context.getSystemService(NsdManager::class.java)
    // Older systems do not receive mDNS replies without a multicast lock; hold it only during the search
    private val lock = context.applicationContext.getSystemService(WifiManager::class.java)
        ?.createMulticastLock("vr180-smb-discovery")?.apply { setReferenceCounted(false) }
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<NsdServiceInfo>()
    private val reported = HashSet<String>()
    private var resolving = false
    private var running = false

    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) {}
        override fun onDiscoveryStopped(type: String) {}
        override fun onStartDiscoveryFailed(type: String, code: Int) { Log.w(TAG, "discovery failed: $code") }
        override fun onStopDiscoveryFailed(type: String, code: Int) {}
        override fun onServiceFound(info: NsdServiceInfo) { main.post { enqueue(info) } }
        override fun onServiceLost(info: NsdServiceInfo) {}
    }

    /** Call from the main thread. */
    fun start() {
        if (running) return
        running = true
        lock?.acquire()
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
    }

    /** Call from the main thread; calling it again is fine. */
    fun stop() {
        if (!running) return
        running = false
        queue.clear()
        // Throws if discovery never started (for example, start failed); nothing else to clean up then.
        try { nsd.stopServiceDiscovery(discovery) } catch (e: IllegalArgumentException) { Log.w(TAG, "stop discovery failed", e) }
        lock?.release()
    }

    private fun enqueue(info: NsdServiceInfo) {
        if (!running) return
        queue.addLast(info)
        resolveNext()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving || !running) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(s: NsdServiceInfo, code: Int) {
                Log.w(TAG, "resolve ${s.serviceName} failed: $code")
                main.post { resolving = false; resolveNext() }
            }

            override fun onServiceResolved(s: NsdServiceInfo) {
                val addrs: List<InetAddress> = if (Build.VERSION.SDK_INT >= 34) s.hostAddresses else listOfNotNull(s.host)
                // IPv4 only: IPv6 link-local addresses need an interface index, which SMB connections cannot use
                val ip = addrs.firstOrNull { it is Inet4Address }?.hostAddress
                if (ip == null) Log.w(TAG, "${s.serviceName}: no IPv4 address, skipped")
                main.post {
                    resolving = false
                    if (running && ip != null && reported.add(ip)) onFound(Found(s.serviceName, ip))
                    resolveNext()
                }
            }
        })
    }

    private companion object {
        const val TAG = "SmbDiscovery"
        const val SERVICE_TYPE = "_smb._tcp"
    }
}
