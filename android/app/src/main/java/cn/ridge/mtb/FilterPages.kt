package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.clearAndSetSemantics

/** Keep the section header stationary while switching the filtered contents. */
@Composable
internal fun FilterPages(index:Int,content:@Composable (Int)->Unit) {
    AnimatedContent(index,modifier=Modifier.fillMaxSize().clipToBounds(),transitionSpec={
        val dir=if(targetState>initialState)1 else -1
        val enter=slideInHorizontally(tween(225,easing=PageEase)){dir*it/5}+fadeIn(tween(180))
        val exit=slideOutHorizontally(tween(195,easing=PageEase)){-dir*it/6}+fadeOut(tween(135))
        (enter togetherWith exit).using(null)
    },label="Filtered collection"){page->
        val mask=if(page==index)Modifier else Modifier.clearAndSetSemantics{}.pointerInput(Unit){
            awaitPointerEventScope {
                while(true)awaitPointerEvent(PointerEventPass.Initial).changes.forEach{it.consume()}
            }
        }
        Box(Modifier.fillMaxSize().then(mask)){content(page)}
    }
}
