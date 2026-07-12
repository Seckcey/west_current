# WestCurrent Phase 1 — Product Foundation

**Product:** WestCurrent by 8 West Ventures, LLC  
**Branch:** `phase-1-westcurrent-foundation`  
**Baseline:** `d12af9d` on `main`  
**Phase 1.1 corrections:** applied on same branch after review  

---

## Phase 1.1 Review Corrections

| Review finding | Correction |
|----------------|------------|
| Domain `HeatMode` / `LightCommand` carried protocol integers | Domain heat modes are semantic-only; light programs are adapter-declared `LightProgram` + opaque `LightProgramId`; ScreenLogic packet ints live in `ScreenLogicHeatMapper` / `ScreenLogicLightPrograms` |
| Raw body/circuit ints as universal IDs | Opaque `BodyId` / `CircuitId` value classes; ScreenLogic creates `screenlogic:body:N` / `screenlogic:circuit:N` only inside the adapter |
| Forced pool+spa on snapshot | `SiteSnapshot.bodies: List<BodyState>` with helpers `primaryPool()` / `primarySpa()`; pool-only and spa-only supported |
| `DEFAULT_SUPPORTED` always allowed all commands | Removed; `SystemCapabilities` from active snapshot required for validation |
| Light success via `asOfMs` | New lifecycle `SentUnverified` + honest messaging; never “Equipment reported the requested state” for lights |
| Confirmation-required heat recorded as Failed | Preflight returns `requiresConfirmation` with **no** receipt |
| Stale/reconnecting messages unreachable | SafetyPolicy evaluates Reconnecting → Stale → Auth → Connecting → Failed → Disconnected before live states |
| `AndroidSecureSettingsStore` claimed secure encryption | Renamed to `AppPreferencesStore` / `AndroidAppPreferencesStore` — **app-private, not encrypted**; remember system code opt-in default **false** |
| Weak architecture tests | Expanded tests for mapping ownership, pool-only, full SiteSession rejection paths, light unverified, confirmation without Failed |
| Global mutex for entire confirm loop | Target-scoped locks per command target; bookkeeping mutex only for receipts |
| Dual production paths (`PoolRepository` / `DemoPoolEngine`) | **Deleted** — only `SiteSession` production path remains |

---

## Architecture (current)

```text
UI (domain types only)
  → PoolViewModel
    → SiteSession
        → SafetyPolicy (capabilities + snapshot + connection state order)
        → CommandOrchestrator (Pending / Applied / SentUnverified / Failed / TimedOut)
        → PoolSystemAdapter
             ├─ ScreenLogicAdapter → protocol/* + ScreenLogic* mappers
             └─ SimulatorAdapter (configurable capabilities / bodies)
        → AppPreferencesStore (app-private prefs, not encrypted)
```

**Vendor-neutral:** domain package has no packet codes.  
**Vendor-owned:** ScreenLogic heat ints, light program ints, discovery layout, TCP session.

---

## Identifiers

| Type | Example | Notes |
|------|---------|--------|
| `BodyId` | `screenlogic:body:0`, `simulator:body:pool` | Opaque; do not parse in UI/session/safety |
| `CircuitId` | `screenlogic:circuit:500` | Opaque |
| `LightProgramId` | `screenlogic:light:party` | Opaque; programs listed by adapter |

---

## Command lifecycle

| State | Meaning |
|-------|---------|
| Pending | Waiting for evidence |
| Applied | Reported state matches request (circuits/heat) |
| SentUnverified | Transport OK; no controller proof (light programs) |
| Failed | Send failed |
| TimedOut | Confirmation window expired |

---

## Capabilities

`SiteSnapshot.capabilities: SystemCapabilities` includes:

- `commandKinds`
- `controllableCircuits`
- `heatCapableBodies`
- `lightPrograms`

`SiteSession` always passes active snapshot capabilities into SafetyPolicy. Empty means none, not all.

---

## Storage (truthful)

- Interface: `AppPreferencesStore`
- Android: `AndroidAppPreferencesStore` → `MODE_PRIVATE` SharedPreferences
- **Not encrypted at rest**
- Optional last system code only when user checks remember (default unchecked)
- Passwords never stored
- Follow-up: Keystore encryption before release

