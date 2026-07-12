# WestCurrent — Phase 0 Discovery and Architecture Assessment

**Product:** WestCurrent by 8 West Ventures, LLC  
**Working directory:** `C:\Users\FrankGonzalez\OneDrive - Frank Gonzalez\Documents - GG IT Security\Projects\pentair_pool_app`  
**Assessment date:** 2026-07-11  
**Scope:** Read-only audit of the existing proof of concept. No feature development, no application code changes in this phase.  
**Confidence legend:** **Confirmed** = evidenced by source code or prior live hardware probe in this environment. **Assumed** = inferred from README/roadmap/community protocol knowledge, not proven by this codebase alone.

---

## 1. Executive summary

The repository is a **single-module Android application** (Kotlin + Jetpack Compose) branded in code as **Pool Control** / package `com.pentaircontrol.pool`. It is **not** a multi-platform product, has **no backend server**, **no database**, and **no authentication system**.

It implements a **community reverse-engineered ScreenLogic-over-IP client** aimed at **EasyTouch / IntelliTouch systems behind a ScreenLogic2 protocol adapter**. Connectivity paths are:

1. **Local LAN** — UDP discovery on port 1444, then TCP to the adapter (often port 80).  
2. **Remote** — TCP to Pentair’s public dispatcher `screenlogicserver.pentair.com:500`, resolve system code `Pentair: XX-XX-XX` to public IP:port, then the same ScreenLogic TCP session.  
3. **Demo mode** — fully offline in-memory simulator.

**What is real today:** connect (local/remote/demo), poll pool status, toggle circuits, adjust heat setpoints/modes, send light show commands, display a dark coastal-themed UI. Remote resolution and status decode were verified against a live ScreenLogic system in prior work (system code form `08-73-19`).

**What is not production:** no desired-vs-reported command model, no reliable command acknowledgement UX, no schedules, no pump RPM/GPM, no IntelliChlor/IntelliChem write path, no history, no roles, no persistence of credentials/settings, no IntelliCenter, no Jandy, fragile circuit naming, incomplete discovery parsing vs community reference, thin tests, cleartext networking by design, and safety-critical controls without guardrails.

**Foundation recommendation:** **Retain selectively.** Keep the ScreenLogic protocol codec and connectivity learnings; rebrand and restructure around a vendor-neutral domain + adapter boundary before building WestCurrent UX and multi-vendor capability.

---

## 2. Existing project structure

### 2.1 Top-level layout

| Path | Role |
|------|------|
| `settings.gradle.kts` | Root project name `PentairPoolControl`; includes `:app` (**duplicated include line — Confirmed**) |
| `build.gradle.kts` | AGP 8.13.2, Kotlin 2.0.21 plugin versions |
| `gradle/libs.versions.toml` | Partial version catalog (mostly unused by app module; app hardcodes many deps) |
| `gradle.properties` | AndroidX, JVM memory |
| `local.properties` / `local.properties.example` | Local SDK path only (machine-specific; not secrets for pool equipment) |
| `README.md` | Product/protocol research notes; still titled “Pool Control”; paths reference old folder `Projects\PentairPoolControl` |
| `PoolControl-debug.apk` | Built debug APK artifact in repo root |
| `docs/PasswordEncoder.reference.js` | Reference material for HLEncoder |
| `docs/PHASE_0_DISCOVERY_AND_ARCHITECTURE.md` | This document |
| `app/` | Sole Android application module |

### 2.2 Application source tree

```text
app/src/main/java/com/pentaircontrol/pool/
  MainActivity.kt              # Single activity, Compose entry
  PentairApp.kt                # Empty Application subclass
  data/
    Models.kt                  # Domain DTOs + ConnectionState
    PoolRepository.kt          # Facade over live client vs demo
    DemoPoolEngine.kt          # In-memory simulator
  protocol/
    ScreenLogicClient.kt       # TCP session, request/response
    RemoteLogin.kt             # Dispatcher resolve
    Discovery.kt               # UDP LAN discovery
    SlMessage.kt               # Binary packet codec
    PoolStatusDecoder.kt       # POOLSTATUS payload parse
    PasswordEncoder.kt         # HLEncoder for remote password
    MessageCodes.kt            # Action IDs + host/port constants
  ui/
    AppNav.kt                  # Shell: connect vs tabbed main UI
    PoolViewModel.kt           # Coroutines + 5s polling
    theme/Theme.kt             # Coastal dark palette
    screens/
      ConnectScreen.kt
      DashboardScreen.kt
      CircuitsScreen.kt
      HeatScreen.kt
      LightsScreen.kt

app/src/test/.../SlMessageTest.kt   # Unit tests (codec/decode)
app/src/test/.../ExampleUnitTest.kt # Placeholder (wrong package)
app/src/androidTest/...             # Default Espresso scaffold only
```

### 2.3 Resources and packaging

- Manifest: internet, network state, Wi‑Fi, multicast, coarse/fine location.  
- `usesCleartextTraffic=true` + open `network_security_config` for plain TCP.  
- App display name: **“Pool Control”** (`strings.xml`).  
- Theme colors: teal/aqua coastal night palette (usable seed for 8 West identity).  
- Min SDK 26, target/compile SDK 35, versionName `1.0.0`, applicationId `com.pentaircontrol.pool`.

---

## 3. Current technology stack

