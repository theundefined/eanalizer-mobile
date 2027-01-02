package com.theundefined.eanalizer.domain

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/**
 * Where tariff prices come from: the user's constant table ([TariffTable]), the built-in Enea
 * tariffs changing in time ([EneaTariffs]) or both ([HouseholdTariffs]).
 *
 * The price of an hour that is paid comes only from [price], called by [Analyzer.runFullAnalysis],
 * and is stored in [SimulationRow.price]; everything downstream reads it from there. In the years
 * of the price freeze it depends on the consumption since the beginning of the year, so it can't be
 * told from the date alone.
 */
interface TariffSource {
    val tariffNames: List<String>

    /**
     * Zone of each hour 0..23 of [day] with its list price (during a freeze: above the kWh limit),
     * null for hours outside every zone. Good for telling zones apart and ordering them.
     */
    fun dayZones(tariff: String, day: LocalDate): List<ZonePrice?>

    /** Name of the zone with the highest list price on [day]. */
    fun mostExpensiveZone(tariff: String, day: LocalDate): String?

    /** First day of the price-freeze limit period covering [day]; null when there is none. */
    fun limitStart(tariff: String, day: LocalDate): LocalDate?

    /**
     * Prices of the grid import of [rows] (not empty, in time order) and the fixed fees. [history]:
     * rows before the first one in the same limit period, they only use the limit up. With
     * [netMeteringRatio] the limit is used by the energy left after the credit, known only for the
     * whole range, and [history] is not used. [prosumer] selects the seller's fixed fee.
     */
    fun price(
        tariff: String,
        rows: List<SimulationRow>,
        netMeteringRatio: Double? = null,
        history: List<SimulationRow> = emptyList(),
        prosumer: Boolean = false,
    ): Pricing

    /**
     * Net-metering of a range growing day by day, giving for each day the same prices as [price];
     * null when prices don't depend on the energy left after the credit.
     */
    fun creditPricing(
        tariff: String,
        netMeteringRatio: Double,
        prosumer: Boolean = false,
    ): CreditPricing? = null
}

/** See [TariffSource.creditPricing]. */
interface CreditPricing {
    /** Adds the next [day] with its [rows] (none when the data has a gap). */
    fun add(day: LocalDate, rows: List<SimulationRow>)

    /** State as if the range were settled after the last added day. */
    fun settle(): CreditState
}

class CreditState(
    /** Volumes by zone (in the order of appearance) and price. */
    val volumes: List<PricedVolume>,
    /** Fixed fees prorated by days, see [FixedFees.prorated]. */
    val fixedFees: Double,
    /** Some energy is above the kWh limit. */
    val aboveLimit: Boolean,
)

/** Energy of [hours] hours with the same zone and price. */
class PricedVolume(val price: ZonePrice, val pobor: Double, val oddanie: Double, val hours: Int)

/** Zone and list price of the hour of [ts]; see [TariffSource.dayZones]. */
fun TariffSource.resolve(ts: LocalDateTime, tariff: String): ZonePrice? =
    dayZones(tariff, ts.toLocalDate())[ts.hour]

/** Last result of [TariffSource.dayZones]: callers go through the hours day by day. */
internal class DayZonesMemo {
    private class Entry(val tariff: String, val day: LocalDate, val zones: List<ZonePrice?>)

    @Volatile private var last: Entry? = null

    fun getOrCompute(
        tariff: String,
        day: LocalDate,
        compute: () -> List<ZonePrice?>,
    ): List<ZonePrice?> {
        last?.let { if (it.day == day && it.tariff == tariff) return it.zones }
        return compute().also { last = Entry(tariff, day, it) }
    }
}

/** Result of [TariffSource.price]. */
class Pricing(
    /** Price of each row, null outside every zone. */
    val prices: List<ZonePrice?>,
    val fees: FixedFees,
    /** Prices vary within a zone, so the zone price is an average. */
    val averageZonePrices: Boolean,
    val info: PriceInfo,
)

