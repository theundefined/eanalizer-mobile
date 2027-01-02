package com.theundefined.eanalizer.domain

import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Fixtures and comparisons shared by the tests against results of the Python eanalizer. */
abstract class GoldenTest(goldenFile: String) {
    protected val golden = Json.parseToJsonElement(fixture(goldenFile)).jsonObject
    protected val eps = 1e-5

    protected fun bytes(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/$name")) { "missing fixture $name" }
            .use { it.readBytes() }

    protected fun fixture(name: String) = String(bytes(name), Charsets.UTF_8)

    protected fun parseFile(name: String) = EneaCsvParser.parse(EneaCsvParser.decode(bytes(name)))

    protected fun JsonObject.num(key: String) = getValue(key).jsonPrimitive.double

    protected fun JsonObject.obj(key: String) = getValue(key).jsonObject

    /** Same synthetic prices as `eanalizer_golden.py`. */
    protected fun rcePrice(ts: LocalDateTime) =
        ((ts.hour * 37 + ts.dayOfYear * 11) % 100 - 15) / 100.0

    protected fun rcemPrice(m: YearMonth) = 0.20 + ((m.year * 12 + m.monthValue) % 7) * 0.05

    protected fun assertResult(what: String, expected: JsonObject, r: AnalysisResult) {
        assertEquals("$what totalCost", expected.num("totalCost"), r.totalCost, eps)
        assertEquals("$what fixedFees", expected.num("fixedFees"), r.fixedFees, eps)
        assertEquals("$what savings", expected.num("savings"), r.savings, eps)
        assertEquals(
            "$what gridImport",
            expected.num("gridImport"),
            r.simulation.sumOf { it.poborZSieci },
            eps,
        )
        assertEquals(
            "$what gridExport",
            expected.num("gridExport"),
            r.simulation.sumOf { it.oddanieDoSieci },
            eps,
        )
        expected["unusedCredit"]?.let {
            assertEquals("$what unusedCredit", it.jsonPrimitive.double, r.unusedCredit!!, eps)
        }
        expected["periods"]?.let { assertPeriods(what, it.jsonArray.map { p -> p.jsonObject }, r) }
        expected["notes"]?.let {
            assertEquals("$what notes", it.jsonPrimitive.int, r.priceInfo.notes.size)
        }
        val zones = expected.obj("zones")
        assertEquals("$what zones", zones.keys, r.zones.map { it.zone }.toSet())
        for (z in r.zones) {
            val e = zones.obj(z.zone)
            assertEquals("$what ${z.zone} pobor", e.num("pobor"), z.poborZSieci, eps)
            assertEquals("$what ${z.zone} oddanie", e.num("oddanie"), z.oddanieDoSieci, eps)
            assertEquals("$what ${z.zone} cost", e.num("cost"), z.kosztPoboru, eps)
            e["price"]?.let {
                assertEquals("$what ${z.zone} price", it.jsonPrimitive.double, z.price, eps)
            }
        }
    }

    private fun assertPeriods(what: String, expected: List<JsonObject>, r: AnalysisResult) {
        val spans = r.priceInfo.spans
        assertEquals("$what periods", expected.size, spans.size)
        expected.zip(spans).forEach { (e, span) ->
            assertEquals(what, e.getValue("from").jsonPrimitive.content, span.from.toString())
            assertEquals(what, e.getValue("to").jsonPrimitive.content, span.to.toString())
            assertEquals(
                what,
                e.getValue("changes").jsonArray.map { it.jsonPrimitive.content },
                span.changes.map { it.toString() },
            )
            assertEquals(what, "limit" in e, span.limit != null)
            span.limit?.let { l ->
                assertEquals("$what limit", e.num("limit"), l.limit, eps)
                assertEquals("$what earlier", e.num("earlier"), l.earlier, eps)
                assertEquals("$what within", e.num("within"), l.within, eps)
                assertEquals("$what above", e.num("above"), l.above, eps)
            }
        }
    }

    protected fun load(directory: String, vararg years: Int) =
        mergeRecords(years.map { parseFile("$directory/$it.csv") })

    /** Compares everything `common()` of `eanalizer_golden.py` computes for each tariff. */
    protected fun assertTariffs(
        expected: JsonObject,
        records: List<HourlyRecord>,
        tariffs: TariffSource,
    ) {
        for ((tariff, e) in expected) {
            val g = e.jsonObject
            fun run(ratio: Double? = null) =
                Analyzer.runFullAnalysis(records, 0.0, tariffs, tariff, ratio)
            val plain = run()
            assertResult(tariff, g.obj("plain"), plain)
            assertResult("$tariff nm0.8", g.obj("netMetering08"), run(0.8))
            assertResult("$tariff nm0.7", g.obj("netMetering07"), run(0.7))
            assertResult(
                "$tariff storage",
                g.obj("storage10"),
                Analyzer.runFullAnalysis(records, 10.0, tariffs, tariff, storageEfficiency = 0.9),
            )
            assertEquals(
                "$tariff optimal capacity",
                g.num("optimalCapacity"),
                Analyzer.optimalCapacity(records, tariffs, tariff),
                // eanalizer prints it with 3 decimals.
                0.0005,
            )
            assertNetBilling(tariff, g, records, plain)
        }
        val ranking =
            expected.entries.sortedBy { (_, e) -> e.jsonObject.obj("plain").num("totalCost") }
        assertEquals(
            ranking.map { it.key },
            Analyzer.compareTariffs(records, 0.0, tariffs).map { it.tariff },
        )
    }

    private fun assertNetBilling(
        tariff: String,
        expected: JsonObject,
        records: List<HourlyRecord>,
        r: AnalysisResult,
    ) {
        val rce = records.associate { it.timestamp to rcePrice(it.timestamp) }
        val rcem = NetBilling.monthsOf(records).associateWith { rcemPrice(it) }
        for ((key, valuation) in
            listOf("rcem" to NetBillingValuation.RCEM, "rce" to NetBillingValuation.RCE)) {
            val g = expected.obj("netBilling_$key")
            val nb = NetBilling.settle(r.simulation, rce, rcem, valuation, r.fixedFees)!!
            val what = "$tariff $key"
            assertEquals(what, g.num("calkowity_koszt"), nb.calkowityKoszt, eps)
            assertEquals(what, g.num("koszt_energii"), nb.kosztEnergii, eps)
            assertEquals(what, g.num("energia_do_zaplaty"), nb.energiaDoZaplaty, eps)
            assertEquals(what, g.num("koszt_dystrybucji"), nb.kosztDystrybucji, eps)
            assertEquals(what, g.num("wartosc_depozytu"), nb.wartoscDepozytu, eps)
            assertEquals(what, g.num("pokryte_depozytem"), nb.pokryteDepozytem, eps)
            assertEquals(what, g.num("zwrot_nadplaty"), nb.zwrotNadplaty, eps)
            assertEquals(what, g.num("przepadly_depozyt"), nb.przepadlyDepozyt, eps)
            assertEquals(what, g.num("depozyt_pozostaly"), nb.depozytPozostaly, eps)
            assertEquals(what, 0, nb.missingRceHours)
            assertEquals(what, emptyList<YearMonth>(), nb.missingRcemMonths)
        }
    }
}

/**
 * Port parity on realistic datasets of synthetic Enea CSVs (`src/sharedTest/fixtures`,
 * `tools/testdata/generate_enea_csv.py`): the analysis with the built-in tariffs must give the same
 * numbers as the Python eanalizer (`eanalizer-golden.json`, `tools/testdata/eanalizer_golden.py`).
 * Works on local files only.
 */
class GoldenDatasetTest : GoldenTest("eanalizer-golden.json") {
    private val records = load("enea", 2024, 2025)
    private val frozen = load("enea-freeze", 2023, 2024)
    private val today = LocalDate.parse(golden.getValue("today").jsonPrimitive.content)

