package com.theundefined.eanalizer.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.serialization.Serializable

/** Which prices the analysis of past data uses. */
@Serializable
enum class PriceMode {
    /** Prices in force at the time, with the price freeze. */
    HISTORICAL,

    /** Today's prices for the whole range, without the freeze. */
    CURRENT,
}

/**
 * Price-freeze limit the household was entitled to, named after its 2023 kWh value ([key] in the
 * data file). The names are stored in settings and backups, so they must not say why the household
 * had a higher limit (disability is health data).
 */
@Serializable
enum class FreezeLimit(val key: String) {
    KWH_3000("podstawowy"),
    KWH_3600("niepelnosprawnosc"),
    KWH_4000("rolnik-kdr"),
}

/** Annual consumption brackets of the capacity ([capacityKey]) and transition fees. */
@Serializable
enum class AnnualUse(val capacityKey: String, val transitionKey: String) {
    BELOW_500("<500", "<500"),
    FROM_500("500-1200", "500-1200"),
    ABOVE_1200(">1200-2800", ">1200"),
    ABOVE_2800(">2800", ">1200"),
}

/** Household settings that select the rates of the built-in tariffs. */
@Serializable
data class Household(
    /** 1 or 3. */
    val phases: Int = 1,
    val annualUse: AnnualUse = AnnualUse.ABOVE_2800,
    /** Length of the billing period in months, one of [BILLING_MONTHS]. */
    val billingMonths: Int = 1,
    val freezeLimit: FreezeLimit = FreezeLimit.KWH_3000,
    val prices: PriceMode = PriceMode.HISTORICAL,
) {
    internal val phasesKey: String
        get() = if (phases == 3) "3f" else "1f"

    internal val billingKey: String
        get() = (if (billingMonths in BILLING_MONTHS) billingMonths else 1).toString()

    companion object {
        val PHASES = listOf(1, 3)
        val BILLING_MONTHS = listOf(1, 2, 6, 12)
    }
}

/** Net price components with their validity (port of eanalizer `RateTable`). */
class RateTable(csv: String) {
    data class Rate(
        val validFrom: LocalDate,
        val validTo: LocalDate,
        val value: Double,
        val exciseIncluded: Boolean,
        val provisional: Boolean,
    )

    private data class Key(
        val component: String,
        val group: String,
        val zone: String,
        val variant: String,
    )

    private val rates: Map<Key, List<Rate>>

    /** Range of the energy tariff data. */
    val firstDay: LocalDate
    val lastDay: LocalDate

    init {
        val lines = csv.lines().filter { it.isNotBlank() }
        val header = lines.first().trim().split(',')
        fun column(name: String) =
            header.indexOf(name).also { require(it >= 0) { "No column $name" } }
        val component = column("skladnik")
        val group = column("grupa")
        val zone = column("strefa")
        val variant = column("wariant")
        val from = column("valid_from")
        val to = column("valid_to")
        val value = column("wartosc_netto")
        val excise = column("akcyza_w_cenie")
        val provisional = column("prowizoryczne")
        rates =
            lines
                .drop(1)
                .map { it.trim().split(',') }
                .groupBy(
                    { Key(it[component], it[group], it[zone], it[variant]) },
                    {
                        Rate(
                            LocalDate.parse(it[from]),
                            LocalDate.parse(it[to]),
                            it[value].toDouble(),
                            it[excise] == "1",
                            it[provisional] == "1",
                        )
                    },
                )
        val energy = rates.filterKeys { it.component == "energia_taryfowa" }.values.flatten()
        firstDay = energy.minOf { it.validFrom }
        lastDay = energy.maxOf { it.validTo }
    }

    /** Validity ranges of every component, by a readable key (for checking the data). */
    internal fun ranges(): Map<String, List<Rate>> =
        rates.mapKeys { (k, _) -> "${k.component}|${k.group}|${k.zone}|${k.variant}" }

    /** Days on which some rate may change, within the data range. */
    val changeDays: List<LocalDate> by lazy {
        (rates.values.flatten().flatMap { listOf(it.validFrom, it.validTo.plusDays(1)) } + firstDay)
            .filter { it in firstDay..lastDay }
            .distinct()
            .sorted()
    }

