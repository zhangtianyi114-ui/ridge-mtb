package cn.ridge.mtb

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver

/** One cursor per post, shared by list, detail and viewer. Only multi-photo posts need an entry. */
internal class PhotoPositions {
    private val positions = mutableMapOf<String, Int>()

    fun page(id: String, count: Int, initial: Int = 0): Int =
        (positions[id] ?: initial).coerceIn(0, (count - 1).coerceAtLeast(0))

    fun update(id: String, page: Int, count: Int) {
        if (count > 1 && page in 0 until count) positions[id] = page
    }

    fun snapshot(): List<Any> = positions.flatMap { listOf(it.key, it.value) }

    fun restore(values: List<Any>) {
        positions.clear()
        for (i in 0 until values.lastIndex step 2) positions[values[i] as String] = values[i+1] as Int
    }
}

// Lives above AnimatedContent. A hidden LazyColumn can dispose its entire item composition.
@Stable
internal class BrowseState {
    var feed by mutableIntStateOf(1)
        private set
    // Outgoing and incoming lists can be measured on the same frame. Keep
    // their scroll owners independent, including rapid changes of direction.
    private val feedLists=List(3){LazyListState()}
    fun feedScroll(index:Int)=feedLists[index]
    private val feedList get()=feedLists[feed]
    val photos = PhotoPositions()

    fun selectFeed(index: Int, reset: Boolean = false) {
        if (reset) feedScroll(index).requestScrollToItem(0)
        feed = index
    }

    val grade = mutableIntStateOf(-1)
    val place = mutableStateOf("全部城市")
    val order = mutableIntStateOf(0)
    val onlySaved = mutableStateOf(false)
    private var routeList = LazyListState()
    private var filters = currentFilters()

    private fun currentFilters() = listOf(place.value, grade.intValue, order.intValue, onlySaved.value)

    fun routeScroll(): LazyListState {
        val current = currentFilters()
        if (current != filters) {
            routeList.requestScrollToItem(0)
            filters = current
        }
        return routeList
    }

    companion object {
        val Saver = listSaver<BrowseState, Any>(
            save = { b ->
                listOf(b.feed, b.feedList.firstVisibleItemIndex, b.feedList.firstVisibleItemScrollOffset,
                    b.grade.intValue, b.place.value, b.order.intValue, b.onlySaved.value,
                    b.routeList.firstVisibleItemIndex, b.routeList.firstVisibleItemScrollOffset) + b.photos.snapshot()
            },
            restore = { v ->
                BrowseState().apply {
                    feed = v[0] as Int
                    feedList.requestScrollToItem(v[1] as Int, v[2] as Int)
                    grade.intValue = v[3] as Int
                    place.value = v[4] as String
                    order.intValue = v[5] as Int
                    onlySaved.value = v[6] as Boolean
                    filters = currentFilters()
                    routeList = LazyListState(v[7] as Int, v[8] as Int)
                    photos.restore(v.drop(9))
                }
            }
        )
    }
}
