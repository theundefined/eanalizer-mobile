package com.theundefined.eanalizer.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.theundefined.eanalizer.R
import com.theundefined.eanalizer.data.local.SettlementMode
import com.theundefined.eanalizer.domain.BillingPoint
import com.theundefined.eanalizer.domain.ZoneStats
import com.theundefined.eanalizer.ui.EanalizerViewModel
import com.theundefined.eanalizer.ui.UiState
import com.theundefined.eanalizer.ui.kwh
import com.theundefined.eanalizer.ui.zl
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Amount due since the last settlement date (main screen); asks to set the date when missing. */
@Composable
fun BillingCard(state: UiState, onSetDate: () -> Unit, onOpenChart: () -> Unit) {
    val date = state.prefs.billingDate
    SectionCard(title = stringResource(R.string.billing_title)) {
        if (date == null) {
            MutedText(stringResource(R.string.billing_unset))
            TextButton(onClick = onSetDate) { Text(stringResource(R.string.billing_set_date)) }
            return@SectionCard
        }
        val a = state.analysis
        val b = a?.sinceBilling
        if (b == null) {
            if (state.analyzing) LinearProgressIndicator(Modifier.fillMaxWidth())
            else MutedText(stringResource(R.string.billing_no_data, date))
            return@SectionCard
        }
        MutedText(
            stringResource(
                R.string.billing_range,
                b.from.toString(),
                b.to.toString(),
                b.days,
                b.result.tariff,
            )
        )
        if (b.from.toString() != date)
            MutedText(stringResource(R.string.billing_data_from, date, b.from.toString()))
        ValueRow(stringResource(R.string.from_grid), kwh(b.result.zones.sumOf { it.poborZSieci }))
        ValueRow(stringResource(R.string.to_grid), kwh(b.result.zones.sumOf { it.oddanieDoSieci }))
        val nb = b.netBilling
        if (nb != null) {
            ValueRow(stringResource(R.string.nb_energy_cost), zl(nb.kosztEnergii))
            ValueRow(stringResource(R.string.nb_covered), "-" + zl(nb.pokryteDepozytem))
            ValueRow(stringResource(R.string.nb_distribution), zl(nb.kosztDystrybucji))
        } else {
            ValueRow(stringResource(R.string.billing_usage_cost), zl(b.usageCost))
        }
        ValueRow(stringResource(R.string.billing_fixed_fees), zl(b.fixedFees))
        if (nb != null && nb.zwrotNadplaty > 0)
            ValueRow(stringResource(R.string.nb_refund), "-" + zl(nb.zwrotNadplaty))
        b.result.unusedCredit?.let { ValueRow(stringResource(R.string.unused_credit), kwh(it)) }
        ValueRow(stringResource(R.string.billing_total), zl(b.total), emphasized = true)
        val paid = state.reportPrefs.billingPaid
        if (paid > 0) {
            ValueRow(stringResource(R.string.billing_paid), "-" + zl(paid))
            val due = b.total - paid
            ValueRow(
                stringResource(if (due >= 0) R.string.billing_due else R.string.billing_overpaid),
                zl(kotlin.math.abs(due)),
                emphasized = true,
            )
        }
        if (nb != null) ValueRow(stringResource(R.string.nb_deposit_left), zl(nb.depozytPozostaly))
        if (nb != null && a.pricesUnavailable)
            Text(
                stringResource(R.string.nb_prices_unavailable),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        PriceInfoRows(b.result.priceInfo, a.inputs.today)
        MutedText(stringResource(R.string.billing_hint))
        TextButton(onClick = onOpenChart) { Text(stringResource(R.string.billing_chart_open)) }
    }
}

/**
 * Cost and credit since the settlement date day by day, against the same days of the previous cycle
 * (a year earlier) - each day as if the period were settled then.
 */
@Composable
fun BillingTimelineScreen(state: UiState, viewModel: EanalizerViewModel, onBack: () -> Unit) {
    val a = state.analysis
    LaunchedEffect(a) { viewModel.loadBillingTimeline() }
    // The mode the shown numbers were computed in (prefs change before the analysis is redone).
    val mode = a?.inputs?.prefs?.mode ?: state.prefs.mode
    var showCredit by remember { mutableStateOf(true) }
    var zoneName by remember { mutableStateOf<String?>(null) }
    SubScreen(stringResource(R.string.screen_billing_chart), onBack) {
        val b = a?.sinceBilling
        val t = state.billingTimeline.result?.takeIf { state.billingTimeline.forAnalysis === a }
        if (b == null || t == null) {
            item {
                SectionCard {
                    if (state.analyzing || state.billingTimeline.loading)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    else MutedText(stringResource(R.string.billing_unset))
                }
            }
            return@SubScreen
        }
        item {
            MutedText(
                stringResource(
                    R.string.billing_range,
                    b.from.toString(),
                    b.to.toString(),
                    b.days,
                    b.result.tariff,
                )
            )
            val date = a.inputs.prefs.billingDate
            if (date != null && b.from.toString() != date)
                MutedText(stringResource(R.string.billing_data_from, date, b.from.toString()))
            if (
                mode == SettlementMode.NET_BILLING &&
                    (a.pricesUnavailable || state.billingTimeline.pricesUnavailable)
            )
                Text(
                    stringResource(R.string.nb_prices_unavailable),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
        }
        val hasCredit = mode != SettlementMode.NONE && t.current.any { it.credit != null }
        val credit = hasCredit && showCredit
        val format: (Double) -> String =
            if (!credit) ::zl else if (mode == SettlementMode.NET_BILLING) ::zl else ::kwh
        val zoneNames = t.current.last().zones.map { it.zone }.takeIf { it.size > 1 }.orEmpty()
        val zone = zoneName?.takeIf { it in zoneNames }
        // One tariff zone only: credit left in it (own credit plus what rolled over, minus its
        // consumption) or its cost of energy; zones carry no fixed fees.
        fun zoneValue(z: ZoneStats?) =
            when {
                z == null -> 0.0
                credit -> (z.magazynWStrefie ?: 0.0) + (z.kredytZPoprzedniej ?: 0.0) - z.poborZSieci
                else -> z.kosztPoboru
            }
        fun value(p: BillingPoint) =
            if (zone != null) zoneValue(p.zones.firstOrNull { it.zone == zone })
            else if (credit) p.balance ?: p.credit ?: 0.0 else p.cost
        val prevFrom = b.from.minusYears(1).takeIf { t.previous.isNotEmpty() }
        fun offset(p: BillingPoint, start: LocalDate) = (p.date.toEpochDay() - start.toEpochDay())
        val current = t.current.map { offset(it, b.from).toInt() to value(it) }
        val previous = prevFrom?.let { s -> t.previous.map { offset(it, s).toInt() to value(it) } }
        val older =
            t.older.mapIndexed { k, pts ->
                val s = b.from.minusYears(k + 2L)
                s.toString() to pts.map { offset(it, s).toInt() to value(it) }
            }
        // The point shown for a day: the last one not after it (net-billing has every 7th day
        // only), none past the end of the series.
        fun at(points: List<Pair<Int, Double>>?, i: Int) =
            points?.takeIf { it.isNotEmpty() && i <= it.last().first }?.lastOrNull { it.first <= i }
        val length =
            maxOf(
                current.last().first,
                previous?.lastOrNull()?.first ?: 0,
                older.maxOfOrNull { it.second.last().first } ?: 0,
            ) + 1
        item {
            SectionCard {
                if (hasCredit)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = showCredit,
                            onClick = { showCredit = true },
                            label = {
                                Text(
                                    stringResource(
                                        if (mode == SettlementMode.NET_BILLING)
                                            R.string.billing_chart_deposit
                                        else R.string.billing_chart_credit
                                    )
                                )
                            },
                        )
                        FilterChip(
                            selected = !showCredit,
                            onClick = { showCredit = false },
                            label = { Text(stringResource(R.string.billing_chart_cost)) },
                        )
                    }
                if (zoneNames.isNotEmpty())
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = zone == null,
                            onClick = { zoneName = null },
                            label = { Text(stringResource(R.string.billing_chart_all_zones)) },
                        )
                        zoneNames.forEach { n ->
                            FilterChip(
                                selected = zone == n,
                                onClick = { zoneName = n },
                                label = { Text(n) },
                            )
                        }
                    }
                ComparisonLineChart(
                    current = current,
                    previous = previous ?: emptyList(),
                    older = older,
                    length = length,
                    currentLabel = stringResource(R.string.billing_chart_current),
                    previousLabel = stringResource(R.string.billing_chart_previous),
                    format = format,
                    label = { i ->
                        // Dates of the points actually shown (net-billing: up to 6 days earlier).
                        val now = at(current, i)
                        val before = at(previous, i)
                        val others =
                            older.joinToString("") { (name, pts) ->
                                at(pts, i)?.let { " · $name: ${format(it.second)}" } ?: ""
                            }
                        stringResource(
                            R.string.billing_chart_value,
                            (now?.first ?: i) + 1,
                            b.from.plusDays((now?.first ?: i).toLong()).toString(),
                            now?.second?.let(format) ?: "—",
                            before?.let { prevFrom?.plusDays(it.first.toLong())?.toString() }
                                ?: "—",
                            before?.second?.let(format) ?: "—",
                        ) + others
                    },
                    hint = stringResource(R.string.billing_chart_tap),
                    startLabel = b.from.toString(),
                    endLabel = stringResource(R.string.billing_chart_day, length),
                )
            }
        }
        item {
            SectionCard {
                val today = current.last()
                ValueRow(
                    stringResource(R.string.billing_chart_now, b.to.toString()),
                    format(today.second),
                    emphasized = true,
                )
                if (previous != null && prevFrom != null) {
                    at(previous, today.first)?.let { (i, v) ->
                        ValueRow(
                            stringResource(
                                R.string.billing_chart_year_ago,
                                prevFrom.plusDays(i.toLong()).toString(),
                            ),
                            format(v),
                        )
                    }
                    ValueRow(
                        stringResource(
                            R.string.billing_chart_previous_end,
                            t.previous.last().date.toString(),
                        ),
                        format(previous.last().second),
                    )
                } else MutedText(stringResource(R.string.billing_chart_no_previous))
            }
        }
        val zones = t.current.last().zones
        if (zones.size > 1)
            item {
                SectionCard {
                    MutedText(stringResource(R.string.billing_chart_zones))
                    zones.forEach { z ->
                        val text =
                            when {
                                credit && z.energiaDoOplacenia != null ->
                                    kwh(
                                        (z.magazynWStrefie ?: 0.0) + (z.kredytZPoprzedniej ?: 0.0) -
                                            z.poborZSieci
                                    )
                                credit -> kwh(z.poborZSieci)
                                else -> "${kwh(z.poborZSieci)} · ${zl(z.kosztPoboru)}"
                            }
                        ValueRow(z.zone, text)
                    }
                }
            }
        item {
            MutedText(
                stringResource(
                    when (mode) {
                        SettlementMode.NET_BILLING -> R.string.billing_chart_hint_nb
                        SettlementMode.NET_METERING -> R.string.billing_chart_hint
                        else -> R.string.billing_chart_hint_none
                    }
                )
            )
            if (t.growingLimit) MutedText(stringResource(R.string.billing_chart_growing_limit))
        }
    }
}

