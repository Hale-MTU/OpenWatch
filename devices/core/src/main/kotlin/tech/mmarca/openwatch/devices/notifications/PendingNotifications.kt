package tech.mmarca.openwatch.devices.notifications

/**
 * One watch family's notifications on their way to its watch: memory only, bounded, the oldest
 * dropped first, never persisted. Each [NotificationSink] keeps its own, so one family draining
 * or clearing its queue takes nothing from another's. Thread-safe: the listener offers on its
 * thread, the family takes on its own.
 */
class PendingNotifications(private val capacity: Int = DEFAULT_CAPACITY) {

    private val pending = ArrayDeque<NotificationMsg>()

    /** Queues [message], dropping the oldest if the queue is full. */
    @Synchronized
    fun offer(message: NotificationMsg) {
        while (pending.size >= capacity) {
            pending.removeFirst()
        }
        pending.addLast(message)
    }

    /** Everything queued, oldest first; the queue is empty afterwards. */
    @Synchronized
    fun takeAll(): List<NotificationMsg> {
        val taken = pending.toList()
        pending.clear()
        return taken
    }

    @Synchronized
    fun clear() {
        pending.clear()
    }

    @Synchronized
    fun isEmpty(): Boolean = pending.isEmpty()

    companion object {
        /** Twenty is generous against the ten a Garmin watch shows. */
        const val DEFAULT_CAPACITY = 20
    }
}
