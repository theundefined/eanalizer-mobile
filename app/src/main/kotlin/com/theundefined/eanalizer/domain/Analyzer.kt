package com.theundefined.eanalizer.domain

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Per-zone totals; net-metering fields are set only when a ratio is used. [price] (energy +
 * distribution per kWh) and its part [distPrice] are averages weighted by import when prices change
 * in time.
 */
data class ZoneStats(
    val zone: String,
    val price: Double,
    val distPrice: Double,
    val poborZSieci: Double,
    val oddanieDoSieci: Double,
    val kosztPoboru: Double,
    val magazynWStrefie: Double? = null,
    val kredytZPoprzedniej: Double? = null,
    val energiaDoOplacenia: Double? = null,
)

/** One simulated hour (kWh). */
data class SimulationRow(
    val timestamp: LocalDateTime,
    val poborZSieci: Double,
    val oddanieDoSieci: Double,
    val poborZMagazynu: Double,
    val oddanieDoMagazynu: Double,
    val stanMagazynu: Double,
    /** Part of [oddanieDoMagazynu] taken from the grid (included in [poborZSieci]). */
    val zSieciDoMagazynu: Double = 0.0,
    /**
     * Zone and price of the grid import in this hour, null outside every zone. Given explicitly, so
     * that an unpriced hour is never taken for a free one.
     */
    val price: ZonePrice?,
) {
    val energyPrice: Double
        get() = price?.energyPrice ?: 0.0

    val distPrice: Double
        get() = price?.distPrice ?: 0.0
}

/**
 * Storage behaviour beyond capacity and efficiency. [usableFraction] of the capacity can be used
 * (depth of discharge); [powerKw] limits charging and discharging per hour (0 = no limit). With
 * [gridCharging] the storage is also charged from the grid in the cheapest zone of a multi-zone
 * tariff, up to yesterday's deficit in the more expensive zones (a forecast that uses only past
 * data), and is not discharged in the cheapest zone.
 */
data class StorageOptions(
    val usableFraction: Double = 1.0,
    val powerKw: Double = 0.0,
    val gridCharging: Boolean = false,
)

data class AnalysisResult(
    val tariff: String,
    val zones: List<ZoneStats>,
    val totalCost: Double,
    val fixedFees: Double,
    val energyCost: Double,
    val savings: Double,
    val unusedCredit: Double?,
    val months: Int,
    val totalPoborPrzed: Double,
    val totalOddaniePrzed: Double,
    val simulation: List<SimulationRow>,
    /** Monthly fixed fees in the range (and around it). */
    val fees: FixedFees,
    val priceInfo: PriceInfo,
    /** The household exports energy, which selects the seller's fixed fee. */
    val prosumer: Boolean,
    /** See [Pricing.averageZonePrices]. */
    val averageZonePrices: Boolean,
)

data class DailyTrends(val totalDays: Int, val surplusDays: Int) {
    val percent: Double
        get() = if (totalDays > 0) surplusDays * 100.0 / totalDays else 0.0
}

/** Port of eanalizer `core.py` analyses. */
object Analyzer {
    /** Volumes and cost of one zone; with [average] its price is not that of [first]. */
    internal class ZoneAcc(private val first: ZonePrice, private val average: Boolean) {
        var pobor = 0.0
            private set

        var oddanie = 0.0
            private set

        var koszt = 0.0
            private set

        private var kosztDystrybucji = 0.0
        private var hours = 0
        private var priceSum = 0.0
        private var distPriceSum = 0.0

        /** Average price: cost / import, without import the mean over the zone's hours. */
        val price: Double
            get() =
                when {
                    !average -> first.price
                    pobor > 0 -> koszt / pobor
                    else -> priceSum / hours
                }

        val distPrice: Double
            get() =
                when {
                    !average -> first.distPrice
                    pobor > 0 -> kosztDystrybucji / pobor
                    else -> distPriceSum / hours
                }

        fun add(p: ZonePrice, pobor: Double, oddanie: Double, hours: Int = 1) {
            this.pobor += pobor
            this.oddanie += oddanie
            koszt += pobor * if (average) p.price else first.price
            kosztDystrybucji += pobor * p.distPrice
            this.hours += hours
            priceSum += hours * p.price
            distPriceSum += hours * p.distPrice
        }

        fun stats(name: String) = ZoneStats(name, price, distPrice, pobor, oddanie, koszt)
    }

    /** Sums priced [rows] per zone into [into]. */
    internal fun addToZones(
        into: MutableMap<String, ZoneAcc>,
        rows: List<SimulationRow>,
        average: Boolean,
    ) {
        for (row in rows) {
            val p = row.price ?: continue
            into
                .getOrPut(p.zone) { ZoneAcc(p, average) }
                .add(p, row.poborZSieci, row.oddanieDoSieci)
        }
    }

    internal fun withPrices(rows: List<SimulationRow>, prices: List<ZonePrice?>) =
        rows.mapIndexed { i, row -> row.copy(price = prices[i]) }

