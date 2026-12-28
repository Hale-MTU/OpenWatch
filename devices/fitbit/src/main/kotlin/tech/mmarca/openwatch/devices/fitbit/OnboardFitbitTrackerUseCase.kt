package tech.mmarca.openwatch.devices.fitbit

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.RadioLeaseBusyException
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner
import tech.mmarca.openwatch.devices.core.pairing.CompanionFilter
import tech.mmarca.openwatch.devices.core.pairing.WatchBondResult
import tech.mmarca.openwatch.devices.core.pairing.WatchPairingPort
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** The steps a tracker's pairing shows, in order. */
enum class FitbitOnboardStep { CONNECTING, PAIRING, READING, BONDING, ASSOCIATING }

/** Why a tracker was not added. */
enum class FitbitOnboardFailure {
    /** No key was given. */
    NO_KEY,

    /** What was given holds no key. */
    NOT_A_KEY,

    /** The tracker asked for a key other than those given. */
    OTHER_KEY,

    /** The tracker holds no key of its own: its vendor's app never set it up. */
    NOT_SET_UP,

    /** The key has the tracker's number, and is not its key. */
    KEY_REFUSED,

    /** The key works, and Android did not pair with the tracker: the request was dismissed, or the tracker never took it. */
    BOND_REFUSED,

    /** The tracker did not answer: out of range, off, or held by its vendor's app. */
    UNREACHABLE,

    /** Another part of the app holds its radio. */
    BUSY,
}

sealed interface FitbitOnboardOutcome {
    data class Succeeded(val device: BleSensorDevice, val associated: Boolean) : FitbitOnboardOutcome

    data class Failed(val reason: FitbitOnboardFailure) : FitbitOnboardOutcome
}

/**
 * Turns a scanned tracker into a registered `(WATCH, FITBIT)` device, with the key its wearer
 * brings: the one the vendor's app and the tracker agreed on when the tracker was set up. The
 * tracker names its key and proves it holds it, so a whole account's keys can be given and the
 * right one is found; only that one is kept, and nothing is registered before it worked.
 *
 * Android's own pairing comes after, in the session, which is where the tracker is told to take a
 * request to bond: it leaves any other unanswered. The bond is left when what follows fails, and when
 * the tracker is removed, as its vendor's app may use it too.
 *
 * The companion association comes last and is optional: it lets the app reach the tracker from the
 * background, and one added without it still syncs while the app is open.
 */
@Singleton
class OnboardFitbitTrackerUseCase @Inject constructor(
    private val registry: DeviceRegistry,
    private val store: FitbitStore,
    private val sessions: FitbitSessions,
    private val radio: FitbitRadio,
    private val pairing: WatchPairingPort,
) {
    suspend operator fun invoke(
        device: BleDiscoveredDevice,
        displayName: String,
        keys: String,
        kind: BleDeviceKind = BleDeviceKind.WATCH,
        onStep: (FitbitOnboardStep) -> Unit = {},
    ): FitbitOnboardOutcome {
        if (keys.isBlank()) return FitbitOnboardOutcome.Failed(FitbitOnboardFailure.NO_KEY)
        val given = FitbitKey.parse(keys)
        if (given.isEmpty()) return FitbitOnboardOutcome.Failed(FitbitOnboardFailure.NOT_A_KEY)
        FitbitLog.log("pairing start, ${given.size} key(s) given")
        // One added before is paired again, with another key: its session under the old one is over.
        registry.devices.firstOrNull { it.address.equals(device.address, ignoreCase = true) }?.let { sessions.end(it.id) }
        onStep(FitbitOnboardStep.CONNECTING)
        val (keyId, info) = try {
            radio.withTransport(device.address, RadioLeaseOwner.SYNC) { transport ->
                FitbitSession.open(
                    transport,
                    given,
                    onStep = { if (it == FitbitSessionStep.PROVING) onStep(FitbitOnboardStep.PAIRING) },
                    log = FitbitLog::log,
                ) { session ->
                    onStep(FitbitOnboardStep.READING)
                    // The key worked: a tracker that then says nothing of itself is added all the same.
                    val info = try {
                        session.deviceInfo()
                    } catch (error: FitbitAnswerException) {
                        FitbitLog.log("about itself: ${error.message}")
                        null
                    }
                    onStep(FitbitOnboardStep.BONDING)
                    try {
                        session.allowBond(BOND_WINDOW)
                    } catch (error: FitbitAnswerException) {
                        // One that knows no such window may take a bond all the same.
                        FitbitLog.log("bond window: ${error.message}")
                    }
                    bond(device.address)
                    session.keyId to info
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // Whatever the platform throws too: the add sheet's scope catches nothing, so it would end the app.
            FitbitLog.log("pairing failed: ${error::class.simpleName}, ${(error as? FitbitException)?.message ?: "the link"}")
            return FitbitOnboardOutcome.Failed(error.asFailure())
        }
        val row = registry.addDevice(
            displayName = displayName,
            address = device.address,
            bluetoothName = device.name,
            capabilities = emptySet(),
            kind = kind,
            integration = FitbitTrackers.INTEGRATION,
        )
        store.putKey(row.id, given.first { it.id == keyId })
        info?.batteryPercent?.let { registry.updateBatteryLevel(row.id, it) }
        store.putFirmware(row.id, info?.firmware)
        onStep(FitbitOnboardStep.ASSOCIATING)
        val associated = try {
            pairing.associateCompanion(device.address, displayName, CompanionFilter.BLE)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
        FitbitLog.log("paired, associated: $associated")
        return FitbitOnboardOutcome.Succeeded(row, associated)
    }

    private suspend fun bond(address: String) {
        val result = pairing.bond(address)
        FitbitLog.log("bond: $result")
        if (result == WatchBondResult.REFUSED) throw BondRefusedException()
        if (result == WatchBondResult.UNREACHABLE) throw FitbitException("Android could not begin to pair")
    }

    private companion object {
        /** In seconds, as long as Android's own request is waited for: its wearer has to accept it. */
        const val BOND_WINDOW = 90
    }

    private class BondRefusedException : FitbitException("Android's pairing was not completed")

    private fun Exception.asFailure(): FitbitOnboardFailure = when (this) {
        is BondRefusedException -> FitbitOnboardFailure.BOND_REFUSED
        is RadioLeaseBusyException -> FitbitOnboardFailure.BUSY
        is FitbitKeyRefusedException -> FitbitOnboardFailure.KEY_REFUSED
        is FitbitNoKeyException -> if (keyId == null) FitbitOnboardFailure.NOT_SET_UP else FitbitOnboardFailure.OTHER_KEY
        else -> FitbitOnboardFailure.UNREACHABLE
    }
}
