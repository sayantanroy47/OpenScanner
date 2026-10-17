# 0007. Tink + Android Keystore for app-level cryptography

- Status: Accepted; amended 2026-10-06 (deferred from v1.0)
- Date: 2026-10-05
- Related: ARD §15 Security architecture

## Context
We must protect, at the app level, things that go beyond file-based encryption: cloud OAuth tokens, LLM
API keys, saved signatures and initials, the "My Profile" autofill data, digital-ID metadata, and the
private vault (documents plus their index). `androidx.security:security-crypto` (EncryptedFile and
EncryptedSharedPreferences) has been deprecated, so we need a maintained, misuse-resistant library.

## Decision
- Use **Google Tink** (Apache-2.0, pure Java, F-Droid-compatible) for all app-level crypto:
  - `Aead` (AES-256-GCM) for small secrets: tokens, API keys, profile fields, signature images.
  - `StreamingAead` (AES-256-GCM-HKDF streaming) for files: vault documents and encrypted backups.
- Tink keysets are **wrapped by Android Keystore** master keys (StrongBox when available):
  - `secrets` key: unlocked while the app is unlocked.
  - `vault` key: `setUserAuthenticationRequired(true)`, bound to biometric/device credential, and
    invalidated when new biometrics are enrolled (the user re-authenticates with the vault PIN).
- The vault's metadata and its private full-text index live in a **SQLCipher** database whose key is
  derived from the vault key.
- Password-based encryption (encrypted backups, vault PIN) uses **Argon2id** to derive keys, then
  Tink/AES-GCM.
- Digital-ID private keys are imported into **AndroidKeyStore** (non-exportable). KeyChain-hosted keys are
  used through the KeyChain API and are never copied.
- Secrets are excluded from Android cloud backup and device transfer via `dataExtractionRules`.

## Consequences
- + A maintained library with safe defaults; hardware-backed keys where available; clear key hierarchy.
- − Losing the vault key (biometric reset without PIN, or factory reset) means the vault cannot be
  recovered by design. The UX must say so clearly, and encrypted backup with a recovery password is offered.
- − SQLCipher adds a few MB of native code; it is loaded only when the vault is used.

## Alternatives considered
- **androidx.security-crypto:** deprecated.
- **Hand-rolled JCA/Keystore code:** error-prone (IV reuse, padding, key handling).
- **Conscrypt/BoringSSL directly:** lower level than we need.

## Amendment (2026-10-06): deferred from v1.0
v1.0 is a scanner-only MVP (PRD §13) and no v1.0 feature holds secrets: app lock, cloud tokens, saved
signatures, the profile data and the vault all arrive in v1.1 or later. So:
- **Tink, Keystore key wrapping and SQLCipher are deferred from v1.0.** They ship with the first release
  that needs them (app lock and cloud tokens in v1.1; the vault later). The design above is unchanged.
- v1.0 relies on app-specific storage (protected by the OS's file-based encryption), `FileProvider`
  grants, minimal exported components, the signed model manifest and the egress log (ARD §15).
- Versions for Tink and SQLCipher are pinned when they are adopted. SQLCipher's driver must work with
  Room 3 ([ADR-0010](0010-room3-fts5-search.md)).
- Benefit: less native code in the v1.0 APK and less work on the startup path.

## Amendment (2026-10-17): the app PIN is hashed with PBKDF2, and the secret store ships in phase 2.2
- The app lock's PIN is stored as a salted **PBKDF2-HMAC-SHA256** record at the OWASP work factor (600 000 iterations), not
  Argon2id. The only FOSS Argon2 on the JVM is Bouncy Castle, which would add megabytes to every build to hash a four-to-eight digit
  number. The record names its algorithm and work factor, so a later move to Argon2id for the vault PIN or the encrypted-backup
  password does not invalidate an existing PIN. Argon2id remains the choice for password-derived keys (backups, the vault).
- The sealed secret store (`SecretStore`), the Keystore-wrapped keyset (`KeystoreSecretAead`) and the sealed text of the barcode
  history (`SealedText`) ship with the app lock (phase 2.2). The `vault` key with user-authentication binding stays with the vault.
- Tink is pinned at 1.23.0, a release on Maven Central well past the two-week minimum, with `tink-android` for the Keystore keyset.
