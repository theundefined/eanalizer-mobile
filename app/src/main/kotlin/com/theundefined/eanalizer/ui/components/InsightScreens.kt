package com.theundefined.eanalizer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.theundefined.eanalizer.R
import com.theundefined.eanalizer.data.local.ReportPrefs
import com.theundefined.eanalizer.data.local.SettlementMode
import com.theundefined.eanalizer.domain.AggregateRow
import com.theundefined.eanalizer.domain.Insights
import com.theundefined.eanalizer.domain.StorageEconomics
import com.theundefined.eanalizer.domain.StorageScenario
import com.theundefined.eanalizer.domain.resolve
import com.theundefined.eanalizer.ui.Analysis
import com.theundefined.eanalizer.ui.EanalizerViewModel
import com.theundefined.eanalizer.ui.UiState
import com.theundefined.eanalizer.ui.formatDecimalList
import com.theundefined.eanalizer.ui.kwh
import com.theundefined.eanalizer.ui.num
import com.theundefined.eanalizer.ui.parseDecimalList
import com.theundefined.eanalizer.ui.zl

/** "Okres analizy: …" line shown on every report based on the selected period. */
@Composable
fun PeriodInfo(a: Analysis) {
    MutedText(
        stringResource(R.string.analysis_period, a.from.toString(), a.to.toString(), a.recordCount)
    )
}

@Composable
private fun EmptyOrLoading(state: UiState) {
    SectionCard {
        if (state.analyzing || state.loadingLocal) LinearProgressIndicator(Modifier.fillMaxWidth())
        else MutedText(stringResource(R.string.no_data_in_period))
    }
}

private fun pct(v: Double) = num(v * 100, 0) + "%"

// ---- Monthly bills ----------------------------------------------------------------------------

