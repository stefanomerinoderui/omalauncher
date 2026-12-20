package dev.omalauncher.wayland

internal class SubsurfaceOrder<T : Any> {
    private val order = ArrayList<T?>().apply { add(null) }

    val all: List<T> get() = order.filterNotNull()
    val below: List<T> get() = order.subList(0, order.indexOf(null)).filterNotNull()
    val above: List<T> get() = order.subList(order.indexOf(null) + 1, order.size).filterNotNull()

    fun add(child: T) {
        order += child
    }

    fun remove(child: T) {
        order.remove(child)
    }

    fun contains(child: T) = order.contains(child)

    fun placeAbove(
        child: T,
        sibling: T?,
    ) = move(child, sibling) { it + 1 }

    fun placeBelow(
        child: T,
        sibling: T?,
    ) = move(child, sibling) { it }

    private fun move(
        child: T,
        sibling: T?,
        target: (Int) -> Int,
    ) {
        if (child == sibling || !order.contains(child) || !order.contains(sibling)) return
        order.remove(child)
        order.add(target(order.indexOf(sibling)), child)
    }
}
