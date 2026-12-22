package tech.mmarca.openwatch.devices.huawei

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import tech.mmarca.openwatch.core.performance.ApplicationScope
import tech.mmarca.openwatch.core.performance.DispatcherProvider
import tech.mmarca.openwatch.core.performance.runSuspendCatching
import tech.mmarca.openwatch.domain.model.BleSensorDevice

/**
 * The satellite data a watch's GPS asks for, served from the package kept ([HuaweiEphemerisStore])
 * where the wearer switched it on ([HuaweiStore.sendsEphemeris]): as the vendor's app does
 * ([HuaweiEphemeris]), each kind the watch names and the package holds in the version it wants,
 * file by file. A watch that asks is noted either way, with the kind it wants where it said, so the
 * panel can show the switch and what to bring. A package older than [MAX_AGE] is not sent: the
 * watch does not check what it gets.
 */
@Singleton
class HuaweiEphemerisRelay(
    private val store: HuaweiStore,
    private val packages: HuaweiEphemerisStore,
    private val bridge: HuaweiBridgeSatellites,
    private val scope: CoroutineScope,
    private val dispatchers: DispatcherProvider,
    private val now: () -> Long,
) : HuaweiBandListener {

    @Inject
    constructor(
        store: HuaweiStore,
        packages: HuaweiEphemerisStore,
        bridge: HuaweiBridgeSatellites,
        @ApplicationScope scope: CoroutineScope,
        dispatchers: DispatcherProvider,
    ) : this(store, packages, bridge, scope, dispatchers, System::currentTimeMillis)

    private val log = HuaweiLog

    /** The transfer under way on each link: the package, the kind asked for, the watch's terms, the file being sent. */
    private class Transfer(val pack: HuaweiEphemerisPackage, val entry: HuaweiEphemerisPackage.Entry, val version: Int) {
        var terms: HuaweiEphemeris.Terms? = null
        var file: Pair<String, ByteArray>? = null
        var sent = 0
    }

    private val transfers = ConcurrentHashMap<HuaweiLink, Transfer>()

    override fun handles(packet: HuaweiPacket): Boolean =
        packet.isOf(HuaweiEphemeris.SERVICE, HuaweiEphemeris.OPERATION) || packet.serviceId == HuaweiEphemeris.FILES

    override suspend fun handle(device: BleSensorDevice, link: HuaweiLink, packet: HuaweiPacket) {
        if (packet.serviceId == HuaweiEphemeris.SERVICE) asked(device, link, packet.tlv()) else transfer(device, link, packet)
    }

    private fun asked(device: BleSensorDevice, link: HuaweiLink, body: HuaweiTlv) {
        if (HuaweiEphemeris.operation(body) != HuaweiEphemeris.DOWNLOAD) return
        transfers.remove(link)
        val previous = store.ephemerisAsked(device.id)?.second
        store.putEphemerisAsked(device.id, now(), previous)
        if (!store.sendsEphemeris(device.id)) return log.log("aGPS: the watch asks for satellite data; not sent, switched off")
        val pack = packages.read()?.takeIf { fresh(it.madeAtMillis, MAX_AGE) }
        if (pack == null && !bridge.installed()) {
            // The vendor's app is silent where it has nothing: so is the phone.
            return log.log("aGPS: the watch asks for satellite data; no fresh package kept and no OpenBridge")
        }
        scope.launch(dispatchers.io) {
            // OpenBridge may download first: it is asked at once, while the watch says what it wants.
            val fromBridge = async { if (bridge.installed()) bridge.agnss() else HuaweiBridgeAgnss.Missing }
            runSuspendCatching {
                link.send(HuaweiEphemeris.SERVICE, HuaweiEphemeris.OPERATION, HuaweiEphemeris.answer(HuaweiEphemeris.OK))
                val (tag, version) = HuaweiEphemeris.wanted(link.request(HuaweiEphemeris.SERVICE, HuaweiEphemeris.CONSULT, HuaweiEphemeris.consult()).tlv())
                    ?: return@runSuspendCatching log.log("aGPS: the watch did not say what it wants")
                store.putEphemerisAsked(device.id, now(), "$tag v$version")
                val chosen = pack?.entry(tag)?.takeIf { it.version == version }?.let { pack to it }
                    ?: bridgePackage(tag, version, fromBridge.await())
                if (chosen == null) {
                    log.log("aGPS: the watch wants $tag v$version, which nothing kept has")
                    link.request(HuaweiEphemeris.SERVICE, HuaweiEphemeris.STATUS, HuaweiEphemeris.status(HuaweiEphemeris.NONE))
                    return@runSuspendCatching
                }
                val (source, entry) = chosen
                transfers[link] = Transfer(source, entry, version)
                log.log("aGPS: the watch wants $tag v$version: ${entry.files.size} file(s) ready")
                link.request(HuaweiEphemeris.SERVICE, HuaweiEphemeris.STATUS, HuaweiEphemeris.status(HuaweiEphemeris.READY))
            }.onFailure { log.log("aGPS: not offered: ${it::class.simpleName}") }
            fromBridge.cancel()
        }
    }

    /**
     * OpenBridge's file as a package for [tag], where the watch asks for the broadcast kind in the
     * version it is made for ([BRIDGE_TAG], [BRIDGE_VERSION]) and the file is fresh; the outcome is
     * noted for the panel either way.
     */
    private fun bridgePackage(tag: String, version: Int, answer: HuaweiBridgeAgnss): Pair<HuaweiEphemerisPackage, HuaweiEphemerisPackage.Entry>? {
        if (answer is HuaweiBridgeAgnss.Missing) return null
        packages.noteBridge(answer, now())
        if (!tag.endsWith(BRIDGE_TAG) || version != BRIDGE_VERSION) return null
        if (answer !is HuaweiBridgeAgnss.Ready) {
            log.log("aGPS: OpenBridge gave nothing (${answer::class.simpleName})")
            return null
        }
        if (!fresh(answer.madeAtMillis, BRIDGE_MAX_AGE)) return null
        val entry = HuaweiEphemerisPackage.Entry(version, BRIDGE_FOLDER, listOf(BRIDGE_FILE))
        val pack = HuaweiEphemerisPackage(answer.madeAtMillis, mapOf(tag to entry), mapOf("$BRIDGE_FOLDER/$BRIDGE_FILE" to answer.file))
        log.log("aGPS: OpenBridge's file, ${answer.file.size} byte(s)")
        return pack to entry
    }

    private fun fresh(madeAtMillis: Long, maxAge: Duration): Boolean {
        val age = now() - madeAtMillis
        return age >= 0 && age <= maxAge.toMillis()
    }

    private suspend fun transfer(device: BleSensorDevice, link: HuaweiLink, packet: HuaweiPacket) {
        val transfer = transfers[link] ?: return
        if (packet.commandId == HuaweiEphemeris.UNIT) {
            // The watch's word on the units it took: raw like them, a status where something went wrong.
            val code = runCatching { HuaweiTlv.parse(link.openRaw(packet.body)).int(0x7F) }.getOrNull()
            if (code != null && code != HuaweiEphemeris.OK) end(link, "the watch refused a part ($code)")
            return
        }
        val body = packet.tlv()
        when (packet.commandId) {
            HuaweiEphemeris.LIST -> {
                val named = body.byte(0x02) == HuaweiEphemeris.NAMED_FILES && transfer.version in KNOWN_VERSIONS
                link.send(HuaweiEphemeris.FILES, HuaweiEphemeris.LIST, if (named) HuaweiEphemeris.fileList(transfer.entry.files) else HuaweiEphemeris.answer(HuaweiEphemeris.REFUSED))
                if (!named) end(link, "the watch asked for files of a kind not known")
            }
            HuaweiEphemeris.TERMS -> {
                val terms = HuaweiEphemeris.terms(body)?.takeIf { it.kind == HuaweiEphemeris.NAMED_FILES } ?: return end(link, "terms not taken")
                transfer.terms = terms
                link.send(HuaweiEphemeris.FILES, HuaweiEphemeris.TERMS, HuaweiEphemeris.answer(HuaweiEphemeris.OK))
            }
            HuaweiEphemeris.FILE_INFO -> {
                val name = body.string(0x01)
                val bytes = name?.takeIf { it in transfer.entry.files }?.let { transfer.pack.file(transfer.entry, it) }
                if (name == null || bytes == null || bytes.isEmpty()) {
                    link.send(HuaweiEphemeris.FILES, HuaweiEphemeris.FILE_INFO, HuaweiEphemeris.answer(HuaweiEphemeris.REFUSED))
                    return end(link, "a file asked for is not in the package")
                }
                transfer.file = name to bytes
                link.send(HuaweiEphemeris.FILES, HuaweiEphemeris.FILE_INFO, HuaweiEphemeris.fileInfo(bytes))
            }
            HuaweiEphemeris.PART -> {
                val (name, bytes) = transfer.file ?: return
                val terms = transfer.terms ?: return
                val offset = body.int(0x02)?.takeIf { it in bytes.indices } ?: return end(link, "a part outside the file")
                if (body.string(0x01) != name) return end(link, "a part of another file")
                link.send(HuaweiEphemeris.FILES, HuaweiEphemeris.PART, HuaweiEphemeris.partAnswer(HuaweiEphemeris.storedName(device.address, name), offset))
                for (unit in HuaweiEphemeris.units(bytes, offset, terms)) link.sendRaw(HuaweiEphemeris.FILES, HuaweiEphemeris.UNIT, unit, link.isSealed)
            }
            HuaweiEphemeris.DONE -> {
                transfer.sent++
                transfer.file = null
                transfer.terms = null
                link.send(HuaweiEphemeris.FILES, HuaweiEphemeris.DONE, HuaweiEphemeris.answer(HuaweiEphemeris.OK))
                log.log("aGPS: file ${transfer.sent} of ${transfer.entry.files.size} sent (result ${body.byte(0x01)})")
                if (transfer.sent >= transfer.entry.files.size) transfers.remove(link)
            }
        }
    }

    private fun end(link: HuaweiLink, why: String) {
        transfers.remove(link)
        log.log("aGPS: stopped: $why")
    }

    private companion object {
        /** The newest a package must be to be sent: the data in it ages by the hour. */
        val MAX_AGE: Duration = Duration.ofHours(2)

        /** OpenBridge's file: the broadcast kind, in the version other tools write it, under the name the watches ask for. */
        const val BRIDGE_TAG = "/HW_AGNSS"
        const val BRIDGE_VERSION = 3
        const val BRIDGE_FOLDER = "openbridge"
        const val BRIDGE_FILE = "HW_AGNSS_RTCM_33"

        /** OpenBridge gives a file again for a quarter of an hour; GLONASS's part of it is good for half an hour. */
        val BRIDGE_MAX_AGE: Duration = Duration.ofMinutes(30)

        /** The versions of the named-files transfer the vendor's app is known to serve. */
        val KNOWN_VERSIONS = 1..3
    }
}
