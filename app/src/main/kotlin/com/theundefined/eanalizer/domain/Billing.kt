package com.theundefined.eanalizer.domain

import java.time.LocalDate

/** Cost from the last settlement (invoice) date to the end of the data. */
data class BillingToDate(
    val from: LocalDate,
    val to: LocalDate,
    val result: AnalysisResult,
    /** Fixed fees prorated by days (see [FixedFees.prorated]). */
    val fixedFees: Double,
    /** Net-billing settlement of the range, null outside net-billing. */
    val netBilling: NetBillingResult?,
) {
    val days: Int
        get() = (to.toEpochDay() - from.toEpochDay() + 1).toInt()

    /** Energy and distribution (after net-metering credit / deposit), without fixed fees. */
    val usageCost: Double
        get() = netBilling?.let { it.energiaDoZaplaty + it.kosztDystrybucji } ?: result.energyCost

    val total: Double
        get() = netBilling?.calkowityKoszt ?: (result.energyCost + fixedFees)
}

/**
 * State of a settlement period as if it were settled at the end of [date]: total cost (with fixed
 * fees prorated to that day) and the credit left - unused net-metering credit in kWh, or the
 * net-billing deposit left in zł; null without a settlement of exported energy.
 */
data class BillingPoint(
    val date: LocalDate,
    val cost: Double,
    val credit: Double?,
    /**
     * Net-metering only: kWh balance, unused credit minus energy still to pay for (negative when
     * the exported energy did not cover the consumption); null elsewhere.
     */
    val balance: Double? = null,
    /** Per-zone (tariff) split of the day's state; empty with a net-billing settlement. */
    val zones: List<ZoneStats> = emptyList(),
)

/** Cost since the settlement date day by day, and the same days of the year before. */
data class BillingTimeline(
    val current: List<BillingPoint>,
    /** The whole previous cycle (a year before the settlement date up to the day before it). */
    val previous: List<BillingPoint>,
    /** Cycles 2, 3, ... years before the current one (nearest first), as full as [previous]. */
    val older: List<List<BillingPoint>> = emptyList(),
)

object Billing {
    /**
     * Cost of [records] (all data) in `[from, to]` in [tariff] without storage. [settle] turns the
     * simulation and the prorated fixed fees into a net-billing settlement (null = no net-billing).
     * Unlike in [Analyzer.runFullAnalysis], which charges every touched month in full, fixed fees
     * are counted by days.
     *
     * Net-billing limitation: deposits are monthly, so days of the first month before [from] are
     * neither in the period nor in the history - their export creates no deposit.
     */
    fun toDate(
        records: List<HourlyRecord>,
        from: LocalDate,
        to: LocalDate,
        tariffs: TariffSource,
        tariff: String,
        netMeteringRatio: Double? = null,
        settle: (List<SimulationRow>, Double) -> NetBillingResult? = { _, _ -> null },
    ): BillingToDate? {
        val recs = Periods.filter(records, from, to)
        if (recs.isEmpty()) return null
        val result =
            Analyzer.runFullAnalysis(
                recs,
                0.0,
                tariffs,
                tariff,
                netMeteringRatio,
                allRecords = records,
            )
        val fees = result.fees.prorated(from, to)
        return BillingToDate(from, to, result, fees, settle(result.simulation, fees))
    }

    /**
     * [BillingPoint]s of [period] for every day - the last one equals its total and unused credit,
     * and each equals [toDate] up to that day. Days without data carry the previous values. With
     * [settle] (net-billing) the cost and deposit come from settling the rows up to the day, only
     * every [settleStep] days and on the last day (it is much slower).
     */
    fun timeline(
        period: BillingToDate,
        tariffs: TariffSource,
        netMeteringRatio: Double? = null,
        settle: ((List<SimulationRow>, Double) -> NetBillingResult?)? = null,
        settleStep: Int = 7,
    ): List<BillingPoint> {
        val (from, to, result) = period
        val simulation = result.simulation
        // Net-metering with a kWh limit: what fits in the limit depends on the credit of the whole
        // range, so every day has its own prices.
        val reprice = netMeteringRatio != null && result.priceInfo.spans.any { it.limit != null }
        val acc = LinkedHashMap<String, Analyzer.ZoneAcc>()
        val average = result.priceInfo.spans.none { it.kind == PriceKind.OWN }
        val points = ArrayList<BillingPoint>()
        var i = 0
        var day = from
        while (day <= to) {
            val end = day.plusDays(1).atStartOfDay()
            val start = i
            while (i < simulation.size && simulation[i].timestamp < end) i++
            val rows = simulation.subList(0, i)
            var zones: Map<String, Analyzer.ZoneAcc> = acc
            var fees = result.fees
            if (reprice && rows.isNotEmpty()) {
                val pricing =
                    tariffs.price(
                        result.tariff,
                        rows,
                        netMeteringRatio,
                        prosumer = result.prosumer,
                    )
                fees = pricing.fees
                zones =
                    LinkedHashMap<String, Analyzer.ZoneAcc>().also {
                        Analyzer.addToZones(it, Analyzer.withPrices(rows, pricing.prices), average)
                    }
            } else Analyzer.addToZones(acc, simulation.subList(start, i), average)
            val fee = fees.prorated(from, day)
            if (settle != null) {
                val offset = day.toEpochDay() - from.toEpochDay()
                if (offset % settleStep == 0L || day == to)
                    settle(rows, fee)?.let {
                        points += BillingPoint(day, it.calkowityKoszt, it.depozytPozostaly)
                    }
            } else if (netMeteringRatio != null) {
                val (stats, cost, unused) = Analyzer.netMetering(zones, netMeteringRatio)
                val toPay = stats.sumOf { it.energiaDoOplacenia ?: 0.0 }
                points += BillingPoint(day, cost + fee, unused, unused - toPay, stats)
            } else {
                val stats = zones.map { (name, z) -> z.stats(name) }
                points +=
                    BillingPoint(day, stats.sumOf { it.kosztPoboru } + fee, null, null, stats)
            }
            day = day.plusDays(1)
        }
        return points
    }

    /**
     * The cycle a year before a period starting at [from]: from the same date a year earlier to the
     * day before [from]; null when the data ([dataStart]) starts later (a partial cycle would not
     * be comparable).
     */
    fun previousCycle(from: LocalDate, dataStart: LocalDate): Pair<LocalDate, LocalDate>? {
        val start = from.minusYears(1)
        return if (start < dataStart) null else start to from.minusDays(1)
    }

    /** [timeline] of [records] in `[from, to]` ([toDate] without storage); empty without data. */
    fun timelineOf(
        records: List<HourlyRecord>,
        from: LocalDate,
        to: LocalDate,
        tariffs: TariffSource,
        tariff: String,
        netMeteringRatio: Double? = null,
        settle: ((List<SimulationRow>, Double) -> NetBillingResult?)? = null,
    ): List<BillingPoint> =
        toDate(records, from, to, tariffs, tariff, netMeteringRatio)?.let {
            timeline(it, tariffs, netMeteringRatio, settle)
        } ?: emptyList()
}
