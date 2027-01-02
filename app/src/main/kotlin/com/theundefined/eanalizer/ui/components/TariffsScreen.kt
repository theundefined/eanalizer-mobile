package com.theundefined.eanalizer.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.theundefined.eanalizer.R
import com.theundefined.eanalizer.domain.DayType
import com.theundefined.eanalizer.domain.EneaTariffs
import com.theundefined.eanalizer.domain.Insights
import com.theundefined.eanalizer.domain.PriceMode
import com.theundefined.eanalizer.domain.RatePeriod
import com.theundefined.eanalizer.domain.RateTable
import com.theundefined.eanalizer.domain.TariffTable
import com.theundefined.eanalizer.domain.TariffZone
import com.theundefined.eanalizer.domain.ZonePrice
import com.theundefined.eanalizer.ui.EanalizerViewModel
import com.theundefined.eanalizer.ui.UiState
import com.theundefined.eanalizer.ui.num
import com.theundefined.eanalizer.ui.parseDecimal

@Composable
fun TariffsScreen(state: UiState, viewModel: EanalizerViewModel, onBack: () -> Unit) {
    val zones = state.tariffs.zones
    // index into zones, -1 = new zone, null = closed
    var editing by remember { mutableStateOf<Int?>(null) }
    val today = state.today
    val builtIn =
        remember(state.prefs.household, today) {
            // The screen shows the rates of each period, whatever prices the analysis uses.
            EneaTariffs(state.prefs.household.copy(prices = PriceMode.HISTORICAL), today)
        }
    val periodStarts = remember(builtIn) { builtIn.changeDays() }
    val currentPeriod = periodStarts.indexOfLast { it <= today }.coerceAtLeast(0)
    var period by remember(builtIn) { mutableIntStateOf(currentPeriod) }
    val day = periodStarts[period]
    val prosumer = state.analysis?.result?.prosumer ?: false
    val ownNames = state.tariffs.tariffNames
    fun isOwn(name: String) = ownNames.any { it.equals(name, ignoreCase = true) }

    SubScreen(
        stringResource(R.string.screen_tariffs),
        onBack,
        actions = {
            IconButton(onClick = { editing = -1 }) {
                Icon(Icons.Default.Add, stringResource(R.string.add))
            }
            if (zones.isNotEmpty())
                IconButton(onClick = { viewModel.resetTariffs() }) {
                    Icon(Icons.Default.RestartAlt, stringResource(R.string.reset_tariffs))
                }
        },
    ) {
        item { MutedText(stringResource(R.string.tariffs_info)) }
        ownNames.forEach { name ->
            item(key = "own-$name") {
                SectionCard(title = stringResource(R.string.tariff_own_title, name)) {
                    zones
                        .withIndex()
                        .filter { it.value.tariff == name }
                        .forEach { (i, z) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        stringResource(
                                            R.string.zone_hours,
                                            z.zoneName,
                                            z.startHour,
                                            z.endHour
                                        ) + " · " + stringResource(dayLabel(z.dayType)),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    MutedText(
                                        stringResource(
                                            R.string.zone_prices,
                                            num(z.energyPrice, 4),
                                            num(z.distPrice, 4),
                                            num(z.distFee),
                                        )
                                    )
                                }
                                IconButton(onClick = { editing = i }) {
                                    Icon(Icons.Default.Edit, stringResource(R.string.edit))
                                }
                                IconButton(
                                    onClick = {
                                        viewModel.saveTariffs(
                                            TariffTable(zones.filterIndexed { j, _ -> j != i })
                                        )
                                    }
                                ) {
                                    Icon(Icons.Default.Delete, stringResource(R.string.delete))
                                }
                            }
                        }
                    UnpricedHours(state.tariffs, name)
                    if (builtIn.tariffNames.any { it.equals(name, ignoreCase = true) })
                        TextButton(
                            onClick = {
                                viewModel.saveTariffs(
                                    TariffTable(zones.filter { it.tariff != name })
                                )
                            }
                        ) {
                            Text(stringResource(R.string.tariff_use_builtin))
                        }
                }
            }
        }
        item(key = "period") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { period-- }, enabled = period > 0) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        stringResource(R.string.tariffs_earlier),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(
                            R.string.tariffs_builtin_range,
                            day.toString(),
                            (periodStarts.getOrNull(period + 1)?.minusDays(1)
                                    ?: RateTable.builtIn.lastDay)
                                .toString(),
                        ),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (period == currentPeriod)
                        MutedText(stringResource(R.string.tariffs_builtin_today))
                }
                IconButton(onClick = { period++ }, enabled = period < periodStarts.lastIndex) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        stringResource(R.string.tariffs_later),
                    )
                }
            }
        }
        builtIn.tariffNames.forEach { name ->
            item(key = name) {
                SectionCard(title = name) {
                    BuiltInTariff(
                        builtIn.periodAt(name, day, prosumer),
                        // Zone hours are the same in every week.
                        (0L..6L)
                            .map { day.plusDays(it) }
                            .partition { Insights.isWorkday(it) }
                            .let { (work, free) ->
                                builtIn.dayZones(name, work.first()) to
                                    builtIn.dayZones(name, free.first())
                            },
                    )
                    if (isOwn(name)) MutedText(stringResource(R.string.tariff_overridden))
                    else
                        TextButton(
                            onClick = {
                                // Today's prices, whichever period is being viewed.
                                viewModel.saveTariffs(
                                    TariffTable(zones + builtIn.asTable(name, today, prosumer))
                                )
                            }
                        ) {
                            Text(stringResource(R.string.tariff_set_own))
                        }
                }
            }
        }
    }

    editing?.let { idx ->
        ZoneDialog(
            initial = zones.getOrNull(idx),
            onDismiss = { editing = null },
            onSave = { z ->
                viewModel.saveTariffRow(idx, z)
                editing = null
            },
        )
    }
}

