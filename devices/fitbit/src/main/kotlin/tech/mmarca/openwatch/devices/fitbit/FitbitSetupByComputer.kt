package tech.mmarca.openwatch.devices.fitbit

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/** Where a setup a computer started stands. The names are what the computer reads: do not rename them. */
enum class FitbitSetupStep {
    IDLE,

    /** The tracker hands over its request. */
    READING,

    /** The request is there for the computer, and its answer is awaited. */
    WAITING,

    /** The answer is written to the tracker, and the tracker asked whether it measures. */
    WRITING,
    DONE,

    /** The tracker took the answer, and is still in its setup. */
    STILL_WAITING,
    FAILED,
}

/** What became of a computer's wish to start. The names are what the computer reads: do not rename them. */
enum class FitbitSetupStart {
    STARTED,

    /** One is under way already. */
    BUSY,

    /** No tracker is still to be set up; or, when any would do, none is added. */
    NO_TRACKER,

    /** More than one tracker it could be. */
    SEVERAL,
}

/**
 * [FitbitSetup] with a computer to carry the two files, so nobody picks any: a computer connected
 * over adb starts it, takes the request, has it answered and brings the answer
 * ([FitbitSetupProvider]). The files are the app's own, there from the request to the answer.
 */
@Singleton
class FitbitSetupByComputer(
    private val setup: FitbitSetup,
    private val registry: DeviceRegistry,
    private val store: FitbitStore,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val folder: File,
) {
    @Inject
    constructor(
        setup: FitbitSetup,
        registry: DeviceRegistry,
        store: FitbitStore,
        dispatchers: DispatcherProvider,
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
    ) : this(setup, registry, store, dispatchers, scope, File(context.noBackupFilesDir, FOLDER))

    private val _step = MutableStateFlow(FitbitSetupStep.IDLE)
    val step: StateFlow<FitbitSetupStep> = _step.asStateFlow()

    private var answered = CompletableDeferred<ByteArray>()

    /**
     * Begins with the one tracker still to be set up; or, with [again], with the one tracker added,
     * set up or not, which sets its clock, as each sync of its vendor's app does.
     */
    @Synchronized
    fun start(again: Boolean): FitbitSetupStart {
        if (_step.value in UNDER_WAY) return FitbitSetupStart.BUSY
        val trackers = registry.devices.filter { it.integration == FitbitTrackers.INTEGRATION && it.enabled && (again || store.isUnmeasured(it.id)) }
        val device = trackers.firstOrNull() ?: return FitbitSetupStart.NO_TRACKER
        if (trackers.size > 1) return FitbitSetupStart.SEVERAL
        _step.value = FitbitSetupStep.READING
        answered = CompletableDeferred()
        scope.launch { _step.value = run(device, answered) }
        return FitbitSetupStart.STARTED
    }

    /** What the tracker has for its vendor's servers, while it waits for their answer. */
    fun request(): File? = File(folder, REQUEST).takeIf { _step.value == FitbitSetupStep.WAITING }

    /** Where the answer goes, while it is awaited. */
    fun answer(): File? = File(folder, ANSWER).takeIf { _step.value == FitbitSetupStep.WAITING }

    /** Takes the answer the computer wrote. False, and it may be written again, when it is not the one of [sha256]. */
    fun take(sha256: String): Boolean {
        val bytes = answer()?.takeIf { it.length() in 1..MAX_BYTES }?.let { runCatching { it.readBytes() }.getOrNull() } ?: return false
        if (!MessageDigest.getInstance("SHA-256").digest(bytes).toHexString().equals(sha256, ignoreCase = true)) return false
        return answered.complete(bytes)
    }

    private suspend fun run(device: BleSensorDevice, answered: CompletableDeferred<ByteArray>): FitbitSetupStep = try {
        val request = setup.request(device)
        withContext(dispatchers.io) {
            folder.mkdirs()
            File(folder, REQUEST).writeBytes(request)
        }
        _step.value = FitbitSetupStep.WAITING
        val answer = withTimeoutOrNull(PATIENCE) { answered.await() }
        if (answer == null) {
            FitbitLog.log("setup: no answer came")
            FitbitSetupStep.FAILED
        } else {
            _step.value = FitbitSetupStep.WRITING
            if (setup.finish(device, answer)) FitbitSetupStep.DONE else FitbitSetupStep.STILL_WAITING
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        FitbitLog.log("setup: ${error::class.simpleName}")
        FitbitSetupStep.FAILED
    } finally {
        folder.deleteRecursively()
    }

    private companion object {
        const val FOLDER = "fitbit-setup"
        const val REQUEST = "request"
        const val ANSWER = "answer"

        /** Far more than an answer is. */
        const val MAX_BYTES = 8L shl 20
        val PATIENCE = 5.minutes
        val UNDER_WAY = setOf(FitbitSetupStep.READING, FitbitSetupStep.WAITING, FitbitSetupStep.WRITING)
    }
}
