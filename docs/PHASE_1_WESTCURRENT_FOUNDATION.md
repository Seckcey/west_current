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

### Reconnect attempt and backoff policy (superseded by Phase 1.3)

Phase 1.2 used short injectable delays. **Phase 1.3** introduced `ReconnectPolicy.PRODUCTION`
with multi-second backoff (see Phase 1.3 section). Tests inject `ReconnectPolicy.FAST_TEST`.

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

---

## Phase 1.3 Final Lifecycle and Reliability Corrections

Final merge-readiness correction pass for PR #1. No Phase 2 features.

### ViewModel / session lifecycle ownership

**Before:** `PoolViewModelFactory` created a free-floating `CoroutineScope(SupervisorJob() + Dispatchers.Default)` not owned by the ViewModel and never canceled.

**After:**
- `PoolViewModel` is constructed with `sessionFactory: (CoroutineScope) -> SiteSession`.
- The factory receives **`viewModelScope`** only (no `GlobalScope`, no application-lifetime free-floating scope).
- `onCleared()` calls `SiteSession.close()`.

### Session close behavior

`SiteSession.close()` is **idempotent** and safe after scope cancellation:

1. Sets a closed-state flag (no further reconnect/install).
2. Cancels poll and reconnect jobs; clears reconnect-in-flight.
3. Under `NonCancellable` + `runBlocking`: disconnects adapter, clears target/factory/password references, clears confirmed temperature unit, clears orchestrator receipts, sets `Disconnected`.

Repeated `close()` is a no-op. Closed sessions reject connect and command APIs with a clear message.

### Closed-state protection

- Delayed reconnect jobs check `closed` before installing a new adapter.
- Successful connect after close disconnects the fresh adapter and does not install it.
- Polling loop exits when closed.

### Production reconnect timing

`ReconnectPolicy.PRODUCTION` (default for production `SiteSession`):

| Attempt index | Delay before attempt |
|---------------|----------------------|
| 0 | immediate (0 ms) |
| 1 | ~2 s |
| 2 | ~5 s |
| 3 | ~10 s |

- Failures before reconnect: **2**
- Max attempts per cycle: **4**
- Max single backoff cap: **30 s**
- Single-flight reconnect (instrumented for tests)
- Tests inject `ReconnectPolicy.FAST_TEST` or zero-delay policies

### Explicit retry after exhausted reconnect

After a bounded automatic cycle fails:

- Last-known snapshot remains visible.
- Connection becomes `ConnectionFailed`.
- `canRetryConnection` is true while the in-memory target remains.
- User may call `retryConnection()` (UI “Retry connection”) — single-flight, reuses target/password, no infinite background loop.
- Disconnect/close clears the target (no credential retention after leave).

### In-session temperature-unit preservation

- Confirmed °F/°C is stored on **`SiteSession`** (memory only), not only on the adapter instance.
- Successful reconnect to the **same** target re-applies the unit to the fresh adapter + snapshot.
- Cleared on: manual disconnect, session close, connection to a different target, process death.
- Never persisted; never inferred from locale/IP/magnitude.

### Credential redaction

- `ScreenLogicLocalTarget` / `ScreenLogicRemoteTarget` are ordinary classes with redacted `toString()` (`password=***`, masked system code in display label).
- Connection failure messages never interpolate password-bearing targets.
- `ScreenLogicAdapter` does not retain a password field after client construction.
- `activeConnectionTargetForTest()` is test-only; production UI does not expose credential-bearing targets.

### Strengthened deterministic tests

| Weak / misleading (1.2) | Replacement assertion (1.3) |
|-------------------------|-----------------------------|
| `noConcurrentReconnectJobs` (no assert) | Instrumentation: max concurrent reconnect == 1; creations ≤ 1 + maxAttempts |
| `reconnectAttemptsBounded` (loose end states) | Exact attempt count, `ConnectionFailed`, reconnect not in flight, snapshot preserved, all failed adapters disconnected |
| “Remote” persistence via simulator | `connectRemote` with fake ScreenLogic factory; prefs free of code/password |
| Handmade “ScreenLogic” reject | Real `ScreenLogicAdapter` rejects simulator target without network |
| `screenLogic_lightStillSentUnverified` on simulator | Renamed to honest light/orchestrator unverified test |

Also: lifecycle close tests, ViewModel clear → session close, production policy multi-second backoff values, unit survival across reconnect, credential `toString` tests, `SimulatorWalkthroughTest` checklist path.

### Manual simulator walkthrough

**Environment note:** This agent host had **no Android AVD** (`emulator -list-avds` empty) and **no attached device** (`adb devices` empty). On-device Compose UI could not be launched here.

