package tech.bimacreative.pacetara.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunTrackTest {
    private val start = 1_765_000_000_000L
    private val degPerM = 1 / 111195.0

    @Test
    fun jarakDihitungDanJedaMembuatSegmenBaru() {
        val t = RunTrack(start)
        assertTrue(t.add(-6.9, 107.6, start, 700.0, 5.0))
        assertTrue(t.add(-6.9 + 100 * degPerM, 107.6, start + 30_000, 701.0, 5.0))
        assertEquals(100.0, t.distanceM, 0.5)

        t.newSegment()
        t.newSegment() // jeda dua kali tanpa titik tidak membuat segmen kosong
        assertEquals(2, t.segments.size)
        assertTrue(t.add(-6.8, 107.6, start + 600_000, null, 5.0))
        // jarak antar-segmen (selama jeda) tidak dihitung
        assertEquals(100.0, t.distanceM, 0.5)
        assertEquals(3, t.pointCount)
    }

    @Test
    fun titikBurukDitolak() {
        val t = RunTrack(start)
        assertFalse(t.add(-6.9, 107.6, start, null, 40.0)) // akurasi buruk
        assertFalse(t.add(-6.9, 107.6, start - 1_000, null, 5.0)) // sebelum mulai
        assertTrue(t.add(-6.9, 107.6, start, null, 5.0))
        assertFalse(t.add(-6.9, 107.6, start, null, 5.0)) // waktu tidak maju
        assertFalse(t.add(-6.9 + 1000 * degPerM, 107.6, start + 10_000, null, 5.0)) // 100 m/s
        assertEquals(1, t.pointCount)
    }

    @Test
    fun jsonSamaDenganFormatHp() {
        val t = RunTrack(start)
        t.add(-6.9, 107.6, start, 700.04, 5.0)
        t.add(-6.8999, 107.6, start + 4_000, null, 5.0)
        t.newSegment()
        assertEquals(
            """{"v":1,"clientRunId":"3f2b8c1e-9a4d-4c2b-8e1f-0a1b2c3d4e5f","startedAt":"2025-12-06T05:46:40Z",""" +
                """"endedAt":"2025-12-06T05:46:44.500Z","segments":[[[-6.900000,107.600000,0.0,700.0],""" +
                """[-6.899900,107.600000,4.0,null]]]}""",
            t.toJson("3f2b8c1e-9a4d-4c2b-8e1f-0a1b2c3d4e5f", start + 4_500),
        )
    }

    @Test
    fun pesanLangsungUntukHp() {
        val t = RunTrack(start)
        t.add(-6.9, 107.6, start, 700.0, 5.0)
        t.newSegment()
        assertEquals(-6.9, t.lastPoint!!.lat, 0.0)
        assertEquals(
            """{"v":1,"s":"running","t":1765000000000,"a":4200,"d":12.3,"hr":142,"lat":-6.900000,"lng":107.600000}""",
            liveJson("running", start, 4_200, 12.34, 142, t.lastPoint),
        )
        assertEquals(
            """{"v":1,"s":"stopped","t":1765000000000,"a":0,"d":0.0}""",
            liveJson("stopped", start, 0, 0.0, null, null),
        )
    }
}
