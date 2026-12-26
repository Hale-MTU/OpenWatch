package tech.mmarca.openwatch.devices.fitbit

/** A radio with a simulated tracker on the other end, a new one for each link; [failure] is a dial that does not land. */
class FakeFitbitRadio(private val tracker: () -> FakeTracker = { FakeTracker() }) : FitbitRadio {

    /** Each link: the address dialled, the owner it held the lease as, and the tracker it reached. */
    val links = mutableListOf<Triple<String, String, FakeTracker>>()

    var failure: Exception? = null

    /** How many links are up now, and the most there ever were at once. */
    var up = 0
        private set
    var mostUp = 0
        private set

    override suspend fun <T> withTransport(address: String, owner: String, body: suspend (FitbitTransport) -> T): T {
        failure?.let { throw it }
        val reached = tracker()
        links += Triple(address, owner, reached)
        up++
        mostUp = maxOf(mostUp, up)
        try {
            return body(reached)
        } finally {
            up--
        }
    }
}