---

## Command concurrency

- Receipt list updates under a short bookkeeping mutex
- Conflicting commands to the **same target** serialize on a target-scoped mutex
- Unrelated targets do not wait on each other’s full confirmation timeout

---

## Legacy code

| File | Status |
|------|--------|
| `data/PoolRepository.kt` | **Removed** |
| `data/DemoPoolEngine.kt` | **Removed** |
| `data/Models.kt` | Retained as **protocol-layer DTO** used by ScreenLogicClient status path only |
| Old “Secure*” settings names | Replaced by AppPreferences* (typealiases removed with files) |

---

## Phase 1.2 Merge-Readiness Corrections

Correction and validation pass only. No Phase 2 features.

### Actual reconnect lifecycle

`SiteSession` retains **in memory only** (never persisted):

| Item | Storage |
|------|---------|
| Active adapter factory | process memory |
| Active `AdapterConnectionTarget` | process memory |
| Transient password on that target | process memory |
| Last successfully reported `SiteSnapshot` | `StateFlow` (preserved) |
| Last successful connection path | process memory |

On consecutive refresh failures (`failuresBeforeReconnect`, default **2**):

1. Mark session `ConnectionStatus.Reconnecting` (SafetyPolicy rejects equipment commands).
2. Disconnect and dispose the failed adapter.
3. Create a **fresh** adapter via the in-memory factory.
4. Call `connect(target)` again with the in-memory target.
5. Install the new adapter **only after** connect + status snapshot succeed.
6. Resume polling; last-known site remains visible throughout.

**Not** a `refresh()` retry on the same TCP session.

### Reconnect attempt and backoff policy

| Parameter | Default | Injectable |
|-----------|---------|------------|
| `failuresBeforeReconnect` | 2 | yes |
| `maxReconnectAttempts` | 3 | yes |
| `reconnectBackoffMs(attemptIndex)` | `50 * (attemptIndex + 1)` ms | yes |

- Bounded: never reconnect forever without state progression.
- Single-flight: `AtomicBoolean` prevents overlapping reconnect jobs.
- Exhausted attempts → `ConnectionFailed` while **preserving** last-known site data.
- Passwords are not written to disk for reconnect.

### Light target model

- `LightTargetId` — opaque vendor-neutral target / group id.
- `LightTarget` — display name + set of available `LightProgramId`s.
- `LightProgram.targetId` binds each program to its target.
- `DomainCommand.lightTargetId` required for light commands.
- Coordination key: `light-target:{id}` — **not** the program id.
- ScreenLogic exposes one target: `screenlogic:lights:all`.
- Simulator exposes `simulator:lights:primary` (optional dual-target mode for tests).
- SafetyPolicy rejects foreign targets and programs not listed for the selected target.
- ScreenLogic light outcomes remain `SentUnverified`.

### Vendor-specific connection target ownership

**Before:** shared sealed `ConnectionTarget` with `Local` / `Remote(systemCode, password)` / `Simulator`.

**After:** shared interface only:

```kotlin
interface AdapterConnectionTarget {
    val adapterId: String
    val path: ConnectionPath
    val displayLabel: String
}
```

Concrete types live with adapters:

- `ScreenLogicLocalTarget`, `ScreenLogicRemoteTarget`
- `SimulatorConnectionTarget`
- Future vendors define their own types without modifying shared domain models

`PoolSystemAdapter.connect()` rejects foreign `adapterId` / unexpected types.

### Temperature unit model

```kotlin
enum class TemperatureUnit { FAHRENHEIT, CELSIUS, UNKNOWN }
data class Temperature(val value: Int, val unit: TemperatureUnit)
// format() → "86°F" / "30°C" / "72°?" — never bare "°"
```

Applied to body current/set/cool, air temp, heat commands, SafetyPolicy, confirmation UI.

**ScreenLogic unit evidence:** `POOLSTATUS` decodes raw i32 temps with **no unit field**. This client does not decode a temperature-scale flag from `CTRLCONFIG`. Official UI allows °F/°C in General Settings, but the scale is not reliably exposed on the IP status path we implement. Mapping therefore uses `UNKNOWN` unless the user confirms a **session** unit. No inference from locale, IP, or value magnitude.