**Covered instead:** `SimulatorWalkthroughTest` end-to-end session path for Fahrenheit/Celsius labels, circuit Applied, elevated heat confirm, light SentUnverified, connection-loss snapshot, exhausted reconnect + explicit retry, disconnect/close without residual polling.

Human reviewer should still smoke-test the APK once on an emulator/device before merge if UI polish is required.

### Remaining limitations

- ScreenLogic may still emit pool+spa body blocks from firmware
- Lights remain `SentUnverified` on ScreenLogic
- ScreenLogic temperature unit requires session confirmation (protocol gap)
- Preferences not encrypted (system codes not stored)
- Package name still `com.pentaircontrol.pool`
- On-device UI walkthrough not executed in this agent environment (no AVD/device)
- No live pool hardware controlled

---

## Phase 1.4 Teardown and Retry Race Correction

Final concurrency fixes for PR #1.

### Non-blocking teardown

**Problem:** `close()` used `runBlocking` + session mutex + suspending `adapter.disconnect()`, which could block Android’s main thread during `ViewModel.onCleared()` if disconnect waited on network or a held mutex.

**Design:**
- `close()` is fully synchronous and non-blocking: mark closed, bump connection generation, cancel poll + reconnect/retry jobs, clear target/factory/unit/receipts, detach adapter reference, publish `Disconnected`.
- No `runBlocking`, no waiting on the install mutex, no network wait on the caller thread.
- Best-effort `adapter.disconnect()` is scheduled on a **per-session** `AdapterCleanupScheduler` (IO dispatcher, 5s timeout). Cleanup cannot install or reactivate adapters.
- Tests inject the scheduler dispatcher and can `awaitCleanupIdle()`.

### Connection-generation design

- Monotonic `connectionGeneration` (atomic int).
- Bumped on: new-target `connect`, `disconnect`, `close`.
- Automatic reconnect keeps the same generation (same target session).
- Every connect/reconnect/retry cycle captures generation + target identity.
- Before install: not closed, generation still matches, `activeTarget ===` expected target.
- On failure: dispose the fresh adapter asynchronously; do not mutate site/connection for an obsolete generation.

### Reconnect/retry job ownership

- Automatic reconnect and explicit `retryConnection()` share one `reconnectJob` + single-flight flag.
- `disconnect` / `close` / new-target connect cancel that job and clear `reconnectInFlight`.
- Retry and auto-reconnect cannot run concurrently.

### Race tests (`Phase14TeardownRetryRaceTest`)

| Scenario | Expected |
|----------|----------|
| `close` while disconnect hangs | returns &lt; 500ms; target/unit cleared; cleanup eventually runs |
| `close` mid-connect | no adapter install after connect resumes |
| Retry then `disconnect` | stays Disconnected; no install; no polling; target null |
| Retry A then connect B | B remains active; A cannot overwrite |
| Auto-reconnect then disconnect | same protection |
| Close during retry | remains closed; no install |
| Valid same-target reconnect | confirmed unit still preserved |
| Source guard | no `runBlocking` / `GlobalScope` in production SiteSession code |

### Remaining limitations (after 1.4)

Same product limitations as Phase 1.3; race windows for stale install after disconnect/close are closed by generation + job cancel.

---

## Known limitations

(See Phase 1.4 / 1.3 sections for the authoritative list.)

---

## Verification

```text
.\gradlew.bat clean testDebugUnitTest assembleDebug
→ BUILD SUCCESSFUL
```

(Intermediates under `%TEMP%\westcurrent-app-build` to avoid OneDrive locks.)

---

## Phase 1 original goals (status after 1.3)

| Goal | Status after 1.3 |
|------|------------------|
| Rebrand WestCurrent | Met |
| Vendor-neutral domain | Met |
| PoolSystemAdapter | Met |
| ScreenLogicAdapter | Met |
| SimulatorAdapter | Met |
| Command lifecycle + confirmation | Met |
| Connection states + last-known | Met |
| Real bounded reconnection | Met (production multi-second policy + explicit retry) |
| ViewModel lifecycle ownership | Met (viewModelScope + close) |
| Temperature unit session survival | Met |
| Credential redaction | Met |
| Discovery fix | Met |
| SafetyPolicy | Met |
| Settings | No system-code persistence; not encrypted |
| UI on domain types | Met |
| Tests | Phase 1.3 deterministic suite + walkthrough test |
| CI | GitHub Actions |
| Docs match code | This revision |

**Ready for final human merge approval when CI is green on the new head — not self-merged.** Do not treat Phase 1 as approved solely from this document.
