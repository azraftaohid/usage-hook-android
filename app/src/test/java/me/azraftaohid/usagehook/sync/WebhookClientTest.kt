package me.azraftaohid.usagehook.sync

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.usagehook.data.CustomHeader
import me.azraftaohid.usagehook.data.SyncTrigger
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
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
    fun `SyncPayload and TestPayload serialize exact contract fields`() {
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
        assertEquals("sync-uuid-1", syncObj["syncId"]?.jsonPrimitive?.content)
        assertEquals("MANUAL", syncObj["trigger"]?.jsonPrimitive?.content)
        assertEquals("America/Los_Angeles", syncObj["timezone"]?.jsonPrimitive?.content)
        assertTrue(syncObj["sentAt"]?.jsonPrimitive?.content.orEmpty().contains("-08:00"))
        assertEquals(1, syncObj["days"]?.jsonArray?.size)

        val testPayload = TestPayload(
            syncId = "sync-uuid-2",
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
    fun `transmits required headers, custom headers, and JSON body on 200 and 204`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
            server.enqueue(MockResponse().setResponseCode(204))

            val client = WebhookClient(appVersion = "1.0.0")
            val url = server.url("/ingest/usage").toString()
            val body = """{"event":"usage_hook.test"}"""
            val headers = listOf(
                CustomHeader("X-API-Key", "secret-key-123"),
                CustomHeader("X-Tenant", "homelab")
            )

            val res200 = client.postJson(
                url = url,
                allowInsecureHttp = true,
                deliveryId = "delivery-001",
                customHeaders = headers,
                jsonBody = body
            )
            assertTrue(res200 is WebhookDeliveryResult.Success)
            assertEquals(200, (res200 as WebhookDeliveryResult.Success).httpCode)

            val req1 = server.takeRequest()
            assertEquals("POST", req1.method)
            assertEquals("application/json; charset=utf-8", req1.getHeader("Content-Type"))
            assertEquals("application/json", req1.getHeader("Accept"))
            assertEquals("UsageHook/1.0.0", req1.getHeader("User-Agent"))
            assertEquals("delivery-001", req1.getHeader(WebhookClient.DELIVERY_ID_HEADER))
            assertEquals("secret-key-123", req1.getHeader("X-API-Key"))
            assertEquals("homelab", req1.getHeader("X-Tenant"))
            assertEquals(body, req1.body.readUtf8())

            val res204 = client.postJson(
                url = url,
                allowInsecureHttp = true,
                deliveryId = "delivery-002",
                customHeaders = headers,
                jsonBody = body
            )
            assertTrue(res204 is WebhookDeliveryResult.Success)
            assertEquals(204, (res204 as WebhookDeliveryResult.Success).httpCode)
        } finally {
            server.shutdown()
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
            originServer.enqueue(MockResponse().setResponseCode(301).addHeader("Location", targetUrl))
            originServer.enqueue(MockResponse().setResponseCode(302).addHeader("Location", targetUrl))

            val client = WebhookClient(appVersion = "1.0.0")
            val headers = listOf(CustomHeader("X-API-Key", "super-secret-key"))

            val res301 = client.postJson(
                url = originServer.url("/hook").toString(),
                allowInsecureHttp = true,
                deliveryId = "deliv-301",
                customHeaders = headers,
                jsonBody = "{}"
            )
            assertTrue(res301 is WebhookDeliveryResult.PermanentFailure)
            assertEquals(301, (res301 as WebhookDeliveryResult.PermanentFailure).httpCode)
            assertTrue(res301.summary.contains("redirect", ignoreCase = true))

            val res302 = client.postJson(
                url = originServer.url("/hook").toString(),
                allowInsecureHttp = true,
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
            originServer.shutdown()
            targetServer.shutdown()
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
                server.enqueue(MockResponse().setResponseCode(permCode).setBody("rejected $permCode"))
                val result = client.postJson(
                    url = url,
                    allowInsecureHttp = true,
                    deliveryId = "id-$permCode",
                    customHeaders = emptyList(),
                    jsonBody = "{}"
                )
                assertTrue("Expected PermanentFailure for $permCode", result is WebhookDeliveryResult.PermanentFailure)
                assertEquals(permCode, (result as WebhookDeliveryResult.PermanentFailure).httpCode)
            }

            for (retryCode in listOf(408, 429, 500, 503)) {
                val response = MockResponse().setResponseCode(retryCode).setBody("temporary $retryCode")
                if (retryCode == 408) {
                    // Prevent OkHttp's internal RetryAndFollowUpInterceptor from auto-retrying 408 once
                    response.addHeader("Retry-After", "5")
                }
                server.enqueue(response)
                val result = client.postJson(
                    url = url,
                    allowInsecureHttp = true,
                    deliveryId = "id-$retryCode",
                    customHeaders = emptyList(),
                    jsonBody = "{}"
                )
                assertTrue("Expected RetryableFailure for $retryCode", result is WebhookDeliveryResult.RetryableFailure)
                assertEquals(retryCode, (result as WebhookDeliveryResult.RetryableFailure).httpCode)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `returns RetryableFailure on socket timeout and connection refused`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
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
                allowInsecureHttp = true,
                deliveryId = "id-timeout",
                customHeaders = emptyList(),
                jsonBody = "{}"
            )
            assertTrue(timeoutResult is WebhookDeliveryResult.RetryableFailure)
        } finally {
            server.shutdown()
        }

        // Bind an ephemeral port and close immediately to reliably trigger connection refused
        val closedPort = ServerSocket(0).use { it.localPort }
        val client = WebhookClient(appVersion = "1.0.0")
        val refusedResult = client.postJson(
            url = "http://127.0.0.1:$closedPort/hook",
            allowInsecureHttp = true,
            deliveryId = "id-refused",
            customHeaders = emptyList(),
            jsonBody = "{}"
        )
        assertTrue(refusedResult is WebhookDeliveryResult.RetryableFailure)
    }

    @Test
    fun `scrubs echoed webhook URL and path-query secrets and truncates error snippets to 256 chars`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val secretPath = "/ingest/secret-hook-path"
            val secretQuery = "token=topsecret99"
            val url = server.url("$secretPath?$secretQuery").toString()
            val longEcho = "Backend failed calling $url and path $secretPath?$secretQuery detail: " + "z".repeat(400)

            server.enqueue(MockResponse().setResponseCode(500).setBody(longEcho))

            val client = WebhookClient(appVersion = "1.0.0")
            val result = client.postJson(
                url = url,
                allowInsecureHttp = true,
                deliveryId = "id-scrub",
                customHeaders = emptyList(),
                jsonBody = "{}"
            )

            assertTrue(result is WebhookDeliveryResult.RetryableFailure)
            val summary = (result as WebhookDeliveryResult.RetryableFailure).summary
            assertTrue("Summary length ${summary.length} exceeded 256", summary.length <= WebhookClient.MAX_ERROR_SNIPPET_LENGTH)
            assertFalse(summary.contains("secret-hook-path"))
            assertFalse(summary.contains("topsecret99"))
            assertTrue(summary.contains("[redacted-url]"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `default OkHttpClient disables redirects, configures exact timeouts, and blocks http when allowInsecureHttp is false`() = runTest {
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
            val webhookClient = WebhookClient(okHttpClient = client, appVersion = "1.0.0")
            val result = webhookClient.postJson(
                url = server.url("/hook").toString(),
                allowInsecureHttp = false,
                deliveryId = "id-http-blocked",
                customHeaders = emptyList(),
                jsonBody = "{}"
            )
            assertTrue(result is WebhookDeliveryResult.PermanentFailure)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }
}