| Layer | Technology | Notes |
|-------|------------|--------|
| Language | Kotlin | 100% of app logic |
| UI | Jetpack Compose + Material 3 | Single-activity |
| Architecture pattern | Informal MVVM | `PoolViewModel` + `PoolRepository`; **no** DI framework, **no** Clean Architecture modules |
| Async | Kotlin coroutines | `viewModelScope`, `Dispatchers.IO` |
| State | `StateFlow` | Connection, status, gateways |
| Navigation | Manual tab index in `AppNav.kt` | `navigation-compose` is a dependency but **not used** as NavHost routes (**Confirmed**) |
| Networking | `java.net.Socket` / `DatagramSocket` | Raw TCP/UDP; **no** OkHttp/Retrofit |
| Persistence | **None** | No Room, DataStore, SharedPreferences, files for settings |
| Backend | **None** | Client-only |
| Auth | **None** (app-level) | Only ScreenLogic remote access password (optional, challenge-encrypted) |
| Database | **None** | |
| Cloud of our own | **None** | Uses manufacturer dispatcher for remote resolve only |
| Tests | JUnit 4 unit tests | Thin; no instrumented UI tests of product flows |
| Build | Gradle / AGP 8.13.2 | Debug APK builds successfully |

**No iOS app, no web app, no shared KMP module.**

---

## 4. Existing functionality

### 4.1 Screens / “routes”

There is no URL-style router. Effective UI states:

| State | Screen | Purpose |
|-------|--------|---------|
| Not connected | `ConnectScreen` | Remote system code, LAN discovery, manual IP, demo |
| Connected tab 0 | `DashboardScreen` | Temps, air, chemistry snapshot, circuit list (read-only on Home) |
| Connected tab 1 | `CircuitsScreen` | Toggle circuits |
| Connected tab 2 | `HeatScreen` | Pool/spa setpoints and heat modes |
| Connected tab 3 | `LightsScreen` | Grid of light show / color commands |

### 4.2 Feature inventory (honest)

| Feature | Status | Evidence |
|---------|--------|----------|
| Demo mode | **Works (in-app)** | `DemoPoolEngine` |
| Remote system code normalize | **Works (unit-tested)** | `RemoteLogin.normalizeSystemName` |
| Remote dispatcher resolve | **Works against live dispatcher** (prior probe) | `RemoteLogin.resolveGateway` |
| Local UDP discovery | **Implemented; parsing fragile** | `Discovery.kt` layout may disagree with node-screenlogic offsets |
| Manual IP connect | **Implemented** | `connectManual` |
| Login handshake | **Implemented; live-verified previously** | CONNECTSERVERHOST → challenge → LOCALLOGIN |
| Pool status poll (5s) | **Implemented; decoder fixed + unit-tested on live capture** | `getPoolStatus` / `PoolStatusDecoder` |
| Circuit toggle | **Implemented; hardware confirmation incomplete** | BUTTONPRESS; no pending/failed UX |
| Heat setpoint / mode | **Implemented; hardware confirmation incomplete** | SETHEATTEMP / SETHEATMODE |
| Light commands | **Implemented; hardware confirmation incomplete** | LIGHTCOMMAND |
| Circuit real names from config | **Partial / unreliable** | Heuristic string scrape; sequential map to 500+ |
| Schedules | **Not implemented** | README roadmap only |
| Pumps RPM/GPM | **Not implemented** | Message code exists; no client API/UI |
| Chlorinator write | **Not implemented** | Codes present; no client API/UI |
| Chemistry write | **Not implemented** | Display only from status tail |
| History / charts | **Not implemented** | |
| Credential remember | **Not implemented** | Password only in memory for session |
| Offline / stale-data UX | **Not implemented** | Errors collapse to connect screen-ish Error state |
| Command ack / ETA | **Not implemented** | Fixed 200ms delay then re-poll |
| Owner vs expert modes | **Not implemented** | |
| Multi-site / multi-pool | **Not implemented** | |
| WestCurrent branding | **Not present** | Still “Pool Control” / Pentair-oriented naming |

### 4.3 Command flow (UI → equipment)

```text
UI action (Compose)
  → PoolViewModel.launch
    → PoolRepository (Mutex)
      → ScreenLogicClient.request(action, payload)
        → TCP write SL header + payload
        → read responses until action+1 or timeout (8s)
      → delay(200ms)
      → getPoolStatus() refresh StateFlow
  → Compose recomposes from status
```

**Desired state is not modeled.** Optimistic UI is not used. Failure after send may leave UI unchanged or throw into Error connection state on next poll.

### 4.4 State synchronization

- **Poll every 5 seconds** while `ConnectionState.Connected`.  
- Unsolicited `STATUS_CHANGED` / color / chemistry pushes are **ignored** during request loops (skipped, not applied).  
- Disconnect on refresh error sets `ConnectionState.Error` (hard fail, no soft offline).  
- No last-known-good cache, no timestamps, no staleness indicators.

### 4.5 Error handling

- Connection errors surface as `ConnectionState.Error(message)` on Connect screen.  
- Command path: exceptions often **unobserved** in ViewModel launches (toggle/heat/light do not set Error).  
- Discovery empty → Error message; success leaves Disconnected with gateway list.  
- No structured error codes, retry policy, or user-facing recovery wizard.

### 4.6 Scheduling capability

**None.** No schedule query, no schedule UI, no next-event calculation.

### 4.7 Testing coverage

