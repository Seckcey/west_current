# Phase 1.6 / 1.6.1 / 1.6.2 — Saved Pools and Secure Reconnect

**Product:** WestCurrent by 8 West Ventures, LLC  
**Scope:** Securely save successfully connected pool systems and reconnect later.  
**1.6.1:** Vault lifetime, AtomicFile, connection-attempt ownership, pre-install identity, password lifecycle, provisional upgrade, capacity, preferred flag, local DHCP recovery, Keystore health.  
**1.6.2:** Password replacement context, merge password preservation, session expected-identity for reconnect/retry, missing-candidate-identity rejection, provisional merge fix, owned local-recovery discovery, local-only DHCP recovery, route-specific password management, AtomicFile recovery-safe read, Keystore mapping completion, intermediate plaintext zeroing.  
**Not in scope:** Pool-equipment features, auto-connect on launch, biometric unlock, cloud sync, Fable UI polish.

Fable did **not** implement security or architecture for this sprint.

---

## 1. Threat model

### Assets

| Asset | Sensitivity |
| --- | --- |
| ScreenLogic system code | Secret |
| Local / remote access password | Secret |
| Saved local controller address and port | Sensitive connection material |
| Complete serialized connection target / route | Secret |
| Any deterministic digest of system code or password | Forbidden outside vault |
| User-facing pool name, last-used time, route label, preferred flag | Non-secret (still stored in vault) |
| Android Keystore AES key | Key material (never exported) |

### Absolute prohibitions

- No ordinary SharedPreferences / unencrypted DataStore for connection history  
- No deprecated `EncryptedSharedPreferences` or `MasterKey`  
- No invented crypto; AES-GCM via platform Keystore only  
- No key derivation from password, system code, controller ID, Android ID, serial, or package name  
- No hard-coded keys, IVs, salts, passwords, or system codes  
- No AES-GCM IV reuse  
- No plaintext fallback when encryption fails  
- No silent overwrite of an undecryptable vault  
- No long-lived decrypted profile cache in the repository  
- No auto-connect on app launch  
- No save of a connection that never succeeded  

### Secret lifetime (1.6.1)

`DefaultSavedPoolRepository` does **not** retain decrypted `SavedPoolProfile` / `SavedRoute` objects between calls.

Every operation:

1. Acquires mutex  
2. Reads encrypted vault  
3. Decrypts locally  
4. Decodes locally  
5. Performs the operation (copy-on-write for mutations)  
6. Re-encrypts when necessary  
7. Zeros temporary plaintext `ByteArray`s in `finally`  

Immutable JVM `String` objects cannot be reliably zeroed; their scope is minimized instead.

---

## 2. Security boundaries

| Layer | Responsibility |
| --- | --- |
| `SavedPoolSummary` / UI state | Non-secret only |
| `SavedPoolRepository` | Merge, consent, load/decrypt for connect — no secret cache |
| `SavedPoolCodec` | Versioned binary payload (`WCSV` v1) |
| `VaultCipher` / `AesGcmVaultEnvelope` | AES-GCM envelope (`WCAE` v1 + AAD) |
| `AndroidKeystoreVaultCipher` | Keystore-backed AES-256-GCM |
| `AndroidAtomicVaultFileStore` | Platform `AtomicFile` under `noBackupFilesDir` |
| `SiteSession` + `ConnectionAttemptResult` | Only connection engine; typed attempt ownership |
| `PoolViewModel` request epoch | Invalidates stale decrypt/connect before SiteSession |

---

## 3. Keystore key specification

| Property | Value |
| --- | --- |
| Provider | `AndroidKeyStore` |
| Alias | `westcurrent.saved_pools.aes.v1` |
| Algorithm / size | AES / 256 |
| Mode / padding | GCM / none |
| Randomized encryption | Required |
| User authentication | Not required |
| StrongBox | Not blindly attempted; security level from `KeyInfo` when available |

### Health mapping

| Condition | VaultHealth |
| --- | --- |
| Missing alias | `KEYSTORE_MISSING` |
| Permanently invalidated / Cipher.init failure | `KEY_INVALIDATED` |
| Provider temporarily unavailable | `LOCKED_OR_UNAVAILABLE` |
| AES-GCM tag mismatch | `AUTH_TAG_FAILURE` |
| Envelope/schema errors | `CORRUPT` / `UNSUPPORTED_SCHEMA` |
| Disk failure | `IO_FAILURE` |

`Cipher.init()` failures are **not** mapped to auth-tag failure.

### Key deletion / reset

`deleteKey()` returns `KeyDeleteResult` and verifies alias absence.  
`resetVault()` succeeds only when vault files **and** Keystore alias are removed. Partial failure is reported, not success.

---

## 4. Cipher-envelope format

```
"WCAE" | version=1 | ivLen=12 | iv[12] | ciphertext||tag(128)
AAD: "WestCurrentSavedPools:v1"
```

Random IV per write; never reused by the writer. Max envelope 600_000 bytes (checked before full allocation on read).

### Android Keystore IV generation (device fix)

