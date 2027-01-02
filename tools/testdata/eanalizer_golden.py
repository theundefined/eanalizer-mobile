#!/usr/bin/env python3
"""Computes reference results of the Python eanalizer for the synthetic test data.

The JVM test `GoldenDatasetTest` checks that the app's domain code gives the same numbers for the
same CSVs with the built-in Enea tariffs (port parity). Run with the eanalizer virtualenv, from
this repo's root:

    ~/programowanie/eanalizer/.venv/bin/python tools/testdata/eanalizer_golden.py \\
        ~/programowanie/eanalizer

Writes app/src/sharedTest/fixtures/eanalizer-golden.json, with the hash of the rates file used:
after copying a new `enea_tariffs.csv` to the app run this again. Net-billing uses synthetic
RCE/RCEm prices (formulas below, mirrored in the Kotlin test), so nothing is downloaded from PSE.

eanalizer-golden-constant-prices.json is not generated any more: it holds results from before the
built-in tariffs (constant prices of the old default table) and guards the user's own prices.
"""

import contextlib
import hashlib
import io
import json
import re
import subprocess
import sys
from datetime import date, datetime
from pathlib import Path

FIXTURES = Path("app/src/sharedTest/fixtures")
TARIFFS = ["G11", "G12", "G12w"]
TODAY = date(2026, 11, 15)  # selects the rates in the "biezace" mode
SETTINGS = {
    "farmer": {"fazy": 3, "roczne_zuzycie": 1500, "okres_rozliczeniowy": 2, "limit_mrozenia": "rolnik-kdr"},
    "disability": {"fazy": 1, "roczne_zuzycie": 400, "okres_rozliczeniowy": 12, "limit_mrozenia": "niepelnosprawnosc"},
    "current": {"fazy": 3, "ceny": "biezace"},
}


def rce_price(ts: datetime) -> float:
    """Synthetic hourly RCE, zł/kWh, -0.15..0.84 (includes negative prices)."""
    return ((ts.hour * 37 + ts.timetuple().tm_yday * 11) % 100 - 15) / 100.0


def rcem_price(year: int, month: int) -> float:
    """Synthetic monthly RCEm, zł/kWh."""
    return 0.20 + ((year * 12 + month) % 7) * 0.05


def rounded(v):
    """Plain floats rounded to 6 decimals (drops float noise and numpy types)."""
    if isinstance(v, dict):
        return {k: rounded(x) for k, x in v.items()}
    if isinstance(v, list):
        return [rounded(x) for x in v]
    if isinstance(v, (str, int)) and not isinstance(v, bool):
        return v
    return round(float(v), 6)