| Suite | What exists | Gap |
|-------|-------------|-----|
| Unit | Header encode/decode, SL string, login payload shape, message codes, system-code normalize, **one live status hex decode** | No PasswordEncoder vectors, no RemoteLogin parse fixtures, no Discovery parse fixtures, no repository/ViewModel tests, no circuit/heat payload tests |
| Instrumented | Default Espresso template | No product tests |
| Hardware CI | None | Manual only |

**Assessment:** protocol smoke coverage only; **not** production-grade.

---

## 5. Current Pentair integration method

### 5.1 Method classification

| Method | Used? | Detail |
|--------|-------|--------|
| Official Pentair public SDK | **No** | Does not exist for third parties (README + industry fact) |
| Official REST/GraphQL cloud API we own | **No** | |
| Unofficial ScreenLogic binary protocol over IP | **Yes — primary** | Community protocol (screenlogicpy, node-screenlogic) |
| Manufacturer remote dispatcher | **Yes — remote path** | `screenlogicserver.pentair.com:500`, GATEWAYDATA 18003/18004 |
| Local TCP to protocol adapter | **Yes** | After discovery or manual IP |
| Local WebSocket (IntelliCenter ~6681) | **No** | Documented as future in README |
| Cloud-only IntelliConnect-style | **No** | |
| Serial / RS-485 direct | **No** | Mentioned only as external open stack |
| Scraped HTTP endpoints | **No** | |
| Mock / simulator | **Yes** | Demo mode |

### 5.2 Protocol details (Confirmed in code)

1. **Discovery:** UDP broadcast to `255.255.255.255:1444`, probe first byte `1`, ~4s listen.  
2. **Session:** TCP to adapter IP:port.  
3. **Handshake:** ASCII `CONNECTSERVERHOST\r\n\r\n` → CHALLENGE (14) → LOCALLOGIN (27) with schema 348, client string `"Android"`, 16-byte password array, procId 2.  
4. **Remote password:** HLEncoder (`PasswordEncoder`) over challenge when password non-blank.  
5. **Remote resolve:** system name `Pentair: XX-XX-XX` sent twice as SL strings in GATEWAYDATA_QUERY.  
6. **Control messages used:** 12526 status, 12530 circuit, 12528 heat temp, 12538 heat mode, 12556 lights, 12532 config (names heuristic), 8120 version.  
7. **Codes defined but unused in client API:** pump, SCG/chlor, chemistry set, schedules, weather, add/remove client, etc.

### 5.3 Hard-coded endpoints and assumptions

| Item | Location | Classification |
|------|----------|----------------|
| `screenlogicserver.pentair.com` | `MessageCodes.REMOTE_DISPATCHER_HOST` | Public manufacturer hostname (not a secret) |
| Port `500` | `REMOTE_DISPATCHER_PORT` | Public |
| UDP `1444` | `DISCOVERY_PORT` | Public community constant |
| Default TCP `80` | `DEFAULT_TCP_PORT` | Assumption for many adapters |
| Login schema `348`, procId `2`, client `"Android"` | `SlMessage.createLoginPayload` | Protocol constants |
| Circuit default names map 500–519 | `PoolStatusDecoder` | EasyTouch-ish defaults; may mismatch installs |
| Poll interval 5s, request timeout 8s, connect 15s | ViewModel / Client | Tunables |
| Remote password default lore `1234` | UI copy / comments | **Not hard-coded as credential**; user-entered only |

**No API keys, OAuth tokens, or private secrets in source.**  
Sensitive config by **name only**:

| Config | Location | Content type |
|--------|----------|--------------|
| `local.properties` → `sdk.dir` | project root | Local Android SDK path |
| User remote system code | UI memory only | Site identifier |
| User remote access password | UI memory / in-process only | Shared equipment password |

---

## 6. Supported and unsupported equipment

Classification rules: **Fully functional** requires code path + reasonable confidence of correct wire format. **Hardware verification still required** for production claims even when code exists.

| Equipment / system | Classification | Notes |
|--------------------|----------------|-------|
| **ScreenLogic2 protocol adapter** | **Partially functional** | Core transport target; remote resolve + login live-probed previously |
| **EasyTouch** (e.g. EasyTouch 8) | **Partially functional** | Intended primary; status/circuits/heat/lights coded; full feature matrix unproven |
| **IntelliTouch** | **Partially functional** | Same ScreenLogic path **Assumed**; not separately tested in repo |
| **IntelliCenter** | **Planned but not implemented** | README: different WebSocket protocol |
| **IntelliCenter Lite** | **Unknown / not implemented** | Not mentioned in code |
| **IntelliConnect / IntelliSync** | **Not supported** | Cloud product family; no integration |
| **IntelliFlo / IntelliFlo3 pumps** | **UI only / planned** | `PUMPSTATUS_QUERY` constant only; no status decode/UI; no speed set |
| **IntelliChlor (SCG)** | **Planned but not implemented** | Codes present; salt may appear in status chemistry tail if controller reports it |
| **IntelliChem** | **Read partial / write none** | pH/ORP/salt display if present in status; no SETCHEMDATA UI/API |
| **Heaters / heat pumps / solar modes** | **Partially functional** | Setpoint + mode (Off/Heater/Solar/Solar Preferred); cool setpoint decode only; no ETA; no solar sensor detail |
| **Pool / spa lighting (IntelliBrite-style shows)** | **Partially functional** | Full command enum sent; effect depends on installed lights |
| **Valves** | **Not implemented** | No valve API/UI |
| **Relays / auxiliary circuits** | **Partially functional** | Exposed as generic circuits if present in status |
| **Water features** | **Partially functional (as circuits)** | Default names Feature 1–8; depends on panel programming |
| **Spa controls** | **Partially functional** | Spa body heat + spa circuit toggle |
| **Temperature sensors** | **Partially functional** | Air, pool, spa last temps from status |
| **Chemistry sensors** | **Partially functional (read)** | Optional pH/ORP/salt from status tail |
| **Schedules / timers** | **Not implemented** | |
| **RS-485 direct equipment** | **Not implemented** | Would require separate bridge (e.g. nodejs-poolController) |
| **Jandy (any)** | **Not implemented** | Architecture target only for WestCurrent |
| **Demo / simulator equipment** | **Mocked or simulated** | Full interactive demo without hardware |

