// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KartaViewTest {
    /** Shaped like the answers in iD's KartaView tests: numbers as strings, escaped slashes. */
    private val answer = """
        {"status":{"apiCode":"600","httpCode":200},
         "currentPageItems":[
           {"id":"1","sequence_id":"100","sequence_index":"1","lat":"50.7401","lng":"8.2201",
            "name":"storage6\/files\/photo\/foo1.jpg","lth_name":"storage6\/files\/photo\/lth\/foo1.jpg",
            "th_name":"storage6\/files\/photo\/th\/foo1.jpg","shot_date":"2017-09-24 23:58:07",
            "heading":"90","username":"rider"},
           {"id":"2","sequence_id":"100","sequence_index":"2","lat":"50.7402","lng":"8.2205",
            "name":"storage6\/files\/photo\/foo2.jpg","date_added":"2017-09-25 08:00:00","heading":"92.5"},
           {"id":"3","lat":"x","lng":"8.0","name":"storage1\/files\/photo\/bad.jpg"}
         ],
         "totalFilteredItems":["2"]}
    """.trimIndent()

    @Test
    fun parsesNearbyPhotos() {
        val photos = KartaViewProvider.parseNearby(answer)
        assertEquals(2, photos.size)
        val p = photos[0]
        assertEquals("kartaview:1", p.id)
        assertEquals("kartaview:100", p.sequenceId)
        assertEquals(1, p.rank)
        assertEquals(50.7401, p.lat, 1e-9)
        assertEquals(8.2201, p.lon, 1e-9)
        assertEquals(90.0, p.azimuthDeg!!, 0.0)
        assertFalse(p.isPanorama)
        assertEquals("2017-09-24T23:58:07", p.capturedAt)
        assertEquals("https://storage6.openstreetcam.org/files/photo/foo1.jpg", p.sdUrl)
        assertEquals("https://storage6.openstreetcam.org/files/photo/th/foo1.jpg", p.thumbUrl)
        assertEquals("rider", p.producer)
        assertEquals("CC-BY-SA-4.0", p.license)
        assertEquals(KartaViewProvider.NAME, p.source)
        assertEquals("2017-09-25T08:00:00", photos[1].capturedAt) // falls back to date_added
    }

    @Test
    fun idsRoundTripAndTimesWork() {
        assertEquals("100", KartaViewProvider.rawId("kartaview:100"))
        val photos = KartaViewProvider.parseNearby(answer)
        // Local times without a zone still order and time a sequence.
        assertTrue(Sequences.timeSpanHours(photos)!! in 8.0..8.1)
        assertEquals(listOf("kartaview:1", "kartaview:2"), Sequences.order(photos.reversed()).map { it.id })
    }

    @Test
    fun errorsInsideAnOkAnswerAreReported() {
        val error = runCatching {
            KartaViewProvider.parseNearby("""{"status":{"apiCode":401,"apiMessage":"You have to be authenticated"}}""")
        }.exceptionOrNull()
        assertTrue(error is java.io.IOException)
        assertTrue(error!!.message!!.contains("401"))
        assertEquals(0, KartaViewProvider.parseNearby("""{"status":{"apiCode":"600"},"currentPageItems":[]}""").size)
    }

    @Test
    fun kartaViewPanoramasAreRecognisedByShape() {
        val flat = KartaViewProvider.parseNearby(answer)[0]
        assertTrue(PanoramaCrop.isPanorama(flat, 5760, 2880))
        assertFalse(PanoramaCrop.isPanorama(flat, 1920, 1080))
        // Panoramax flags its panoramas itself; its 2:1 flat photos stay flat.
        val panoramax = flat.copy(source = PanoramaxProvider.NAME)
        assertFalse(PanoramaCrop.isPanorama(panoramax, 4000, 2000))
    }

    @Test
    fun kartaViewPhotosHaveFallbackAddresses() {
        val p = KartaViewProvider.parseNearby(answer)[0].copy(sdUrl = "https://storage7.openstreetcam.org/files/photo/2018/2/6/proc/1124191_5161a_1.jpg")
        assertEquals(
            listOf(
                "https://storage7.openstreetcam.org/files/photo/2018/2/6/proc/1124191_5161a_1.jpg",
                "https://kartaview.org/storage7/files/photo/2018/2/6/proc/1124191_5161a_1.jpg",
                "https://storage7.openstreetcam.org/files/photo/2018/2/6/lth/1124191_5161a_1.jpg",
                "https://storage6.openstreetcam.org/files/photo/th/foo1.jpg",
            ),
            p.photoUrls(),
        )
        // Panoramax photos: the normal size, then the thumbnail.
        val q = p.copy(source = PanoramaxProvider.NAME, sdUrl = "https://x/sd.jpg", thumbUrl = "https://x/thumb.jpg")
        assertEquals(listOf("https://x/sd.jpg", "https://x/thumb.jpg"), q.photoUrls())
    }
}
