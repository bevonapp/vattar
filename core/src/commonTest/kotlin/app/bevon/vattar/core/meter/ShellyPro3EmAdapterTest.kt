package app.bevon.vattar.core.meter

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ShellyPro3EmAdapterTest {

    @Test
    fun probesDeviceHandlesNullableCellsAndDeduplicatesPaginatedEmData() = runTest {
        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            val query = request.url.parameters
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

            when {
                path.endsWith("/rpc/Shelly.GetDeviceInfo") -> respond(
                    content = """{"id":"shellypro3em-aabbcc","name":"Guesthouse","model":"SPEM-003CEBEU","app":"Pro3EM","profile":"triphase","gen":2}""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                path.endsWith("/rpc/EM.GetStatus") -> respond(
                    content = """{"a_act_power":400.0,"b_act_power":300.0,"c_act_power":300.0,"total_act_power":1000.0}""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                path.endsWith("/rpc/EMData.GetStatus") -> respond(
                    content = """{"total_act":123456.7}""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                path.endsWith("/rpc/EMData.GetData") && query["ts"] == "1761955200" -> respond(
                    content = """
                    {
                      "keys": ["total_act_energy", "unused_metric"],
                      "data": [
                        {
                          "ts": 1761955200,
                          "period": 60,
                          "values": [[10.0, null], [20.0, 1.0], [30.0, null]]
                        }
                      ],
                      "next_record_ts": 1761955320
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                path.endsWith("/rpc/EMData.GetData") && query["ts"] == "1761955320" -> respond(
                    content = """
                    {
                      "keys": ["total_act_energy", "unused_metric"],
                      "data": [
                        {
                          "ts": 1761955320,
                          "period": 60,
                          "values": [[30.0, null], [40.0, null]]
                        }
                      ]
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                else -> respond(
                    content = """{"error":"unexpected"}""",
                    status = HttpStatusCode.NotFound,
                    headers = jsonHeaders
                )
            }
        }

        val adapter = ShellyPro3EmAdapter(HttpClient(mockEngine))
        val meter = adapter.probeDevice("192.168.1.50")
        assertNotNull(meter)
        assertEquals("Guesthouse", meter.name)

        val live = adapter.fetchLiveStatus(meter)
        assertEquals(1000.0, live.totalPowerWatts, 0.01)

        val intervals = adapter.fetchEnergyIntervals(
            meter = meter,
            fromEpochSeconds = 1761955200,
            toEpochSeconds = 1761957000,
            bucketSeconds = 900
        )
        assertEquals(1, intervals.size)
        // Overlapping timestamp 1761955320 (30.0) must not be double-counted: 10+20+30+40 = 100.0
        assertEquals(100.0, intervals[0].activeEnergyWh, 0.001)
    }

    @Test
    fun rejectsMonophaseAndProEm50AndThrowsOnHttp401() = runTest {
        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path.endsWith("/rpc/Shelly.GetDeviceInfo") && request.url.host == "192.168.1.60" -> respond(
                    content = """{"id":"shellyproem50-1122","model":"SPEM-002CEBEU50","app":"ProEM","gen":2}""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                path.endsWith("/rpc/EM.GetStatus") -> respond(
                    content = """{"auth_type":"digest"}""",
                    status = HttpStatusCode.Unauthorized,
                    headers = jsonHeaders
                )
                else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
            }
        }

        val adapter = ShellyPro3EmAdapter(HttpClient(mockEngine))
        assertNull(adapter.probeDevice("192.168.1.60"))

        assertFailsWith<IllegalStateException> {
            adapter.fetchLiveStatus(DiscoveredMeter("m1", "Locked", "192.168.1.50"))
        }
        assertFailsWith<IllegalArgumentException> {
            adapter.buildBaseUrl("evil.com/path?x=1", 80)
        }
        assertEquals("http://[fe80::1]:8080", adapter.buildBaseUrl("fe80::1%wlan0", 8080))
    }

    @Test
    fun usesBulkCsvEndpointWhenAvailableAndDeduplicatesRows() = runTest {
        val mockEngine = MockEngine { request ->
            if (request.url.encodedPath.endsWith("/emdata/0/data.csv")) {
                respond(
                    content = """
                    timestamp,a_total_act_energy,b_total_act_energy,c_total_act_energy
                    1761955200,10.0,20.0,30.0
                    1761955200,10.0,20.0,30.0
                    1761955260,5.0,15.0,20.0
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/csv")
                )
            } else {
                respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }

        val adapter = ShellyPro3EmAdapter(HttpClient(mockEngine))
        val intervals = adapter.fetchEnergyIntervals(
            meter = DiscoveredMeter("m1", "Pro3EM", "192.168.1.104"),
            fromEpochSeconds = 1761955200L,
            toEpochSeconds = 1761957000L,
            bucketSeconds = 900
        )
        assertEquals(1, intervals.size)
        // Row 1 (60.0) + Row 2 (40.0), duplicate timestamp ignored -> 100.0 Wh
        assertEquals(100.0, intervals[0].activeEnergyWh, 0.001)
    }
}