### 6.1 Confirmed vs assumed for the live site previously used

**Confirmed (prior session probes against real adapter, not re-run in this Phase 0 write):**  
Dispatcher found system, TCP login with blank remote password succeeded, status payload decoded (air/pool/spa temps, 7 circuits).  

**Still requiring structured hardware verification:** every write command (circuit, heat, lights), config name accuracy, chlor/chem presence, multi-body edge cases, discovery on phone Wi‑Fi, mobile carrier remote path reliability, passworded remote login, relay-on/port-closed edge cases.

---

## 7. Proof-of-concept quality assessment

Scores are 1–10 with **no inflation**. WestCurrent production bar is intentionally higher than “app runs.”

| Category | Score | Rationale |
|----------|------:|-----------|
| **Architecture** | **3** | Single module, repository talks to concrete ScreenLogic client, no adapter interface, no domain events, navigation-compose unused, package still Pentair-centric. Protocol knowledge is the only solid architectural asset. |
| **Reliability** | **3** | Fire-and-poll commands; refresh failure hard-errors the session; unsolicited events ignored; no reconnect/backoff; discovery parse likely wrong vs reference; command failures often silent in UI. |
| **User experience** | **4** | Clean dark UI and demo path; Connect screen is workable; Home does not answer “healthy / ready to swim / next schedule / connection mode” well; raw circuit IDs; no progressive disclosure or scenes. |
| **Mobile usability** | **5** | Compose Material3, bottom nav, edge-to-edge; missing saved sites, deep links, widgets, background reliability, accessibility audit, large-tap primary actions. |
| **Security** | **3** | Cleartext TCP by design to adapters; remote path uses manufacturer dispatcher + optional weak shared password; no app auth; `allowBackup=true`; system code knowledge can be enough to control unpassworded systems; location permissions requested without runtime rationale UX. |
| **Device compatibility** | **3** | One protocol family (ScreenLogic). No IntelliCenter/Jandy. Capability discovery is effectively “whatever status returns.” |
| **Maintainability** | **4** | Small readable codebase (~20 Kotlin files). Counterweights: monolithic client, heuristic config parse, README drift, version catalog mismatch, placeholder test package, duplicated Gradle include. |
| **Extensibility** | **2** | Adding Jandy or IntelliCenter requires invasive surgery today; UI bound to ScreenLogic models and codes. |
| **Testability** | **3** | Few pure unit tests; sockets not abstracted; no fakes/fixtures for full session; no golden command packets. |
| **Production readiness** | **2** | Debug-oriented, no crash reporting, no analytics, no release signing pipeline documented, minify off, no product analytics of failures, no safety interlocks, brand not productized. |

**Overall POC maturity:** solid **protocol spike** and **UX shell**, far from a **shippable WestCurrent product**.

---

## 8. Security findings

### 8.1 Confirmed issues / risks

1. **Cleartext equipment control plane** — TCP without TLS to local and remote-resolved adapter IPs (`usesCleartextTraffic`, raw sockets). Inherent to ScreenLogic; must be disclosed and mitigated with network assumptions, not pretended away.  
2. **Remote control via shared system code** — if remote password unset, knowledge of adapter code may allow control (README already warns). App does not force password set.  
3. **No credential vault** — when we add “remember me,” must use EncryptedSharedPreferences / Keystore; currently N/A.  
4. **No app-level authentication / multi-user roles** — any phone with the app and code can operate the pool.  
5. **`allowBackup=true`** — future stored secrets could leak via backup if added carelessly.  
6. **Location permissions declared** — for Wi‑Fi SSID/scan context on some Android versions; no in-app explanation or least-privilege flow.  
7. **Login rejects swallowed generically** — better than silent; still no rate limiting / lockout UX.  
8. **Debug APK / non-minified release config** — reverse engineering of protocol client is easy (acceptable for OSS-style client; less ideal for commercial hardening).  
9. **No certificate pinning for dispatcher** — raw TCP, not HTTPS; MITM on hostile networks theoretically possible for dispatcher step.  
10. **Commands lack safety policy layer** — spa heat, lights, features can be commanded without confirmation thresholds or “children present” style locks.

### 8.2 What is *not* present (good for now)

- No hard-coded customer passwords or system codes in source.  
- No third-party analytics SDKs exfiltrating data.  
- No custom cloud account database to breach.

### 8.3 Compliance / legal (product caution)

Third-party unofficial protocol use: not a security bug, but a **product/legal risk**. WestCurrent should document “unofficial client,” avoid claiming Pentair certification, and plan manufacturer terms review (**Assumed legal process outside engineering**).

