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

## Known limitations

- ScreenLogic still maps both pool and spa bodies from status when the panel reports them; a true “pool-only” EasyTouch still returns two body blocks in many firmwares — domain can represent pool-only via simulator and future config filtering
- Light programs cannot be state-confirmed on ScreenLogic
- Preferences not encrypted
- Package name still `com.pentaircontrol.pool`
- No live hardware exercise in this correction pass

---

## Verification

```text
.\gradlew.bat testDebugUnitTest assembleDebug
→ BUILD SUCCESSFUL
```

(Intermediates under `%TEMP%\westcurrent-app-build` to avoid OneDrive locks.)

---

## Phase 1 original goals (status after 1.1)

| Goal | Status after 1.1 |
|------|------------------|
| Rebrand WestCurrent | Met |
| Vendor-neutral domain | Met (codes removed) |
| PoolSystemAdapter | Met |
| ScreenLogicAdapter | Met |
| SimulatorAdapter | Met |
| Command lifecycle + confirmation | Met (+ SentUnverified) |
| Connection states + last-known | Met |
| Discovery fix | Met |
| SafetyPolicy | Met (capabilities + state order) |
| Secure settings | **Honest rename** — not encryption |
| UI on domain types | Met |
| Tests | Expanded |
| Docs match code | This revision |

**Not merge-ready without another review.** Do not treat Phase 1 as approved solely from this document.
