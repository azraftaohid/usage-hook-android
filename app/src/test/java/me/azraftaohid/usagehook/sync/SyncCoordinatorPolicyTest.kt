package me.azraftaohid.usagehook.sync

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SyncCoordinatorPolicyTest {

    @Test
    fun `first run syncs today only`() {
        val today = LocalDate.of(2026, 11, 29)
        val dates = SyncCoordinator.computeCandidateDates(
            trigger = SyncTrigger.MANUAL,
            lastFinalizedDate = null,
            earliestRetainedDate = LocalDate.of(2026, 11, 22),
            today = today
        )
        assertEquals(listOf(today), dates)
    }

    @Test
    fun `normal run includes unfinalized past days capped by earliestRetainedDate plus today`() {
        val today = LocalDate.of(2026, 11, 29)
        val dates = SyncCoordinator.computeCandidateDates(
            trigger = SyncTrigger.SCHEDULED,
            lastFinalizedDate = LocalDate.of(2026, 11, 20),
            earliestRetainedDate = LocalDate.of(2026, 11, 26),
            today = today
        )
        assertEquals(
            listOf(
                LocalDate.of(2026, 11, 26),
                LocalDate.of(2026, 11, 27),
                LocalDate.of(2026, 11, 28),
                LocalDate.of(2026, 11, 29)
            ),
            dates
        )
    }

    @Test
    fun `zero-overwrite filter skips past days without observed data but keeps today`() {
        val snapshots = listOf(
            DailyUsageSnapshot(
                date = "2026-11-27",
                timezone = "UTC",
                windowStartMs = 0L,
                windowEndMs = 86_400_000L,
                isFinal = true,
                totalScreenOnMs = 0L,
                totalAppForegroundMs = 0L,
                screenOnCount = 0,
                unlockCount = 0,
                hadObservedData = false,
                apps = emptyList()
            ),
            DailyUsageSnapshot(
                date = "2026-11-28",
                timezone = "UTC",
                windowStartMs = 86_400_000L,
                windowEndMs = 172_800_000L,
                isFinal = true,
                totalScreenOnMs = 10_000L,
                totalAppForegroundMs = 5_000L,
                screenOnCount = 1,
                unlockCount = 1,
                hadObservedData = true,
                apps = emptyList()
            ),
            DailyUsageSnapshot(
                date = "2026-11-29",
                timezone = "UTC",
                windowStartMs = 172_800_000L,
                windowEndMs = 173_000_000L,
                isFinal = false,
                totalScreenOnMs = 0L,
                totalAppForegroundMs = 0L,
                screenOnCount = 0,
                unlockCount = 0,
                hadObservedData = false,
                apps = emptyList()
            )
        )

        val filtered = SyncCoordinator.filterSnapshotsForDelivery(snapshots, todayIso = "2026-11-29")
        assertEquals(listOf("2026-11-28", "2026-11-29"), filtered.map { it.date })
    }

    @Test
    fun `schemaVersion 1 SyncPayload and TestPayload serialize exact contract fields`() {
        val json = Json { encodeDefaults = true }
        val zone = ZoneId.of("America/Los_Angeles")
        val device = DevicePayload(
            id = "dev-123",
            label = "Pixel 9",
            androidSdk = 36,
            appVersion = "1.0.0"
        )
        val syncPayload = SyncPayload(
            syncId = "sync-uuid-1",
            trigger = SyncTrigger.MANUAL.name,
            sentAt = formatIsoOffset(1_795_973_400_000L, zone),
            device = device,
            timezone = zone.id,
            days = emptyList()
        )
        val syncObj = json.parseToJsonElement(json.encodeToString(syncPayload)).jsonObject
        assertEquals("1", syncObj["schemaVersion"]?.jsonPrimitive?.content)
        assertEquals("usage_hook.sync", syncObj["event"]?.jsonPrimitive?.content)
        assertEquals("sync-uuid-1", syncObj["syncId"]?.jsonPrimitive?.content)
        assertEquals("MANUAL", syncObj["trigger"]?.jsonPrimitive?.content)
        assertEquals("America/Los_Angeles", syncObj["timezone"]?.jsonPrimitive?.content)
        assertTrue(syncObj["sentAt"]?.jsonPrimitive?.content.orEmpty().contains("-08:00"))

        val testPayload = TestPayload(
            syncId = "sync-uuid-2",
            sentAt = formatIsoOffset(1_795_973_400_000L, zone),
            device = device
        )
        val testObj = json.parseToJsonElement(json.encodeToString(testPayload)).jsonObject
        assertEquals("1", testObj["schemaVersion"]?.jsonPrimitive?.content)
        assertEquals("usage_hook.test", testObj["event"]?.jsonPrimitive?.content)
        assertEquals("TEST", testObj["trigger"]?.jsonPrimitive?.content)
    }
}