    /**
     * Net-metering of zone volumes [acc]: exported energy times [ratio] becomes credit consumed in
     * zones ordered by price (most expensive first), leftover credit rolling over to cheaper zones.
     * Returns zone stats (in the order of [acc]), the energy cost and the unused credit.
     */
    internal fun netMetering(
        acc: Map<String, ZoneAcc>,
        ratio: Double,
    ): Triple<List<ZoneStats>, Double, Double> {
        var cost = 0.0
        var rollover = 0.0
        val byName = HashMap<String, ZoneStats>()
        for ((name, z) in acc.entries.sortedByDescending { it.value.price }) {
            val magazyn = z.oddanie * ratio
            val kredyt = magazyn + rollover
            val doZaplaty = maxOf(0.0, z.pobor - kredyt)
            cost += doZaplaty * z.price
            byName[name] =
                z.stats(name)
                    .copy(
                        kosztPoboru = doZaplaty * z.price,
                        magazynWStrefie = magazyn,
                        kredytZPoprzedniej = rollover,
                        energiaDoOplacenia = doZaplaty,
                    )
            rollover = maxOf(0.0, kredyt - z.pobor)
        }
        return Triple(acc.keys.map { byName.getValue(it) }, cost, rollover)
    }

    /**
     * Hour by hour simulation of a storage (see [runFullAnalysis]), empty at the start; rows are
     * not priced yet. Grid charging compares list prices of the day.
     */
    private fun simulate(
        records: List<HourlyRecord>,
        capacity: Double,
        tariffs: TariffSource,
        tariff: String,
        storageEfficiency: Double,
        options: StorageOptions,
    ): List<SimulationRow> {
        val usable = capacity * options.usableFraction.coerceIn(0.0, 1.0)
        val power = if (options.powerKw > 0) options.powerKw else Double.POSITIVE_INFINITY
        var stan = 0.0
        var deficitYesterday = 0.0
        var deficitToday = 0.0
        var day: LocalDate? = null
        var zones = emptyList<ZonePrice?>()
        // Cheapest price of the day, set only when it is cheaper than another zone.
        var cheapest: Double? = null
        val sim = ArrayList<SimulationRow>(records.size)

        for (r in records) {
            val date = r.timestamp.toLocalDate()
            if (date != day) {
                if (day != null) deficitYesterday = deficitToday
                deficitToday = 0.0
                day = date
                if (options.gridCharging) {
                    zones = tariffs.dayZones(tariff, date)
                    val prices = zones.mapNotNull { it?.price }
                    cheapest = prices.minOrNull()?.takeIf { min -> prices.any { it > min + 1e-9 } }
                }
            }
            val min = cheapest
            val cheapHour =
                min != null && (zones[r.timestamp.hour]?.price ?: Double.MAX_VALUE) <= min + 1e-9
            var zMag = 0.0
            var doMag = 0.0
            var zSieciDoMag = 0.0
            var zSieci = 0.0
            var doSieci = 0.0
            fun chargeRoom() =
                if (storageEfficiency > 0) (usable - stan).coerceAtLeast(0.0) / storageEfficiency
                else Double.POSITIVE_INFINITY
            if (r.oddaniePrzed > r.poborPrzed) {
                val nadwyzka = r.oddaniePrzed - r.poborPrzed
                doMag = minOf(nadwyzka, chargeRoom(), power)
                stan += doMag * storageEfficiency
                doSieci = nadwyzka - doMag
            } else if (r.poborPrzed > r.oddaniePrzed) {
                val niedobor = r.poborPrzed - r.oddaniePrzed
                if (options.gridCharging && !cheapHour) deficitToday += niedobor
                if (!cheapHour) zMag = minOf(niedobor, stan, power)
                stan -= zMag
                zSieci = niedobor - zMag
            }
            if (cheapHour && storageEfficiency > 0) {
                val target = minOf(usable, deficitYesterday)
                val need = (target - stan).coerceAtLeast(0.0) / storageEfficiency
                zSieciDoMag = minOf(need, chargeRoom(), (power - doMag).coerceAtLeast(0.0))
                stan += zSieciDoMag * storageEfficiency
                doMag += zSieciDoMag
                zSieci += zSieciDoMag
            }
            sim +=
                SimulationRow(
                    r.timestamp,
                    zSieci,
                    doSieci,
                    zMag,
                    doMag,
                    stan,
                    zSieciDoMag,
                    price = null,
                )
        }
        return sim
    }

