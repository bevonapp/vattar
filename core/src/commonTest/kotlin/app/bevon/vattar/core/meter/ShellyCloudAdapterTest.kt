package app.bevon.vattar.core.meter

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShellyCloudAdapterTest {

    private val validKey = "MWRkOTFkM2E4YmM1ZDY3OGY5MDEyMzQ1Njc4OTBhYmNkZWY"

    @Test
    fun validatesServerUrlAndRejectsNonShellyOrHttpHosts() {
        assertEquals(
            "https://shelly-123-eu.shelly.cloud",
            ShellyCloudAdapter.normalizeAndValidateServerUrl("https://shelly-123-eu.shelly.cloud/")
        )
        assertEquals(
            "https://shelly-42-us.shelly.cloud",
            ShellyCloudAdapter.normalizeAndValidateServerUrl("SHELLY-42-US.SHELLY.CLOUD")
        )
        assertFailsWith<IllegalArgumentException> {
            ShellyCloudAdapter.normalizeAndValidateServerUrl("http://shelly-123-eu.shelly.cloud")
        }
        assertFailsWith<IllegalArgumentException> {
            ShellyCloudAdapter.normalizeAndValidateServerUrl("https://evil.example.com")
        }
        assertFailsWith<IllegalArgumentException> {
            ShellyCloudAdapter.normalizeAndValidateServerUrl("https://shelly-123-eu.shelly.cloud/path?x=1")
        }
        assertFalse(ShellyCloudAdapter.isValidConfiguration("https://shelly-123-eu.shelly.cloud", "short"))
        assertTrue(ShellyCloudAdapter.isValidConfiguration("https://shelly-123-eu.shelly.cloud", validKey))
    }

    @Test
    fun discoversPro3EmAndShem3UsesShowInfoFriendlyNamesAndParses2DHistoryAndSum() = runTest {
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
        var sawShowInfo = false
        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            when {
                path.endsWith("/device/all_status") -> {
                    val bodyText = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                    sawShowInfo = bodyText.contains("show_info=true")
                    respond(
                        content = """
                        {
                          "isok": true,
                          "data": {
                            "devices_status": {
                              "a842e3112233": {
                                "_dev_info": {"id": "a842e3112233", "code": "SPEM-003CEBEU", "online": true},
                                "em:0": {"a_act_power": 500.0, "b_act_power": 300.0, "c_act_power": 200.0, "total_act_power": 1000.0},
                                "emdata:0": {"total_act": 54321.0}
                              },
                              "c01122334455": {
                                "_dev_info": {"id": "c01122334455", "code": "SHEM-3", "online": true},
                                "emeters": [{"power": 100.0, "total": 1000.0}, {"power": 200.0, "total": 2000.0}, {"power": 300.0, "total": 3000.0}]
                              },
                              "b91122334455": {
                                "_dev_info": {"id": "b91122334455", "code": "SPEM-002CEBEU50", "online": true}
                              }
                            }
                          }
                        }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                path.endsWith("/interface/device/list") -> respond(
                    content = """
                    {
                      "isok": true,
                      "data": {
                        "devices": {
                          "a842e3112233": {"id": "a842e3112233", "name": "Guesthouse"},
                          "c01122334455": {"id": "c01122334455", "name": "Sauna 3EM"}
                        }
                      }
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                path.endsWith("/v2/statistics/power-consumption/em-3p") && request.url.parameters["id"] == "a842e3112233" -> respond(
                    content = """
                    {
                      "timezone": "UTC",
                      "history": [
                        [
                          {"datetime": "2025-11-01 00:00:00", "consumption": 100.0, "missing": false},
                          {"datetime": "2025-11-01 01:00:00", "consumption": 0.0, "missing": true},
                          {"datetime": "2025-11-01 02:00:00", "consumption": 150.0, "missing": false}
                        ],
                        [
                          {"datetime": "2025-11-01 00:00:00", "consumption": 200.0, "missing": false},
                          {"datetime": "2025-11-01 01:00:00", "consumption": 0.0, "missing": true},
                          {"datetime": "2025-11-01 02:00:00", "consumption": 250.0, "missing": false}
                        ],
                        [
                          {"datetime": "2025-11-01 00:00:00", "consumption": 150.5, "missing": false},
                          {"datetime": "2025-11-01 01:00:00", "consumption": 0.0, "missing": true},
                          {"datetime": "2025-11-01 02:00:00", "consumption": 50.0, "missing": false}
                        ]
                      ]
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                path.endsWith("/v2/statistics/power-consumption/em-3p") && request.url.parameters["id"] == "c01122334455" -> respond(
                    content = """
                    {
                      "timezone": "UTC",
                      "history": [
                        {"datetime": "2025-11-01 00:00:00", "consumption": 100.0, "missing": false}
                      ],
                      "sum": [
                        {"datetime": "2025-11-01 00:00:00", "consumption": 333.0, "missing": false},
                        {"datetime": "2025-11-01 01:00:00", "consumption": 222.0, "missing": false}
                      ]
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
            }
        }

        val adapter = ShellyCloudAdapter(
            httpClient = HttpClient(mockEngine),
            serverUrl = "https://shelly-123-eu.shelly.cloud",
            authKey = validKey,
            minRequestIntervalMs = 0L,
            delayFn = {}
        )

        val meters = adapter.discoverDevices()
        assertTrue(sawShowInfo)
        assertEquals(2, meters.size)

        val guesthouse = meters.first { it.host == "a842e3112233" }
        assertEquals("shellypro3em-a842e3112233", guesthouse.id)
        assertEquals("Guesthouse", guesthouse.name)
        assertEquals(ShellyCloudAdapter.ADAPTER_TYPE, guesthouse.adapterType)

        val sauna = meters.first { it.host == "c01122334455" }
        assertEquals("Sauna 3EM", sauna.name)
        assertEquals(600.0, adapter.fetchLiveStatus(sauna).totalPowerWatts, 0.01)

        // 2D per-phase history must sum all 3 phases AND keep 3600s step even across a missing hour
        val intervals = adapter.fetchEnergyIntervals(
            meter = guesthouse,
            fromEpochSeconds = 1761955200L,
            toEpochSeconds = 1761966000L
        )
        assertEquals(2, intervals.size)
        assertEquals(3600, intervals[0].durationSeconds)
        assertEquals(450.5, intervals[0].activeEnergyWh, 0.001)
        assertEquals(3600, intervals[1].durationSeconds)
        assertEquals(450.0, intervals[1].activeEnergyWh, 0.001)

        // `sum` array must be preferred over single-channel 1D `history`
        val saunaIntervals = adapter.fetchEnergyIntervals(
            meter = sauna,
            fromEpochSeconds = 1761955200L,
            toEpochSeconds = 1761966000L
        )
        assertEquals(2, saunaIntervals.size)
        assertEquals(333.0, saunaIntervals[0].activeEnergyWh, 0.001)
        assertEquals(222.0, saunaIntervals[1].activeEnergyWh, 0.001)
    }

    @Test
    fun handlesDstFallbackAndRedactsAuthKeyOnNetworkFailure() = runTest {
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
        val mockEngine = MockEngine { request ->
            if (request.url.parameters["id"] == "failkey") {
                throw IllegalStateException("Request timeout url=https://shelly-123-eu.shelly.cloud/v2?auth_key=$validKey")
            }
            respond(
                content = """
                {
                  "timezone": "Europe/Tallinn",
                  "history": [
                    {"datetime": "2025-10-26 03:00:00", "consumption": 100.0, "missing": true},
                    {"datetime": "2025-10-26 03:00:00", "consumption": 250.0, "missing": false}
                  ]
                }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders
            )
        }

        val adapter = ShellyCloudAdapter(
            httpClient = HttpClient(mockEngine),
            serverUrl = "https://shelly-123-eu.shelly.cloud",
            authKey = validKey,
            minRequestIntervalMs = 0L,
            delayFn = {}
        )

        // Europe/Tallinn fall-back on 2025-10-26: 03:00 EEST = 1761436800, 03:00 EET = 1761440400
        val intervals = adapter.fetchEnergyIntervals(
            meter = DiscoveredMeter("m1", "DST", "dstmeter", adapterType = ShellyCloudAdapter.ADAPTER_TYPE),
            fromEpochSeconds = 1761433200L,
            toEpochSeconds = 1761444000L
        )
        assertEquals(1, intervals.size)
        assertEquals(1761440400L, intervals[0].startEpochSeconds)
        assertEquals(250.0, intervals[0].activeEnergyWh, 0.001)

        val err = assertFailsWith<IllegalStateException> {
            adapter.fetchEnergyIntervals(
                meter = DiscoveredMeter("m2", "Fail", "failkey", adapterType = ShellyCloudAdapter.ADAPTER_TYPE),
                fromEpochSeconds = 1761433200L,
                toEpochSeconds = 1761444000L
            )
        }
        assertFalse(err.message.orEmpty().contains(validKey))
        assertTrue(err.message.orEmpty().contains("[REDACTED]"))
    }

    @Test
    fun retriesOnHttp429AndThrowsAuthExceptionOnHttp401WithoutLeakingKey() = runTest {
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
        var attempts = 0
        var clockMs = 10_000L
        val delays = mutableListOf<Long>()

        val mockEngine = MockEngine { request ->
            attempts++
            if (request.url.encodedPath.endsWith("/device/all_status")) {
                if (attempts == 1) {
                    respond("""{"isok":false}""", HttpStatusCode.TooManyRequests, jsonHeaders)
                } else {
                    respond("""{"isok":true,"data":{"devices_status":{}}}""", HttpStatusCode.OK, jsonHeaders)
                }
            } else {
                respond("""{"isok":false,"errors":{"invalid_token":"bad"}}""", HttpStatusCode.Unauthorized, jsonHeaders)
            }
        }

        val adapter = ShellyCloudAdapter(
            httpClient = HttpClient(mockEngine),
            serverUrl = "https://shelly-123-eu.shelly.cloud",
            authKey = validKey,
            minRequestIntervalMs = 0L,
            delayFn = { ms -> delays += ms; clockMs += ms },
            nowMs = { clockMs }
        )

        val empty = adapter.discoverDevices()
        assertTrue(empty.isEmpty())
        assertEquals(2, attempts)
        assertEquals(listOf(1500L), delays)

        val ex = assertFailsWith<ShellyCloudAuthException> {
            adapter.fetchLiveStatus(
                DiscoveredMeter(
                    id = "shellypro3em-aabbcc112233",
                    name = "Test",
                    host = "aabbcc112233",
                    adapterType = ShellyCloudAdapter.ADAPTER_TYPE
                )
            )
        }
        assertFalse(ex.message.orEmpty().contains(validKey))
    }
}