@Composable
fun BillsScreen(state: UiState, onBack: () -> Unit) {
    val a = state.analysis
    SubScreen(stringResource(R.string.screen_bills), onBack) {
        item { MutedText(stringResource(R.string.bills_info)) }
        if (a == null || a.bills.isEmpty()) {
            item { EmptyOrLoading(state) }
            return@SubScreen
        }
        item {
            PeriodInfo(a)
            PriceInfoRows(a.result.priceInfo, a.inputs.today)
        }
        if (state.prefs.mode == SettlementMode.NET_METERING) {
            item {
                Text(
                    stringResource(R.string.bills_net_metering),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        val bills = a.bills.reversed()
        items(bills.size, key = { bills[it].month.toString() }) { i ->
            val b = bills[i]
            SectionCard(title = b.month.toString()) {
                val w = listOf(1.3f, 1f, 1f, 1f)
                TableRow(
                    listOf(
                        stringResource(R.string.zone),
                        stringResource(R.string.from_grid),
                        stringResource(R.string.bills_energy),
                        stringResource(R.string.bills_distribution),
                    ),
                    header = true,
                    weights = w,
                )
                b.lines.forEach { l ->
                    TableRow(
                        listOf(l.zone, kwh(l.kwh), zl(l.energyCost), zl(l.distCost)),
                        weights = w,
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                ValueRow(stringResource(R.string.bills_energy_total), zl(b.energyCost))
                b.coveredByDeposit?.let {
                    if (it > 0) ValueRow(stringResource(R.string.nb_covered), "-" + zl(it))
                }
                ValueRow(stringResource(R.string.bills_distribution_total), zl(b.distCost))
                ValueRow(stringResource(R.string.bills_fixed), zl(b.fixedFee))
                b.refund?.let {
                    if (it > 0) ValueRow(stringResource(R.string.nb_refund), "-" + zl(it))
                }
                ValueRow(stringResource(R.string.bills_total), zl(b.total), emphasized = true)
            }
        }
    }
}

// ---- Storage profitability --------------------------------------------------------------------

@Composable
fun StorageScreen(state: UiState, viewModel: EanalizerViewModel, onBack: () -> Unit) {
    val a = state.analysis
    val rp = state.reportPrefs
    LaunchedEffect(a, rp.storageCapacities, rp.storageSelected, rp.storageSim()) {
        if (a != null) viewModel.loadStorage()
    }
    SubScreen(stringResource(R.string.screen_storage), onBack) {
        item { MutedText(stringResource(R.string.storage_info)) }
        if (a == null) {
            item { EmptyOrLoading(state) }
            return@SubScreen
        }
        item {
            PeriodInfo(a)
            PriceInfoRows(a.outlookPrices, a.inputs.today)
        }
        item { StorageParamsCard(rp, viewModel) }
        item { StorageFinanceCard(state, viewModel) }
        val s = state.storage
        if (s.loading || s.forAnalysis !== a || s.costs.isEmpty()) {
            item { SectionCard { LinearProgressIndicator(Modifier.fillMaxWidth()) } }
            return@SubScreen
        }
        val finance = rp.storageFinance()
        val scenarios =
            StorageEconomics.scenarios(
                s.costs.keys,
                java.time.temporal.ChronoUnit.DAYS.between(a.from, a.to).toInt() + 1,
                finance,
            ) {
                s.costs.getValue(it)
            }
        val sized = scenarios.filter { it.capacity > 0 }
        val best = sized.filter { it.netGain > 0 }.maxByOrNull { it.netGain }
        item {
            val pick = { c: Double -> viewModel.updateReportPrefs { it.copy(storageSelected = c) } }
            val selected =
                sized.firstOrNull { it.capacity == rp.storageSelected }
                    ?: best
                    ?: sized.firstOrNull()
            LaunchedEffect(selected?.capacity, s.forAnalysis, s.sim) {
                selected?.let { viewModel.loadStorageDetail(it.capacity) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionCard(
                    title = stringResource(R.string.storage_gain_chart, finance.horizonYears)
                ) {
                    ValueBarChart(
                        keys = sized.map { num(it.capacity, 1) + " kWh" },
                        values = sized.map { it.netGain },
                        label = { i ->
                            val sc = sized[i]
                            stringResource(
                                R.string.storage_gain_value,
                                num(sc.capacity, 1),
                                zl(sc.netGain),
                                sc.marginalPerKwh?.let { zl(it) } ?: "—",
                            )
                        },
                        hint = stringResource(R.string.storage_gain_hint),
                        selected = sized.indexOf(selected).takeIf { it >= 0 },
                        onSelect = { pick(sized[it].capacity) },
                    )
                }
                SectionCard {
                    val w = listOf(1.0f, 1.0f, 0.8f, 1.1f)
                    TableRow(
                        listOf(
                            stringResource(R.string.storage_capacity_col),
                            stringResource(R.string.storage_savings_col),
                            stringResource(R.string.storage_payback_col),
                            stringResource(R.string.storage_gain_col, finance.horizonYears),
                        ),
                        header = true,
                        weights = w,
                    )
                    scenarios.forEach { sc ->
                        val marks = if (sc == best) " ★" else ""
                        Box(
                            Modifier.clickable(enabled = sc.capacity > 0) { pick(sc.capacity) }
                                .then(
                                    if (sc == selected)
                                        Modifier.background(
                                            MaterialTheme.colorScheme.secondaryContainer,
                                            RoundedCornerShape(4.dp),
                                        )
                                    else Modifier
                                )
                                .padding(vertical = 2.dp)
                        ) {
                            TableRow(
                                listOf(
                                    num(sc.capacity, 1) + " kWh" + marks,
                                    if (sc.capacity == 0.0) zl(sc.cost) else zl(sc.annualSavings),
                                    sc.paybackYears?.let {
                                        stringResource(R.string.years, num(it, 1))
                                    } ?: "—",
                                    if (sc.capacity == 0.0) "—" else zl(sc.netGain),
                                ),
                                weights = w,
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    MutedText(stringResource(R.string.storage_legend, finance.horizonYears))
                }
                if (selected != null) StorageDetailCard(state, a, selected)
            }
        }
    }
}

/** Physical storage parameters (simulation on this screen only). */
@Composable
private fun StorageParamsCard(rp: ReportPrefs, viewModel: EanalizerViewModel) {
    fun update(t: (ReportPrefs) -> ReportPrefs) = viewModel.updateReportPrefs(t)
    SectionCard(title = stringResource(R.string.storage_params)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DecimalField(
                label = stringResource(R.string.storage_power),
                value = rp.storagePowerKw,
                modifier = Modifier.weight(1f),
                valid = { it >= 0 },
            ) { v ->
                update { it.copy(storagePowerKw = v) }
            }
            DecimalField(
                label = stringResource(R.string.storage_usable),
                value = Math.round(rp.storageUsableFraction * 1000) / 10.0,
                modifier = Modifier.weight(1f),
                valid = { it > 0 && it <= 100 },
            ) { v ->
                update { it.copy(storageUsableFraction = v / 100) }
            }
        }
        DecimalField(
            label = stringResource(R.string.storage_efficiency),
            value = Math.round(rp.storageEfficiency * 1000) / 10.0,
            modifier = Modifier.fillMaxWidth(),
            valid = { it > 0 && it <= 100 },
        ) { v ->
            update { it.copy(storageEfficiency = v / 100) }
        }
        MutedText(stringResource(R.string.storage_params_hint))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.storage_grid_charging))
                MutedText(stringResource(R.string.storage_grid_charging_hint))
            }
            Switch(
                checked = rp.storageGridCharging,
                onCheckedChange = { on -> update { it.copy(storageGridCharging = on) } },
            )
        }
    }
}

/** Investment, subsidy and long-term assumptions (report settings only). */
@Composable
private fun StorageFinanceCard(state: UiState, viewModel: EanalizerViewModel) {
    val rp = state.reportPrefs
    fun update(t: (ReportPrefs) -> ReportPrefs) = viewModel.updateReportPrefs(t)
    SectionCard(title = stringResource(R.string.storage_finance)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DecimalField(
                label = stringResource(R.string.storage_price),
                value = rp.storagePricePerKwh,
                modifier = Modifier.weight(1f),
                valid = { it >= 0 },
            ) { v ->
                update { it.copy(storagePricePerKwh = v) }
            }
            DecimalField(
                label = stringResource(R.string.storage_fixed_cost),
                value = rp.storageFixedCost,
                modifier = Modifier.weight(1f),
                valid = { it >= 0 },
            ) { v ->
                update { it.copy(storageFixedCost = v) }
            }
        }
        MutedText(stringResource(R.string.storage_price_hint))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DecimalField(
                label = stringResource(R.string.storage_subsidy_percent),
                value = rp.storageSubsidyPercent,
                modifier = Modifier.weight(1f),
                valid = { it in 0.0..100.0 },
            ) { v ->
                update { it.copy(storageSubsidyPercent = v) }
            }
            DecimalField(
                label = stringResource(R.string.storage_subsidy_max),
                value = rp.storageSubsidyMax,
                modifier = Modifier.weight(1f),
                valid = { it >= 0 },
            ) { v ->
                update { it.copy(storageSubsidyMax = v) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DecimalField(
                label = stringResource(R.string.storage_degradation),
                value = rp.storageDegradationPercent,
                modifier = Modifier.weight(1f),
                valid = { it in 0.0..50.0 },
            ) { v ->
                update { it.copy(storageDegradationPercent = v) }
            }
            DecimalField(
                label = stringResource(R.string.storage_price_growth),
                value = rp.priceGrowthPercent,
                modifier = Modifier.weight(1f),
                valid = { it in -50.0..100.0 },
            ) { v ->
                update { it.copy(priceGrowthPercent = v) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DecimalField(
                label = stringResource(R.string.storage_discount),
                value = rp.discountPercent,
                modifier = Modifier.weight(1f),
                valid = { it in 0.0..50.0 },
            ) { v ->
                update { it.copy(discountPercent = v) }
            }
            DecimalField(
                label = stringResource(R.string.storage_horizon),
                value = rp.storageHorizonYears.toDouble(),
                modifier = Modifier.weight(1f),
                valid = { it >= 1 && it <= 40 && it == Math.floor(it) },
            ) { v ->
                update { it.copy(storageHorizonYears = v.toInt()) }
            }
        }
        CapacityListField(rp.storageCapacities) { list ->
            update { it.copy(storageCapacities = list) }
        }
        MutedText(stringResource(R.string.storage_capacities_hint))
    }
}

@Composable
private fun CapacityListField(value: List<Double>, onValue: (List<Double>) -> Unit) {
    var text by remember { mutableStateOf(formatDecimalList(value)) }
    LaunchedEffect(value) { if (parseDecimalList(text) != value) text = formatDecimalList(value) }
    fun valid(l: List<Double>?) =
        l != null && l.isNotEmpty() && l.size <= 15 && l.all { it > 0 && it <= 100 }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            val l = parseDecimalList(it)
            if (valid(l)) onValue(l!!.distinct().sorted())
        },
        label = { Text(stringResource(R.string.storage_capacities), maxLines = 1) },
        isError = !valid(parseDecimalList(text)),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Investment, usage, monthly discharge and the tariff comparison for [sc]. */
@Composable
private fun StorageDetailCard(state: UiState, a: Analysis, sc: StorageScenario) {
    val d = state.storage.detail?.takeIf { it.capacity == sc.capacity }
    SectionCard(title = stringResource(R.string.storage_detail, num(sc.capacity, 1))) {
        ValueRow(stringResource(R.string.storage_investment), zl(sc.investment))
        ValueRow(stringResource(R.string.storage_savings_col), zl(sc.annualSavings))
        ValueRow(
            stringResource(R.string.storage_payback_col),
            sc.paybackYears?.let { stringResource(R.string.years, num(it, 1)) }
                ?: stringResource(
                    R.string.storage_payback_never,
                    StorageEconomics.MAX_PAYBACK_YEARS,
                ),
        )
        if (d == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@SectionCard
        }
        val u = d.usage
        val days = java.time.temporal.ChronoUnit.DAYS.between(a.from, a.to).toInt() + 1
        val perYear = if (days > 0) 365.0 / days else 0.0
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        ValueRow(stringResource(R.string.storage_usable_kwh), kwh(u.usable))
        ValueRow(stringResource(R.string.storage_discharged), kwh(u.discharged))
        ValueRow(stringResource(R.string.storage_cycles), num(u.cycles * perYear, 0))
        ValueRow(stringResource(R.string.storage_full_days), pct(u.fullDays))
        if (u.fromGrid > 0) ValueRow(stringResource(R.string.storage_from_grid), kwh(u.fromGrid))
        ValueRow(stringResource(R.string.storage_still_exported), kwh(u.exported))
        if (u.monthly.size > 1) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text(
                stringResource(R.string.storage_monthly),
                style = MaterialTheme.typography.titleSmall,
            )
            ValueBarChart(
                keys = u.monthly.map { it.first.toString() },
                values = u.monthly.map { it.second },
                label = { i -> "${u.monthly[i].first}: ${kwh(u.monthly[i].second)}" },
                hint = stringResource(R.string.chart_hint),
            )
        }
        if (d.tariffs.size > 1) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text(
                stringResource(R.string.storage_tariffs),
                style = MaterialTheme.typography.titleSmall,
            )
            val w = listOf(0.8f, 1.1f, 1.1f, 1.1f)
            TableRow(
                listOf(
                    stringResource(R.string.tariff),
                    stringResource(R.string.storage_without),
                    stringResource(R.string.storage_with),
                    stringResource(R.string.storage_savings_col),
                ),
                header = true,
                weights = w,
            )
            d.tariffs.forEach { t ->
                TableRow(
                    listOf(
                        t.tariff + if (t.tariff == a.inputs.tariff) " •" else "",
                        zl(t.withoutStorage),
                        zl(t.withStorage),
                        zl((t.withoutStorage - t.withStorage) * perYear),
                    ),
                    weights = w,
                )
                if (t.priceInfo.incomplete) PriceNotes(t.priceInfo)
            }
            MutedText(stringResource(R.string.storage_tariffs_hint))
        }
    }
}

// ---- Year over year ---------------------------------------------------------------------------

@Composable
fun YearOverYearScreen(state: UiState, onBack: () -> Unit) {
    // Zone-split years come with the analysis; until then the plain sums from the stored data.
    val years = state.analysis?.years ?: state.years
    SubScreen(stringResource(R.string.screen_yoy), onBack) {
        item { MutedText(stringResource(R.string.yoy_info)) }
        if (years.isEmpty()) {
            item { EmptyOrLoading(state) }
            return@SubScreen
        }
        item {
            var chosen by rememberSaveable { mutableStateOf(years.take(2).map { it.year }) }
            var exportSeries by rememberSaveable { mutableStateOf(false) }
            // Colour follows the year (newest = first slot), not its position in the selection.
            val palette = categoricalColors()
            val shown = years.filter { it.year in chosen }.ifEmpty { years.take(1) }
            fun value(r: AggregateRow?) =
                r?.let { if (exportSeries) it.oddaniePrzed else it.poborPrzed }
            SectionCard {
                YearChips(stringResource(R.string.yoy_years), years.map { it.year }, chosen) { y ->
                    val next = if (y in chosen) chosen - y else chosen + y
                    if (next.isNotEmpty()) chosen = next
                }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(false, true).forEachIndexed { i, exp ->
                        SegmentedButton(
                            selected = exportSeries == exp,
                            onClick = { exportSeries = exp },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                        ) {
                            Text(
                                stringResource(
                                    if (exp) R.string.legend_export else R.string.legend_consumption
                                )
                            )
                        }
                    }
                }
                val monthNames = (1..12).map { java.time.Month.of(it).shortName() }
                // Mean of the shown years per month (at least two with data).
                val average =
                    if (shown.size < 2) emptyList()
                    else
                        (0 until 12).map { m ->
                            shown
                                .mapNotNull { value(it.forecastOrActual(m)) }
                                .takeIf { it.size >= 2 }
                                ?.average()
                        }
                GroupedZoneBarChart(
                    keys = monthNames,
                    series =
                        shown.map { y ->
                            BarSeries(
                                y.year.toString(),
                                palette[years.indexOf(y) % palette.size],
                                y.months,
                                y.forecast?.let { mapOf(it.month - 1 to it.row) }.orEmpty(),
                            )
                        },
                    export = exportSeries,
                    tariff = state.analysis?.inputs?.tariff,
                    average = average,
                )
                // Two years: relative change of the newer one; more: kWh without the unit to fit.
                // An incomplete month is compared and averaged by its forecast.
                val pair = shown.size == 2
                val avg = average.any { it != null }
                val fmt: (Double) -> String = if (shown.size > 2) ({ num(it, 0) }) else ::kwh
                val w =
                    listOf(0.8f) +
                        shown.map { 1f } +
                        (if (pair) listOf(0.8f) else emptyList()) +
                        if (avg) listOf(1f) else emptyList()
                TableRow(
                    listOf(
                        stringResource(
                            if (shown.size > 2) R.string.yoy_month_kwh else R.string.month
                        )
                    ) +
                        shown.map { it.year.toString() } +
                        (if (pair) listOf(stringResource(R.string.yoy_change)) else emptyList()) +
                        if (avg) listOf(stringResource(R.string.yoy_average)) else emptyList(),
                    header = true,
                    weights = w,
                )
                (0 until 12).forEach { m ->
                    val vs = shown.map { value(it.months[m]) }
                    if (vs.all { it == null }) return@forEach
                    val fs = shown.map { value(it.forecastOrActual(m)) }
                    TableRow(
                        listOf(monthNames[m]) +
                            vs.mapIndexed { j, v ->
                                val f = fs[j]
                                when {
                                    v == null -> "—"
                                    f != v -> "${fmt(v)} (~${fmt(f!!)})"
                                    else -> fmt(v)
                                }
                            } +
                            (if (pair) listOf(change(fs[0], fs[1])) else emptyList()) +
                            if (avg) listOf(average[m]?.let(fmt) ?: "—") else emptyList(),
                        weights = w,
                    )
                }
                val totals = shown.map { if (exportSeries) it.oddaniePrzed else it.poborPrzed }
                TableRow(
                    listOf("Σ") +
                        totals.map(fmt) +
                        (if (pair) listOf(change(totals[0], totals[1])) else emptyList()) +
                        if (avg) listOf(fmt(average.sumOf { it ?: 0.0 })) else emptyList(),
                    header = true,
                    weights = w,
                )
                shown
                    .firstNotNullOfOrNull { y -> y.forecast?.let { y.year to it } }
                    ?.let { (y, f) ->
                        MutedText(
                            stringResource(
                                R.string.yoy_forecast_note,
                                "${monthNames[f.month - 1]} $y",
                                num(f.share * 100, 0),
                                num(1 / f.share, 1),
                            )
                        )
                    }
                if (avg) MutedText(stringResource(R.string.yoy_average_note))
                MutedText(stringResource(R.string.yoy_partial))
            }
        }
    }
}

/** Relative change of [a] vs [b] (b is the reference). */
private fun change(a: Double?, b: Double?): String =
    if (a == null || b == null || b == 0.0) "—"
    else (if (a >= b) "+" else "") + num((a - b) / b * 100, 0) + "%"

private fun java.time.Month.shortName(): String =
    getDisplayName(java.time.format.TextStyle.SHORT_STANDALONE, java.util.Locale.getDefault())

@Composable
private fun YearChips(
    label: String,
    years: List<Int>,
    selected: List<Int>,
    onToggle: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        MutedText(label)
        years.forEach { y ->
            FilterChip(
                selected = y in selected,
                onClick = { onToggle(y) },
                label = { Text(y.toString()) },
            )
        }
    }
}

// ---- Daily profile & heatmap ------------------------------------------------------------------

@Composable
fun ProfileScreen(state: UiState, onBack: () -> Unit) {
    val a = state.analysis
    SubScreen(stringResource(R.string.screen_profile), onBack) {
        item { MutedText(stringResource(R.string.profile_info)) }
        if (a == null) {
            item { EmptyOrLoading(state) }
            return@SubScreen
        }
        item { PeriodInfo(a) }
        val tariff = a.inputs.tariff
        // Zone hours don't change in time; prices in the legend are today's.
        val (workdays, daysOff) =
            (0L..6L).map { a.inputs.today.plusDays(it) }.partition { Insights.isWorkday(it) }
        val zonesWorkday = a.inputs.currentTariffs.dayZones(tariff, workdays.first())
        val zonesWeekend = a.inputs.currentTariffs.dayZones(tariff, daysOff.first())
        val shades = zoneShades(zonesWorkday + zonesWeekend)
        item {
            var weekends by rememberSaveable { mutableStateOf(false) }
            SectionCard(title = stringResource(R.string.profile_day)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(false, true).forEachIndexed { i, w ->
                        SegmentedButton(
                            selected = weekends == w,
                            onClick = { weekends = w },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                        ) {
                            Text(
                                stringResource(
                                    if (w) R.string.profile_weekends else R.string.profile_workdays
                                )
                            )
                        }
                    }
                }
                val hours = if (weekends) a.dayProfile.weekends else a.dayProfile.workdays
                val zones = if (weekends) zonesWeekend else zonesWorkday
                ImportExportChart(
                    remember(hours) {
                        hours.map {
                            AggregateRow("%02d:00".format(it.hour), it.pobor, it.oddanie, 0.0, 0.0)
                        }
                    },
                    underBars = { TariffZoneStrip(zones, shades) },
                )
                MutedText(stringResource(R.string.profile_unit))
                MutedText(stringResource(R.string.profile_tariff_zones, tariff))
                TariffZoneLegend(zones, shades)
            }
        }
        item {
            // Zone filter; the colour scale stays that of the whole map so zones are comparable.
            val zoneNames = shades.keys.toList()
            var zone by rememberSaveable { mutableStateOf<String?>(null) }
            val heatmap =
                remember(a, zone) {
                    val z = zone
                    if (z == null || z !in zoneNames) a.heatmap
                    else
                        Insights.heatmap(a.inputs.records) {
                            a.inputs.currentTariffs.resolve(it, tariff)?.zone == z
                        }
                }
            SectionCard(title = stringResource(R.string.profile_heatmap)) {
                if (zoneNames.size > 1)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        (listOf(null) + zoneNames).forEach { z ->
                            FilterChip(
                                selected = zone == z,
                                onClick = { zone = z },
                                label = { Text(z ?: stringResource(R.string.heatmap_all_zones)) },
                            )
                        }
                    }
                HeatmapChart(
                    rowLabels = heatmap.months.map { it.toString() },
                    values = heatmap.values,
                    maxAbs = a.heatmap.maxAbs,
                    format = { kwh(it) },
                    underCells = {
                        val rows =
                            if (zonesWorkday == zonesWeekend) listOf(tariff to zonesWorkday)
                            else
                                listOf(
                                    stringResource(R.string.profile_workdays_short) to zonesWorkday,
                                    stringResource(R.string.profile_weekends_short) to zonesWeekend,
                                )
                        rows.forEach { (label, zones) ->
                            Row(
                                Modifier.padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MutedText(label, modifier = Modifier.width(HeatmapLabelWidth))
                                TariffZoneStrip(zones, shades, Modifier.weight(1f))
                            }
                        }
                    },
                )
            }
        }
    }
}

