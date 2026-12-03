package dev.tg9.tg

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import org.drinkless.tdlib.TdApi

/** The kind of network the phone is on, as TDLib counts it (setNetworkType). */
enum class NetKind {
    NONE,
    MOBILE,
    ROAMING,
    WIFI,
    OTHER,
    ;

    /** Mobile data, at home or roaming: what a data plan pays for. */
    val isMobile: Boolean get() = this == MOBILE || this == ROAMING

    fun toTd(): TdApi.NetworkType = when (this) {
        NONE -> TdApi.NetworkTypeNone()
        MOBILE -> TdApi.NetworkTypeMobile()
        ROAMING -> TdApi.NetworkTypeMobileRoaming()
        WIFI -> TdApi.NetworkTypeWiFi()
        OTHER -> TdApi.NetworkTypeOther()
    }

    companion object {
        /** Wi-Fi wins over cellular: a VPN's capabilities list the transports under it, and a
         *  network that is both is the Wi-Fi one. Pure, for tests. */
        fun of(wifi: Boolean, cellular: Boolean, roaming: Boolean): NetKind = when {
            wifi -> WIFI
            cellular -> if (roaming) ROAMING else MOBILE
            else -> OTHER
        }
    }
}

/** Decides when TDLib must hear about a network change. setNetworkType reopens every connection,
 *  even for the same type, so it's sent once per real change: another network (Wi-Fi to mobile,
 *  one Wi-Fi to another) or another kind on the same one (roaming starts) — never for the
 *  capability updates Android sends on every signal-strength change. Pure, for tests. */
class NetworkChanges {
    private var network: Long? = null

    var kind: NetKind? = null
        private set

    /** [networkId] is now the default network, of [kind]: the kind to send TDLib, or null if it
     *  already knows. */
    fun onAvailable(networkId: Long, kind: NetKind): NetKind? {
        if (network == networkId && this.kind == kind) return null
        network = networkId
        this.kind = kind
        return kind
    }

    /** [networkId] went away: [NetKind.NONE] if it was the default one, else null (an old network
     *  lingering after the switch to a new one). */
    fun onLost(networkId: Long): NetKind? {
        if (network != networkId) return null
        network = null
        kind = NetKind.NONE
        return NetKind.NONE
    }

    /** No default network at all when watching starts. */
    fun onNone(): NetKind? {
        if (kind == NetKind.NONE) return null
        network = null
        kind = NetKind.NONE
        return NetKind.NONE
    }
}

/** Watches the phone's default network and tells TDLib (through [Tg]) which kind it is, so TDLib
 *  reconnects at once after a switch instead of after a ping timeout, waits quietly while there's
 *  no network, and counts traffic per network type (Settings → Storage). [current] is also what the
 *  viewer asks before downloading a big file on mobile data. Main thread. */
object Network {
    private val changes = NetworkChanges()

    /** The kind the phone is on; [NetKind.OTHER] until the first callback. */
    val current: NetKind get() = changes.kind ?: NetKind.OTHER

    /** What TDLib was last told, or null before anything is known. */
    val known: NetKind? get() = changes.kind

    private var started = false

    fun start(context: Context, onChange: (NetKind) -> Unit) {
        if (started) return
        started = true
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        if (manager.activeNetwork == null) changes.onNone()?.let(onChange)
        manager.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: android.net.Network, caps: NetworkCapabilities) {
                    val kind = NetKind.of(
                        wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                        cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                        roaming = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
                    )
                    changes.onAvailable(network.networkHandle, kind)?.let(onChange)
                }

                override fun onLost(network: android.net.Network) {
                    changes.onLost(network.networkHandle)?.let(onChange)
                }
            },
            Handler(Looper.getMainLooper()),
        )
    }
}
