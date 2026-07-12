# WestCurrent Phase 1 — Product Foundation

**Product:** WestCurrent by 8 West Ventures, LLC  
**Branch:** `phase-1-westcurrent-foundation`  
**Baseline:** `d12af9d` on `main`  
**Date:** 2026-07-11  

---

## 1. Goals completed

1. Visible rebrand to **WestCurrent by 8 West Ventures** (display name, connect copy, theme alias).  
2. Vendor-neutral **domain models** under `domain/`.  
3. **`PoolSystemAdapter`** boundary interface.  
4. **`ScreenLogicAdapter`** wrapping existing protocol client/discovery/remote login.  
5. **`SimulatorAdapter`** promoted from demo engine concepts (delay, fail, hang/timeout, loss, reconnect).  
6. **Command lifecycle:** Pending → Applied / Failed / TimedOut via `CommandOrchestrator`.  
7. Success requires **reported-state confirmation** when possible (circuits, heat).  
8. Normalized **connection states** (Disconnected, Connecting, Local, Remote, Simulator, Reconnecting, Stale, Auth required, Failed).  
9. **Last-known state preserved** on temporary refresh/connection failures.  
10. UI shows **connection path + last updated**.  
11. **Discovery parse fix** (port at offset 8, type==2) + fixtures.  
12. **SafetyPolicy v0** (range reject, elevated spa confirm, unsupported/disconnected/duplicate).  
13. **SecureSettingsStore** + EncryptedSharedPreferences Android implementation.  
14. Compose UI consumes **domain types only** (no protocol imports in UI).  
15. Expanded unit tests.  
16. This document.

**Package name** remains `com.pentaircontrol.pool` (explicitly out of scope for migration).

---

## 2. Architecture before → after

### Before (Phase 0)

```text
UI → PoolViewModel → PoolRepository → ScreenLogicClient / DemoPoolEngine
UI imported data models shared with protocol DTOs
No command confirmation; poll-only refresh hard-failed session
```

### After (Phase 1)

```text
UI (domain types only)
  → PoolViewModel
    → SiteSession
        → SafetyPolicy
        → CommandOrchestrator  (Pending/Applied/Failed/TimedOut)
        → PoolSystemAdapter
             ├─ ScreenLogicAdapter → protocol/* (ScreenLogicClient, Discovery, RemoteLogin)
             └─ SimulatorAdapter
        → SecureSettingsStore
```

**Rules enforced**

- UI must not import `protocol.*` or message codes.  
- Domain has no Pentair packet IDs.  
- Future Jandy adapter implements `PoolSystemAdapter` without UI rewrite.

---

## 3. Key packages

| Package | Role |
|---------|------|
| `domain` | Models, adapter port, SafetyPolicy, CommandOrchestrator |
| `adapter.screenlogic` | ScreenLogicAdapter, mapper, domain discovery wrapper |
| `adapter.simulator` | SimulatorAdapter |
| `session` | SiteSession façade |
| `settings` | Secure settings abstraction |
| `protocol` | Unchanged protocol codecs + fixed discovery parser |
| `ui` | Compose on domain state |

Legacy `data/PoolRepository.kt` and `DemoPoolEngine.kt` remain in tree as historical POC code; the live path is `SiteSession`.

---

## 4. Command confirmation behavior

| Kind | Confirmation |
|------|----------------|
| Circuit on/off | Reported circuit `isOn` matches desired |
| Heat setpoint | Reported body `heatSetPoint` matches |
| Heat mode | Reported `heatMode` matches |
| Lights | Weak: successful post-send refresh with fresher `asOf` (no discrete light state in protocol snapshot) |

TCP/write acceptance alone leaves command **Pending**.  
If write fails → **Failed**.  
If state never matches within timeout → **TimedOut**.

---

## 5. SafetyPolicy v0

- Reject out-of-range spa/pool temps (**no silent clamp**).  
- Spa ≥ elevated threshold (default 100°F) requires explicit confirmation flag.  
- Reject unsupported kinds, disconnected/stale/reconnecting, duplicate pending commands.  
- Human-readable rejection reasons.

---

## 6. Secure storage decision

- Interface: `SecureSettingsStore` (swappable implementations).  
- Android: `AndroidSecureSettingsStore` using **app-private SharedPreferences** (`MODE_PRIVATE`) for Phase 1.  
- EncryptedSharedPreferences can replace the Android implementation later without UI/session changes.  
- Tests: `InMemorySecureSettingsStore`.  
- Phase 1 stores optional **last system code** only (not passwords).

---

## 7. Discovery correction

Community layout (node-screenlogic):

- `type` int32 @ 0 (must be 2)  
- `port` int16 @ **8** (not @ 4)  
- name from offset 12  

Implemented in `protocol.ScreenLogicDiscoveryParser` with unit fixtures.

---

## 8. Known limitations

- Light command confirmation is not true equipment-state proof.  
- ScreenLogic adapter still uses legacy `data.*` DTOs internally (mapped at boundary).  
- No schedule/pump/chlor/chem write (out of scope).  
- No automatic multi-strategy reconnect beyond poll-driven Reconnecting/Stale.  
- Package id still `com.pentaircontrol.pool`.  
- Real hardware not exercised in this sprint (simulator + unit tests only).

---

## 9. Verification

```text
.\gradlew.bat test
.\gradlew.bat assembleDebug
```

Expected: BUILD SUCCESSFUL; Phase 1 unit suite green.

---

## 10. Recommended next sprint (Phase 2 sketch)

- Harden reconnect + background reliability  
- Real circuit name decode from controller config  
- Stronger light/status capability detection  
- Owner home “ready to swim / health” composites  
- Begin schedules read path  

---

*End of Phase 1 foundation document.*
