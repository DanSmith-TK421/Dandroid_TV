package com.dandroid.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemStatsProviderTest {

    @Test
    fun parseProcMemInfoSwap_calculatesUsedAndTotalMb() {
        val sample = """
            MemTotal:        2097152 kB
            MemFree:          102856 kB
            SwapTotal:       1048572 kB
            SwapFree:         742908 kB
        """.trimIndent()

        val (usedMb, totalMb) = SystemStatsProvider.parseProcMemInfoSwap(sample)

        assertEquals(298L, usedMb)
        assertEquals(1023L, totalMb)
    }

    @Test
    fun parseLoadAverage_formatsThreeLoadValuesOrNa() {
        assertEquals("0.84 / 0.91 / 1.05", SystemStatsProvider.parseLoadAverage("0.84 0.91 1.05 2/650 1842\n"))
        assertEquals("N/A", SystemStatsProvider.parseLoadAverage("invalid"))
    }

    @Test
    fun formatUptime_formatsDaysHoursMinutesCleanly() {
        assertEquals("42m", SystemStatsProvider.formatUptime(42L * 60_000L))
        assertEquals("3h 05m", SystemStatsProvider.formatUptime((3L * 60L + 5L) * 60_000L))
        assertEquals("2d 04h 09m", SystemStatsProvider.formatUptime(((2L * 24L + 4L) * 60L + 9L) * 60_000L))
    }
}