Keys use `setRandomizedEncryptionRequired(true)`. Android Keystore **rejects**
caller-provided IVs on encrypt (`cipher.init(ENCRYPT_MODE, key, GCMParameterSpec(...))`).

Correct production path (`AndroidKeystoreVaultCipher`):

1. `Cipher.getInstance("AES/GCM/NoPadding")`
2. `cipher.init(Cipher.ENCRYPT_MODE, key)` — **no** caller IV
3. Apply AAD
4. `doFinal(plaintext)`
5. `val iv = cipher.iv` — validate non-null and 12 bytes
6. Pack IV + ciphertext into the WCAE envelope via `AesGcmVaultEnvelope.pack`

Decrypt continues to supply the **stored** IV through `GCMParameterSpec`.

JVM/unit tests use `SecretKeyVaultCipher` / `encryptWithCallerIv` (software AES allows
caller IVs). Envelope pack/parse is platform-neutral and shared.

Physical failure before this fix: remote connect succeeded with Save enabled, but the
app showed “Connected, but the pool could not be saved securely on this phone.”

**Physical retest (2026-07-13):** After commit `4d463e6`, Frankie confirmed on a real
Android phone that secure save of a remote pool **succeeded** (Keystore-generated IV
path). See §16 for passed vs pending detail.

---

## 5. Secure storage path

`context.noBackupFilesDir / saved_pools_v1.enc`

### AtomicFile (1.6.1 / 1.6.2)

Production: `android.util.AtomicFile`

- Write: `startWrite()` → full envelope → `finishWrite()`; `failWrite()` on failure  
- Read: **only** via `openRead()` recovery API (not `baseFile` length/exists first)  
- `FileNotFoundException` → empty vault  
- Size from opened stream/channel; zero/oversized → `CORRUPT`  
- No live-vault `writeBytes` fallback  

JVM tests: `SimulatedAtomicVaultFileStore` + fault injection. Repository uses `read()` null as empty.

---

## 6. Backup exclusions

- `allowBackup=true` for non-sensitive prefs  
- `backup_rules.xml` / `data_extraction_rules.xml` exclude vault  
- Vault under `noBackupFilesDir`  

---

## 7. Saved-profile schema (payload v1)

Magic `WCSV`, schema version `1`.

Per profile: opaque UUID, display name, adapter ID, optional controller identity, created/last-success, preferred route, **isPreferred boolean**, routes.

### Routes

**Remote:** system code, optional password, passwordRequired, blankPasswordSucceeded  
**Local:** address, port, gateway label, optional password, flags, optional controller identity  

### Sorting

1. Preferred profile  
2. Last successful connection time  
3. Stable id tie-breaker  

Only a successful connection updates `lastSuccessAtMs`. Prefer does **not**.

### Capacity

Default max 40 profiles. New profiles at limit → `ProfileLimitReached` (no silent drop). Merge/update of existing profiles still works.

---

## 8. Local and remote routes

### Remote reconnect

Decrypt system code only when connecting; existing ScreenLogic remote flow; password only if remembered; else password-only prompt; auth failure keeps profile; password update only after success.

### Local reconnect + DHCP recovery (1.6.1 / 1.6.2)

1. Try last-known address once  
2. Pre-install identity validation when expected identity known  
3. On **local reachability** failure only: keep profile; offer **Find on Wi‑Fi**  
4. Remote failures never start local recovery  
5. Discovery is owned by a cancellable job + request epoch; quiet discovery does not publish global Connecting  
6. Stale discovery exits without publishing gateways  
7. User selects gateway; private candidate + identity check  
8. Update encrypted address only after successful validation  
9. UI messages sanitized (no raw addresses / exception text)  

---

## 9. Consent and password behavior

| Control | Default |
| --- | --- |
| Save this pool on this phone | Off |
| Remember password securely | Off |

### PasswordSaveDecision (1.6.1 / 1.6.2)

| Decision | Meaning |
| --- | --- |
| `OMIT_FOR_NEW_PROFILE` | New profile; do not store password |
| `PRESERVE_EXISTING` | Route update keeps stored password |
| `STORE_NEW` | After success, store provided password |
| `REMOVE_EXISTING` | Explicit forget / remember-off after replacement success |

**Normal connect / Save current (1.6.2):** Remember on → `STORE_NEW`; Remember off → `PRESERVE_EXISTING`.

**PasswordPromptReason (1.6.2):** `MISSING_PASSWORD` | `REPLACE_REJECTED_STORED_PASSWORD` — carried through the override connection. REPLACE + Remember off → remove known-bad after success.

Settings shows **route-specific** remote/local password status and separate Forget actions.

---

## 10. Controller-identity merge + provisional upgrade (1.6.2)

1. Exact adapter + known controller identity  
2. New known identity upgrades exact-route profile with stored identity **null**  
3. Identity-null connection matches exact-route profile with stored identity **null**  
4. Otherwise separate profile  

Never merge null-identity connections into known-identity profiles. Never merge different known identities.

### Expected identity on session (1.6.2)

