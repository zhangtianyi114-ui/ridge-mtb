package cn.ridge.mtb

import androidx.compose.animation.core.*
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.node.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

/** Lazy creation by clickable. Never remeasure the list or consume a swipe. */
internal data object PressMotion:IndicationNodeFactory {
    override fun create(interactionSource:InteractionSource):DelegatableNode=PressNode(interactionSource)
}

private class PressNode(private val interactions:InteractionSource):Modifier.Node(),DrawModifierNode {
    private var pressure=Animatable(0f)
    private var focused by mutableStateOf(false)
    private var motion:Job?=null
    override fun onAttach(){
        coroutineScope.launch {
            interactions.interactions.collect{event->
                when(event){
                    is PressInteraction.Press->{
                        motion?.cancel()
                        motion=launch { pressure.animateTo(1f,tween(86,easing=LinearOutSlowInEasing)) }
                    }
                    is PressInteraction.Release,is PressInteraction.Cancel->{
                        motion?.cancel()
                        motion=launch {
                            if(event is PressInteraction.Release && pressure.value<.45f)
                                pressure.animateTo(.45f,tween(36))
                            pressure.animateTo(0f,spring(.78f,690f))
                        }
                    }
                    is FocusInteraction.Focus->focused=true
                    is FocusInteraction.Unfocus->focused=false
                }
            }
        }
    }
    override fun onDetach(){motion?.cancel();motion=null;pressure=Animatable(0f);focused=false}
    override fun ContentDrawScope.draw(){
        val p=pressure.value
        if(p==0f && !focused){drawContent();return}
        val amount=minOf(.062f,3.6.dp.toPx()/size.maxDimension.coerceAtLeast(1f))
        scale(1f-amount*p){
            this@draw.drawContent()
            val radius=androidx.compose.ui.geometry.CornerRadius(minOf(size.height*.5f,17.dp.toPx()))
            drawRoundRect(Color(0xff899589),cornerRadius=radius,alpha=.16f*p.coerceIn(0f,1f))
            if(focused)drawRoundRect(Color(0xff729782),cornerRadius=radius,style=Stroke(2.dp.toPx()))
        }
    }
}
