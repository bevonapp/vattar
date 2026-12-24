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
import kotlin.test.assertNotNull

class ShellyPro3EmAdapterTest {

    @Test
    fun probesDeviceAndPaginatesEmDataInto15MinBuckets() = runTest {
        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            val query = request.url.parameters
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

            when {
                path.endsWith("/rpc/Shelly.GetDeviceInfo") -> respond(
                    content = """{"id":"shellypro3em-aabbcc","name":"Guesthouse","model":"SPEM-003CEBEU","app":"Pro3EM","gen":2}""",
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
                      "keys": ["total_act_energy"],
                      "data": [
                        {
                          "ts": 1761955200,
                          "period": 60,
                          "values": [[10.0], [20.0], [30.0]]
                        }
                      ],
                      "next_record_ts": 1761956100
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders
                )
                path.endsWith("/rpc/EMData.GetData") && query["ts"] == "1761956100" -> respond(
                    content = """
                    {
                      "keys": ["total_act_energy"],
                      "data": [
                        {
                          "ts": 1761956100,
                          "period": 60,
                          "values": [[40.0], [60.0]]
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
        assertEquals("shellypro3em-aabbcc", meter.id)

        val live = adapter.fetchLiveStatus(meter)
        assertEquals(1000.0, live.totalPowerWatts, 0.01)
        assertEquals(123456.7, live.totalActiveEnergyWh ?: 0.0, 0.01)

        val intervals = adapter.fetchEnergyIntervals(
            meter = meter,
            fromEpochSeconds = 1761955200,
            toEpochSeconds = 1761957000,
            bucketSeconds = 900
        )
        assertEquals(2, intervals.size)
        assertEquals(60.0, intervals[0].activeEnergyWh, 0.001)
        assertEquals(100.0, intervals[1].activeEnergyWh, 0.001)
    }
}
