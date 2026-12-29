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

    @Test
    fun usesEnergiDataServiceForDenmarkAndAwattarFallbackForGermany() = runTest {
        val t0 = 1761955200L // 2025-11-01T00:00:00Z
        val mockEngine = MockEngine { request ->
            val headers = headersOf(HttpHeaders.ContentType, "application/json")
            when (request.url.host) {
                "api.energidataservice.dk" -> respond(
                    content = """
                    {
                      "records": [
                        {"TimeUTC": "2025-11-01T00:00:00", "DayAheadPriceEUR": 85.0},
                        {"TimeUTC": "2025-11-01T00:15:00", "DayAheadPriceEUR": 95.0}
                      ]
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headers
                )
                "api.energy-charts.info" -> respond(
                    content = """{"error":"timeout"}""",
                    status = HttpStatusCode.GatewayTimeout,
                    headers = headers
                )
                "api.awattar.de" -> respond(
                    content = """
                    {
                      "data": [
                        {"start_timestamp": ${t0 * 1000L}, "end_timestamp": ${(t0 + 3600) * 1000L}, "marketprice": 72.5}
                      ]
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headers
                )
                else -> respond("{}", HttpStatusCode.NotFound, headers)
            }
        }

        val client = SpotPriceClient(HttpClient(mockEngine))

        val dkPoints = client.fetchHistoricalPrices("DK1", t0, t0 + 3600)
        assertEquals(2, dkPoints.size)
        assertEquals(0.085, dkPoints[0].eurPerKwh, 1e-6)
        assertEquals(900, dkPoints[0].durationSeconds)

        val dePoints = client.fetchHistoricalPrices("DE-LU", t0, t0 + 3600)
        assertEquals(1, dePoints.size)
        assertEquals(0.0725, dePoints[0].eurPerKwh, 1e-6)
    }
}
