package cn.ridge.mtb

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.unit.dp

// Both screens use the same named modes. Resource selection never depends on ordinal.
internal val RideMode.cover:Int get()=when(this){
    RideMode.FREE -> R.drawable.bike
    RideMode.ROAD -> R.drawable.start_road
    RideMode.LEISURE -> R.drawable.start_friends
    RideMode.COMMUTE -> R.drawable.forest
    RideMode.TOUR -> R.drawable.start_coastal
    RideMode.XC -> R.drawable.start_hardride
    RideMode.TRAIL -> R.drawable.start_newtrail
    RideMode.ENDURO -> R.drawable.start_downhill // Reign Advanced on a technical descent
    RideMode.DH -> R.drawable.hero
    RideMode.FR -> R.drawable.mode_freeride
}

internal val RideMode.symbol:Ic get()=when(this){
    RideMode.FREE -> Ic.Bike
    RideMode.ROAD -> Ic.Ahead
    RideMode.LEISURE -> Ic.Heart
    RideMode.COMMUTE -> Ic.Clock
    RideMode.TOUR -> Ic.Map
    RideMode.XC -> Ic.Peak
    RideMode.TRAIL -> Ic.Trail
    RideMode.ENDURO -> Ic.Flag
    RideMode.DH -> Ic.Turn
    RideMode.FR -> Ic.Plane
}

private data class CoverFrame(val id:Int,val bitmap:ImageBitmap)

// In this wide Joyride shot the rider is at (34%, 41%). Keep the drop and rider
// in the middle on both the tall welcome screen and the short recording banner.
private val freerideScale=object:ContentScale {
    override fun computeScaleFactor(srcSize:Size,dstSize:Size):ScaleFactor {
        val zoom=maxOf(dstSize.width/srcSize.width,dstSize.height/srcSize.height)*1.78f
        return ScaleFactor(zoom,zoom)
    }
}

@Composable
internal fun PreferenceCover(id:Int,mod:Modifier) {
    val bitmap=rememberRideBitmap(id)
    var visible by remember { mutableStateOf<CoverFrame?>(null) }
    // Wait for decode before starting the transition. A quick second tap must
    // neither flash a blank frame nor show a late result for the previous mode.
    LaunchedEffect(id,bitmap){
        if(bitmap!=null)visible=CoverFrame(id,bitmap.asImageBitmap())
    }
    Crossfade(visible,mod.clipToBounds().background(Soft),animationSpec=tween(230),label="Ride cover"){frame->
        if(frame!=null)when(frame.id){
            R.drawable.start_hard,R.drawable.start_full,R.drawable.start_emtb,R.drawable.start_road ->
                Image(frame.bitmap,null,Modifier.fillMaxSize().background(Color.White).padding(top=32.dp,bottom=23.dp),
                    contentScale=ContentScale.Fit)
            R.drawable.mode_freeride ->
                Image(frame.bitmap,null,Modifier.fillMaxSize(),alignment=BiasAlignment(-.7f,-.27f),
                    contentScale=freerideScale)
            else -> Image(frame.bitmap,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        }
    }
}
