package cn.ridge.mtb

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @Test fun systemModeFollowsOsAndExplicitChoiceWins(){
        for(dark in listOf(true,false)){
            assertEquals(!dark,Appearance.SYSTEM.light(dark))
            assertTrue(Appearance.LIGHT.light(dark))
            assertFalse(Appearance.DARK.light(dark))
        }
    }
    private fun ratio(a:Color,b:Color):Float {
        val x=a.luminance()+.05f
        val y=b.luminance()+.05f
        return maxOf(x,y)/minOf(x,y)
    }
    @Test fun primaryButtonsHaveReadableTextInBothContrastModes(){
        for(light in listOf(true,false))for(high in listOf(true,false)){
            val c=ridgeColors(light,high)
            assertTrue(ratio(c.buttonFill(),c.buttonInk())>=4.5f)
            assertTrue(ratio(c.buttonFill(),c.base)>=3f)
        }
    }
    @Test fun solidNavigationIsOpaqueAndLabelsStayReadable(){
        for(light in listOf(true,false))for(high in listOf(true,false)){
            val colors=ridgeColors(light,high)
            val background=colors.dockBackground()
            assertEquals(1f,background.alpha,0f)
            assertTrue(ratio(colors.accent,background)>=4.5f)
            assertTrue(ratio(colors.muted,background)>=4.5f)
        }
    }
    @Test fun textAndActionsRemainReadableOnDayAndNightSurfaces(){
        for(light in listOf(true,false))for(high in listOf(true,false)){
            val c=ridgeColors(light,high)
            for(background in listOf(c.base,c.tile,c.soft,c.moss))
                for(ink in listOf(c.title,c.body,c.muted,c.accent,c.alert,c.blue,c.amber)){
                    assertTrue("$ink on $background",ratio(ink,background)>=4.5f)
                }
            if(high)assertEquals(c.title,c.muted)
        }
        assertTrue(ratio(Ink,Lime)>7f)
    }
}