    private fun tariffs(household: Household = Household()) =
        HouseholdTariffs(TariffTable.EMPTY, household, today)

    @Test
    fun ratesFileIsTheOneTheGoldenResultsComeFrom() {
        val digest =
            MessageDigest.getInstance("SHA-256").digest(bytes(RateTable.RESOURCE.removePrefix("/")))
        assertEquals(
            "regenerate eanalizer-golden.json (tools/testdata/eanalizer_golden.py)",
            golden.getValue("ratesSha256").jsonPrimitive.content,
            digest.joinToString("") { "%02x".format(it) },
        )
    }

    @Test
    fun loadsAllFiles() {
        assertEquals(golden.getValue("records").jsonPrimitive.int, records.size)
        assertEquals(LocalDateTime.of(2024, 10, 1, 0, 0), records.first().timestamp)
        assertEquals(LocalDateTime.of(2025, 12, 31, 23, 0), records.last().timestamp)
        // The data gap is reported; the spring DST hour is not a real gap.
        val missing =
            Periods.findMissingHours(records).filterNot { Periods.isProbableDstSpringGap(it) }
        assertEquals((10..15).map { LocalDateTime.of(2025, 6, 10, it, 0) }, missing)
    }

    private fun assertMonthly(expected: JsonObject, records: List<HourlyRecord>) {
        val monthly = expected.obj("monthly")
        val rows = Aggregation.monthly(records)
        assertEquals(monthly.keys.toList(), rows.map { it.key })
        for (row in rows) {
            val e = monthly.getValue(row.key).jsonArray.map { it.jsonPrimitive.double }
            val actual = listOf(row.poborPrzed, row.oddaniePrzed, row.pobor, row.oddanie)
            e.zip(actual).forEach { (x, a) -> assertEquals(row.key, x, a, eps) }
        }
        val totals = expected.obj("totals")
        val total = Aggregation.total(rows)
        assertEquals(totals.num("pobor_przed"), total.poborPrzed, eps)
        assertEquals(totals.num("oddanie_przed"), total.oddaniePrzed, eps)
        assertEquals(totals.num("pobor"), total.pobor, eps)
        assertEquals(totals.num("oddanie"), total.oddanie, eps)
    }

