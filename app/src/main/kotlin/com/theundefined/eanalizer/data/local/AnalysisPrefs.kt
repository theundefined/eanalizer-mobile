package com.theundefined.eanalizer.data.local

import com.theundefined.eanalizer.domain.EneaTariffs
import com.theundefined.eanalizer.domain.Household
import com.theundefined.eanalizer.domain.NetBillingValuation
import com.theundefined.eanalizer.domain.Period
import com.theundefined.eanalizer.domain.TariffTable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Format of the stored settings. Unknown enum values and nulls (a newer or an older version of the
 * app) become the defaults of their fields, the other settings are kept.
 */
internal val settingsJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** [settingsJson] with the default values written too, so that restoring a backup sets them. */
internal val backupFormat = Json(settingsJson) { encodeDefaults = true }

/** How exported energy is settled. */
@Serializable
enum class SettlementMode {
    /** Exported energy is not settled. */
    NONE,

    /** Net-metering (0.7/0.8 of exported energy back). */
    NET_METERING,

    /** Net-billing (deposit valued at RCEm/RCE). */
    NET_BILLING,
}

@Serializable
data class AnalysisPrefs(
    val period: Period = Period.LAST_365_DAYS,
    val tariff: String = "G11",
    val mode: SettlementMode = SettlementMode.NONE,
    val netMeteringRatio: Double = 0.8,
    val valuation: NetBillingValuation = NetBillingValuation.RCEM,
    /** [Period.CUSTOM] range, ISO dates. */
    val customFrom: String? = null,
    val customTo: String? = null,
    /** Last settlement (invoice) date, ISO; the amount due is counted from it. */
    val billingDate: String? = null,
    /** Household settings selecting the rates of the built-in tariffs. */
    val household: Household = Household(),
) {
    companion object {
        private const val HOUSEHOLD = "household"

        /**
         * Reads stored settings; null when they are unusable. [missingHousehold] is used when the
         * text has no (valid) household settings, e.g. in a backup made by an older version.
         */
        fun decode(text: String, missingHousehold: Household = Household()): AnalysisPrefs? {
            val obj =
                runCatching { settingsJson.parseToJsonElement(text).jsonObject }.getOrNull()
                    ?: return null
            val household =
                (obj[HOUSEHOLD] as? JsonObject)?.let {
                    runCatching { settingsJson.decodeFromJsonElement(Household.serializer(), it) }
                        .getOrNull()
                } ?: missingHousehold
            return runCatching {
                    settingsJson.decodeFromJsonElement(serializer(), JsonObject(obj - HOUSEHOLD))
                }
                .getOrNull()
                ?.copy(household = household)
        }
    }
}

/**
 * Whether to explain that amounts changed with the built-in tariffs: not on a new installation, in
 * the demo or when all tariffs have the user's [own] prices.
 */
internal fun pricesNoticeNeeded(hasData: Boolean, demo: Boolean, own: TariffTable): Boolean =
    hasData &&
        !demo &&
        EneaTariffs.NAMES.any { name ->
            own.tariffNames.none { it.equals(name, ignoreCase = true) }
        }
