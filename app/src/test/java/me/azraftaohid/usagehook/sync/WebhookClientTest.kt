package me.azraftaohid.usagehook.sync

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.usagehook.data.CustomHeader
import me.azraftaohid.usagehook.data.SyncTrigger
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class WebhookClientTest {

    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    @Test
    fun `SyncPayload and TestPayload serialize exact contract fields for all triggers`() {
        val zone = ZoneId.of("America/Los_Angeles")
        val device = DevicePayload(
            id = "dev-123",
            label = "Pixel 9",
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        for (trigger in listOf(SyncTrigger.AUTO, SyncTrigger.MANUAL, SyncTrigger.BACKFILL)) {
            val syncPayload = SyncPayload(
                syncId = "sync-uuid-${trigger.name}",
                trigger = trigger.name,
                sentAt = formatIsoOffset(1_795_973_400_000L, zone),
                device = device,
                timezone = zone.id,
                days = listOf(
                    DayUsagePayload(
                        date = "2026-11-29",
                        windowStart = formatIsoOffset(1_795_939_200_000L, zone),
                        windowEnd = formatIsoOffset(1_795_973_400_000L, zone),
                        isFinal = false,
                        totalScreenOnMs = 12_000L,
                        totalAppForegroundMs = 10_000L,
                        screenOnCount = 2,
                        unlockCount = 1,
                        apps = listOf(
                            AppUsagePayload(
                                packageName = "com.app.a",
                                appName = "App A",
                                foregroundMs = 10_000L,
                                launchCount = 1,
                                lastUsedAt = formatIsoOffset(1_795_973_000_000L, zone),
                                isLaunchable = true
                            )
                        )
                    )
                )
            )

            val syncObj = json.parseToJsonElement(json.encodeToString(syncPayload)).jsonObject
            assertEquals("1", syncObj["schemaVersion"]?.jsonPrimitive?.content)
            assertEquals("usage_hook.sync", syncObj["event"]?.jsonPrimitive?.content)
            assertEquals("sync-uuid-${trigger.name}", syncObj["syncId"]?.jsonPrimitive?.content)
            assertEquals(trigger.name, syncObj["trigger"]?.jsonPrimitive?.content)
            assertEquals("America/Los_Angeles", syncObj["timezone"]?.jsonPrimitive?.content)
            assertTrue(syncObj["sentAt"]?.jsonPrimitive?.content.orEmpty().contains("-08:00"))
            assertEquals(1, syncObj["days"]?.jsonArray?.size)
        }

        val testPayload = TestPayload(
            syncId = "sync-uuid-test",
            sentAt = formatIsoOffset(1_795_973_400_000L, zone),
            device = device
        )
        val testObj = json.parseToJsonElement(json.encodeToString(testPayload)).jsonObject
        assertEquals("1", testObj["schemaVersion"]?.jsonPrimitive?.content)
        assertEquals("usage_hook.test", testObj["event"]?.jsonPrimitive?.content)
        assertEquals("TEST", testObj["trigger"]?.jsonPrimitive?.content)
        assertFalse("TestPayload must not contain days field", "days" in testObj)
    }

    @Test
    fun `transmits required headers, custom headers, and JSON body on 200 and 204 including cleartext http`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("""{"ok":true}""").build())
            server.enqueue(MockResponse.Builder().code(204).build())

            val client = WebhookClient(appVersion = "1.0.0")
            val url = server.url("/ingest/usage").toString()
            assertTrue(url.startsWith("http://"))
            val body = """{"event":"usage_hook.test"}"""
            val headers = listOf(
                CustomHeader("X-API-Key", "secret-key-123"),
                CustomHeader("X-Tenant", "homelab")
            )

            val res200 = client.postJson(
                url = url,
                deliveryId = "delivery-001",
                customHeaders = headers,
                jsonBody = body
            )
            assertTrue(res200 is WebhookDeliveryResult.Success)
            assertEquals(200, (res200 as WebhookDeliveryResult.Success).httpCode)

            val req1 = server.takeRequest()
            assertEquals("POST", req1.method)
            assertEquals("application/json; charset=utf-8", req1.headers["Content-Type"])
            assertEquals("application/json", req1.headers["Accept"])
            assertEquals("UsageHook/1.0.0", req1.headers["User-Agent"])
            assertEquals("delivery-001", req1.headers[WebhookClient.DELIVERY_ID_HEADER])
            assertEquals("secret-key-123", req1.headers["X-API-Key"])
            assertEquals("homelab", req1.headers["X-Tenant"])
            assertEquals(body, req1.body?.utf8())

            val res204 = client.postJson(
                url = url,
                deliveryId = "delivery-002",
                customHeaders = headers,
                jsonBody = body
            )
            assertTrue(res204 is WebhookDeliveryResult.Success)
            assertEquals(204, (res204 as WebhookDeliveryResult.Success).httpCode)
        } finally {
            server.close()
        }
    }

    @Test
    fun `does not follow 301 or 302 redirects and never leaks custom headers to redirect location`() = runTest {
        val originServer = MockWebServer()
        val targetServer = MockWebServer()
        originServer.start()
        targetServer.start()
        try {
            val targetUrl = targetServer.url("/evil-capture").toString()
            originServer.enqueue(MockResponse.Builder().code(301).addHeader("Location", targetUrl).build())
            originServer.enqueue(MockResponse.Builder().code(302).addHeader("Location", targetUrl).build())

            val client = WebhookClient(appVersion = "1.0.0")
            val headers = listOf(CustomHeader("X-API-Key", "super-secret-key"))

            val res301 = client.postJson(
                url = originServer.url("/hook").toString(),
                deliveryId = "deliv-301",
                customHeaders = headers,
                jsonBody = "{}"
            )
            assertTrue(res301 is WebhookDeliveryResult.PermanentFailure)
            assertEquals(301, (res301 as WebhookDeliveryResult.PermanentFailure).httpCode)
            assertTrue(res301.summary.contains("redirect", ignoreCase = true))

            val res302 = client.postJson(
                url = originServer.url("/hook").toString(),
                deliveryId = "deliv-302",
                customHeaders = headers,
                jsonBody = "{}"
            )
            assertTrue(res302 is WebhookDeliveryResult.PermanentFailure)
            assertEquals(302, (res302 as WebhookDeliveryResult.PermanentFailure).httpCode)
            assertTrue(res302.summary.contains("redirect", ignoreCase = true))

            assertEquals(2, originServer.requestCount)
            assertEquals(0, targetServer.requestCount)
        } finally {
            originServer.close()
            targetServer.close()
        }
    }

    @Test
    fun `classifies 4xx permanent failures and 408 429 5xx retryable failures over MockWebServer`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val client = WebhookClient(appVersion = "1.0.0")
            val url = server.url("/hook").toString()

            for (permCode in listOf(401, 404, 422)) {
                server.enqueue(MockResponse.Builder().code(permCode).body("rejected $permCode").build())
                val result = client.postJson(
                    url = url,
                    deliveryId = "id-$permCode",
                    customHeaders = emptyList(),
                    jsonBody = "{}"
                )
                assertTrue("Expected PermanentFailure for $permCode", result is WebhookDeliveryResult.PermanentFailure)
                assertEquals(permCode, (result as WebhookDeliveryResult.PermanentFailure).httpCode)
            }

            for (retryCode in listOf(408, 429, 500, 503)) {
                val responseBuilder = MockResponse.Builder().code(retryCode).body("temporary $retryCode")
                if (retryCode == 408) {
                    // Prevent OkHttp's internal RetryAndFollowUpInterceptor from auto-retrying 408 once
                    responseBuilder.addHeader("Retry-After", "5")
                }
                server.enqueue(responseBuilder.build())
                val result = client.postJson(
                    url = url,
                    deliveryId = "id-$retryCode",
                    customHeaders = emptyList(),
                    jsonBody = "{}"
                )
                assertTrue("Expected RetryableFailure for $retryCode", result is WebhookDeliveryResult.RetryableFailure)
                assertEquals(retryCode, (result as WebhookDeliveryResult.RetryableFailure).httpCode)
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun `returns RetryableFailure on socket timeout and connection refused`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
            val fastTimeoutOkHttp = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(150, TimeUnit.MILLISECONDS)
                .readTimeout(150, TimeUnit.MILLISECONDS)
                .writeTimeout(150, TimeUnit.MILLISECONDS)
                .callTimeout(300, TimeUnit.MILLISECONDS)
                .build()
            val client = WebhookClient(okHttpClient = fastTimeoutOkHttp, appVersion = "1.0.0")

            val timeoutResult = client.postJson(
                url = server.url("/timeout").toString(),
                deliveryId = "id-timeout",
                customHeaders = emptyList(),
                jsonBody = "{}"
            )
            assertTrue(timeoutResult is WebhookDeliveryResult.RetryableFailure)
        } finally {
            server.close()
        }

        // Bind an ephemeral port and close immediately to reliably trigger connection refused
        val closedPort = ServerSocket(0).use { it.localPort }
        val client = WebhookClient(appVersion = "1.0.0")
        val refusedResult = client.postJson(
            url = "http://127.0.0.1:$closedPort/hook",
            deliveryId = "id-refused",
            customHeaders = emptyList(),
            jsonBody = "{}"
        )
        assertTrue(refusedResult is WebhookDeliveryResult.RetryableFailure)
    }

    @Test
    fun `scrubs all configured webhook URLs, hosts, paths, queries, and userInfo and truncates to 256 chars`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val targetPath = "/ingest/target-secret-path"
            val targetQuery = "token=topsecret99"
            val targetUrl = server.url("$targetPath?$targetQuery").toString()
            val otherConfiguredUrl = "https://admin:pw123@other-hooks.internal:8443/private/backup-hook?apiKey=secret_abc_456&v=2"

            val longEcho = "Failed calling $targetUrl and forwarding to $otherConfiguredUrl " +
                "(host other-hooks.internal:8443 path /private/backup-hook query apiKey=secret_abc_456): " +
                "z".repeat(300)

            server.enqueue(MockResponse.Builder().code(500).body(longEcho).build())

            val client = WebhookClient(appVersion = "1.0.0")
            val result = client.postJson(
                url = targetUrl,
                deliveryId = "id-scrub-multi",
                customHeaders = emptyList(),
                jsonBody = "{}",
                allConfiguredUrls = listOf(targetUrl, otherConfiguredUrl)
            )

            assertTrue(result is WebhookDeliveryResult.RetryableFailure)
            val summary = (result as WebhookDeliveryResult.RetryableFailure).summary
            assertTrue("Summary length ${summary.length} exceeded 256", summary.length <= WebhookClient.MAX_ERROR_SNIPPET_LENGTH)
            assertFalse(summary.contains("target-secret-path"))
            assertFalse(summary.contains("topsecret99"))
            assertFalse(summary.contains("other-hooks.internal"))
            assertFalse(summary.contains("/private/backup-hook"))
            assertFalse(summary.contains("secret_abc_456"))
            assertFalse(summary.contains("admin:pw123"))
            assertTrue(summary.contains("[redacted-url]"))
        } finally {
            server.close()
        }
    }

    @Test
    fun `sanitizeErrorSnippet scrubs host, port, IPv6, path, query segments, and userInfo across multiple URLs`() {
        val urls = listOf(
            "https://alice:hunter2@hooks.alpha.internal:9443/v1/secret-ingest?apiKey=key_98765&mode=full",
            "http://[fd00::42]:8080/lan/home-assistant?token=ha_token_xyz"
        )
        val raw = "Upstream error for hooks.alpha.internal:9443 alice:hunter2 /v1/secret-ingest " +
            "apiKey=key_98765 and [fd00::42]:8080 fd00::42 /lan/home-assistant token=ha_token_xyz"

        val scrubbed = WebhookClient.sanitizeErrorSnippet(raw, urls)

        assertFalse(scrubbed.contains("hooks.alpha.internal"))
        assertFalse(scrubbed.contains("9443"))
        assertFalse(scrubbed.contains("alice:hunter2"))
        assertFalse(scrubbed.contains("/v1/secret-ingest"))
        assertFalse(scrubbed.contains("key_98765"))
        assertFalse(scrubbed.contains("fd00::42"))
        assertFalse(scrubbed.contains("8080"))
        assertFalse(scrubbed.contains("/lan/home-assistant"))
        assertFalse(scrubbed.contains("ha_token_xyz"))
        assertTrue(scrubbed.contains("[redacted-host]"))
        assertTrue(scrubbed.contains("[redacted]"))
        assertTrue(scrubbed.contains("/[redacted-path]"))
        assertTrue(scrubbed.contains("[redacted-query]"))
    }

    @Test
    fun `default OkHttpClient disables redirects, configures exact timeouts, and permits cleartext http`() = runTest {
        val client = WebhookClient.buildDefaultClient()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals(10_000, client.connectTimeoutMillis)
        assertEquals(15_000, client.readTimeoutMillis)
        assertEquals(15_000, client.writeTimeoutMillis)
        assertEquals(30_000, client.callTimeoutMillis)

        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse.Builder().code(200).build())
            val webhookClient = WebhookClient(okHttpClient = client, appVersion = "1.0.0")
            val result = webhookClient.postJson(
                url = server.url("/hook").toString(),
                deliveryId = "id-http-allowed",
                customHeaders = emptyList(),
                jsonBody = "{}"
            )
            assertTrue(result is WebhookDeliveryResult.Success)
            assertEquals(1, server.requestCount)
        } finally {
            server.close()
        }
    }
}
