package app.bevon.vattar.core.pricing

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SpotPriceClientTest {

    @Test
    fun parsesEleringAndDoesNotStretchDurationAcrossMissingGaps() = runTest {
        val t0 = 1761955200L
        val mockEngine = MockEngine { request ->
            assertEquals("dashboard.elering.ee", request.url.host)
            respond(
                content = """
                {
                  "success": true,
                  "data": {
                    "ee": [
                      {"timestamp": $t0, "price": 100.0},
                      {"timestamp": ${t0 + 900}, "price": 120.0},
                      {"timestamp": ${t0 + 3600}, "price": 80.0}
                    ]
                  }
                }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val client = SpotPriceClient(HttpClient(mockEngine))
        val points = client.fetchHistoricalPrices("EE", t0, t0 + 7200)
        assertEquals(3, points.size)
        assertEquals(0.10, points[0].eurPerKwh, 1e-6)
        assertEquals(900, points[0].durationSeconds)
        // Gap between t0+900 and t0+3600 must NOT stretch points[1] to 2700s!
        assertEquals(900, points[1].durationSeconds)
        assertEquals(900, points[2].durationSeconds)
    }

    @Test
    fun fallsBackToEnergyChartsForNonBalticZones() = runTest {
        val t0 = 1761955200L
        val mockEngine = MockEngine { request ->
            assertEquals("api.energy-charts.info", request.url.host)
            assertEquals("IT-North", request.url.parameters["bzn"])
            respond(
                content = """{"unix_seconds":[$t0,${t0 + 3600}],"price":[95.5,null]}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val client = SpotPriceClient(HttpClient(mockEngine))
        val points = client.fetchHistoricalPrices("IT-NORTH", t0, t0 + 7200)
        assertEquals(1, points.size)
        assertEquals(0.0955, points[0].eurPerKwh, 1e-6)
    }
}