---

## 9. Reliability findings

| Finding | Severity | Detail |
|---------|----------|--------|
| No command acknowledgement model | **High** | UI does not show pending → applied → failed; 200ms sleep is not confirmation |
| Poll-only sync | **High** | Misses push events; 5s lag; no coalescing |
| Session dies on one refresh error | **High** | Transient blip becomes full disconnect Error |
| No automatic reconnect | **High** | User must reconnect manually |
| Discovery binary layout mismatch risk | **Medium** | Reference client reads port at offset 8; our sequential read may mis-parse type≠2 filters absent |
| Circuit name heuristic | **Medium** | Wrong names → wrong operator mental model |
| Config query failures ignored | **Low–Medium** | Silent degradation |
| Mutex serializes all IO | **Medium** | One slow command blocks poll and other controls |
| Request loop may accept unexpected messages for login | **Medium** | Defensive but can mask protocol drift |
| No multi-packet buffering beyond simple readFully | **Medium** | Works for typical sizes; no stress tests |
| Relay / closed-port remote modes | **Unknown** | Fields parsed (`relayOn`, `portOpen`) but not special-cased in connect strategy |
| README says remote “stubbed” in one place | **Doc drift** | Code is implemented; docs partially stale |

---

## 10. User-experience findings

**Strengths**

- Coherent dark coastal visual direction (teal/aqua).  
- Demo mode lowers fear of “breaking the pool” while learning UI.  
- Remote connect is first-class (matches real owner need when not on LAN).  
- Heat and lights screens are understandable without equipment jargon overload *if* names are correct.

**Weaknesses vs WestCurrent vision**

| Vision need | Current gap |
|-------------|-------------|
| “Is the pool healthy?” | No health score, alerts, chemistry thresholds, or freeze/fault narrative |
| “Ready to swim?” | No readiness composite (temp, filter running, chem in range) |
| “What is running?” | Circuit list only; no pump RPM, heater energy, valve positions |
| “When will heat finish?” | No ETA model |
| “What happens next?” | No schedules |
| Local vs remote vs cached | Top bar shows name; no connection mode chip or stale clock |
| Owner simplicity | Advanced light modes and all circuits dumped equally |
| Expert depth | Missing pumps, chem control, schedules, diagnostics |
| Command confidence | Toggles feel instantaneous with no progress/result |
| Offline | Error wall, not cached dashboard |
| Brand | Still “Pool Control,” Pentair-first naming |

**Misleading aspects**

- App name and package imply a finished “1.0.0” product.  
- Chemistry cards appear authoritative without sensor-presence/quality flags.  
- Default circuit names may not match the owner’s panel labels.  
- Lights screen claims IntelliBrite shows even if site has no color lights.

---

## 11. Recommended target architecture

### 11.1 Principles

1. **Local-first** — full owner control on LAN without cloud.  
2. **Vendor-neutral domain** — UI and rules never import ScreenLogic message codes.  
3. **Adapters at the edge** — Pentair ScreenLogic now; IntelliCenter later; Jandy later.  
4. **Desired vs reported state** — every command is a tracked intent.  
5. **Capability-driven UI** — screens appear based on discovered capabilities.  
6. **Mode layers** — Owner / Expert / Installer.  
7. **Safety before cleverness** — validation, rate limits, confirmations for high-risk actions.  
8. **Simulator parity** — same domain APIs as hardware adapters.

### 11.2 Logical components

```text
┌─────────────────────────────────────────────────────────────┐
│ Presentation (Compose) — WestCurrent UI, modes, scenes      │
├─────────────────────────────────────────────────────────────┤
│ Application services                                        │
│  - SiteSession, CommandOrchestrator, CapabilityService      │
│  - ScheduleService, AlertService, HistoryService            │
│  - SafetyPolicy, AuditLog, RoleContext                      │
├─────────────────────────────────────────────────────────────┤
│ Domain model (vendor-neutral)                               │
│  Site, Body, Circuit, Pump, Heater, LightGroup, Chem, …     │
│  Command, CommandResult, ConnectionPath, HealthSnapshot     │
├─────────────────────────────────────────────────────────────┤
│ Adapter ports (interfaces)                                  │
│  PoolSystemAdapter, DiscoveryAdapter, RemoteAccessAdapter   │
├──────────────┬──────────────────────┬───────────────────────┤
│ ScreenLogic  │ IntelliCenter        │ Jandy (future)        │
│ Adapter      │ Adapter (future)     │ Adapter               │
├──────────────┴──────────────────────┴───────────────────────┤
│ SimulatorAdapter (dev/demo/QA)                              │
├─────────────────────────────────────────────────────────────┤
│ Platform                                                    │
│  Secure storage, connectivity observers, logging, DI        │
└─────────────────────────────────────────────────────────────┘
```

### 11.3 Process placement

- **Phase 1–2:** all of the above **on-device** (no mandatory WestCurrent cloud).  
- **Optional later:** user account cloud for multi-site backup, push alerts, family sharing — never required for local control.  
- **Do not** re-expose raw ScreenLogic ports to the public internet.

### 11.4 Must-evaluate capabilities (all recommended)

