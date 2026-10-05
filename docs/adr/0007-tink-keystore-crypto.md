# 0007. Tink + Android Keystore for app-level cryptography

- Status: Accepted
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
