package com.theundefined.eanalizer.domain

import com.theundefined.eanalizer.domain.TestData.at
import com.theundefined.eanalizer.domain.TestData.rec
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Boundaries of the built-in Enea tariffs: rate changes, price freeze and its kWh limit, fixed
 * fees. Amounts are written as net components from the tariffs times VAT. Whole datasets are
 * compared with eanalizer in [GoldenDatasetTest].
 */
class EneaTariffsTest {
    private val eps = 1e-9
    private val vat = 1.23
    private val today = LocalDate.of(2026, 11, 15)
    private val enea = enea()

    /** G11, 2023: energy and distribution within the limit, energy above it. */
    private val frozenEnergy = 0.4142 * vat
    private val frozenDist = (0.1745 + 0.0095 + 0.00496) * vat
    private val aboveEnergy = (0.6930 + 0.005) * vat

    private fun enea(household: Household = Household(), today: LocalDate = this.today) =
        EneaTariffs(household, today)

    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d)

    private fun rows(start: LocalDateTime, vararg kwh: Double) =
        kwh.mapIndexed { i, v ->
            SimulationRow(start.plusHours(i.toLong()), v, 0.0, 0.0, 0.0, 0.0, price = null)
        }

    /** Price of a single hour with 1 kWh of import. */
    private fun price(tariffs: TariffSource, tariff: String, ts: LocalDateTime): ZonePrice =
        tariffs.price(tariff, rows(ts, 1.0)).prices.single()!!

    private fun hourly(
        from: LocalDateTime,
        until: LocalDateTime,
        pobor: (LocalDateTime) -> Double,
        oddanie: (LocalDateTime) -> Double = { 0.0 },
    ): List<HourlyRecord> =
        generateSequence(from) { it.plusHours(1) }
            .takeWhile { it < until }
            .map { rec(it, pobor(it), oddanie(it)) }
            .toList()

    private fun assertPrice(ts: LocalDateTime, energy: Double, dist: Double) {
        val p = price(enea, "G11", ts)
        assertEquals("$ts energy", energy, p.energyPrice, eps)
        assertEquals("$ts distribution", dist, p.distPrice, eps)
    }

    private fun fee(household: Household, year: Int, month: Int, prosumer: Boolean = false) =
        enea(household)
            .price("G11", rows(at(year, month, 15), 0.0), prosumer = prosumer)
            .fees
            .month(YearMonth.of(year, month))

    // --- data ---

    @Test
    fun ratePeriodsInTheDataFileAreContinuous() {
        val year2021 = day(2021, 1, 1)
        val end2027 = day(2027, 12, 31)
        for ((key, ranges) in RateTable.builtIn.ranges()) {
            val sorted = ranges.sortedBy { it.validFrom }
            val expected =
                when {
                    "zamrozona" in key || "limit_zamrozenia" in key || "ponad-limit" in key ->
                        day(2023, 1, 1) to day(2024, 6, 30)
                    "bez-limitu" in key -> day(2024, 7, 1) to day(2025, 12, 31)
                    else -> year2021 to end2027
                }
            assertEquals(key, expected, sorted.first().validFrom to sorted.last().validTo)
            sorted.zipWithNext { a, b -> assertEquals(key, a.validTo.plusDays(1), b.validFrom) }
            assertTrue(key, ranges.all { it.value >= 0 })
        }
    }

    @Test
    fun everyHouseholdHasPositivePricesAndFees() {
        val households =
            Household.PHASES.flatMap { phases ->
                AnnualUse.entries.flatMap { use ->
                    Household.BILLING_MONTHS.flatMap { months ->
                        FreezeLimit.entries.map { Household(phases, use, months, it) }
                    }
                }
            }
        for (household in households) {
            val tariffs = enea(household)
            val periods =
                tariffs.tariffNames.flatMap {
                    tariffs.periods(it, prosumer = false) + tariffs.periods(it, prosumer = true)
                }
            for (p in periods) {
                assertTrue(p.fixedFee > 0)
                assertTrue(p.prices.values.all { it.energyPrice > 0 && it.distPrice > 0 })
            }
        }
    }

    // --- prices in time ---

    @Test
    fun pricesChangeOnTheRightDays() {
        val vat22 = 1.05
        assertPrice(at(2021, 1, 31, 23), 0.3015 * vat, (0.1694 + 0.0133 + 0.0022) * vat)
        assertPrice(at(2021, 2, 1, 0), 0.3015 * vat, (0.1648 + 0.0102 + 0.0022) * vat)
        assertPrice(at(2021, 12, 31, 23), 0.3015 * vat, (0.1648 + 0.0102 + 0.0022) * vat)
        assertPrice(at(2022, 1, 1, 0), 0.4142 * vat22, (0.1745 + 0.0095 + 0.00496) * vat22)
        assertPrice(at(2022, 3, 1, 23), 0.4142 * vat22, (0.1745 + 0.0095 + 0.00496) * vat22)
        assertPrice(at(2022, 3, 2, 0), 0.4092 * vat22, (0.1745 + 0.0095 + 0.00496) * vat22)
        assertPrice(at(2022, 12, 31, 23), 0.4092 * vat22, (0.1745 + 0.0095 + 0.00496) * vat22)
        assertPrice(at(2023, 1, 1, 0), frozenEnergy, frozenDist)
        assertPrice(at(2023, 12, 31, 23), frozenEnergy, frozenDist)
        assertPrice(at(2024, 1, 1, 0), frozenEnergy, (0.1745 + 0.0095 + 0.00618) * vat)
        assertPrice(at(2024, 6, 30, 23), frozenEnergy, (0.1745 + 0.0095 + 0.00618) * vat)
        assertPrice(at(2024, 7, 1, 0), 0.505 * vat, (0.2486 + 0.0314 + 0.00618) * vat)
        assertPrice(at(2024, 12, 31, 23), 0.505 * vat, (0.2486 + 0.0314 + 0.00618) * vat)
        assertPrice(at(2025, 1, 1, 0), 0.505 * vat, (0.2456 + 0.0321 + 0.0065) * vat)
        assertPrice(at(2025, 12, 31, 23), 0.505 * vat, (0.2456 + 0.0321 + 0.0065) * vat)
        assertPrice(at(2026, 1, 31, 23), 0.503 * vat, (0.2456 + 0.0331 + 0.0103) * vat)
        assertPrice(at(2026, 2, 1, 0), 0.503 * vat, (0.2456 + 0.0332 + 0.0103) * vat)
        assertPrice(at(2026, 12, 31, 23), 0.503 * vat, (0.2456 + 0.0332 + 0.0103) * vat)
        assertPrice(at(2027, 1, 1, 0), 0.503 * vat, (0.2406 + 0.0358 + 0.00981) * vat)
    }

    @Test
    fun maximumPriceDoesNotRaiseCheaperZones() {
        assertEquals(0.505 * vat, price(enea, "G12", at(2025, 10, 7, 10)).energyPrice, eps)
        assertEquals(0.389 * vat, price(enea, "G12", at(2025, 10, 7, 2)).energyPrice, eps)
        assertEquals(0.399 * vat, price(enea, "G12w", at(2025, 10, 7, 2)).energyPrice, eps)
    }

    @Test
    fun zonesFollowHoursWeekendsAndHolidays() {
        fun zone(tariff: String, ts: LocalDateTime) = enea.resolve(ts, tariff)?.zone
        assertEquals("nocna", zone("G12", at(2023, 4, 4, 5)))
        assertEquals("dzienna", zone("G12", at(2023, 4, 4, 6)))
        assertEquals("nocna", zone("G12", at(2023, 4, 4, 13)))
        assertEquals("dzienna", zone("G12", at(2023, 4, 4, 15)))
        assertEquals("nocna", zone("G12", at(2023, 4, 4, 22)))
        assertEquals("pozaszczytowa", zone("G12w", at(2023, 4, 4, 5)))
        assertEquals("szczytowa", zone("G12w", at(2023, 4, 4, 13)))
        assertEquals("pozaszczytowa", zone("G12w", at(2023, 4, 4, 21)))
        // Saturday and a holiday on Wednesday.
        assertEquals("pozaszczytowa", zone("G12w", at(2023, 4, 8, 10)))
        assertEquals("pozaszczytowa", zone("G12w", at(2023, 5, 3, 10)))
        assertEquals("stala", zone("g11", at(2023, 5, 3, 10)))
        // Christmas Eve is a holiday since 2025.
        assertEquals("szczytowa", zone("G12w", at(2024, 12, 24, 10)))
        assertEquals("pozaszczytowa", zone("G12w", at(2025, 12, 24, 10)))
    }

    @Test
    fun outsideTheDataTheNearestRatesAreUsedWithANote() {
        val before = enea.price("G11", rows(at(2020, 6, 1), 1.0))
        assertEquals(price(enea, "G11", at(2021, 1, 1)), before.prices.single())
        assertEquals(listOf(PriceNote.BeforeData(day(2021, 1, 1))), before.info.notes)
        assertTrue(before.fees.month(YearMonth.of(2020, 6)) > 0)

        val after = enea.price("G11", rows(at(2028, 6, 1), 1.0))
        assertEquals(price(enea, "G11", at(2027, 12, 31)), after.prices.single())
        assertTrue(PriceNote.AfterData(day(2027, 12, 31)) in after.info.notes)
        assertTrue(after.fees.month(YearMonth.of(2028, 6)) > 0)
    }

    @Test
    fun rates2027AreReportedAsProvisional() {
        fun notes(ts: LocalDateTime) = enea.price("G11", rows(ts, 1.0)).info.notes
        assertEquals(emptyList<PriceNote>(), notes(at(2026, 12, 31, 23)))
        assertEquals(listOf(PriceNote.Provisional(day(2027, 1, 1))), notes(at(2027, 1, 1)))
    }

    @Test
    fun currentPricesIgnoreHistoryAndFreeze() {
        val current = enea(Household(prices = PriceMode.CURRENT))
        val now = price(enea, "G12", at(2026, 11, 16, 10))
        for (year in 2020..2028) {
            val p = price(current, "G12", at(year, 3, 7, 10))
            assertEquals("$year", now, p)
        }
        val pricing = current.price("G11", rows(at(2023, 1, 1), 9999.0, 1.0))
        assertEquals(price(enea, "G11", at(2026, 11, 15)), pricing.prices.first())
        assertEquals(PriceKind.CURRENT, pricing.info.spans.single().kind)
        assertEquals(
            fee(Household(), 2026, 11),
            pricing.fees.month(YearMonth.of(2023, 1)),
            eps,
        )
        assertNull(current.limitStart("G11", day(2023, 5, 1)))
    }

    // --- fixed fees ---

    @Test
    fun capacityFeeIsSuspendedForAYear() {
        val h = Household()
        assertEquals((4.66 + 13.25 + 0.33 + 3.84) * 1.05, fee(h, 2022, 6), eps)
        assertEquals((4.66 + 14.90 + 0.33 + 3.84) * vat, fee(h, 2024, 6), eps)
        assertEquals((7.25 + 0.33 + 3.84) * vat, fee(h, 2024, 7), eps)
        assertEquals((7.25 + 0.33 + 3.84) * vat, fee(h, 2025, 6), eps)
        assertEquals((7.25 + 16.01 + 0.33 + 3.84) * vat, fee(h, 2025, 7), eps)
    }

    @Test
    fun subscriptionMovesFromDistributionToTheSeller() {
        for ((months, subscription) in listOf(1 to 3.84, 2 to 1.92, 6 to 0.64, 12 to 0.32)) {
            val h = Household(billingMonths = months)
            val base = 7.45 + 24.05
            assertEquals((base + subscription) * vat, fee(h, 2026, 9), eps)
            assertEquals(base * vat, fee(h, 2026, 10), eps)
            assertEquals(base * vat, fee(h, 2026, 11, prosumer = true), eps)
            // The seller's fee applies from 2 December: 30 of 31 days.
            assertEquals((base + 5.30 * 30 / 31) * vat, fee(h, 2026, 12), eps)
            assertEquals((base + 7.94 * 30 / 31) * vat, fee(h, 2026, 12, prosumer = true), eps)
            assertEquals((9.06 + 24.05 + 5.30) * vat, fee(h, 2027, 1), eps)
        }
        val fees = enea.price("G11", rows(at(2026, 12, 1), 0.0)).fees
        assertEquals(
            5.30 * vat / 31,
            fees.prorated(day(2026, 12, 2), day(2026, 12, 2)) -
                fees.prorated(day(2026, 12, 1), day(2026, 12, 1)),
            eps,
        )
    }

    @Test
    fun feesDependOnPhasesAndAnnualUse() {
        assertEquals((10.41 + 24.05) * vat, fee(Household(phases = 3), 2026, 10), eps)
        for ((use, capacity, transition) in
            listOf(
                Triple(AnnualUse.BELOW_500, 2.86, 0.02),
                Triple(AnnualUse.FROM_500, 6.86, 0.10),
                Triple(AnnualUse.ABOVE_1200, 11.44, 0.33),
                Triple(AnnualUse.ABOVE_2800, 16.01, 0.33),
            )) {
            assertEquals(
                (7.25 + capacity + transition + 3.84) * vat,
                fee(Household(annualUse = use), 2025, 8),
                eps,
            )
        }
    }

    @Test
    fun exportMakesTheHouseholdAProsumer() {
        val from = at(2027, 1, 1)
        val until = at(2027, 1, 3)
        val consumer = hourly(from, until, { 0.5 })
        val exporting = hourly(from, until, { 0.5 }, { if (it.hour == 12) 0.1 else 0.0 })
        fun fees(records: List<HourlyRecord>, all: List<HourlyRecord> = emptyList()) =
            Analyzer.runFullAnalysis(records, 0.0, enea, "G11", allRecords = all).fixedFees
        val difference = (7.94 - 5.30) * vat
        assertEquals(difference, fees(exporting) - fees(consumer), eps)
        // Any export in the data counts, not only in the analysed range.
        assertEquals(difference, fees(consumer, exporting) - fees(consumer), eps)
    }

    // --- price freeze ---

    @Test
    fun exampleA3500kWhIn2023() {
        val lastFrozen = at(2023, 1, 1).plusDays(300)
        val records =
            hourly(
                at(2023, 1, 1),
                at(2024, 1, 1),
                { if (it < lastFrozen) 10.0 / 24 else 500.0 / 65 / 24 },
            )
        val tariffs = enea(Household(phases = 3, billingMonths = 2))
        val r = Analyzer.runFullAnalysis(records, 0.0, tariffs, "G11")
        val energy = r.simulation.sumOf { it.poborZSieci * it.energyPrice } / vat
        val dist = r.simulation.sumOf { it.poborZSieci * it.distPrice } / vat
        assertEquals(1242.60 + 349.00, energy, 1e-4)
        assertEquals(552.00 + 146.65 + 17.36, dist, 1e-4)
        // The frozen network fee applies through 27 October, the day the limit is used up.
        val network = 6.51 * (9 + 27.0 / 31) + 10.14 * (2 + 4.0 / 31)
        assertEquals(network + 187.20, r.fixedFees / vat, 1e-6)
        assertEquals(3174.21, r.totalCost, 0.005)
        val usage = r.priceInfo.spans.single().limit!!
        assertEquals(3000.0, usage.within, 1e-6)
        assertEquals(500.0, usage.above, 1e-6)
        assertEquals(emptyList<PriceNote>(), r.priceInfo.notes)
    }

    @Test
    fun exampleBG12InOctober2025() {
        val hours = hourly(at(2025, 10, 1), at(2025, 11, 1), { 0.0 })
        val zones = hours.map { enea.resolve(it.timestamp, "G12")!!.zone }
        val records =
            hours.zip(zones) { h, zone ->
                val kwh = if (zone == "dzienna") 200.0 else 100.0
                h.copy(poborPrzed = kwh / zones.count { it == zone })
            }
        val sim = Analyzer.runFullAnalysis(records, 0.0, enea, "G12").simulation
        assertEquals(172.077, sim.sumOf { it.poborZSieci * it.energyPrice }, 1e-6)
    }

    @Test
    fun hourCrossingTheLimitIsSplit() {
        val pricing = enea.price("G11", rows(at(2023, 5, 8, 10), 2999.0, 4.0, 1.0))
        val energy = pricing.prices.map { it!!.energyPrice }
        assertEquals(frozenEnergy, energy[0], eps)
        assertEquals((frozenEnergy + 3 * aboveEnergy) / 4, energy[1], eps)
        assertEquals(aboveEnergy, energy[2], eps)
        val usage = pricing.info.spans.single().limit!!
        assertEquals(3000.0, usage.within, eps)
        assertEquals(4.0, usage.above, eps)
    }

    @Test
    fun hourWithoutImportHasThePriceOfTheNextKwh() {
        val prices = enea.price("G11", rows(at(2023, 5, 8, 10), 0.0, 3000.0, 0.0)).prices
        assertEquals(frozenEnergy, prices[0]!!.energyPrice, eps)
        assertEquals(aboveEnergy, prices[2]!!.energyPrice, eps)
    }

    @Test
    fun limitDependsOnTheHousehold() {
        for ((limit, kwh) in
            listOf(
                FreezeLimit.KWH_3000 to 3000.0,
                FreezeLimit.KWH_3600 to 3600.0,
                FreezeLimit.KWH_4000 to 4000.0,
            )) {
            val tariffs = enea(Household(freezeLimit = limit))
            val spans = tariffs.price("G11", rows(at(2023, 5, 8), 5000.0)).info.spans
            assertEquals(kwh, spans.single().limit!!.within, eps)
        }
    }

    @Test
    fun cheaperTariffPriceAboveTheLimitAppliesOnlyFrom2024() {
        fun above(ts: LocalDateTime) =
            enea.price("G12", rows(ts, 3000.0, 1.0)).prices.last()!!.energyPrice
        assertEquals((0.6930 + 0.005) * vat, above(at(2023, 5, 8, 2)), eps)
        assertEquals((0.4571 + 0.005) * vat, above(at(2024, 5, 8, 2)), eps)
    }

    @Test
    fun counterStartsAgainOnNewYear() {
        val pricing = enea.price("G11", rows(at(2023, 12, 31, 23), 3500.0, 1400.0))
        assertEquals(frozenEnergy, pricing.prices[1]!!.energyPrice, eps)
        val spans = pricing.info.spans
        assertEquals(listOf(day(2023, 12, 31), day(2024, 1, 1)), spans.map { it.from })
        assertEquals(listOf(500.0, 0.0), spans.map { it.limit!!.above })
    }

    @Test
    fun analysisFromMidYearCountsEarlierConsumption() {
        // 4380 kWh in the year.
        val year = hourly(at(2023, 1, 1), at(2024, 1, 1), { 0.5 })
        val (first, second) = year.partition { it.timestamp < at(2023, 7, 1) }
        fun run(records: List<HourlyRecord>, all: List<HourlyRecord>) =
            Analyzer.runFullAnalysis(records, 0.0, enea, "G11", allRecords = all)
        val known = run(second, year)
        assertEquals(run(year, year).totalCost, run(first, year).totalCost + known.totalCost, 1e-6)
        assertEquals(emptyList<PriceNote>(), known.priceInfo.notes)
        assertEquals(2172.0, known.priceInfo.spans.single().limit!!.earlier, 1e-6)

        val alone = run(second, second)
        assertTrue(alone.totalCost < known.totalCost)
        assertEquals(
            listOf(PriceNote.MissingLimitHours(day(2023, 1, 1), 4344, day(2023, 7, 1))),
            alone.priceInfo.notes,
        )
    }

    @Test
    fun limitUsedUpBeforeTheRange() {
        val all = hourly(at(2023, 1, 1), at(2023, 7, 3), { 1.0 })
        val records = all.filter { it.timestamp >= at(2023, 7, 1) }
        val r = Analyzer.runFullAnalysis(records, 0.0, enea, "G11", allRecords = all)
        assertEquals(aboveEnergy, r.simulation.first().energyPrice, eps)
        assertEquals((7.25 + 13.35 + 0.33 + 3.84) * vat, r.fixedFees, eps)
        assertEquals(0.0, r.priceInfo.spans.single().limit!!.within, eps)
    }

    @Test
    fun storageSavesTheLimit() {
        val records =
            hourly(
                at(2023, 1, 1),
                at(2024, 1, 1),
                { if (it.hour >= 18) 1.5 else 0.1 },
                { if (it.hour in 10..14) 1.0 else 0.0 },
            )
        fun above(capacity: Double): Double {
            val r = Analyzer.runFullAnalysis(records, capacity, enea, "G11")
            val usage = r.priceInfo.spans.single().limit!!
            val imported = r.simulation.sumOf { it.poborZSieci }
            assertEquals(imported, usage.within + usage.above, 1e-6)
            return usage.above
        }
        assertTrue(above(0.0) > 0)
        assertTrue(above(5.0) < above(0.0))
    }

    @Test
    fun netMeteringCountsTheLimitAfterTheCredit() {
        val records =
            hourly(at(2023, 1, 1), at(2024, 1, 1), { 0.5 }).mapIndexed { i, r ->
                if (i in 4000 until 4100) r.copy(poborPrzed = 0.0, oddaniePrzed = 10.0) else r
            }
        val payable = (records.size - 100) * 0.5 - 800
        val r = Analyzer.runFullAnalysis(records, 0.0, enea, "G11", 0.8)
        val usage = r.priceInfo.spans.single().limit!!
        assertTrue(usage.afterCredit)
        assertEquals(3000.0, usage.within, 1e-6)
        assertEquals(payable - 3000, usage.above, 1e-6)
        val above = (0.698 + 0.2691 + 0.0242 + 0.00496) * vat
        assertEquals(
            3000 * (frozenEnergy + frozenDist) + (payable - 3000) * above,
            r.energyCost,
            1e-6,
        )
        val share = 3000 / payable
        assertEquals(
            12 * (share * 4.66 + (1 - share) * 7.25 + 13.35 + 0.33 + 3.84) * vat,
            r.fixedFees,
            1e-6,
        )
    }

    @Test
    fun netMeteringLimitIsProportionalToMonths() {
        val records = hourly(at(2023, 10, 1), at(2024, 4, 1), { 1.0 })
        val spans = Analyzer.runFullAnalysis(records, 0.0, enea, "G12", 0.8).priceInfo.spans
        assertEquals(listOf(750.0, 750.0), spans.map { it.limit!!.limit })
    }

    @Test
    fun netBillingUsesThePricesOfTheSimulation() {
        val records =
            hourly(
                at(2023, 1, 1),
                at(2024, 1, 1),
                { 1.0 },
                { if (it.hour in 11..13) 3.0 else 0.0 },
            )
        val r = Analyzer.runFullAnalysis(records, 0.0, enea, "G12")
        val rcem = (1..12).associate { YearMonth.of(2023, it) to 0.3 }
        val nb = NetBilling.settle(r.simulation, emptyMap(), rcem, fixedFee = r.fixedFees)!!
        assertEquals(r.energyCost, nb.kosztEnergii + nb.kosztDystrybucji, 1e-6)
        assertTrue(nb.pokryteDepozytem > 0)
        // December: everything above the limit.
        val december = r.simulation.filter { it.timestamp.monthValue == 12 }
        assertTrue(december.all { it.energyPrice > aboveEnergy - eps })
    }

    @Test
    fun billsAddUpToTheTotalCost() {
        val records = hourly(at(2022, 11, 1), at(2024, 9, 1), { if (it.hour % 5 > 0) 0.9 else 0.0 })
        for (tariff in enea.tariffNames) {
            val r = Analyzer.runFullAnalysis(records, 0.0, enea, tariff)
            assertEquals(r.totalCost, Bills.monthly(r.simulation, r.fees).sumOf { it.total }, 1e-6)
            for (z in r.zones) assertEquals(z.kosztPoboru, z.price * z.poborZSieci, 1e-6)
        }
    }

    @Test
    fun timelineEqualsTheCostUpToEachDay() {
        val all =
            hourly(
                at(2023, 1, 1),
                at(2024, 2, 1),
                { if (it.hour >= 16) 1.4 else 0.2 },
                { if (it.hour in 10..13) 0.9 else 0.0 },
            )
        val from = day(2023, 8, 10)
        val to = day(2024, 1, 20)
        for (ratio in listOf(null, 0.8)) {
            val period = Billing.toDate(all, from, to, enea, "G12w", ratio)!!
            assertTrue(period.result.priceInfo.spans.first().limit!!.above > 0)
            val points = Billing.timeline(period, enea, ratio)
            assertEquals(period.days, points.size)
            assertEquals(period.total, points.last().cost, 1e-6)
            for (d in listOf(from, day(2023, 9, 1), day(2023, 11, 23), day(2023, 12, 31), to)) {
                val expected = Billing.toDate(all, from, d, enea, "G12w", ratio)!!
                val unused = expected.result.unusedCredit ?: 0.0
                val point = points.single { it.date == d }
                assertEquals("$ratio $d", expected.total, point.cost, 1e-6)
                assertEquals("$ratio $d", unused, point.credit ?: 0.0, 1e-6)
            }
        }
    }

    @Test
    fun netMeteringTimelineEqualsSettlingEveryDay() {
        // Little exported in winter: the limit is exceeded in some months and not in others. With a
        // day without data and a rate change inside a month.
        val all =
            hourly(
                    at(2022, 11, 20),
                    at(2024, 8, 10),
                    { if (it.hour >= 16) 1.1 else 0.3 },
                    { if (it.hour in 9..14 && it.monthValue in 4..9) 1.6 else 0.0 },
                )
                .filter { it.timestamp.toLocalDate() != day(2023, 2, 28) }
        for (tariff in listOf("G11", "G12w")) {
            val from = day(2022, 12, 10)
            val to = day(2024, 8, 9)
            val points = Billing.timelineOf(all, from, to, enea, tariff, 0.7)
            assertEquals(to.toEpochDay() - from.toEpochDay() + 1, points.size.toLong())
            for (p in points) {
                val expected = Billing.toDate(all, from, p.date, enea, tariff, 0.7)!!
                val what = "$tariff ${p.date}"
                assertEquals(what, expected.total, p.cost, 1e-6)
                assertEquals(what, expected.result.unusedCredit!!, p.credit!!, 1e-6)
                assertEquals(what, expected.result.priceInfo.growingLimit, p.aboveLimit)
                assertEquals(what, expected.result.zones.map { it.zone }, p.zones.map { it.zone })
                expected.result.zones.zip(p.zones) { e, z ->
                    assertEquals(what, e.kosztPoboru, z.kosztPoboru, 1e-6)
                    assertEquals(what, e.price, z.price, 1e-9)
                    assertEquals(what, e.distPrice, z.distPrice, 1e-9)
                }
            }
            // The limit grows by month, so the cost drops on some first days of a month.
            val drops = points.zipWithNext().filter { (a, b) -> b.cost < a.cost - 1 }
            assertTrue(drops.any { it.second.date.dayOfMonth == 1 })
            assertTrue(BillingTimeline(emptyList(), points).growingLimit)
        }
        val later = Billing.timelineOf(all, day(2024, 7, 1), day(2024, 8, 9), enea, "G11", 0.7)
        assertFalse(BillingTimeline(later, emptyList()).growingLimit)
    }

    @Test
    fun timelineCanBeCancelled() {
        val all = hourly(at(2023, 1, 1), at(2024, 1, 1), { 1.0 })
        val period = Billing.toDate(all, day(2023, 1, 1), day(2023, 12, 31), enea, "G11", 0.8)!!
        var days = 0
        assertThrows(IllegalStateException::class.java) {
            Billing.timeline(period, enea, 0.8, onDay = { check(++days < 5) })
        }
        assertEquals(5, days)
    }

    // --- own prices and settings ---

    @Test
    fun firstOwnRowOfABuiltInTariffKeepsTheOtherHours() {
        val night = TariffZone("g12", "nocna", DayType.ALL, 22, 6, 0.3, 0.1, 40.0)
        val table = TariffTable.EMPTY.withRow(-1, night) { enea.asTable(it, today) }
        assertEquals(listOf("G12"), table.tariffNames)
        assertEquals(40.0, table.fixedFee("G12"), 0.0)
        for (d in listOf(day(2026, 11, 14), day(2026, 11, 16))) {
            for (h in 0..23) {
                val own = table.resolve(d.atTime(h, 0), "G12")!!
                val builtIn = enea.resolve(d.atTime(h, 0), "G12")!!
                assertEquals(builtIn.zone, own.zone)
                val expected = if (h >= 22 || h < 6) 0.4 else builtIn.price
                assertEquals("$d $h", expected, own.price, 1e-6)
            }
        }
        // The night zone has two prices now: both are charged.
        val records = hourly(at(2026, 11, 16), at(2026, 11, 17), { 1.0 })
        val r = Analyzer.runFullAnalysis(records, 0.0, table, "G12")
        assertEquals(r.simulation.sumOf { it.price!!.price }, r.energyCost, 1e-9)
        assertFalse(r.priceInfo.incomplete)

        // A weekend row over workday/weekend prices.
        val weekend = TariffZone("G12w", "weekend", DayType.WEEKEND, 0, 24, 0.2, 0.1, 50.0)
        val g12w = table.withRow(-1, weekend) { enea.asTable(it, today) }
        assertEquals("weekend", g12w.resolve(at(2026, 11, 14, 10), "G12w")?.zone)
        assertEquals("szczytowa", g12w.resolve(at(2026, 11, 16, 10), "G12w")?.zone)
        assertEquals(40.0, g12w.fixedFee("G12"), 0.0)
    }

    @Test
    fun everyNewRowReplacesItsHours() {
        fun cost(table: TariffTable, tariff: String, from: LocalDateTime) =
            Analyzer.runFullAnalysis(hourly(from, from.plusDays(1), { 1.0 }), 0.0, table, tariff)
                .energyCost
        val builtIn = { name: String -> enea.asTable(name, today) }
        val monday = at(2026, 11, 16)
        val saturday = at(2026, 11, 14)
        val night = TariffZone("G12", "nocna", DayType.ALL, 22, 6, 0.3, 0.1, 40.0)
        val one = TariffTable.EMPTY.withRow(-1, night, builtIn)
        val morning = TariffZone("g12", "dzienna", DayType.ALL, 6, 13, 5.0, 0.0, 41.0)
        val two = one.withRow(-1, morning, builtIn)
        val before = (6..12).sumOf { one.resolve(monday.withHour(it), "G12")!!.price }
        assertEquals(cost(one, "G12", monday) - before + 35.0, cost(two, "G12", monday), 1e-9)
        assertEquals(41.0, two.fixedFee("G12"), 0.0)
        assertEquals(listOf("G12"), two.tariffNames)

        // A row for all days in a tariff with separate workday and weekend rows.
        val g12w = TariffTable(enea.asTable("G12w", today) + night)
        val noon = TariffZone("G12w", "moja", DayType.ALL, 10, 12, 5.0, 0.0, 50.0)
        val allDays = g12w.withRow(-1, noon, builtIn)
        for (start in listOf(monday, saturday)) {
            for (h in 0..23) {
                val t = start.withHour(h)
                val expected = if (h in 10..11) 5.0 else g12w.resolve(t, "G12w")!!.price
                assertEquals("$t", expected, allDays.resolve(t, "G12w")!!.price, 1e-9)
            }
        }
        // Other tariffs keep their rows and the order of tariffs stays.
        assertEquals(listOf("G12w", "G12"), allDays.tariffNames)
        assertEquals(night, allDays.zones.last())

        // A workday row in a tariff with rows for all days.
        val dear = morning.copy(dayType = DayType.WEEKDAY, energyPrice = 9.0)
        val workday = two.withRow(-1, dear, builtIn)
        assertEquals(9.0, workday.resolve(monday.withHour(8), "G12")!!.price, 1e-9)
        assertEquals(5.0, workday.resolve(saturday.withHour(8), "G12")!!.price, 1e-9)
        assertEquals(cost(two, "G12", saturday), cost(workday, "G12", saturday), 1e-9)
    }

    @Test
    fun rowsOfOwnTariffsAreAddedAndReplacedAsTheyAre() {
        val builtIn = { name: String ->
            if (name in enea.tariffNames) enea.asTable(name, today) else null
        }
        val row = TariffZone("Moja", "stala", DayType.ALL, 0, 12, 0.9, 0.1, 5.0)
        val one = TariffTable.EMPTY.withRow(-1, row, builtIn)
        assertEquals(listOf(row), one.zones)
        val changed = row.copy(endHour = 24)
        assertEquals(listOf(changed), one.withRow(0, changed, builtIn).zones)
        val second = row.copy(startHour = 12, endHour = 24)
        val dearer = second.copy(energyPrice = 1.0)
        assertEquals(listOf(row, dearer), one.withRow(-1, dearer, builtIn).zones)
        // The same zone and price: one range of hours.
        assertEquals(listOf(changed), one.withRow(-1, second, builtIn).zones)
        // Renamed to a built-in tariff: that one starts complete, the old row is gone.
        val renamed = one.withRow(0, row.copy(tariff = "G11"), builtIn)
        assertEquals(listOf("G11"), renamed.tariffNames)
        assertTrue(renamed.hourlyZones("G11", false).all { it != null })
    }

    @Test
    fun hoursWithoutAPriceAreReported() {
        val table =
            TariffTable(listOf(TariffZone("G12", "nocna", DayType.WEEKDAY, 22, 6, 0.3, 0.1, 40.0)))
        // Monday: 16 hours without a price.
        val records = hourly(at(2026, 11, 16), at(2026, 11, 17), { 0.5 })
        val info = Analyzer.runFullAnalysis(records, 0.0, table, "G12").priceInfo
        assertEquals(listOf(PriceNote.Unpriced("G12", 16, 8.0)), info.notes)
        assertTrue(info.incomplete)
        val tariffs = HouseholdTariffs(table, Household(), today)
        assertTrue(tariffs.isIncomplete("G12"))
        assertFalse(tariffs.isIncomplete("G11"))
        val complete = TariffTable(enea.asTable("G12w", today))
        assertFalse(HouseholdTariffs(complete, Household(), today).isIncomplete("G12w"))
    }

    @Test
    fun ownPricesReplaceOnlyTheirTariffs() {
        val changed =
            TariffTable.default().zones.map {
                if (it.tariff == "G11") it.copy(energyPrice = 0.5) else it
            }
        val mine = TariffZone("Moja", "stala", DayType.ALL, 0, 24, 0.9, 0.1, 5.0)
        val tariffs = HouseholdTariffs(TariffTable(changed + mine), Household(), today)
        assertEquals(setOf("G11", "G12", "G12w", "Moja"), tariffs.tariffNames.toSet())
        assertTrue(tariffs.isOwn("G11"))
        assertFalse(tariffs.isOwn("G12"))
        for (year in listOf(2022, 2023, 2026)) {
            val ts = at(year, 5, 10, 10)
            assertEquals(0.5, price(tariffs, "G11", ts).energyPrice, 0.0)
            assertEquals(0.35547, price(tariffs, "G11", ts).distPrice, 0.0)
            assertEquals(price(enea, "G12", ts), price(tariffs, "G12", ts))
        }
        val pricing = tariffs.price("Moja", rows(at(2023, 1, 1), 1.0))
        assertEquals(10.0, pricing.fees.months(day(2023, 1, 1), day(2023, 2, 1)), 0.0)
        assertEquals(PriceKind.OWN, pricing.info.spans.single().kind)
    }

    @Test
    fun oldDefaultTableMeansTheBuiltInTariffs() {
        val tariffs = HouseholdTariffs(TariffTable.default(), Household(), today)
        assertEquals(listOf("G11", "G12", "G12w"), tariffs.tariffNames)
        assertTrue(tariffs.tariffNames.none { tariffs.isOwn(it) })
        val ts = at(2022, 5, 10, 10)
        assertEquals(price(enea, "G11", ts), price(tariffs, "G11", ts))
    }

    @Test
    fun builtInRatesCanBeTurnedIntoAnOwnTable() {
        for (tariff in enea.tariffNames) {
            val table = TariffTable(enea.asTable(tariff, today))
            for (d in listOf(day(2026, 11, 11), day(2026, 11, 14), day(2026, 11, 16))) {
                for (h in 0..23) {
                    val ts = d.atTime(h, 0)
                    val builtIn = price(enea, tariff, ts)
                    val p = price(table, tariff, ts)
                    assertEquals(builtIn.zone, p.zone)
                    assertEquals(builtIn.energyPrice, p.energyPrice, 1e-6)
                    assertEquals(builtIn.distPrice, p.distPrice, 1e-6)
                }
            }
            assertEquals(enea.periodAt(tariff, today).fixedFee, table.fixedFee(tariff), 1e-6)
            val day2027 = day(2027, 1, 2)
            val prosumer = TariffTable(enea.asTable(tariff, day2027, prosumer = true))
            val fee = enea.periodAt(tariff, day2027, prosumer = true).fixedFee
            assertEquals(fee, prosumer.fixedFee(tariff), 1e-6)
        }
    }

    @Test
    fun householdIsReadFromPartialJson() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(Household(), json.decodeFromString<Household>("{}"))
        val h = Household(3, AnnualUse.FROM_500, 6, FreezeLimit.KWH_3600, PriceMode.CURRENT)
        val text = json.encodeToString(Household.serializer(), h)
        assertEquals(h, json.decodeFromString<Household>(text))
    }

    @Test
    fun unknownTariffIsAnError() {
        assertThrows(IllegalArgumentException::class.java) { enea.periods("C11") }
        assertNotNull(enea.periodAt("g12W", today))
    }
}
