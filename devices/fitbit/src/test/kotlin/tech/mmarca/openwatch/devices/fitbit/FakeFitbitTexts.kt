package tech.mmarca.openwatch.devices.fitbit

object FakeFitbitTexts : FitbitNotificationTexts {
    override val clear = "Clear"
    override val reply = "Reply"
    override val replies = listOf("OK", "On my way")
    override val findTitle = "Here I am"
    override val findBody = "Your phone is looking for this tracker."
    override val found = "Found it"
}
