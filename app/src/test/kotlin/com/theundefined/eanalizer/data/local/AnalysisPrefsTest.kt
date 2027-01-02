package com.theundefined.eanalizer.data.local

import com.theundefined.eanalizer.domain.AnnualUse
import com.theundefined.eanalizer.domain.EneaTariffs
import com.theundefined.eanalizer.domain.FreezeLimit
import com.theundefined.eanalizer.domain.Household
import com.theundefined.eanalizer.domain.Period
import com.theundefined.eanalizer.domain.PriceMode
import com.theundefined.eanalizer.domain.TariffTable
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisPrefsTest {
    private val household =
        Household(3, AnnualUse.FROM_500, 6, FreezeLimit.KWH_4000, PriceMode.CURRENT)
    private val prefs =
        AnalysisPrefs(Period.ALL, "G12w", SettlementMode.NET_METERING, household = household)

    @Test
    fun settingsAreReadBack() {
        val text = settingsJson.encodeToString(AnalysisPrefs.serializer(), prefs)
        assertEquals(prefs, AnalysisPrefs.decode(text))
    }

    @Test
    fun oldBackupKeepsTheCurrentHousehold() {
        val old = """{"period":"ALL","tariff":"G12w","mode":"NET_METERING"}"""
        assertEquals(prefs, AnalysisPrefs.decode(old, missingHousehold = household))
        assertEquals(Household(), AnalysisPrefs.decode(old)?.household)
    }

    @Test
    fun newBackupRestoresTheDefaultHousehold() {
        val text = backupFormat.encodeToString(AnalysisPrefs.serializer(), AnalysisPrefs())
        assertEquals(AnalysisPrefs(), AnalysisPrefs.decode(text, missingHousehold = household))
    }

    @Test
    fun unknownValuesDoNotResetOtherSettings() {
        val text =
            """{"period":"ALL","tariff":"G12w","mode":"NET_METERING","household":
            {"phases":3,"annualUse":"FROM_500","billingMonths":6,"freezeLimit":"BASIC",
            "prices":null}}"""
        val expected =
            household.copy(freezeLimit = FreezeLimit.KWH_3000, prices = PriceMode.HISTORICAL)
        assertEquals(prefs.copy(household = expected), AnalysisPrefs.decode(text))
        for (bad in listOf("null", "5", """{"phases":"trzy"}""")) {
            val broken =
                """{"period":"ALL","tariff":"G12w","mode":"NET_METERING","household":$bad}"""
            assertEquals(bad, prefs, AnalysisPrefs.decode(broken, missingHousehold = household))
        }
        assertEquals(Period.LAST_365_DAYS, AnalysisPrefs.decode("""{"period":"X"}""")?.period)
        assertNull(AnalysisPrefs.decode("nonsense"))
    }

    @Test
    fun pricesNoticeIsForThoseWhoSawOtherAmounts() {
        assertTrue(pricesNoticeNeeded(hasData = true, demo = false, TariffTable.EMPTY))
        assertFalse(pricesNoticeNeeded(hasData = false, demo = false, TariffTable.EMPTY))
        assertFalse(pricesNoticeNeeded(hasData = true, demo = true, TariffTable.EMPTY))
        val enea = EneaTariffs(Household(), LocalDate.of(2026, 11, 15))
        fun own(names: List<String>) =
            TariffTable(names.flatMap { enea.asTable(it, LocalDate.of(2026, 11, 15)) })
        assertTrue(pricesNoticeNeeded(hasData = true, demo = false, own(listOf("G11"))))
        assertFalse(pricesNoticeNeeded(hasData = true, demo = false, own(EneaTariffs.NAMES)))
    }
}
