# Evidence format, version 1

> The format the app writes for a document scanned in **Evidence mode** (M1 1.23, FR-SEC-005): a manifest that says what
> was captured, when, where and on what; a signature over it; and the public key and attestation to check the signature
> with. It is written so that **anyone can verify it without the app**: the manifest is JSON, the hashes are SHA-256, the
> signature is ECDSA P-256 in the standard DER encoding, and the key is a standard X.509 public key. `openssl` and a few
> lines of any language are enough.

## What it proves, and what it does not

| It shows | It does not show |
|---|---|
| These page files are byte for byte the ones the app captured (each original's SHA-256 is in the signed manifest). | That the scene in front of the camera was real. A photograph of a screen or a print is a photograph of a screen or a print. |
| The manifest was signed by one particular key, that never left the phone's secure hardware (when its attestation chain shows hardware backing). | Who held the phone. The key identifies a device and an app install, not a person. |
| The capture time and location in the manifest are the ones the phone reported when the pages were taken, and have not been changed since. | That the phone's clock or its location were honest. A phone with a wrong clock signs the wrong time. |
| Nothing in the manifest or the pages has been altered, added or removed since signing. | Anything about the document's content: that it is true, or authorised. |

A counter-signature (below) adds "and the person who unlocked the phone, with a screen lock or a biometric, approved this".

## Files

An evidence export is a ZIP, and the evidence is the four files at its top level, beside the page images:

```
evidence/manifest.json       the manifest, exactly the bytes that were signed
evidence/manifest.sig        the signature over those bytes: ECDSA, P-256, SHA-256, ASN.1 DER, Base64
evidence/manifest.pub        the signing key: X.509 SubjectPublicKeyInfo, DER, Base64
evidence/attestation.pem     the key's Android Keystore attestation chain, leaf first, PEM (may be empty)
evidence/countersign.sig     optional: a second signature over the same bytes by a user-authenticated key
evidence/countersign.pub     optional: that key's public half
pages/page-001.jpg ...       the page originals, named by position
```

A PDF exported from a sealed evidence document carries the same record files as PDF attachments (the catalogue's
`/Names /EmbeddedFiles` tree, by the file names above), so the PDF alone can be checked: extract them with any PDF tool
(`qpdf --show-attachment=manifest.json`, `mutool extract`) and verify as below. The PDF's pages are the renders, not the
originals, so the page hashes are checked against the ZIP export, not against the PDF's pictures.

The images in `pages/` are the **originals** the camera produced, not the cropped and filtered renders: the renders can be
made again from an original and the recipe, the original is what cannot.

## The manifest

UTF-8 JSON with no byte order mark, keys in the order shown, no insignificant white space, `\n` nowhere outside strings.
**The signature is over these exact bytes**, so a verifier hashes the file as it is and never re-serialises it.

```json
{"format":"openscanner-evidence","version":1,"documentId":"…","createdAt":"2026-10-09T09:41:07Z","app":{"name":"OpenScanner","version":"1.0.0","versionCode":10000},"device":{"manufacturer":"…","model":"…","sdk":36},"location":{"latitude":51.5007,"longitude":-0.1246,"accuracyMeters":12.0,"time":"2026-10-09T09:41:05Z"},"stamp":true,"pages":[{"index":0,"file":"pages/page-001.jpg","sha256":"…64 hex…","bytes":2457631,"recipeSha256":"…","capturedAt":"2026-10-09T09:41:07Z"}]}
```

| Field | Meaning |
|---|---|
| `format`, `version` | Always `openscanner-evidence` and `1`. A verifier refuses a version it does not know. |
| `documentId` | The app's id for the document. Not secret, not meaningful outside the app. |
| `createdAt` | When the manifest was made, UTC, ISO 8601 with a trailing `Z`. |
| `app` | The app that signed it. |
| `device` | Manufacturer, model and Android API level, as the system reports them. No serial number or other identifier is recorded. |
| `location` | Where the phone was when the first page was taken, or `null` when the person did not allow it or none was available. `time` is the fix's own time. |
| `stamp` | True when the pages carry a visible stamp of the time (and place) drawn into the render. The original has no stamp. |
| `pages[].sha256` | SHA-256 of the page original's bytes, lower-case hex. |
| `pages[].recipeSha256` | SHA-256 of the page's edit recipe (its crop, rotation, filter) at signing time, so a verifier can tell the render was not re-made differently afterwards. |
| `pages[].capturedAt` | When that page was captured. |

## Verifying

1. Read `evidence/manifest.json` as bytes. Read `manifest.sig` (Base64 → DER) and `manifest.pub` (Base64 → DER).
2. Check the signature: ECDSA with SHA-256 over the manifest bytes against the public key. With OpenSSL:

   ```
   base64 -d manifest.sig > sig.der
   base64 -d manifest.pub | openssl pkey -pubin -inform DER -out pub.pem
   openssl dgst -sha256 -verify pub.pem -signature sig.der manifest.json
   ```

3. For each entry in `pages`, hash the file at `file` and compare with `sha256` (`sha256sum`). A page file that is missing, or an
   extra page file that is not listed, is a failure.
4. Optionally, read `attestation.pem`: a chain whose leaf certificate contains the Android Key Attestation extension
   (`1.3.6.1.4.1.11129.2.1.17`) for the key in `manifest.pub`, ending in a Google hardware attestation root, says the key was
   made in secure hardware and cannot be exported. The app does not check the root against Google's published list (see
   below); a verifier that cares does.

The app's **Verify** screen does steps 1 to 3 on a document in the library or on an export, and reports which part failed:
the manifest (it was changed), the signature (it does not match the key, or the key is not the one in the manifest), a page
(it was changed), a page missing, or a page added.

## Counter-signature (specified, not yet written by the app)

The signing key above signs without asking: it exists so that a scan made in the field is signed at the moment of capture.
A person who wants to say "I, the holder of this phone, stand behind these pages" can add a **counter-signature**: a second
ECDSA P-256 signature over the same manifest bytes, made with a second key that Android only lets the person use after they
unlock the phone (`setUserAuthenticationRequired`). Both signatures are checked the same way; the counter-signature proves
a person was present, which the first does not.

## Not done in version 1

- The counter-signature above is reserved in the format; this version of the app neither writes nor checks it.
- The attestation chain is stored, not validated against a root; and a device without hardware attestation stores an empty chain.
- A PDF export does not carry the manifest as an embedded file (the ZIP does).
- No timestamp authority: the time is the phone's.
