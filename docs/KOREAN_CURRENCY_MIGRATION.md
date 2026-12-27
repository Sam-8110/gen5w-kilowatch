# Korean currency migration design

## Status

Design note only. No user charging settings or session history are changed by this document.

## Problem

The Korean localization stores newly entered charging rates as KRW/kWh, but existing installations may contain rates entered under the original USD/kWh convention.

Relevant persisted data:

- `settings`: `homeRate` and `publicRate`
- `plans`: `place0` ... `placeN` and `placeElse`, encoded by `ChargePlan`
- Place time-of-use windows are encoded inside each `ChargePlan` by `TimeOfUse`
- Session history and the open-session recovery record are CSV strings managed by `Sessions`

The session CSV stores numeric `cost`, `rate`, and `touRate` fields without a currency code. Old and new rows therefore cannot safely be interpreted as one currency merely by changing labels.

## Required behavior before implementation

1. Never apply a live exchange rate or silently convert historical values.
2. Never erase or rewrite session history as part of currency migration.
3. Never discard place metadata such as name, limits, departure settings, geofence coordinates, or charging current.
4. Never treat a missing currency marker as KRW.
5. Distinguish installations upgrading from the original USD convention from clean Korean installations.
6. Until a user's rates have an explicit currency basis, do not use ambiguous saved rates to calculate or display a KRW amount.
7. Provide a clear setup path for entering home, public, place-specific, and time-of-use rates in KRW/kWh.
8. Preserve the ability to recover an in-progress session across an app restart.

## Data-format direction

A safe implementation needs explicit currency metadata for both settings and session records.

- Add a versioned currency-basis marker for charging-rate preferences.
- Add a currency marker to newly written session records, with backward-compatible parsing of existing rows.
- Treat legacy rows with no marker as legacy/unknown currency; preserve their numeric values and exclude them from KRW totals unless the UI can label them accurately as legacy values.
- Preserve unknown legacy values for export/backup. Do not relabel them as KRW.
- Apply the same policy to the open-session recovery record so a session cannot change currency interpretation after restart.

The exact migration policy for legacy place and time-of-use rates must be implemented together with the settings UI. Clearing only `homeRate` and `publicRate` is insufficient because place and time-of-use rates are stored separately.

## Regression tests required

- A legacy installation with old home/public rates is detected as legacy, not silently accepted as KRW.
- Existing place names, charging limits, departure settings, geofence data, and current survive migration unchanged.
- Place base rates and every time-of-use window are not silently reinterpreted as KRW.
- A clean installation can enter and persist KRW/kWh rates.
- A legacy session CSV row still parses and retains its original numeric values and legacy/unknown currency classification.
- A new KRW session round-trips through CSV with its currency marker.
- Mixed legacy and KRW history does not produce a misleading single-currency total.
- An open session retains its currency classification after restart and recovery.
- Backup and restore preserve all currency metadata and legacy values.

## Release gate

Do not ship the currency migration until the above tests pass and the UI clearly distinguishes legacy/unknown amounts from KRW amounts. The existing build #35 predates this work and is not a final Korean-currency-safe release.