/** Monthly fixed fees (gross) that may change in time. */
class FixedFees
private constructor(private val constant: Double?, private val rateOn: (LocalDate) -> Double) {
    constructor(monthly: Double) : this(monthly, { monthly })

    /** [rateOn] gives the monthly rate in force on a day. */
    constructor(rateOn: (LocalDate) -> Double) : this(null, rateOn)

    /** Fee of a whole month; a rate change within the month is weighted by days. */
    fun month(month: YearMonth): Double =
        constant ?: sumOfDays(month.atDay(1), month.atEndOfMonth()) / month.lengthOfMonth()

    /** Every month touched by `[from, to]` in full. */
    fun months(from: LocalDate, to: LocalDate): Double {
        val first = YearMonth.from(from)
        val count = monthCount(from, to)
        return if (constant != null) constant * count
        else (0 until count).sumOf { month(first.plusMonths(it.toLong())) }
    }

    /** Days of `[from, to]` only: each month counts with the share of its days in the range. */
    fun prorated(from: LocalDate, to: LocalDate): Double {
        if (to < from) return 0.0
        var sum = 0.0
        var m = YearMonth.from(from)
        while (m <= YearMonth.from(to)) {
            val start = maxOf(from, m.atDay(1))
            val end = minOf(to, m.atEndOfMonth())
            sum +=
                if (constant != null)
                    constant * (end.toEpochDay() - start.toEpochDay() + 1) / m.lengthOfMonth()
                else sumOfDays(start, end) / m.lengthOfMonth()
            m = m.plusMonths(1)
        }
        return sum
    }

    private fun sumOfDays(from: LocalDate, to: LocalDate): Double {
        var sum = 0.0
        var day = from
        while (day <= to) {
            sum += rateOn(day)
            day = day.plusDays(1)
        }
        return sum
    }
}

/** Number of calendar months touched by `[from, to]`. */
internal fun monthCount(from: LocalDate, to: LocalDate): Int =
    (to.year - from.year) * 12 + to.monthValue - from.monthValue + 1

enum class PriceKind {
    /** The user's own constant prices. */
    OWN,

    /** Today's built-in rates applied to the whole range. */
    CURRENT,

    /** Approved tariff. */
    TARIFF,

    /** Maximum energy price without a kWh limit. */
    CAPPED,

    /** Prices frozen up to a kWh limit. */
    FROZEN,
}

/** Consumption against the freeze limit of one limit period, kWh. */
data class LimitUsage(
    val limit: Double,
    /** Used before the analysed range (known from earlier data). */
    val earlier: Double,
    val within: Double,
    val above: Double,
    /** Net-metering: counted on the energy left after the credit, an approximation. */
    val afterCredit: Boolean,
)

/** Part of the analysed range with one kind of prices. */
data class PriceSpan(
    val from: LocalDate,
    val to: LocalDate,
    val kind: PriceKind,
    /** Days within the span on which a rate changed. */
    val changes: List<LocalDate> = emptyList(),
    val limit: LimitUsage? = null,
)

sealed interface PriceNote {
    /** No rates before [first]: the earliest known ones were used. */
    data class BeforeData(val first: LocalDate) : PriceNote

    /** No rates after [last]: the latest known ones were used. */
    data class AfterData(val last: LocalDate) : PriceNote

    /** Energy prices from [since] are not approved yet. */
    data class Provisional(val since: LocalDate) : PriceNote

    /**
     * [hours] hours since [limitStart] are missing in the data (the first known one is on
     * [firstKnown]), so less of the limit was used than in reality and the cost may be too low.
     */
    data class MissingLimitHours(
        val limitStart: LocalDate,
        val hours: Int,
        val firstKnown: LocalDate,
    ) : PriceNote

    /**
     * Own prices of [tariff] leave out [hours] hours of the range: their [kwh] of import cost
     * nothing, so the cost is too low.
     */
    data class Unpriced(val tariff: String, val hours: Int, val kwh: Double) : PriceNote
}

/** What prices an analysis used, for the user. */
data class PriceInfo(
    val spans: List<PriceSpan> = emptyList(),
    val notes: List<PriceNote> = emptyList(),
) {
    /** Some hours have no price, so the cost can't be compared with other tariffs. */
    val incomplete: Boolean
        get() = notes.any { it is PriceNote.Unpriced }

    /**
     * Net-metering above the kWh limit: the limit grows with every month of the range, so a longer
     * range may cost less.
     */
    val growingLimit: Boolean
        get() = spans.any { s -> s.limit?.let { it.afterCredit && it.above > 0 } ?: false }
}
