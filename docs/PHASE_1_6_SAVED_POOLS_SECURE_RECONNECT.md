# Phase 1.6 — Saved Pools and Secure Reconnect

**Product:** WestCurrent by 8 West Ventures, LLC  
**Scope:** Securely save successfully connected pool systems and reconnect later without re-entering the controller address or ScreenLogic system code every time.  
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
| Any deterministic digest of system code or password | Forbidden |
| User-facing pool name, last-used time, route label | Non-secret (still stored in vault) |
| Android Keystore AES key | Key material (never exported) |

### Adversaries considered

- Casual inspection of ordinary SharedPreferences / DataStore
- Android cloud backup and device-to-device transfer
- Logcat, crash reports, exception messages, `toString()` dumps
- Screenshots of UI (no secrets on cards)
- Stale or corrupted vault files after app update or Keystore invalidation

### Explicit non-goals (Phase 1.6)

- Protecting secrets from a fully compromised running app process
- Biometric / lock-screen binding
- Multi-device sync
- Server-side credential storage

### Absolute prohibitions (enforced in design)

- No ordinary SharedPreferences / unencrypted DataStore for connection history
- No deprecated `EncryptedSharedPreferences` or `MasterKey`
- No invented crypto; AES-GCM via platform Keystore only
- No key derivation from password, system code, controller ID, Android ID, serial, or package name
- No hard-coded keys, IVs, salts, passwords, or system codes
- No AES-GCM IV reuse
- No plaintext fallback when encryption fails
- No silent overwrite of an undecryptable vault
- No auto-connect on app launch
- No save of a connection that never succeeded

---

## 2. Security boundaries

| Layer | Responsibility |
| --- | --- |
| `SavedPoolSummary` / UI state | Non-secret only |
| `SavedPoolRepository` | Merge, consent, load/decrypt for connect |
| `SavedPoolCodec` | Pure Kotlin versioned serialization of decrypted payload |
| `VaultCipher` / `AesGcmVaultEnvelope` | AES-GCM envelope with AAD |
| `AndroidKeystoreVaultCipher` | Keystore-backed AES-256 key |
| `AtomicVaultFileStore` | Atomic write under `noBackupFilesDir` |
| `SiteSession` | Existing connection engine (generation, cancel, reconnect) |

Decrypted connection material exists only long enough to build an adapter-owned `AdapterConnectionTarget` and begin `SiteSession` connect. It is **never** placed in `StateFlow`, Compose state, diagnostics models, or public summaries.

---

## 3. Keystore key specification

| Property | Value |
| --- | --- |
| Provider | `AndroidKeyStore` |
| Alias | `westcurrent.saved_pools.aes.v1` |
| Algorithm | AES |
| Key size | 256 bits |
| Purposes | Encrypt, Decrypt |
| Block mode | GCM |
| Padding | None |
| Randomized encryption | Required |
| User authentication | **Not** required (Phase 1.6) |
| StrongBox | Preferred when available; **not** required |

**Important:** Android Keystore protects the encryption key from extraction; it does **not** protect a compromised running app that can already call decrypt APIs.

Keystore and disk I/O run on `Dispatchers.IO`, not the main thread.

---

## 4. Cipher-envelope format

Magic: `WCAE` (ASCII)  
Version: `1` (u8)  
Layout:

```
magic[4] = "WCAE"
version  u8 = 1
ivLen    u8 = 12
iv[12]
ciphertext || GCM tag (128-bit tag)
```

**AAD (associated authenticated data):** UTF-8 string  
`WestCurrentSavedPools:v1`

IV is random per write via `SecureRandom`. Never reused with the same key by the writer.

---

## 5. Secure storage path

```
context.noBackupFilesDir / saved_pools_v1.enc
```

Atomic write pattern:

1. Encrypt complete new vault payload  
2. Write `saved_pools_v1.enc.tmp`  
3. Flush / best-effort `fsync`  
4. Rename over prior file (with backup rename fallback)

A crash leaves either the prior valid vault or the new valid vault.

---

## 6. Backup and device-transfer exclusions

- `android:allowBackup="true"` remains for non-sensitive preferences  
- `fullBackupContent` → `@xml/backup_rules` excludes vault filenames  
- `dataExtractionRules` → `@xml/data_extraction_rules` excludes vault from **cloud-backup** and **device-transfer**  
- Vault lives under `noBackupFilesDir` (platform excludes from legacy full backup)

The secure vault must never leave the device through Android backup.

---

## 7. Saved-profile schema (payload v1)

Decrypted payload magic: `WCSV`, schema version `1`.

Per profile:

- Opaque random profile ID (`UUID`)  
- Display name  
- Adapter ID  
- Optional controller-reported identity  
- Created / last-success timestamps  
- Preferred route kind  
- One or more routes  

### Routes

**ScreenLogic remote (`sl_remote`)**

- Full system code  
- Optional password  
- `passwordRequired`  
- `blankPasswordSucceeded`  

**ScreenLogic local (`sl_local`)**