// ---- Self-consumption -------------------------------------------------------------------------

@Composable
fun SelfUseScreen(state: UiState, viewModel: EanalizerViewModel, onBack: () -> Unit) {
    val a = state.analysis
    SubScreen(stringResource(R.string.screen_selfuse), onBack) {
        item { MutedText(stringResource(R.string.selfuse_info)) }
        if (a == null) {
            item { EmptyOrLoading(state) }
            return@SubScreen
        }
        item { PeriodInfo(a) }
        item {
            SectionCard(title = stringResource(R.string.pv_installation)) {
                PvProductionField(state, viewModel)
            }
        }
        val annual = state.reportPrefs.pvAnnualKwh
        val months = a.selfUseUnit.map { it.copy(production = it.production * annual) }
        val balanced = months.sumOf { it.balanced }
        item {
            SectionCard(title = stringResource(R.string.selfuse_balancing)) {
                ValueRow(stringResource(R.string.selfuse_balanced), kwh(balanced))
                MutedText(stringResource(R.string.selfuse_balanced_hint))
            }
        }
        if (annual <= 0) return@SubScreen
        val prod = months.sumOf { it.production }
        val self = months.sumOf { it.selfUse }
        val pobor = months.sumOf { it.pobor }
        item {
            SectionCard(title = stringResource(R.string.selfuse_estimate)) {
                ValueRow(stringResource(R.string.selfuse_production), kwh(prod))
                ValueRow(stringResource(R.string.selfuse_self), kwh(self))
                ValueRow(stringResource(R.string.selfuse_export), kwh(months.sumOf { it.oddanie }))
                ValueRow(
                    stringResource(R.string.selfuse_share),
                    if (prod > 0) pct(self / prod) else "—",
                    emphasized = true,
                )
                ValueRow(
                    stringResource(R.string.selfuse_coverage),
                    if (self + pobor > 0) pct(self / (self + pobor)) else "—",
                    emphasized = true,
                )
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                val w = listOf(1f, 1f, 1f, 0.8f, 0.8f)
                TableRow(
                    listOf(
                        stringResource(R.string.month),
                        stringResource(R.string.selfuse_production_short),
                        stringResource(R.string.selfuse_self_short),
                        stringResource(R.string.selfuse_share_short),
                        stringResource(R.string.selfuse_coverage_short),
                    ),
                    header = true,
                    weights = w,
                )
                months.forEach { m ->
                    TableRow(
                        listOf(
                            m.month.toString(),
                            num(m.production, 0),
                            num(m.selfUse, 0),
                            pct(m.selfUseShare),
                            pct(m.coverage),
                        ),
                        weights = w,
                    )
                }
                MutedText(stringResource(R.string.selfuse_estimate_hint))
            }
        }
    }
}