def main() -> None:
    eanalizer = Path(sys.argv[1]).expanduser().resolve()
    sys.path.insert(0, str(eanalizer))
    from eanalizer import core, netbilling
    from eanalizer.data_loader import load_from_enea_csv
    from eanalizer.enea_tariffs import DATA_FILE, HouseholdSettings, HouseholdTariffs

    def load(directory):
        recs = []
        with contextlib.redirect_stdout(io.StringIO()):
            for f in sorted((FIXTURES / directory).glob("*.csv")):
                recs += load_from_enea_csv(str(f))
        return sorted(recs, key=lambda r: r.timestamp)

    def household(settings):
        missing = Path("no-own-prices.csv")
        return HouseholdTariffs(missing, range(2022, 2027), HouseholdSettings.from_values(settings), TODAY)

    default = household({})

    def run(data, tariff, capacity=0.0, ratio=None, efficiency=1.0, history=None, tm=default):
        with contextlib.redirect_stdout(io.StringIO()):
            return core.run_full_analysis(
                data, capacity, tm, tariff, ratio, efficiency, history=history
            )

    def summary(stats, sim):
        out = {
            "totalCost": stats["calkowity_koszt"],
            "fixedFees": stats["oplaty_stale"],
            "savings": stats["oszczednosc"],
            "gridImport": float(sim["pobor_z_sieci"].sum()),
            "gridExport": float(sim["oddanie_do_sieci"].sum()),
            "zones": {
                z: {
                    "pobor": s["pobor_z_sieci"],
                    "oddanie": s["oddanie_do_sieci"],
                    "cost": s["koszt_poboru"],
                    "price": s["price"],
                }
                for z, s in stats["strefy"].items()
            },
            "periods": [
                {
                    "from": str(p["od"]),
                    "to": str(p["do"]),
                    "changes": [str(d) for d in p["zmiany"]],
                    **(
                        {
                            "limit": p["limit"]["limit"],
                            "earlier": p["limit"]["wczesniej"],
                            "within": p["limit"]["w_limicie"],
                            "above": p["limit"]["ponad_limit"],
                        }
                        if "limit" in p
                        else {}
                    ),
                }
                for p in stats["okresy_cen"]
            ],
            "notes": len(stats["uwagi_cen"]),
        }
        if "niewykorzystany_kredyt_koncowy" in stats:
            out["unusedCredit"] = stats["niewykorzystany_kredyt_koncowy"]
        return out

    def printed(fn, *args):
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            fn(*args)
        return buf.getvalue()

    def between(recs, first, last):
        with contextlib.redirect_stdout(io.StringIO()):
            return core.filter_data_by_date(recs, first, last)

    def common(recs, t):
        """Results for a whole dataset in tariff t."""
        daily = core.aggregate_daily_data(recs)
        rce = {r.timestamp: rce_price(r.timestamp) for r in recs}
        rcem = {f"{y}-{m:02d}": rcem_price(y, m) for y in range(2022, 2027) for m in range(1, 13)}
        stats, sim = run(recs, t)
        entry = {
            "plain": summary(stats, sim),
            "netMetering08": summary(*run(recs, t, ratio=0.8)),
            "netMetering07": summary(*run(recs, t, ratio=0.7)),
            "storage10": summary(*run(recs, t, capacity=10.0, efficiency=0.9)),
            "optimalCapacity": float(
                re.search(
                    r"Wynik: ([\d.]+)",
                    printed(core.calculate_optimal_capacity, recs, daily, default, t),
                ).group(1)
            ),
        }
        for wycena in ["rcem", "rce"]:
            nb = netbilling.settle_net_billing(
                sim, default, t, rce_prices=rce, rcem_prices=rcem, wycena=wycena,
                fixed_fee=stats["oplaty_stale"],
            )
            assert nb["brakujace_ceny_rce_godziny"] == 0 and not nb["brakujace_ceny_rcem"]
            entry[f"netBilling_{wycena}"] = {
                k: nb[k]
                for k in [
                    "calkowity_koszt", "koszt_energii", "energia_do_zaplaty", "koszt_dystrybucji",
                    "wartosc_depozytu", "pokryte_depozytem", "zwrot_nadplaty", "przepadly_depozyt",
                    "depozyt_pozostaly",
                ]
            }
        return entry

    def totals(recs):
        daily = core.aggregate_daily_data(recs)
        monthly = core.aggregate_monthly_data(recs)
        trends = printed(core.analyze_daily_trends, daily)
        return {
            "records": len(recs),
            "first": str(recs[0].timestamp),
            "last": str(recs[-1].timestamp),
            "totals": {
                k: float(monthly[k].sum())
                for k in ["pobor_przed", "oddanie_przed", "pobor", "oddanie"]
            },
            "monthly": {
                row.miesiac: [row.pobor_przed, row.oddanie_przed, row.pobor, row.oddanie]
                for row in monthly.itertuples()
            },
            "days": len(daily),
            "surplusDays": int(re.search(r"(\d+) z \d+ dni", trends).group(1)),
            "tariffs": {},
        }

    recs = load("enea")
    golden = totals(recs)
    golden["ratesSha256"] = hashlib.sha256(DATA_FILE.read_bytes()).hexdigest()
    golden["eanalizerCommit"] = subprocess.check_output(
        ["git", "-C", str(eanalizer), "rev-parse", "--short", "HEAD"], text=True
    ).strip()
    golden["today"] = str(TODAY)
    year2025 = between(recs, "2025-01-01", "2025-12-31")
    for t in TARIFFS:
        golden["tariffs"][t] = {**common(recs, t), "year2025": summary(*run(year2025, t))}

    frozen = load("enea-freeze")
    golden["freeze"] = totals(frozen)
    before = between(frozen, "2023-01-01", "2023-06-14")
    later = between(frozen, "2023-06-15", "2024-03-10")
    for t in TARIFFS:
        golden["freeze"]["tariffs"][t] = {
            **common(frozen, t),
            "later": summary(*run(later, t, history=before)),
            "laterNoHistory": summary(*run(later, t)),
            "laterStorage": summary(*run(later, t, capacity=5.0, efficiency=0.9, history=before)),
            "laterNetMetering": summary(*run(later, t, ratio=0.8, history=before)),
            **{
                name: summary(*run(frozen, t, tm=household(settings)))
                for name, settings in SETTINGS.items()
            },
        }

    out = FIXTURES / "eanalizer-golden.json"
    out.write_text(json.dumps(rounded(golden), indent=1, sort_keys=True) + "\n")
    print(f"{out}: {len(recs)} + {len(frozen)} records")


if __name__ == "__main__":
    main()