    /** The rate of [group], else the one common to all groups; null when there is none. */
    fun find(
        day: LocalDate,
        component: String,
        group: String,
        zone: String = "",
        variant: String = "",
    ): Rate? =
        listOf(group, "").firstNotNullOfOrNull { g ->
            rates[Key(component, g, zone, variant)]?.firstOrNull { day in it.validFrom..it.validTo }
        }

    companion object {
        /** The built-in data, parsed once. */
        val builtIn: RateTable by lazy {
            val stream =
                checkNotNull(RateTable::class.java.getResourceAsStream(RESOURCE)) {
                    "Missing $RESOURCE"
                }
            RateTable(stream.use { it.readBytes() }.toString(Charsets.UTF_8))
        }

        /** Copy of eanalizer `eanalizer/data/enea_tariffs.csv`. */
        const val RESOURCE = "/enea_tariffs.csv"
    }
}

/** Gross rates of one tariff while none of them changes. */
data class RatePeriod(
    val start: LocalDate,
    /** Zone -> price; with a [freeze] the one above the limit. */
    val prices: Map<String, ZonePrice>,
    /** zł/month; with a [freeze] the one after the limit is used up. */
    val fixedFee: Double,
    /** A maximum energy price without a kWh limit applies. */
    val capped: Boolean,
    val provisional: Boolean,
    val freeze: Freeze?,
) {
    /** Prices within the kWh [limit] of the days `[start, end]`. */
    data class Freeze(
        val limit: Double,
        val start: LocalDate,
        val end: LocalDate,
        val prices: Map<String, ZonePrice>,
        val fixedFee: Double,
    )

    /** Fixed fee when [share] of it is frozen. */
    fun fee(share: Double): Double =
        if (freeze == null) fixedFee else share * freeze.fixedFee + (1 - share) * fixedFee

    /** Price of [zone] when [share] of the energy is within the freeze limit. */
    fun blended(zone: String, share: Double): ZonePrice {
        val above = prices.getValue(zone)
        if (freeze == null || share <= 0) return above
        val within = freeze.prices.getValue(zone)
        if (share >= 1) return within
        return ZonePrice(
            zone,
            share * within.energyPrice + (1 - share) * above.energyPrice,
            share * within.distPrice + (1 - share) * above.distPrice,
        )
    }
}

/**
 * Built-in Enea tariffs (seller Enea S.A., distribution Enea Operator) changing in time since 2021,
 * with the price freezes; port of eanalizer `enea_tariffs.py`, whose `docs/taryfy-enea.md` lists
 * sources and assumptions. [today] selects the rates in the [PriceMode.CURRENT] mode.
 */
