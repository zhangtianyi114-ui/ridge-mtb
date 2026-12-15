package cn.ridge.mtb

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * A route can leave composition while the single Activity stays alive. Give
 * the map plugin a view-tree owner with that shorter lifetime. Detaching a
 * surface is reversible. Releasing it or destroying its host is final.
 */
internal class MapViewLifetime(
    private val parent: Lifecycle,
    registry: (LifecycleOwner) -> LifecycleRegistry = { LifecycleRegistry(it) }
) : LifecycleOwner {
    override val lifecycle = registry(this)
    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) release()
        else if (lifecycle.currentState != Lifecycle.State.DESTROYED)
            lifecycle.handleLifecycleEvent(event)
    }

    init {
        if (parent.currentState == Lifecycle.State.DESTROYED) release()
        else parent.addObserver(observer)
    }

    fun release() {
        parent.removeObserver(observer)
        // LifecycleRegistry cannot transition directly from INITIALIZED to
        // DESTROYED when composition ends before the first layout.
        if (lifecycle.currentState == Lifecycle.State.INITIALIZED)
            lifecycle.currentState = Lifecycle.State.CREATED
        if (lifecycle.currentState != Lifecycle.State.DESTROYED)
            lifecycle.currentState = Lifecycle.State.DESTROYED
    }
}