In-memory with active target/factory. Cleared on unrelated target, disconnect, close. Enforced on install, automatic reconnect, and explicit retry. Known expected + missing candidate identity → `CONTROLLER_IDENTITY_UNAVAILABLE` reject before publish.

---

## 11. One-tap reconnect + attempt ownership (1.6.1)

### ConnectionAttemptResult

`Installed` | `Failed` | `Superseded` | `Rejected(code)` | `Closed`

Save / last-success / password / active-profile updates only on **Installed** for that exact attempt generation and target.

### ViewModel request epoch

Starting request B invalidates A before A can decrypt, connect, install, save, or show a password prompt. Disconnect and ViewModel clear invalidate outstanding work.

### Pre-install identity validation

1. Candidate adapter connects privately  
2. Candidate snapshot + identity obtained (no global mutation yet)  
3. Expected identity compared  
4. Only valid candidates enter `adapterRef` / `_site` / `_connection` / polling  
5. Mismatch → cleanup disconnect → `Rejected` — no temporary live controls  

---

## 12. Vault corruption handling

Fail-closed; message “Saved pools could not be opened on this device.”; Retry + confirmed Reset (vault file + Keystore alias only; not appearance prefs).

Reset All does **not** erase unrelated controller temperature preferences for controllers still referenced… (profiles are wiped, so identity-linked temp units for removed profiles are not bulk-cleared on reset unless product policy expands later; per-profile delete clears temp unit only when no remaining profile shares the identity).

---

## 13. Compose sensitive state (1.6.1)

Do **not** use `rememberSaveable` for:

- System code  
- Local address / port  
- Passwords  

Use `remember`; system code masked by default with controlled reveal. Source guard test enforces this.

---

## 14. Logging and redaction

Secret-bearing types use redacted `toString()`. Diagnostics: profile id, adapter, route type, last success, Keystore level label, vault health/schema. No “show secret.”

---

## 15. Tests

Categories: serialization, encryption envelope, repository (no-cache, password, provisional, capacity, prefer), connection behavior, atomic crash recovery, attempt ownership / races, pre-install identity, security/backup, Compose source guard, **1.6.2** replacement context, merge preserve, expected-identity reconnect, missing-identity reject, local-only recovery, route-specific passwords, deterministic A/B save.

**Android instrumentation** (`androidTest`): `AndroidKeystoreVaultCipherInstrumentedTest` — alias create, round trip, delete, missing alias, tampered ciphertext. Run on emulator/device when available.

Existing Phase 1.x tests remain green.

---

## 16. Physical verification checklist (Frankie)

APK used for validation: `%TEMP%\westcurrent-app-build\outputs\apk\debug\app-debug.apk`  
**Physically tested code commit:** `4d463e6bb59e3e3032c1b792b6d6330c69795e62`

### 16.1 Physical validation log — 2026-07-13 (partial pass)

Frankie installed the debug APK built from `4d463e6` on his real Android phone and
exercised remote ScreenLogic connect + secure save against a real controller.

#### Passed (explicitly confirmed)

| Check | Result |
|-------|--------|
| Remote ScreenLogic connection | Succeeded |
| “Save this pool on this phone” enabled | Yes |
| “Remember password securely” | Left **off** for this first pass |
| Android Keystore key creation | Succeeded (implied by vault write) |
| Keystore-generated AES-GCM encryption IV | Succeeded (secure save completed) |
| Encrypted vault write | Succeeded |
| Prior error *“Connected, but the pool could not be saved securely on this phone”* | **Did not appear** |
| Saved remote pool created on the phone | Succeeded |
| Plaintext or software-encryption fallback | **Not used** (fail-closed Keystore path only) |
| Pool / spa / jets / light / heat / temperature or other equipment commands | **None sent** |

The Keystore-generated-IV correction therefore **passed real-device validation** for the
secure-save path only.

#### Still pending (not marked complete)

Do **not** treat these as passed unless confirmed separately:

- Force-stop and reopen persistence  
- Recent Pools after restart  
- Password-only reconnect  
- Remembered-password reconnect  
- Rename persistence  
- Forget-password behavior  
- Removal persistence  
- Local Wi-Fi connection and DHCP / “Find on Wi-Fi” recovery  
- Full Android instrumentation suite on device/emulator  
- Remaining pre-merge correctness cleanup  

**Status:** Physical validation is **partially passed**, not fully complete.  
PR #3 remains **draft and unmerged**.

---

## 17. Known limitations

- Keystore protects the key, not a compromised running app  
- No biometric requirement  
- No auto-connect on launch  
- Device-local only; not backed up  
- Uninstall / clear data removes saved pools  
- Local recovery is user-driven discovery  
- JVM Strings not zeroable  
- Simulator not saved as pool profile  

---

## 18. Architecture summary

Small, testable layers: pure Kotlin models + codec, injectable cipher, AtomicFile no-backup store, cache-free repository with mutex and COW, typed connection attempts, ViewModel request epoch, existing `SiteSession` as the only connection engine.
