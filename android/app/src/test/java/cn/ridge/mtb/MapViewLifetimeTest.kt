package cn.ridge.mtb

import androidx.lifecycle.Lifecycle.Event
import androidx.lifecycle.Lifecycle.State
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.*
import org.junit.Test

class MapViewLifetimeTest {
    private class Host : LifecycleOwner {
        override val lifecycle=LifecycleRegistry.createUnsafe(this)
        fun remove() { lifecycle.currentState=State.DESTROYED }
        fun map()=MapViewLifetime(lifecycle){ LifecycleRegistry.createUnsafe(it) }
    }

    @Test fun closeOneSurfaceWhileAnotherMapIsVisible() {
        val activity=Host()
        activity.lifecycle.currentState=State.RESUMED
        val (a,b)=activity.map() to activity.map()
        val events=mutableListOf<Event>()
        a.lifecycle.addObserver(LifecycleEventObserver{_,e-> events.add(e)})
        assertEquals(2,activity.lifecycle.observerCount)
        a.release()
        a.release()
        assertEquals(1,activity.lifecycle.observerCount)
        assertEquals(listOf(Event.ON_CREATE,Event.ON_START,Event.ON_RESUME,
            Event.ON_PAUSE,Event.ON_STOP,Event.ON_DESTROY),events)
        assertEquals(State.RESUMED,b.lifecycle.currentState)
        activity.remove()
        assertEquals(State.DESTROYED,b.lifecycle.currentState)
        assertEquals(0,activity.lifecycle.observerCount)
    }

    @Test fun backgroundPauseAndForegroundRemainReversible() {
        val host=Host()
        val map=host.map()
        for (state in listOf(State.CREATED,State.RESUMED,State.CREATED,State.STARTED,State.RESUMED,State.DESTROYED)) {
            host.lifecycle.currentState=state
            assertEquals(state,map.lifecycle.currentState)
        }
        map.release()
        assertEquals(0,host.lifecycle.observerCount)
    }

    @Test fun releaseBeforeFirstFrameAndOnAlreadyDestroyedHost() {
        val host=Host()
        val early=host.map()
        early.release()
        host.lifecycle.currentState=State.RESUMED
        assertEquals(State.DESTROYED,early.lifecycle.currentState)
        host.remove()
        val late=host.map()
        assertEquals(State.DESTROYED,late.lifecycle.currentState)
        assertEquals(0,host.lifecycle.observerCount)
    }

    @Test fun changingTabsDoesNotAccumulateOwners() {
        val host=Host()
        host.lifecycle.currentState=State.RESUMED
        repeat(1000) {
            val lifetime=host.map()
            assertEquals(State.RESUMED,lifetime.lifecycle.currentState)
            lifetime.release()
            assertEquals(0,host.lifecycle.observerCount)
        }
    }
}
