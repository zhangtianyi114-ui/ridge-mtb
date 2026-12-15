package cn.ridge.mtb

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

// Observe only when an online map or public feed is in use. Internet capability is
// enough to make an attempt, even on networks without Android validation.
// Let the renderer report a style failure or timeout on inaccessible networks.
@Composable
internal fun rememberInternetAvailable():Boolean {
    val app=LocalContext.current.applicationContext
    val manager=remember(app){app.getSystemService(ConnectivityManager::class.java)} ?:return true
    fun connected()=runCatching {
        val network=manager.activeNetwork
        network!=null && manager.getNetworkCapabilities(network)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)!=false
    }.getOrDefault(true)
    var online by remember(manager){mutableStateOf(connected())}
    DisposableEffect(manager) {
        val handler=Handler(Looper.getMainLooper())
        var active=true
        // Avoid rebuilding the MapView on a short Wi-Fi to mobile handoff.
        val update=Runnable{if(active)online=connected()}
        val listener=object:ConnectivityManager.NetworkCallback(){
            private fun refresh(){
                if(!active)return
                handler.removeCallbacks(update)
                handler.postDelayed(update,350L)
            }
            override fun onAvailable(network:Network)=refresh()
            override fun onLost(network:Network)=refresh()
            override fun onCapabilitiesChanged(network:Network,capabilities:NetworkCapabilities)=refresh()
        }
        val registered=runCatching {manager.registerDefaultNetworkCallback(listener,handler)}.isSuccess
        if(!registered)online=true
        onDispose {
            active=false
            handler.removeCallbacks(update)
            if(registered)runCatching{manager.unregisterNetworkCallback(listener)}
        }
    }
    return online
}