| Capability | Recommendation |
|------------|----------------|
| Normalized domain model | **Required** |
| Vendor adapters | **Required** |
| Pentair ScreenLogic adapter | **Required first** |
| Future Jandy adapter | **Interface now; implement later** |
| Local discovery | **Required** (fix parse; mDNS/other per vendor) |
| Desired vs reported state | **Required** |
| Command ack + timeout + retry | **Required** |
| Capability detection | **Required** |
| Event history | **Required** (local DB first) |
| Schedule normalization | **Required** (after status reliability) |
| Alert normalization | **Required** |
| Offline operation | **Required** (stale cache + disabled writes) |
| Optional secure remote | **Required product-wise**; prefer local; remote via manufacturer path or user VPN/relay with warnings |
| Simulator | **Required** (evolve DemoPoolEngine) |
| Owner / Expert / Installer modes | **Required** |
| Role-based permissions | **Required** once multi-user/cloud; on-device PIN/role for shared tablets earlier |
| Audit logging | **Required** for Installer mode |
| Safe command validation | **Required** |
| Emergency stop / protection rules | **Required** (freeze respect, max spa temp, rapid-cycle limits) |

---

## 12. Recommended normalized device model

### 12.1 Core entities

```text
Site
  id, displayName, timezone, units (F/C)
  connection: ConnectionSnapshot
  capabilities: Set<Capability>
  bodies: List<Body>
  circuits: List<Circuit>
  pumps: List<Pump>
  heaters: List<Heater>          // or heater state on Body
  lights: List<LightGroup>
  chlorinators: List<Chlorinator>
  chemistry: ChemistrySnapshot?
  schedules: List<Schedule>
  alerts: List<Alert>
  lastReportedAt: Instant

Body (pool/spa/…)
  id, displayName, kind
  temperature, setPoint, coolSetPoint?
  heatMode, heatActive
  readiness hints

Circuit
  id, displayName, function (filter, light, feature, spa, cleaner, …)
  isOn, isDelayed, isWritable

Pump
  id, displayName, type (single-speed, VS, VSF, …)
  rpm?, gpm?, watts?, activeCircuit?

Heater
  bodyId, type (gas, heatpump, solar, hybrid)
  mode, active, fault?

LightGroup
  id, displayName, supportsShows, supportsColor
  state

ChemistrySnapshot
  pH?, orp?, saltPpm?, saturation?, quality flags, asOf

Schedule
  id, displayName, target, start, end, days, enabled, nextFire

Alert
  id, severity, code, plainEnglish, since, acknowledged

Command
  id, type, targetRef, desiredValue, issuedAt, timeout
  state: Pending | Sent | Applied | Failed | TimedOut | Cancelled
  resultEvidence (reported value, raw ack)

ConnectionSnapshot
  path: LocalLan | RemoteManufacturer | RemoteUserRelay | Cached | Simulator
  quality, gatewayDisplay, lastSuccessAt, lastError?
```

### 12.2 Capabilities (examples)

`CIRCUIT_TOGGLE`, `HEAT_SETPOINT`, `HEAT_MODE`, `LIGHT_SHOW`, `PUMP_SPEED`, `CHLOR_OUTPUT`, `CHEM_SETPOINTS`, `SCHEDULE_READ`, `SCHEDULE_WRITE`, `HISTORY_TEMP`, `REMOTE_ACCESS`, `VALVE_CONTROL`, …

UI and SafetyPolicy **query capabilities**, never assume full EasyTouch feature sets.

---

## 13. Proposed Pentair adapter boundary

### 13.1 Interface (conceptual)

```text
interface PoolSystemAdapter {
  suspend fun connect(target: ConnectionTarget, credentials: Credentials): Session
  suspend fun disconnect()
  fun observeState(): Flow<SiteSnapshot>
  suspend fun submit(command: DomainCommand): CommandReceipt
  suspend fun discoverCapabilities(): Set<Capability>
}
```

### 13.2 `ScreenLogicAdapter` responsibilities

| Responsibility | Maps to existing code (seed) |
|----------------|------------------------------|
| LAN discovery | Evolve `Discovery.kt` (fix offsets, type==2 filter) |
| Remote resolve | `RemoteLogin.kt` |
| Session/login | `ScreenLogicClient.connect` |
| Status → SiteSnapshot | `PoolStatusDecoder` + new mappers |
| DomainCommand → message codes | New command translators |
| Config/names/schedules/pumps | New decoders (replace heuristic) |
| Keepalive / reconnect | New (missing today) |
| AddClient for push subscriptions | Message codes exist; unused |

### 13.3 What stays outside the adapter

- Compose UI, scenes, owner language, roles.  
- Safety policy (e.g. spa max temp) — domain service, not vendor-specific.  
- History persistence.  
- Branding.

### 13.4 Future `IntelliCenterAdapter`

Separate module using WebSocket protocol (~6681) and its own capability map. **Do not** stretch ScreenLogicClient with if-IntelliCenter branches.

---

## 14. Future Jandy integration boundary

| Concern | Approach |
|---------|----------|
| Discovery | Jandy-specific (local APIs / bridges as research dictates) |
| Auth | Vendor-specific credentials object implementing common `Credentials` |
| State | Map into same `SiteSnapshot` |
| Commands | Same `DomainCommand` set where semantics match; capability-hide the rest |
| Schedules/alerts | Normalize into domain; preserve vendor raw payload in debug/installer pane |
| Mixed-vendor sites | Multiple adapters under one `Site` **or** multiple Sites per property — product decision; architecture should allow **multiple adapters per property** |

