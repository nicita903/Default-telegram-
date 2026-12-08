package com.vector.messenger.feature

/** Auto-follow is never an explicit navigation command. Incoming arrivals are conservatively
 * unread until actually visible; only a user's latest action may cross an unread boundary. */
object ConversationScrollPolicy {
    fun follow(outgoing: Boolean, wasFollowing: Boolean, unreadBoundary: Boolean,
        restoring: Boolean, scrolling: Boolean, suspended: Boolean, atLatest: Boolean): Boolean =
        outgoing && wasFollowing && !unreadBoundary && !restoring && !scrolling && !suspended && atLatest

    fun survivingAnchor(previous: List<Long>, current: List<Long>, anchor: Long?): Long? {
        if (anchor == null) return null
        val ids = current.toHashSet()
        if (anchor in ids) return anchor
        val index = previous.indexOf(anchor)
        if (index < 0) return null
        return (1..previous.size).firstNotNullOfOrNull { distance ->
            previous.getOrNull(index + distance)?.takeIf { it in ids }
                ?: previous.getOrNull(index - distance)?.takeIf { it in ids }
        }
    }
}

/** Reorder against measured slots in a stationary parent, never against transformed children. */
fun reorderComposerPart(order: List<ComposerPart>, part: ComposerPart, center: Float,
    direction: Float, centers: Map<ComposerPart, Float>, widths: Map<ComposerPart, Float> = emptyMap()): List<ComposerPart> {
    val index = order.indexOf(part)
    if (index < 0) return order
    val neighbor = if (direction > 0) index + 1 else if (direction < 0) index - 1 else return order
    val target = order.getOrNull(neighbor) ?: return order
    val threshold = centers[target] ?: return order
    // A wide flexible editor's center cannot reach a small edge button while it stays
    // inside the viewport. Its leading edge can cross that button's measured midpoint.
    val probe = center + (widths[part] ?: 0f) / 2 * if (direction > 0) 1 else -1
    if ((direction > 0 && probe <= threshold) || (direction < 0 && probe >= threshold)) return order
    return order.toMutableList().apply { removeAt(index); add(neighbor, part) }
}