- Address, port, gateway label  
- Optional password  
- `passwordRequired` / `blankPasswordSucceeded`  
- Optional controller identity on the route  

Vendor fields stay outside shared domain models; routes are vendor-owned in the vault package.

---

## 8. Local and remote route designs

### Remote reconnect

1. Decrypt system code only when connecting  
2. Resolve through existing ScreenLogic remote flow (`SiteSession.connectWithFactory`)  
3. Use saved password only if user opted in  
4. Otherwise prompt **only** for password  
5. Auth failure keeps the profile  
6. Optional password update only after a successful authenticated connection  

### Local reconnect

1. Try last-known address once  
2. On success, verify controller identity when both expected and actual are known  
3. Identity conflict → disconnect candidate; do not install  
4. Address failure → user may use existing **Find on Wi-Fi** discovery (no background scanner)  
5. Successful discovery reconnect with matching identity may update saved local address  
6. Missing identity → conservative; do not silently replace routes with unrelated devices  

---

## 9. Consent and password behavior

| Control | Default |
| --- | --- |
| Save this pool on this phone | **Off** |
| Remember password securely | **Off** (only shown when Save is on and password non-blank) |

- Nothing is saved until the connection **succeeds**  
- Failed connects create no profile and do not update secrets  
- Blank password that succeeds records “no password required”  
- Password-only prompt on reconnect offers Remember again (default off)  

Copy states: encrypted on this phone; password optional; removable later; save/reconnect never sends equipment commands by itself.

---

## 10. Controller-identity merge rules

- After success, controller-reported identity (when available) may merge remote + local routes into one profile  
- DHCP address change must not create a duplicate when identity proves same controller  
- Different identities never merge automatically  
- Missing / placeholder identity: save allowed; profile stays independent until identity is known  
- Identity is **never** an encryption key or a substitute for the system code  

---

## 11. One-tap reconnect lifecycle

1. User taps Recent pool (no auto-connect on launch)  
2. `loadConnection` on IO dispatcher  
3. If password required → password dialog only (no system code / address re-entry)  
4. Build adapter-owned target  
5. `SiteSession.connectWithFactory` — same generation, cancellation, reconnect protections  
6. On success: update last-success; optional password remember; optional local address update  
7. On failure: keep profile and last-success timestamp; plain-language error; allow retry / rename / remove  

No second connection engine. No equipment command is submitted by reconnect itself.

---

## 12. Vault corruption / invalidation handling

Explicit `VaultHealth` outcomes: Available, Empty, Keystore missing, Key invalidated, Auth tag failure, Unsupported schema, Corrupt, IO failure, Locked/unavailable.

**Fail-closed:**

- Do not regenerate key and overwrite silently  
- Do not show partial profiles  
- Do not fall back to plaintext  
- Message: “Saved pools could not be opened on this device.”  
- Offer: Retry · Reset saved pools (confirmed)  

Reset removes: vault file, Keystore alias for saved pools, saved-pool preference references tied to removed profiles. Does **not** erase appearance or unrelated settings.

---

## 13. Logging and redaction

- Secret-bearing types are not naive data classes with default `toString`  
- `toString()` redacts system code, password, full address  
- Diagnostics may show profile ID, adapter ID, route type, last success, Keystore security level label, vault schema, vault health  
- No “show secret” feature  

---

## 14. Tests

Categories:

- Serialization (codec round-trip, corrupt, version, allocation bounds)  
- Encryption envelope (GCM auth, IV uniqueness, AAD/version, secret absence in ciphertext)  
- Repository (consent, merge, remove, concurrent save, fail-closed)  
- Connection behavior (SiteSession path, password required, no commands)  
- Security / backup XML / no EncryptedSharedPreferences  

Existing Phase 1.x tests remain green.

---

## 15. Physical verification checklist (Frankie)

APK: `%TEMP%\westcurrent-app-build\outputs\apk\debug\app-debug.apk`

1. **Save without password** — remote connect, Save on, Remember off → disconnect → Recent pools → password-only prompt → connect  
2. **Save remembered password** — Remember on → force-stop → one-tap reconnect without code/password  
3. **Rename / remove** — rename persists; remove clears after restart  
4. **Safety** — no circuit / heat / light commands during reconnect  

Record any accidental live command honestly.

---

## 16. Known limitations

- Android Keystore protects the key, not a compromised running app  
- No biometric requirement in Phase 1.6  
- No automatic connection on launch  
- Saved profiles are **device-local** and intentionally not backed up  
- Uninstalling the app or clearing app data removes saved pools  
- Moving to another phone requires setting them up again  
- Local DHCP recovery relies on user-driven discovery, not background scanning  
- StrongBox is optional  
- Simulator connections are not saved as pool profiles  

---

## 17. Architecture summary

Small, testable layers: pure Kotlin models + codec, injectable `VaultCipher`, atomic no-backup store, repository with mutex, Android Keystore production cipher, ViewModel orchestration that never stores secrets in UI state, existing `SiteSession` as the only connection engine.