class EneaTariffs(
    private val household: Household,
    private val today: LocalDate,
    private val rates: RateTable = RateTable.builtIn,
) : TariffSource {
    override val tariffNames: List<String> = NAMES

    private val periods = HashMap<Pair<String, Boolean>, List<RatePeriod>>()
    private val lastDay = DayZonesMemo()

    private fun build(tariff: String, day: LocalDate, prosumer: Boolean): RatePeriod {
        fun find(component: String, zone: String = "", variant: String = "") =
            rates.find(day, component, tariff, zone, variant)
        // A missing rate is an error in the data, never a zero price.
        fun get(component: String, zone: String = "", variant: String = "") =
            checkNotNull(find(component, zone, variant)) {
                "No rate $component $tariff $zone $variant on $day"
            }
        val vat = 1 + get("vat").value / 100
        val excise = get("akcyza").value
        fun energy(rate: RateTable.Rate) =
            (rate.value + if (rate.exciseIncluded) 0.0 else excise) * vat

        val limit =
            find("limit_zamrozenia", variant = household.freezeLimit.key).takeIf {
                household.prices == PriceMode.HISTORICAL
            }
        val surcharges = get("oze").value + get("kogeneracyjna").value
        val fees =
            listOf(
                get("mocowa", variant = household.annualUse.capacityKey),
                get("przejsciowa", variant = household.annualUse.transitionKey),
                get("abonament_dystrybucja", variant = household.billingKey),
                get("abonament_sprzedaz", variant = if (prosumer) "prosument" else "nie-prosument"),
            )
        val feeSum = fees.sumOf { it.value }
        val zones = ZONES.getValue(tariff).first.distinct().sorted()
        var capped = false
        var provisional = fees.any { it.provisional }
        val prices =
            zones.associateWith { zone ->
                val tariffRate = get("energia_taryfowa", zone)
                provisional = provisional || tariffRate.provisional
                val regular = energy(tariffRate)
                val energyPrice =
                    if (limit != null) {
                        val max = energy(get("energia_cena_maksymalna", zone, "ponad-limit"))
                        // In 2023 the tariff itself sets the maximum price above the limit.
                        if (day >= LOWER_PRICE_ABOVE_LIMIT) minOf(max, regular) else max
                    } else
                        find("energia_cena_maksymalna", zone, "bez-limitu")?.let {
                            capped = true
                            minOf(energy(it), regular)
                        } ?: regular
                val dist =
                    (get("siec_zmienna", zone).value + get("jakosciowa").value + surcharges) * vat
                ZonePrice(zone, energyPrice, dist)
            }
        return RatePeriod(
            start = day,
            prices = prices,
            fixedFee = (get("siec_stala", variant = household.phasesKey).value + feeSum) * vat,
            capped = capped,
            provisional = provisional,
            freeze =
                limit?.let {
                    val quality = get("jakosciowa_zamrozona_w_limicie").value
                    RatePeriod.Freeze(
                        limit = it.value,
                        start = it.validFrom,
                        end = it.validTo,
                        prices =
                            zones.associateWith { zone ->
                                ZonePrice(
                                    zone,
                                    energy(get("energia_zamrozona_w_limicie", zone)),
                                    (get("siec_zmienna_zamrozona_w_limicie", zone).value +
                                        quality +
                                        surcharges) * vat,
                                )
                            },
                        fixedFee =
                            (get("siec_stala_zamrozona_w_limicie", variant = household.phasesKey)
                                .value + feeSum) * vat,
                    )
                },
        )
    }

    private fun canonical(tariff: String): String =
        requireNotNull(ZONES.keys.firstOrNull { it.equals(tariff, ignoreCase = true) }) {
            "Unknown tariff $tariff"
        }

    /** Consecutive periods of constant rates; a single one in the [PriceMode.CURRENT] mode. */
    @Synchronized
    fun periods(tariff: String, prosumer: Boolean = false): List<RatePeriod> {
        val name = canonical(tariff)
        return periods.getOrPut(name to prosumer) {
            if (household.prices == PriceMode.CURRENT)
                listOf(build(name, today.coerceIn(rates.firstDay, rates.lastDay), prosumer))
            else
                rates.changeDays.fold(ArrayList<RatePeriod>()) { out, day ->
                    val period = build(name, day, prosumer)
                    val last = out.lastOrNull()
                    if (last == null || period.copy(start = last.start) != last) out += period
                    out
                }
        }
    }

    /** Rates on [day]; outside the data range the nearest known ones. */
    fun periodAt(tariff: String, day: LocalDate, prosumer: Boolean = false): RatePeriod =
        at(periods(tariff, prosumer), day)

    private fun at(periods: List<RatePeriod>, day: LocalDate): RatePeriod {
        val i = periods.binarySearchBy(day) { it.start }
        return periods[if (i >= 0) i else maxOf(-i - 2, 0)]
    }

    override fun dayZones(tariff: String, day: LocalDate): List<ZonePrice?> =
        lastDay.getOrCompute(tariff, day) {
            val name = canonical(tariff)
            val prices = periodAt(name, day).prices
            hourZones(name, Insights.isWorkday(day)).map { prices.getValue(it) }
        }

    private fun hourZones(tariff: String, workday: Boolean): List<String> =
        ZONES.getValue(tariff).let { (work, free) -> if (workday) work else free }

    override fun mostExpensiveZone(tariff: String, day: LocalDate): String? =
        periodAt(tariff, day).prices.values.maxByOrNull { it.price }?.zone

    override fun limitStart(tariff: String, day: LocalDate): LocalDate? =
        periodAt(tariff, day).freeze?.start

    override fun price(
        tariff: String,
        rows: List<SimulationRow>,
        netMeteringRatio: Double?,
        history: List<SimulationRow>,
        prosumer: Boolean,
    ): Pricing {
        val name = canonical(tariff)
        val periods = periods(name, prosumer)
        val hours = ArrayList<Hour>(rows.size)
        var day: LocalDate? = null
        var period = periods.first()
        var zones = emptyList<String>()
        for (row in rows) {
            val date = row.timestamp.toLocalDate()
            if (date != day) {
                day = date
                period = at(periods, date)
                zones = hourZones(name, Insights.isWorkday(date))
            }
            hours += Hour(row, date, period, zones[row.timestamp.hour])
        }
        val freeze =
            if (netMeteringRatio != null) afterCredit(hours, netMeteringRatio)
            else byCounter(hours, history)
        val notes =
            rangeNotes(hours) +
                if (netMeteringRatio != null) emptyList() else missingHourNotes(hours, history)
        return Pricing(
            prices = freeze.prices,
            fees =
                FixedFees { d ->
                    val p = at(periods, d)
                    p.fee(p.freeze?.let { freeze.feeShare(it.start, d) } ?: 0.0)
                },
            averageZonePrices = true,
            info = PriceInfo(spans(hours, freeze.usage), notes),
        )
    }

    private class Hour(
        val row: SimulationRow,
        val day: LocalDate,
        val period: RatePeriod,
        val zone: String,
    )

    private class FreezeResult(
        val prices: List<ZonePrice?>,
        /** Limit period start -> its usage. */
        val usage: Map<LocalDate, LimitUsage>,
        /** Share of the frozen fixed fee in a limit period (by its start) on a day. */
        val feeShare: (LocalDate, LocalDate) -> Double,
    )

    /** Chronological kWh counter reset at the start of each limit period. */
    private fun byCounter(hours: List<Hour>, history: List<SimulationRow>): FreezeResult {
        val prices = ArrayList<ZonePrice?>(hours.size)
        val counters = LinkedHashMap<LocalDate, LimitCounter>()
        val exhausted = HashMap<LocalDate, LocalDate>()
        for (h in hours) {
            val f = h.period.freeze
            if (f == null) {
                prices += h.period.prices.getValue(h.zone)
                continue
            }
            val counter =
                counters.getOrPut(f.start) {
                    var earlier = 0.0
                    for (r in history) {
                        val d = r.timestamp.toLocalDate()
                        if (d < f.start || d > f.end) continue
                        earlier += r.poborZSieci
                        if (earlier >= f.limit - EPSILON_KWH) exhausted.putIfAbsent(f.start, d)
                    }
                    LimitCounter(f.limit, earlier)
                }
            val left = (f.limit - counter.used).let { if (it <= EPSILON_KWH) 0.0 else it }
            val kwh = h.row.poborZSieci
            val within = minOf(kwh, left)
            counter.used += kwh
            counter.within += within
            counter.above += kwh - within
            // Without import: the marginal price, what the next kWh would cost.
            val share = if (kwh > 0) within / kwh else if (left > 0) 1.0 else 0.0
            prices += h.period.blended(h.zone, share)
            if (counter.used >= f.limit - EPSILON_KWH) exhausted.putIfAbsent(f.start, h.day)
        }
        val usage =
            counters.mapValues { (_, c) ->
                LimitUsage(c.limit, c.earlier, c.within, c.above, afterCredit = false)
            }
        return FreezeResult(prices, usage) { start, day ->
            if (day <= (exhausted[start] ?: day)) 1.0 else 0.0
        }
    }

    private class LimitCounter(val limit: Double, val earlier: Double) {
        var used = earlier
        var within = 0.0
        var above = 0.0
    }

    private class Volume {
        var import = 0.0
        var export = 0.0
        var hours = 0
    }

    /** Result of [CreditMeter.solve]. */
    private class CreditShares(
        /** Start of a limit period -> share of its energy within the limit. */
        val shares: Map<LocalDate, Double>,
        val usage: Map<LocalDate, LimitUsage>,
    ) {
        fun of(period: RatePeriod) = period.freeze?.let { shares.getValue(it.start) } ?: 0.0
    }

    /**
     * Net-metering, an approximation: the share of the energy left after the credit that fits in
     * the limit. The energy to pay for in a zone is divided between limit periods by import, the
     * limit by the months of the limit period covered by the range. Keeps only sums by zone and
     * rate period, so [solve] is quick for any length of the range.
     */
    private class CreditMeter(private val ratio: Double) {
        /** Zone -> rate period -> volume, both in the order of appearance. */
        val volumes = LinkedHashMap<String, LinkedHashMap<RatePeriod, Volume>>()
        private val limits = LinkedHashMap<LocalDate, RatePeriod.Freeze>()
        private var period: RatePeriod? = null
        private val current = HashMap<String, Volume>()
        private var first: LocalDate? = null
        private var last: LocalDate? = null

        fun add(period: RatePeriod, zone: String, day: LocalDate, row: SimulationRow) {
            if (period !== this.period) {
                this.period = period
                current.clear()
                period.freeze?.let { limits[it.start] = it }
            }
            if (first == null) first = day
            last = day
            val v =
                current.getOrPut(zone) {
                    volumes.getOrPut(zone) { LinkedHashMap() }.getOrPut(period) { Volume() }
                }
            v.import += row.poborZSieci
            v.export += row.oddanieDoSieci
            v.hours++
        }

        private fun averagePrice(
            byPeriod: Map<RatePeriod, Volume>,
            zone: String,
            shares: CreditShares,
        ): Double {
            val imported = byPeriod.values.sumOf { it.import }
            fun weight(v: Volume) = if (imported > 0) v.import else v.hours.toDouble()
            val sum = byPeriod.entries.sumOf { (p, v) ->
                weight(v) * p.blended(zone, shares.of(p)).price
            }
            return sum / byPeriod.values.sumOf { weight(it) }
        }

        fun solve(): CreditShares {
            val shares = HashMap<LocalDate, Double>()
            limits.keys.forEach { shares[it] = 1.0 }
            val usage = HashMap<LocalDate, LimitUsage>()
            val result = CreditShares(shares, usage)
            val from = first
            val to = last
            if (limits.isEmpty() || from == null || to == null) return result
            val imported = volumes.mapValues { (_, v) -> v.values.sumOf { it.import } }
            val exported = volumes.mapValues { (_, v) -> v.values.sumOf { it.export } }
            var order = emptyList<String>()
            // The order of zones depends on prices and those on the shares; usually one pass.
            for (pass in 0 until volumes.size + 2) {
                val prices = volumes.mapValues { (zone, v) -> averagePrice(v, zone, result) }
                val next = volumes.keys.sortedByDescending { prices.getValue(it) }
                if (next == order) break
                order = next
                val payable = HashMap<String, Double>()
                var credit = 0.0
                for (zone in order) {
                    credit += exported.getValue(zone) * ratio
                    val used = imported.getValue(zone)
                    payable[zone] = maxOf(0.0, used - credit)
                    credit = maxOf(0.0, credit - used)
                }
                for ((start, f) in limits) {
                    val toPay =
                        order
                            .filter { imported.getValue(it) > 0 }
                            .sumOf { zone ->
                                val inPeriod =
                                    volumes.getValue(zone).entries.sumOf { (p, v) ->
                                        if (p.freeze?.start == start) v.import else 0.0
                                    }
                                payable.getValue(zone) * inPeriod / imported.getValue(zone)
                            }
                    val covered = monthCount(maxOf(from, start), minOf(to, f.end))
                    val limit = f.limit * covered / monthCount(start, f.end)
                    val share = if (toPay > 0) minOf(1.0, limit / toPay) else 1.0
                    shares[start] = share
                    usage[start] = LimitUsage(limit, 0.0, toPay * share, toPay * (1 - share), true)
                }
            }
            return result
        }
    }

    private fun afterCredit(hours: List<Hour>, ratio: Double): FreezeResult {
        val meter = CreditMeter(ratio)
        for (h in hours) meter.add(h.period, h.zone, h.day, h.row)
        val solved = meter.solve()
        val blended =
            meter.volumes.mapValues { (zone, byPeriod) ->
                byPeriod.keys.associate { it.start to it.blended(zone, solved.of(it)) }
            }
        val prices = hours.map { blended.getValue(it.zone).getValue(it.period.start) }
        return FreezeResult(prices, solved.usage) { start, _ -> solved.shares[start] ?: 1.0 }
    }

    override fun creditPricing(
        tariff: String,
        netMeteringRatio: Double,
        prosumer: Boolean,
    ): CreditPricing {
        val name = canonical(tariff)
        return DailyCredit(name, periods(name, prosumer), netMeteringRatio)
    }

    private inner class DailyCredit(
        private val tariff: String,
        private val periods: List<RatePeriod>,
        ratio: Double,
    ) : CreditPricing {
        private val meter = CreditMeter(ratio)

        /** Months (by days) spent in each rate period, for the fixed fees. */
        private val months = LinkedHashMap<LocalDate, PeriodMonths>()

        override fun add(day: LocalDate, rows: List<SimulationRow>) {
            val period = at(periods, day)
            months.getOrPut(period.start) { PeriodMonths(period) }.count +=
                1.0 / day.lengthOfMonth()
            val zones = hourZones(tariff, Insights.isWorkday(day))
            for (row in rows) meter.add(period, zones[row.timestamp.hour], day, row)
        }

        override fun settle(): CreditState {
            val solved = meter.solve()
            return CreditState(
                volumes =
                    meter.volumes.flatMap { (zone, byPeriod) ->
                        byPeriod.map { (p, v) ->
                            PricedVolume(p.blended(zone, solved.of(p)), v.import, v.export, v.hours)
                        }
                    },
                fixedFees =
                    months.values.sumOf { m ->
                        val share = m.period.freeze?.let { solved.shares[it.start] ?: 1.0 } ?: 0.0
                        m.count * m.period.fee(share)
                    },
                aboveLimit = solved.usage.values.any { it.above > EPSILON_KWH },
            )
        }
    }

    private class PeriodMonths(val period: RatePeriod) {
        var count = 0.0
    }

    /** Price spans of the range; neighbours of the same kind are merged. */
    private fun spans(hours: List<Hour>, usage: Map<LocalDate, LimitUsage>): List<PriceSpan> {
        if (household.prices == PriceMode.CURRENT)
            return listOf(PriceSpan(hours.first().day, hours.last().day, PriceKind.CURRENT))
        val out = ArrayList<PriceSpan>()
        var previous: RatePeriod? = null
        for (h in hours) {
            val p = h.period
            if (p !== previous) {
                val kind =
                    when {
                        p.freeze != null -> PriceKind.FROZEN
                        p.capped -> PriceKind.CAPPED
                        else -> PriceKind.TARIFF
                    }
                val last = out.lastOrNull()
                if (last?.kind == kind && previous?.freeze?.start == p.freeze?.start)
                    out[out.lastIndex] = last.copy(changes = last.changes + p.start)
                else out += PriceSpan(h.day, h.day, kind, limit = p.freeze?.let { usage[it.start] })
                previous = p
            }
            if (out.last().to != h.day) out[out.lastIndex] = out.last().copy(to = h.day)
        }
        return out
    }

    private fun rangeNotes(hours: List<Hour>): List<PriceNote> = buildList {
        val current = household.prices == PriceMode.CURRENT
        val first = if (current) today else hours.first().day
        val last = if (current) today else hours.last().day
        if (first < rates.firstDay) add(PriceNote.BeforeData(rates.firstDay))
        if (last > rates.lastDay) add(PriceNote.AfterData(rates.lastDay))
        hours
            .firstOrNull { it.period.provisional }
            ?.let { add(PriceNote.Provisional(it.period.start.withDayOfYear(1))) }
    }

    /** Warnings about limit periods whose consumption is known only in part. */
    private fun missingHourNotes(
        hours: List<Hour>,
        history: List<SimulationRow>,
    ): List<PriceNote> =
        hours
            .filter { it.period.freeze != null }
            .groupBy { it.period.freeze!!.start }
            .mapNotNull { (start, known) ->
                val end = known.first().period.freeze!!.end
                val before =
                    history.filter { it.timestamp.toLocalDate().let { d -> d in start..end } }
                val last = known.last().row.timestamp
                val expected = ChronoUnit.HOURS.between(start.atStartOfDay(), last).toInt() + 1
                val missing = expected - known.size - before.size
                if (missing <= MISSING_HOURS_TOLERANCE) null
                else
                    PriceNote.MissingLimitHours(
                        start,
                        missing,
                        before.firstOrNull()?.timestamp?.toLocalDate() ?: known.first().day,
                    )
            }

    /** First days of the periods in which any built-in tariff changes, for browsing. */
    fun changeDays(): List<LocalDate> =
        tariffNames.flatMap { t -> periods(t).map { it.start } }.distinct().sorted()

    /** Rows of [tariff] as an own price table with the list prices of [day]. */
    fun asTable(tariff: String, day: LocalDate, prosumer: Boolean = false): List<TariffZone> {
        val name = canonical(tariff)
        val period = periodAt(name, day, prosumer)
        fun prices(hours: List<String>) =
            hours.map { zone ->
                val p = period.prices.getValue(zone)
                ZonePrice(zone, round6(p.energyPrice), round6(p.distPrice))
            }
        val (work, free) = ZONES.getValue(name)
        return TariffTable.rows(name, prices(work), prices(free), round6(period.fixedFee))
    }

    private fun round6(v: Double) = Math.round(v * 1e6) / 1e6

    companion object {
        private const val EPSILON_KWH = 1e-6

        /** So many missing hours of a limit period don't cause a warning yet. */
        private const val MISSING_HOURS_TOLERANCE = 24

        /** From 2024 the lower of the maximum and the tariff price applies above the limit. */
        private val LOWER_PRICE_ABOVE_LIMIT = LocalDate.of(2024, 1, 1)

        private fun hours(first: String, second: String, inFirst: (Int) -> Boolean) =
            List(24) { if (inFirst(it)) first else second }

        /** Tariff -> zones of the hours of workdays and of weekends/holidays. */
        private val ZONES: Map<String, Pair<List<String>, List<String>>> = run {
            val g11 = List(24) { "stala" }
            val g12 = hours("nocna", "dzienna") { it < 6 || it >= 22 || it in 13..14 }
            linkedMapOf(
                "G11" to (g11 to g11),
                "G12" to (g12 to g12),
                "G12w" to
                    (hours("szczytowa", "pozaszczytowa") { it in 6..20 } to
                        List(24) { "pozaszczytowa" }),
            )
        }

        /** Names of the built-in tariffs. */
        val NAMES: List<String> = ZONES.keys.toList()
    }
}