/** Settlement date and payments since then (Settings). */
@Composable
fun BillingSettings(state: UiState, viewModel: EanalizerViewModel) {
    var pick by remember { mutableStateOf(false) }
    val date = state.prefs.billingDate
    ValueRow(stringResource(R.string.billing_date), date ?: "—")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { pick = true }) {
            Text(stringResource(R.string.billing_set_date))
        }
        if (date != null)
            TextButton(onClick = { viewModel.updatePrefs { it.copy(billingDate = null) } }) {
                Text(stringResource(R.string.billing_clear))
            }
    }
    DecimalField(
        label = stringResource(R.string.billing_paid_field),
        value = state.reportPrefs.billingPaid,
        modifier = Modifier.fillMaxWidth(),
        valid = { it >= 0 },
    ) { v ->
        viewModel.updateReportPrefs { it.copy(billingPaid = v) }
    }
    MutedText(stringResource(R.string.billing_settings_hint))
    if (pick) {
        DateDialog(
            initial = date?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            max = state.dataEnd ?: LocalDate.now(),
            onDismiss = { pick = false },
        ) { d ->
            pick = false
            viewModel.updatePrefs { it.copy(billingDate = d.toString()) }
        }
    }
}

/** Single date picker up to [max] (dates as UTC midnight millis). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateDialog(
    initial: LocalDate?,
    max: LocalDate,
    onDismiss: () -> Unit,
    onConfirm: (LocalDate) -> Unit,
) {
    fun LocalDate.millis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun Long.date() = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
    val state =
        rememberDatePickerState(
            initialSelectedDateMillis = initial?.millis(),
            initialDisplayedMonthMillis = (initial ?: max).millis(),
            yearRange = 2015..max.year,
            selectableDates =
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis.date() <= max
                },
        )
    val selected = state.selectedDateMillis
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { if (selected != null) onConfirm(selected.date()) },
                enabled = selected != null,
            ) {
                Text(stringResource(R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    ) {
        DatePicker(
            state = state,
            title = {
                Text(
                    stringResource(R.string.billing_date),
                    modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp),
                )
            },
        )
    }
}

/** Net-billing deposits at the end of the data and what happens to them. */
@Composable
fun DepositScreen(state: UiState, onBack: () -> Unit) {
    val a = state.analysis
    SubScreen(stringResource(R.string.screen_deposit), onBack) {
        item { MutedText(stringResource(R.string.deposit_info)) }
        if (state.prefs.mode != SettlementMode.NET_BILLING) {
            item { SectionCard { MutedText(stringResource(R.string.deposit_not_net_billing)) } }
            return@SubScreen
        }
        val nb = a?.depositsNow
        if (a == null || nb == null) {
            item {
                SectionCard {
                    if (state.analyzing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else MutedText(stringResource(R.string.no_data_in_period))
                }
            }
            return@SubScreen
        }
        item { MutedText(stringResource(R.string.deposit_state_at, state.dataEnd.toString())) }
        item {
            SectionCard(title = stringResource(R.string.deposit_now)) {
                ValueRow(stringResource(R.string.nb_deposit_left), zl(nb.depozytPozostaly), true)
                if (nb.deposits.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    val w = listOf(1.2f, 1.2f, 1f, 1f)
                    TableRow(
                        listOf(
                            stringResource(R.string.deposit_from),
                            stringResource(R.string.deposit_valid_to),
                            stringResource(R.string.deposit_left),
                            stringResource(R.string.deposit_max_refund),
                        ),
                        header = true,
                        weights = w,
                    )
                    nb.deposits.forEach { d ->
                        TableRow(
                            listOf(
                                d.from.minusMonths(1).toString(),
                                d.to.toString(),
                                zl(d.left),
                                zl(d.maxRefund),
                            ),
                            weights = w,
                        )
                    }
                    MutedText(stringResource(R.string.deposit_table_hint))
                }
                if (nb.missingRcemMonths.isNotEmpty())
                    Text(
                        stringResource(
                            R.string.nb_missing_rcem,
                            nb.missingRcemMonths.joinToString(", "),
                        ),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
            }
        }
        val f = a.depositForecast
        if (f.isEmpty()) return@SubScreen
        item {
            SectionCard(title = stringResource(R.string.deposit_forecast)) {
                ValueRow(stringResource(R.string.deposit_forecast_used), zl(f.sumOf { it.covered }))
                ValueRow(stringResource(R.string.nb_refund), zl(f.sumOf { it.refund }), true)
                ValueRow(stringResource(R.string.nb_expired), zl(f.sumOf { it.lost }), true)
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                val w = listOf(1.1f, 1f, 1f, 1f, 1f)
                TableRow(
                    listOf(
                        stringResource(R.string.month),
                        stringResource(R.string.deposit_expected),
                        stringResource(R.string.deposit_expiring),
                        stringResource(R.string.deposit_refund_short),
                        stringResource(R.string.deposit_balance),
                    ),
                    header = true,
                    weights = w,
                )
                f.forEach { m ->
                    TableRow(
                        listOf(
                            m.month.toString(),
                            zl(m.expectedCost),
                            zl(m.expiring),
                            zl(m.refund),
                            zl(m.balance),
                        ),
                        weights = w,
                    )
                }
                MutedText(stringResource(R.string.deposit_forecast_hint))
                PriceInfoRows(a.outlookPrices, a.inputs.today)
            }
        }
    }
}