    @Test
    fun monthlyAndDailyAggregatesMatchEanalizer() {
        assertMonthly(golden, records)
        assertMonthly(golden.obj("freeze"), frozen)
        val total = Aggregation.total(Aggregation.monthly(records))
        // Daily rows add up to the same totals.
        val daily = Aggregation.daily(records)
        assertEquals(golden.getValue("days").jsonPrimitive.int, daily.size)
        assertEquals(total.pobor, daily.sumOf { it.pobor }, eps)
        val trends = Analyzer.dailyTrends(records)
        assertEquals(golden.getValue("days").jsonPrimitive.int, trends.totalDays)
        assertEquals(golden.getValue("surplusDays").jsonPrimitive.int, trends.surplusDays)
    }

    @Test
    fun builtInTariffsMatchEanalizer() {
        assertTariffs(golden.obj("tariffs"), records, tariffs())
        val year = Periods.filter(records, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31))
        for ((tariff, e) in golden.obj("tariffs")) {
            assertResult(
                "$tariff 2025",
                e.jsonObject.obj("year2025"),
                Analyzer.runFullAnalysis(year, 0.0, tariffs(), tariff),
            )
        }
    }

    @Test
    fun priceFreezeMatchesEanalizer() {
        assertTariffs(golden.obj("freeze").obj("tariffs"), frozen, tariffs())
    }

    @Test
    fun priceFreezeFromMidYearMatchesEanalizer() {
        val later = Periods.filter(frozen, LocalDate.of(2023, 6, 15), LocalDate.of(2024, 3, 10))
        for ((tariff, e) in golden.obj("freeze").obj("tariffs")) {
            fun check(
                key: String,
                capacity: Double = 0.0,
                ratio: Double? = null,
                efficiency: Double = 1.0,
                all: List<HourlyRecord> = frozen,
            ) =
                assertResult(
                    "$tariff $key",
                    e.jsonObject.obj(key),
                    Analyzer.runFullAnalysis(
                        later,
                        capacity,
                        tariffs(),
                        tariff,
                        ratio,
                        efficiency,
                        allRecords = all,
                    ),
                )
            check("later")
            check("laterNoHistory", all = emptyList())
            check("laterStorage", capacity = 5.0, efficiency = 0.9)
            check("laterNetMetering", ratio = 0.8)
        }
    }

    @Test
    fun householdSettingsMatchEanalizer() {
        // The same settings as SETTINGS in eanalizer_golden.py.
        val settings =
            mapOf(
                "farmer" to
                    Household(
                        phases = 3,
                        annualUse = AnnualUse.ABOVE_1200,
                        billingMonths = 2,
                        freezeLimit = FreezeLimit.KWH_4000,
                    ),
                "disability" to
                    Household(
                        annualUse = AnnualUse.BELOW_500,
                        billingMonths = 12,
                        freezeLimit = FreezeLimit.KWH_3600,
                    ),
                "current" to Household(phases = 3, prices = PriceMode.CURRENT),
            )
        for ((tariff, e) in golden.obj("freeze").obj("tariffs")) {
            for ((key, household) in settings) {
                assertResult(
                    "$tariff $key",
                    e.jsonObject.obj(key),
                    Analyzer.runFullAnalysis(frozen, 0.0, tariffs(household), tariff),
                )
            }
        }
    }
}

/**
 * The user's own constant prices must give exactly what the app showed before the built-in tariffs:
 * results saved then, for the table that was the default.
 */
class ConstantPricesRegressionTest : GoldenTest("eanalizer-golden-constant-prices.json") {
    private val records = load("enea", 2024, 2025)
    private val table = TariffTable.default()

    @Test
    fun ownPricesGiveTheSameCostsAsBefore() {
        assertTariffs(golden.obj("tariffs"), records, table)
        val year = Periods.filter(records, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31))
        for ((tariff, e) in golden.obj("tariffs")) {
            assertResult(
                "$tariff 2025",
                e.jsonObject.obj("year2025"),
                Analyzer.runFullAnalysis(year, 0.0, table, tariff, allRecords = records),
            )
        }
    }
}