/**
 * Tariffs used by the analyses: the user's [own] constant prices where a tariff has them, the
 * built-in ones for the rest (port of eanalizer `HouseholdTariffs`).
 */
class HouseholdTariffs(own: TariffTable, household: Household, today: LocalDate) : TariffSource {
    val builtIn = EneaTariffs(household, today)
    private val own = own.withoutOldDefaults()

    override val tariffNames: List<String> =
        (builtIn.tariffNames + this.own.tariffNames).let { names ->
            val ownNames = this.own.tariffNames.associateBy { it.lowercase() }
            names.map { ownNames[it.lowercase()] ?: it }.distinct()
        }

    fun isOwn(tariff: String): Boolean =
        own.tariffNames.any { it.equals(tariff, ignoreCase = true) }

    /** Own prices of [tariff] leave out some hours, so its cost is too low. */
    fun isIncomplete(tariff: String): Boolean =
        isOwn(tariff) && listOf(false, true).any { null in own.hourlyZones(tariff, it) }

    private fun source(tariff: String): TariffSource = if (isOwn(tariff)) own else builtIn

    override fun dayZones(tariff: String, day: LocalDate) = source(tariff).dayZones(tariff, day)

    override fun mostExpensiveZone(tariff: String, day: LocalDate) =
        source(tariff).mostExpensiveZone(tariff, day)

    override fun limitStart(tariff: String, day: LocalDate) = source(tariff).limitStart(tariff, day)

    override fun price(
        tariff: String,
        rows: List<SimulationRow>,
        netMeteringRatio: Double?,
        history: List<SimulationRow>,
        prosumer: Boolean,
    ) = source(tariff).price(tariff, rows, netMeteringRatio, history, prosumer)

    override fun creditPricing(tariff: String, netMeteringRatio: Double, prosumer: Boolean) =
        source(tariff).creditPricing(tariff, netMeteringRatio, prosumer)
}