/** Annual PV production field (shared by Settings and the self-consumption screen). */
@Composable
fun PvProductionField(state: UiState, viewModel: EanalizerViewModel) {
    DecimalField(
        label = stringResource(R.string.pv_annual),
        value = state.reportPrefs.pvAnnualKwh,
        modifier = Modifier.fillMaxWidth(),
        valid = { it >= 0 },
    ) { v ->
        viewModel.updateReportPrefs { it.copy(pvAnnualKwh = v) }
    }
    MutedText(stringResource(R.string.pv_annual_hint))
}

// ---- Dynamic tariff (card on the comparison screen) -------------------------------------------

@Composable
fun DynamicTariffCard(state: UiState, viewModel: EanalizerViewModel) {
    val a = state.analysis ?: return
    val d = state.dynamic
    val margin = state.reportPrefs.dynamicMargin
    val current = d.forAnalysis === a && d.margin == margin
    SectionCard(title = stringResource(R.string.dynamic_title)) {
        MutedText(stringResource(R.string.dynamic_info, a.inputs.tariff))
        DecimalField(
            label = stringResource(R.string.dynamic_margin),
            value = margin,
            modifier = Modifier.fillMaxWidth(),
            valid = { it >= 0 && it < 5 },
        ) { v ->
            viewModel.updateReportPrefs { it.copy(dynamicMargin = v) }
        }
        val r = d.result
        when {
            d.loading -> {
                MutedText(stringResource(R.string.rce_progress, d.done, d.total))
                LinearProgressIndicator(
                    progress = { if (d.total > 0) d.done.toFloat() / d.total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            r != null && current -> {
                ValueRow(stringResource(R.string.total_cost), zl(r.totalCost), emphasized = true)
                val cheapest = a.comparison.firstOrNull()
                if (cheapest != null)
                    MutedText(
                        stringResource(
                            R.string.dynamic_vs,
                            cheapest.tariff,
                            (if (r.totalCost >= cheapest.totalCost) "+" else "") +
                                zl(r.totalCost - cheapest.totalCost),
                        )
                    )
                val nb = r.netBilling
                if (nb != null) {
                    ValueRow(stringResource(R.string.nb_energy_cost), zl(nb.kosztEnergii))
                    ValueRow(stringResource(R.string.nb_covered), zl(nb.pokryteDepozytem))
                    ValueRow(stringResource(R.string.nb_distribution), zl(nb.kosztDystrybucji))
                } else {
                    ValueRow(stringResource(R.string.energy_cost), zl(r.energyCost))
                    ValueRow(stringResource(R.string.nb_distribution), zl(r.distCost))
                }
                ValueRow(stringResource(R.string.fixed_fees, a.result.months), zl(r.fixedFees))
                if (r.missingHours > 0 || d.failedDays > 0)
                    Text(
                        stringResource(R.string.dynamic_missing, r.missingHours),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                MutedText(stringResource(R.string.dynamic_estimate))
            }
            r != null ->
                OutlinedButton(onClick = { viewModel.loadDynamic() }) {
                    Text(stringResource(R.string.recalculate))
                }
            else ->
                Button(onClick = { viewModel.loadDynamic() }) {
                    Text(stringResource(R.string.dynamic_load))
                }
        }
    }
}