    /**
     * Simulates a physical storage of [capacity] kWh (0 = no storage) on pre-balancing volumes,
     * [storageEfficiency] applied on charging, [options] for usable capacity, power and grid
     * charging, then prices consumption per zone. With [netMeteringRatio] exported energy becomes
     * credit consumed in zones ordered by price (most expensive first), leftover credit rolling
     * over to cheaper zones.
     *
     * [allRecords]: all data of the household. Earlier records use up the price-freeze kWh limit of
     * the year in which [records] start, and any export in it makes the household a prosumer.
     */
    fun runFullAnalysis(
        records: List<HourlyRecord>,
        capacity: Double,
        tariffs: TariffSource,
        tariff: String,
        netMeteringRatio: Double? = null,
        storageEfficiency: Double = 1.0,
        options: StorageOptions = StorageOptions(),
        allRecords: List<HourlyRecord> = emptyList(),
    ): AnalysisResult {
        fun flows(rs: List<HourlyRecord>) =
            simulate(rs, capacity, tariffs, tariff, storageEfficiency, options)
        val prosumer = records.any { it.oddaniePrzed > 0 } || allRecords.any { it.oddaniePrzed > 0 }
        val raw = flows(records)
        val acc = LinkedHashMap<String, ZoneAcc>()
        var sim = raw
        var fees = FixedFees(0.0)
        var info = PriceInfo()
        var average = false
        var fixed = 0.0
        var months = 0
        if (raw.isNotEmpty()) {
            val start = raw.first().timestamp
            val from = start.toLocalDate()
            val to = raw.last().timestamp.toLocalDate()
            val limitStart =
                if (netMeteringRatio == null) tariffs.limitStart(tariff, from)?.atStartOfDay()
                else null
            val earlier =
                if (limitStart == null) emptyList()
                else flows(allRecords.filter { it.timestamp >= limitStart && it.timestamp < start })
            val pricing = tariffs.price(tariff, raw, netMeteringRatio, earlier, prosumer)
            sim = withPrices(raw, pricing.prices)
            average = pricing.averageZonePrices
            addToZones(acc, sim, average)
            fees = pricing.fees
            info = pricing.info
            fixed = fees.months(from, to)
            months = monthCount(from, to)
        }

        val zones: List<ZoneStats>
        var energyCost: Double
        var unused: Double? = null
        if (netMeteringRatio != null) {
            val (z, cost, u) = netMetering(acc, netMeteringRatio)
            zones = z
            energyCost = cost
            unused = u
        } else {
            zones = acc.map { (name, z) -> z.stats(name) }
            energyCost = zones.sumOf { it.kosztPoboru }
        }
        val poborPrzed = records.sumOf { it.poborPrzed }
        return AnalysisResult(
            tariff = tariff,
            zones = zones,
            totalCost = energyCost + fixed,
            fixedFees = fixed,
            energyCost = energyCost,
            // Grid energy that went into the storage isn't consumption.
            savings =
                poborPrzed - zones.sumOf { it.poborZSieci } + sim.sumOf { it.zSieciDoMagazynu },
            unusedCredit = unused,
            months = months,
            totalPoborPrzed = poborPrzed,
            totalOddaniePrzed = records.sumOf { it.oddaniePrzed },
            simulation = sim,
            fees = fees,
            priceInfo = info,
            prosumer = prosumer,
            averageZonePrices = average,
        )
    }

    /** Runs [runFullAnalysis] for every tariff of [tariffs], cheapest first. */
    fun compareTariffs(
        records: List<HourlyRecord>,
        capacity: Double,
        tariffs: TariffSource,
        netMeteringRatio: Double? = null,
        storageEfficiency: Double = 1.0,
        options: StorageOptions = StorageOptions(),
        allRecords: List<HourlyRecord> = emptyList(),
    ): List<AnalysisResult> {
        if (records.isEmpty()) return emptyList()
        return tariffs.tariffNames
            .map {
                runFullAnalysis(
                    records,
                    capacity,
                    tariffs,
                    it,
                    netMeteringRatio,
                    storageEfficiency,
                    options,
                    allRecords,
                )
            }
            .sortedBy { it.totalCost }
    }

    /**
     * Suggested storage size: max of (a) the largest daily post-balancing consumption on a
     * net-export day and (b) the largest daily pre-balancing consumption in the most expensive zone
     * of [tariff].
     */
    fun optimalCapacity(
        records: List<HourlyRecord>,
        tariffs: TariffSource,
        tariff: String,
    ): Double {
        if (records.isEmpty()) return 0.0
        val byDay = records.groupBy { it.timestamp.toLocalDate() }
        val forExport =
            byDay.values
                .filter { day -> day.sumOf { it.oddanie } > day.sumOf { it.pobor } }
                .maxOfOrNull { day -> day.sumOf { it.pobor } } ?: 0.0
        val forArbitrage =
            byDay.maxOfOrNull { (day, rs) ->
                val expensive = tariffs.mostExpensiveZone(tariff, day)
                val zones = tariffs.dayZones(tariff, day)
                rs.sumOf { r ->
                    if (expensive != null && zones[r.timestamp.hour]?.zone == expensive)
                        r.poborPrzed
                    else 0.0
                }
            } ?: 0.0
        return maxOf(forExport, forArbitrage)
    }

    /** Days where post-balancing export exceeded import. */
    fun dailyTrends(records: List<HourlyRecord>): DailyTrends {
        val days: Map<LocalDate, List<HourlyRecord>> =
            records.groupBy { it.timestamp.toLocalDate() }
        return DailyTrends(
            days.size,
            days.values.count { d -> d.sumOf { it.oddanie } > d.sumOf { it.pobor } },
        )
    }
}