**Do not** implement Jandy in sprint 1. **Do** keep UI free of Pentair types so Jandy is an adapter drop-in.

---

## 15. Local-first and remote-access strategy

### 15.1 Priority order

1. **Local LAN** — default happy path; full control.  
2. **Cached last snapshot** — when offline: read-only with staleness banner; writes disabled.  
3. **Manufacturer remote (ScreenLogic dispatcher)** — optional; explicit “Remote” badge; educate on password.  
4. **User-controlled remote** (WireGuard/Tailscale/home VPN) — preferred long-term for security-conscious owners; document, don’t require.  
5. **WestCurrent cloud relay** — only if product strategy demands it later; end-to-end encrypted; never mandatory for basic use.

### 15.2 Connection UX (required)

Always show one of: **Local · Remote · Simulator · Offline (cached) · Connecting · Error**.  
Never imply live control when showing cached data.

### 15.3 Remote security policy

- Encourage remote access password.  
- Warn if dispatcher reports gateway found without password set (**if detectable** — may only know after login reject patterns).  
- Do not log passwords.  
- Store system code + password only in encrypted storage with user opt-in.

---

## 16. Testing and simulation strategy

### 16.1 Layers

| Layer | What |
|-------|------|
| **Unit** | Codecs, normalizers, decoders with golden hex fixtures (status, gateway response, login) |
| **Adapter contract tests** | Fake socket / recorded sessions |
| **Simulator tests** | Demo engine implements same adapter interface |
| **UI tests** | Compose tests for Owner home, command pending states |
| **Hardware lab checklist** | Manual script per equipment class |
| **Regression** | Capture anonymized payloads from real sites (no secrets) |

### 16.2 Simulator evolution

Promote `DemoPoolEngine` → `SimulatorAdapter`:

- Configurable equipment profile (EasyTouch 8, pool+spa, chlor, VS pump).  
- Injectible faults (timeouts, login reject, stale).  
- Deterministic clock for schedules/ETA.  
- Same CommandOrchestrator path as hardware.

### 16.3 What not to do

- Do not hit customer pools from CI.  
- Do not commit real system codes or passwords.  
- Do not treat “unit test green” as “heater safe.”

---

## 17. Proposed development phases

| Phase | Name | Goal |
|-------|------|------|
| **0** | Discovery (this document) | Baseline truth |
| **1** | Foundation | Brand WestCurrent; domain model; adapter port; move ScreenLogic behind adapter; DI; secure prefs shell; fix discovery; command orchestrator skeleton; expand simulator |
| **2** | Reliable core control | Solid status, circuit/heat/lights with pending/applied/failed; reconnect; connection badges; circuit names from real config decode |
| **3** | Owner experience | Health/readiness home; scenes; plain-English; favorites; confirmation UX |
| **4** | Expert depth | Pumps, chlor, chem detail, schedules, diagnostics, installer mode + audit |
| **5** | History & insights | Local DB charts, energy estimates, alert history |
| **6** | Multi-vendor prep | IntelliCenter research spike; Jandy research spike; second adapter scaffold |
| **7** | Hardening | Release signing, crash reporting, accessibility, performance, pen-test of remote path, legal review |
| **8** | Scale product | Multi-site, optional accounts, family roles, support tools |

Phases 1–2 are the minimum before claiming “production-quality control.”

---

## 18. Major technical risks

1. **Unofficial protocol fragility** — firmware changes can break decode/login.  
2. **Safety** — incorrect heat/circuit commands can damage equipment or create unsafe spa temperatures.  
3. **False confidence UX** — showing success without applied confirmation.  
4. **Remote attack surface** — unpassworded system codes.  
5. **Vendor diversity** — IntelliCenter and Jandy are not “ports”; they are new adapters.  
6. **Capability variance** — EasyTouch feature packs differ; hardcoded circuit maps will wrong-foot users.  
7. **Mobile OS networking** — background limits, Wi‑Fi isolation, CGNAT remote ports.  
8. **Legal / ToS** — reverse-engineered access may conflict with manufacturer terms.  
9. **Support burden** — installers will expect diagnostics we do not yet have.  
10. **Scope creep** — trying to match every ScreenLogic Connect + Pentair Pool feature before reliability exists.

---

## 19. Questions requiring real hardware testing

1. Do circuit toggles with wire IDs (500+) apply reliably on EasyTouch 8 + ScreenLogic2, or must IDs be normalized (±499) per firmware?  
2. Does CTRLCONFIG full decode yield correct circuit names on the target site?  
3. Passworded remote login: HLEncoder interoperability with official ScreenLogic Connect passwords?  
4. Behavior when `portOpen=0` / `relayOn=1`?  
5. LAN discovery success rates on modern Android (Wi‑Fi permissions, subnet broadcast, AP isolation)?  
6. Presence and accuracy of chemistry tail without IntelliChem?  
7. IntelliChlor config/read/write on this panel?  
8. Variable-speed pump status message layout for installed pump type?  
9. Schedule message round-trip and daylight-saving behavior?  
10. Concurrent clients (official app + WestCurrent) — collisions, kickouts?  
11. Freeze protection interactions when user forces circuits?  
12. Light commands with non-IntelliBrite loads — errors or no-ops?  
13. Session longevity overnight (keepalive need)?  
14. Mobile data remote reliability vs home Wi‑Fi?  
15. Multi-body or pool-only configurations — decoder edge cases?  
16. IntelliCenter sites (if any customer) — separate spike.  
17. Jandy sample hardware — discovery and auth model.

