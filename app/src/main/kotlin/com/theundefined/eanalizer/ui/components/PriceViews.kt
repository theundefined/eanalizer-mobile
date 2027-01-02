package com.theundefined.eanalizer.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.theundefined.eanalizer.R
import com.theundefined.eanalizer.domain.AnnualUse
import com.theundefined.eanalizer.domain.FreezeLimit
import com.theundefined.eanalizer.domain.Household
import com.theundefined.eanalizer.domain.PriceInfo
import com.theundefined.eanalizer.domain.PriceKind
import com.theundefined.eanalizer.domain.PriceMode
import com.theundefined.eanalizer.domain.PriceNote
import com.theundefined.eanalizer.ui.kwh
import com.theundefined.eanalizer.ui.num
import java.time.LocalDate

/**
 * Which prices a result was computed with: periods, use of the price-freeze limit and warnings.
 * [today] is the day of the rates in the "today's prices" mode.
 */
@Composable
fun PriceInfoRows(info: PriceInfo, today: LocalDate) {
    info.spans.forEach { span ->
        when (span.kind) {
            PriceKind.OWN -> MutedText(stringResource(R.string.prices_own))
            PriceKind.CURRENT ->
                MutedText(stringResource(R.string.prices_current, today.toString()))
            else -> {
                val kind =
                    stringResource(
                        when (span.kind) {
                            PriceKind.FROZEN -> R.string.prices_frozen
                            PriceKind.CAPPED -> R.string.prices_capped
                            else -> R.string.prices_tariff
                        }
                    )
                val changes =
                    if (span.changes.isEmpty()) ""
                    else
                        " " +
                            stringResource(R.string.prices_changes, span.changes.joinToString(", "))
                MutedText(
                    stringResource(
                        R.string.prices_span,
                        span.from.toString(),
                        span.to.toString(),
                        kind,
                    ) + changes
                )
            }
        }
        span.limit?.let { l ->
            MutedText(
                "• " +
                    stringResource(
                        if (l.afterCredit) R.string.prices_limit_credit else R.string.prices_limit,
                        num(l.limit, 0),
                        num(l.within, 0),
                        num(l.above, 0),
                    ) +
                    if (l.earlier > 0)
                        " " + stringResource(R.string.prices_limit_earlier, num(l.earlier, 0))
                    else ""
            )
        }
    }
    if (info.growingLimit) MutedText(stringResource(R.string.prices_growing_limit))
    PriceNotes(info)
}

/** Warnings about the prices of a result. */
@Composable
fun PriceNotes(info: PriceInfo) {
    info.notes.forEach { note ->
        Text(
            when (note) {
                is PriceNote.BeforeData ->
                    stringResource(R.string.prices_note_before, note.first.toString())
                is PriceNote.AfterData ->
                    stringResource(R.string.prices_note_after, note.last.toString())
                is PriceNote.Provisional ->
                    stringResource(R.string.prices_note_provisional, note.since.toString())
                is PriceNote.MissingLimitHours ->
                    stringResource(
                        R.string.prices_note_missing,
                        note.limitStart.toString(),
                        note.hours,
                        note.firstKnown.toString(),
                    )
                is PriceNote.Unpriced ->
                    stringResource(
                        R.string.prices_note_unpriced,
                        note.tariff,
                        note.hours,
                        kwh(note.kwh),
                    )
            },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Household settings selecting the rates of the built-in tariffs (Settings). */
@Composable
fun HouseholdSettings(household: Household, onChange: ((Household) -> Household) -> Unit) {
    MutedText(stringResource(R.string.household_info))
    MutedText(stringResource(R.string.household_prices))
    Segmented(
        PriceMode.entries,
        household.prices,
        {
            stringResource(
                when (it) {
                    PriceMode.HISTORICAL -> R.string.household_prices_historical
                    PriceMode.CURRENT -> R.string.household_prices_current
                }
            )
        },
    ) { v ->
        onChange { it.copy(prices = v) }
    }
    MutedText(
        stringResource(
            when (household.prices) {
                PriceMode.HISTORICAL -> R.string.household_prices_historical_hint
                PriceMode.CURRENT -> R.string.household_prices_current_hint
            }
        )
    )
    MutedText(stringResource(R.string.household_phases))
    Segmented(Household.PHASES, household.phases, { it.toString() }) { v ->
        onChange { it.copy(phases = v) }
    }
    MutedText(stringResource(R.string.household_annual_use))
    ChipRow(
        AnnualUse.entries.reversed(),
        household.annualUse,
        {
            stringResource(
                when (it) {
                    AnnualUse.BELOW_500 -> R.string.household_use_below_500
                    AnnualUse.FROM_500 -> R.string.household_use_500
                    AnnualUse.ABOVE_1200 -> R.string.household_use_1200
                    AnnualUse.ABOVE_2800 -> R.string.household_use_2800
                }
            )
        },
        wrap = true,
    ) { v ->
        onChange { it.copy(annualUse = v) }
    }
    MutedText(stringResource(R.string.household_billing_months))
    Segmented(Household.BILLING_MONTHS, household.billingMonths, { it.toString() }) { v ->
        onChange { it.copy(billingMonths = v) }
    }
    MutedText(stringResource(R.string.household_limit))
    ChipRow(
        FreezeLimit.entries,
        household.freezeLimit,
        {
            stringResource(
                when (it) {
                    FreezeLimit.KWH_3000 -> R.string.household_limit_3000
                    FreezeLimit.KWH_3600 -> R.string.household_limit_3600
                    FreezeLimit.KWH_4000 -> R.string.household_limit_4000
                }
            )
        },
        wrap = true,
    ) { v ->
        onChange { it.copy(freezeLimit = v) }
    }
    MutedText(stringResource(R.string.household_limit_hint))
}