**Simulator:** explicit F and C profiles via `SimulatorAdapter.Config.temperatureUnit`.

**Safety ranges (explicit, no silent clamp/convert):**

| Unit | Spa range | Pool range | Elevated spa threshold |
|------|-----------|------------|------------------------|
| °F | 40–104 | 40–104 | 100 |
| °C | 4–40 | 4–40 | 38 |

Rejects: unknown units, mismatched command/body/system units, out-of-range values. Conversion helpers live only in `TemperatureConversion` (tested).

### Removal of system-code persistence

- “Remember system code” UI and APIs removed.
- System codes and passwords are **never** written to preferences.
- Stale keys (`westcurrent.last_system_code`, `westcurrent.remember_system_code`) are cleared on store init / session init and ignored.
- `AppPreferencesStore` remains for non-sensitive flags only (e.g. display/simulator hints).
- **No encrypted storage claimed.** Future Keystore sprint may add protected storage.

### GitHub Actions workflow

`.github/workflows/android-ci.yml`:

- Triggers: PRs to `main`, pushes to `main`
- JDK 17 (Temurin) + Gradle wrapper
- `./gradlew testDebugUnitTest assembleDebug`
- No signing secrets, no pool credentials, no live equipment, no public APK publish
- Dependency cache via `gradle/actions/setup-gradle`

### Tests added (Phase 1.2)

`Phase12MergeReadinessTest` (+ updated `Phase1FoundationTest`):

- Temperature format F/C; F and C safety ranges; unknown/mismatch rejection; elevated both units; conversion helpers
- ScreenLogic UNKNOWN default + confirmed unit mapping; simulator F/C profiles
- Light target key equality; same-target serialization; dual-target independence; foreign/invalid program reject; SentUnverified
- Adapter-owned targets; ScreenLogic/Simulator accept/reject; future vendor target without domain change
- Preferences: no system code/password persistence; stale clear; non-sensitive keys work
- Reconnect: single failure preserves snapshot; repeated failures create new adapter + connect + disconnect old; commands rejected while reconnecting; bounded attempts; no concurrent reconnect; successful reconnect restores live

### Known limitations remaining

- ScreenLogic still maps both pool and spa bodies from status when the panel reports them; true pool-only depends on panel payload / future filtering
- Light programs cannot be state-confirmed on ScreenLogic (`SentUnverified`)
- Preferences **not encrypted** (and system codes no longer stored at all)
- Package name still `com.pentaircontrol.pool`
- ScreenLogic temperature unit requires session confirmation (protocol gap)
- No live hardware exercise in this correction pass
- Reconnect uses short default backoff for testability; production timing may be tuned later

---

## Known limitations

(See Phase 1.2 section for the authoritative list after 1.2.)

---

## Verification

```text
.\gradlew.bat clean testDebugUnitTest assembleDebug
→ BUILD SUCCESSFUL
```

(Intermediates under `%TEMP%\westcurrent-app-build` to avoid OneDrive locks.)

---

## Phase 1 original goals (status after 1.2)

| Goal | Status after 1.2 |
|------|------------------|
| Rebrand WestCurrent | Met |
| Vendor-neutral domain | Met (no vendor login fields; unit-aware temps; light targets) |
| PoolSystemAdapter | Met |
| ScreenLogicAdapter | Met |
| SimulatorAdapter | Met (F/C + multi light target) |
| Command lifecycle + confirmation | Met (+ SentUnverified) |
| Connection states + last-known | Met |
| **Real bounded reconnection** | Met (Phase 1.2) |
| Discovery fix | Met |
| SafetyPolicy | Met (capabilities + units + light targets) |
| Settings | Honest non-encryption; **no** system-code persistence |
| UI on domain types | Met |
| Tests | Expanded (Phase 1.2 suite) |
| CI | GitHub Actions unit test + assembleDebug |
| Docs match code | This revision |

**Ready for human merge review when CI is green and the PR is open — not self-approved as merged.** Do not treat Phase 1 as approved solely from this document.