/** Warning about hours without a price in the own table of [tariff]. */
@Composable
private fun UnpricedHours(table: TariffTable, tariff: String) {
    fun missing(weekend: Boolean) =
        zoneHours(
            table.hourlyZones(tariff, weekend).map {
                if (it == null) ZonePrice("-", 0.0, 0.0) else null
            },
            "-",
        )
    val parts =
        listOf(R.string.day_weekday to missing(false), R.string.day_weekend to missing(true))
            .filter { it.second.isNotEmpty() }
            .map { (day, hours) -> stringResource(day) + " " + hours }
    if (parts.isNotEmpty())
        Text(
            stringResource(R.string.tariff_unpriced, parts.joinToString("; ")),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
}

/** Zones with hours ([hours]: of a workday and a day off) and gross prices, and the fixed fee. */
@Composable
private fun BuiltInTariff(
    period: RatePeriod,
    hours: Pair<List<ZonePrice?>, List<ZonePrice?>>,
) {
    val (work, free) = hours
    val freeze = period.freeze
    period.prices.values
        .sortedBy { it.price }
        .forEach { z ->
            val workHours = zoneHours(work, z.zone)
            val freeHours = zoneHours(free, z.zone)
            Column {
                Text(
                    when {
                        workHours == freeHours -> "${z.zone}, $workHours"
                        freeHours.isEmpty() ->
                            stringResource(R.string.zone_hours_workdays, z.zone, workHours)
                        else ->
                            stringResource(R.string.zone_hours_week, z.zone, workHours, freeHours)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (freeze == null) MutedText(prices(z))
                else {
                    val within = freeze.prices.getValue(z.zone)
                    MutedText(
                        stringResource(
                            R.string.tariff_within_limit,
                            num(freeze.limit, 0),
                            prices(within),
                        )
                    )
                    MutedText(stringResource(R.string.tariff_above_limit, prices(z)))
                }
            }
        }
    MutedText(
        if (freeze == null) stringResource(R.string.tariff_fixed_fee, num(period.fixedFee))
        else
            stringResource(
                R.string.tariff_fixed_fee_limit,
                num(freeze.fixedFee),
                num(period.fixedFee),
            )
    )
    if (period.provisional) MutedText(stringResource(R.string.tariff_provisional))
}

@Composable
private fun prices(p: ZonePrice) =
    stringResource(R.string.zone_prices_kwh, num(p.energyPrice, 4), num(p.distPrice, 4))

private fun dayLabel(d: DayType) =
    when (d) {
        DayType.ALL -> R.string.day_all
        DayType.WEEKDAY -> R.string.day_weekday
        DayType.WEEKEND -> R.string.day_weekend
    }

@Composable
private fun ZoneDialog(initial: TariffZone?, onDismiss: () -> Unit, onSave: (TariffZone) -> Unit) {
    var tariff by remember { mutableStateOf(initial?.tariff ?: "") }
    var zone by remember { mutableStateOf(initial?.zoneName ?: "") }
    var dayType by remember { mutableStateOf(initial?.dayType ?: DayType.ALL) }
    var start by remember { mutableStateOf(initial?.startHour?.toString() ?: "0") }
    var end by remember { mutableStateOf(initial?.endHour?.toString() ?: "24") }
    var energy by remember { mutableStateOf(initial?.energyPrice?.toString() ?: "") }
    var dist by remember { mutableStateOf(initial?.distPrice?.toString() ?: "") }
    var fee by remember { mutableStateOf(initial?.distFee?.toString() ?: "") }

    val startH = start.trim().toIntOrNull()?.takeIf { it in 0..24 }
    val endH = end.trim().toIntOrNull()?.takeIf { it in 0..24 }
    val e = parseDecimal(energy)?.takeIf { it >= 0 }
    val d = parseDecimal(dist)?.takeIf { it >= 0 }
    val f = parseDecimal(fee)?.takeIf { it >= 0 }
    val valid =
        tariff.isNotBlank() &&
            zone.isNotBlank() &&
            !tariff.contains(',') &&
            !zone.contains(',') &&
            startH != null &&
            endH != null &&
            startH != endH &&
            e != null &&
            d != null &&
            f != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.add else R.string.edit)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Field(stringResource(R.string.tariff_name), tariff, tariff.isNotBlank()) {
                    tariff = it
                }
                Field(stringResource(R.string.zone_name), zone, zone.isNotBlank()) { zone = it }
                MutedText(stringResource(R.string.day_type))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DayType.entries.forEach { t ->
                        FilterChip(
                            selected = dayType == t,
                            onClick = { dayType = t },
                            label = { Text(stringResource(dayLabel(t)), maxLines = 1) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(
                        stringResource(R.string.hour_from),
                        start,
                        startH != null,
                        Modifier.weight(1f),
                        true
                    ) {
                        start = it
                    }
                    Field(
                        stringResource(R.string.hour_to),
                        end,
                        endH != null,
                        Modifier.weight(1f),
                        true
                    ) {
                        end = it
                    }
                }
                Field(stringResource(R.string.energy_price), energy, e != null, numeric = true) {
                    energy = it
                }
                Field(stringResource(R.string.dist_price), dist, d != null, numeric = true) {
                    dist = it
                }
                Field(stringResource(R.string.dist_fee), fee, f != null, numeric = true) {
                    fee = it
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onSave(
                        TariffZone(
                            tariff.trim(),
                            zone.trim(),
                            dayType,
                            startH!!,
                            endH!!,
                            e!!,
                            d!!,
                            f!!
                        )
                    )
                },
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun Field(
    label: String,
    value: String,
    ok: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth(),
    numeric: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, maxLines = 1) },
        isError = !ok,
        singleLine = true,
        keyboardOptions =
            if (numeric) KeyboardOptions(keyboardType = KeyboardType.Decimal)
            else KeyboardOptions.Default,
        modifier = modifier,
    )
}
