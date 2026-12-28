package tech.mmarca.openwatch.devices.fitbit

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.Record
import io.mockk.MockKAnswerScope
import io.mockk.coEvery
import io.mockk.mockk
import java.time.Instant
import kotlin.reflect.KClass
import tech.mmarca.openwatch.data.repository.FakeHealthRecordStore
import tech.mmarca.openwatch.data.repository.timeSpan
import tech.mmarca.openwatch.healthconnect.HealthConnectReads

/**
 * Health Connect's reads over what [records] holds, with the grants [granted] says and other apps' data in
 * sight as [seesOthers] says. As the real one it refuses a type without its read grant, and the app's own
 * records of it only without the write grant too.
 */
fun healthReads(records: FakeHealthRecordStore, seesOthers: () -> Boolean = { true }, granted: () -> Set<String>): HealthConnectReads = mockk {
    coEvery { grantedPermissions() } answers { granted() }
    coEvery { readsOtherAppsDataNow() } answers { seesOthers() }
    coEvery { forEachSyncRecordPage(any(), any(), any(), any()) } coAnswers { page(records) { readGrant(it) in granted() } }
    coEvery { forEachOwnRecordPage(any(), any(), any(), any()) } coAnswers {
        page(records) { readGrant(it) in granted() || HealthPermission.getWritePermission(it) in granted() }
    }
}

private suspend fun MockKAnswerScope<Unit, Unit>.page(records: FakeHealthRecordStore, allowed: (KClass<out Record>) -> Boolean) {
    val type = firstArg<KClass<out Record>>()
    val from = secondArg<Instant>()
    val to = thirdArg<Instant>()
    if (!allowed(type)) throw SecurityException("Caller does not have permission to read data for ${type.simpleName}")
    val found = records.stored.values.filter { record ->
        type.isInstance(record) && record.timeSpan()!!.let { it.start < to && it.endInclusive >= from }
    }
    if (found.isNotEmpty()) arg<suspend (List<Record>) -> Unit>(3)(found)
}

private fun readGrant(type: KClass<out Record>): String = HealthPermission.getReadPermission(type)

fun readGrants(vararg types: KClass<out Record>): Set<String> = types.map { HealthPermission.getReadPermission(it) }.toSet()

fun writeGrants(vararg types: KClass<out Record>): Set<String> = types.map { HealthPermission.getWritePermission(it) }.toSet()
