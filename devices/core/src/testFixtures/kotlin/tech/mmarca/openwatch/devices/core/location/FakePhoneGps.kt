package tech.mmarca.openwatch.devices.core.location

/** The phone's GPS without a phone: it finds what a test says, for whoever uses it. */
class FakePhoneGps(var stands: PhoneGpsStanding = PhoneGpsStanding.READY) : PhoneGps {

    /** Who uses it now, and how often it was asked for. */
    val uses = mutableListOf<PhoneGpsUse>()
    var starts = 0
        private set

    override fun standing(): PhoneGpsStanding = stands

    /** Where the phone was last. */
    var known: PhoneFix? = null

    override fun lastKnown(): PhoneFix? = known

    override fun start(use: PhoneGpsUse) {
        starts++
        uses += use
    }

    override fun stop(use: PhoneGpsUse) {
        uses -= use
    }

    fun finds(fix: PhoneFix) = uses.toList().forEach { it.onFix(fix) }
}
