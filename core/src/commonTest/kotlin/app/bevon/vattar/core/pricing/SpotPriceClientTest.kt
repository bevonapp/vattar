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
    fun parsesEleringForBalticsDeduplicatesAndDoesNotStretchAcrossGaps() = runTest {
        val t0 = 1761955200L
        val mockEngine = MockEngine { request ->
            assertEquals("dashboard.elering.ee", request.url.host)
            respond(
                content = """
                {
                  "success": true,
                  "data": {
                    "ee": [
                      {"timestamp": $t0, "price": 90.0},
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
        assertEquals(900, points[1].durationSeconds)
        assertEquals(900, points[2].durationSeconds)
    }

    @Test
    fun fallsBackToEnergyChartsWhenEleringFailsAndMapsItalianZones() = runTest {
        val t0 = 1761955200L
        val mockEngine = MockEngine { request ->
            when (request.url.host) {
                "dashboard.elering.ee" -> respond(
                    content = """{"error":"down"}""",
                    status = HttpStatusCode.ServiceUnavailable,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "api.energy-charts.info" -> {
                    val bzn = request.url.parameters["bzn"]
                    val price = if (bzn == "IT-North") 95.5 else 110.0
                    respond(
                        content = """{"unix_seconds":[$t0,${t0 + 3600}],"price":[$price,null]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                else -> respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }

        val client = SpotPriceClient(HttpClient(mockEngine))
        val eeFallback = client.fetchHistoricalPrices("EE", t0, t0 + 7200)
        assertEquals(1, eeFallback.size)
        assertEquals(0.11, eeFallback[0].eurPerKwh, 1e-6)

        val itPoints = client.fetchHistoricalPrices("IT-NORTH", t0, t0 + 7200)
        assertEquals(1, itPoints.size)
        assertEquals(0.0955, itPoints[0].eurPerKwh, 1e-6)
    }
}
