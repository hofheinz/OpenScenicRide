// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class BRouterTest {
    @Test
    fun urlWithSeveralPointsParsesAsJavaWouldSendIt() {
        val url = BRouter.url(listOf(50.74 to 8.21, 50.68 to 8.30, 50.66 to 8.31), BRouter.Profile.QUIET)
        // The real parser the app's HTTP client uses (build 18 failed here on a bare "|").
        val uri = URI(url)
        assertEquals("brouter.de", uri.host)
        assertEquals("lonlats=8.21000,50.74000|8.30000,50.68000|8.31000,50.66000&profile=safety&alternativeidx=0&format=gpx", uri.query)
        uri.toURL()
    }

    @Test
    fun longitudeComesFirstAndLocaleDoesNotMatter() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            val url = BRouter.url(listOf(45.0563 to 6.0335, 45.0921 to 6.0702))
            assertTrue(url, url.contains("lonlats=6.03350,45.05630%7C6.07020,45.09210&profile=fastbike"))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun oneRoutePointIsNotARoute() {
        BRouter.url(listOf(1.0 to 2.0))
    }

    @Test
    fun climbsUseTheSameAddress() {
        val c = Climb.ALL.first()
        assertEquals(BRouter.url(listOf(c.startLat to c.startLon, c.summitLat to c.summitLon)), c.brouterUrl())
    }

    @Test
    fun explainsTheServersErrors() {
        // Texts as brouter.de sent them on 8 December 2026 (HTTP 400; "retry later" with HTTP 403).
        assertTrue(BRouter.explain("operation killed by thread-priority-watchdog after 2 seconds").contains("too long"))
        assertTrue(BRouter.explain("datafile W30_N40.rd5 not found\n").contains("no map data"))
        assertTrue(BRouter.explain("Please, retry later!").contains("try again"))
        assertEquals("BRouter sent no route", BRouter.explain(null))
        assertTrue(BRouter.explain("something else").startsWith("BRouter: something else"))
    }
}