---

## 20. Exact recommendation for the first implementation sprint

### Sprint goal (1–2 weeks engineering)

> **Establish WestCurrent foundation: vendor-neutral domain + ScreenLogic adapter boundary + reliable command lifecycle + connection truthfulness — without expanding equipment feature surface.**

### In scope

1. **Product rename shell**  
   - Display name → WestCurrent  
   - Keep applicationId migration plan documented (may remain `com.pentaircontrol.pool` temporarily to avoid reinstall pain; decide explicitly).  
2. **Introduce packages/modules**  
   - `domain` models + `PoolSystemAdapter` interface  
   - `adapter.screenlogic` wrapping existing protocol classes (move, don’t rewrite protocol)  
   - `simulator` from `DemoPoolEngine`  
3. **CommandOrchestrator**  
   - States: Pending / Applied / Failed / TimedOut  
   - Wire circuit, heat setpoint, heat mode, light commands through it  
   - UI: per-control progress + error toast/banner  
4. **ConnectionSnapshot in UI**  
   - Local / Remote / Simulator badges; last updated timestamp  
5. **Fix LAN discovery parse** to match community layout; unit fixtures  
6. **Encrypted storage stub** for last system code (password opt-in later)  
7. **Test expansion**  
   - Golden status decode (existing)  
   - Gateway response fixture  
   - Command orchestrator unit tests with fake adapter  
8. **SafetyPolicy v0**  
   - Spa setpoint clamp  
   - Optional confirm dialog for spa heat enable  

### Explicitly out of scope for sprint 1

- Schedules, pumps UI, chlor/chem write, history charts  
- Jandy / IntelliCenter  
- Cloud accounts  
- Full installer mode  
- iOS  
- Large visual redesign beyond rename + connection/command feedback

### Definition of done

- Demo + (if hardware available) live site: toggle circuit shows **pending → applied** (or failed with message).  
- Home shows connection path and last update age.  
- UI compiles against domain types, not `MessageCodes`.  
- Unit tests green; no secrets committed.  
- Existing POC still runnable (adapter preserves protocol behavior).

### Foundation decision (summary)

| Option | Verdict |
|--------|---------|
| Full rewrite from zero | **No** — wastes working ScreenLogic session code |
| Keep as-is and only add features | **No** — locks in Pentair UI coupling and reliability debt |
| **Selective refactor: retain protocol, introduce domain/adapter, rebrand** | **Yes** |

---

## Appendix A — File inventory (source of truth for audit)

### Application Kotlin (main)

- `MainActivity.kt`, `PentairApp.kt`  
- `data/Models.kt`, `PoolRepository.kt`, `DemoPoolEngine.kt`  
- `protocol/ScreenLogicClient.kt`, `RemoteLogin.kt`, `Discovery.kt`, `SlMessage.kt`, `PoolStatusDecoder.kt`, `PasswordEncoder.kt`, `MessageCodes.kt`  
- `ui/AppNav.kt`, `PoolViewModel.kt`, `theme/Theme.kt`  
- `ui/screens/ConnectScreen.kt`, `DashboardScreen.kt`, `CircuitsScreen.kt`, `HeatScreen.kt`, `LightsScreen.kt`

### Tests

- `app/src/test/.../SlMessageTest.kt`  
- `app/src/test/.../ExampleUnitTest.kt` (placeholder)  
- `app/src/androidTest/.../ExampleInstrumentedTest.kt` (scaffold)

### Config / docs

- Gradle files, `AndroidManifest.xml`, resources, `README.md`, `docs/PasswordEncoder.reference.js`, this document.

---

## Appendix B — Distinction table (facts vs assumptions)

| Statement | Class |
|-----------|--------|
| App is Android Kotlin Compose client-only | **Confirmed** |
| Uses ScreenLogic binary protocol | **Confirmed** |
| No Room/DataStore persistence | **Confirmed** |
| Remote dispatcher host/port constants | **Confirmed** |
| Schedules not implemented | **Confirmed** |
| Pumps/chlor write not implemented | **Confirmed** |
| Live remote login worked for a specific site previously | **Confirmed** (prior probe; not re-validated during doc-only Phase 0) |
| Discovery port offset bug vs node-screenlogic | **Confirmed code mismatch**; field impact **Assumed** until fixture test |
| EasyTouch 8 is the primary real hardware target | **Assumed** (README + prior product conversation) |
| IntelliTouch works identically | **Assumed** via same adapter |
| Circuit wire IDs 500+ are correct for BUTTONPRESS | **Likely** from status capture; **needs hardware write verification** |

---

## Appendix C — Mapping WestCurrent vision → current gap (quick)

| Vision pillar | Current state |
|---------------|---------------|
| Apple-like simplicity | Partial visual calm; incomplete mental model |
| Android-like expert control | Missing depth (pumps, schedules, chem, diagnostics) |
| Pentair first | ScreenLogic-only spike |
| Jandy later | No boundary yet (must add in Phase 1) |
| Local first | Supported in design; remote currently prominent in UI order |
| Command confirmation | **Missing** |
| Plain English | Partial; default IDs and modes remain technical |
| Coastal identity | Color seed exists; brand name does not |

---

*End of Phase 0 document. No application source was modified to produce this assessment. The only new artifact is this file under `docs/`.*
