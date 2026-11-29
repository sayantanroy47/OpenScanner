# Publishing checklist

> M1 1.26-11. Kept ready for the day the owner makes the source public. **1.0.0 and then 1.0.1 were released on 2026-11-16** as GitHub releases
> of the private repository ([notes](v1.0.1.md)): the boxes ticked below were done for it. The repository is still private and no
> store listing exists. The rest of the list is what to do, in the order that avoids doing it twice.

## Before anything is published

- [ ] **Decide the source goes public.** Publishing a store build makes the AGPL source offer real: the corresponding source for
      every released build must be reachable (GitHub tag + the `third_party/` pins).
- [ ] **History.** Read `git log` once for anything that should not be public (names in test fixtures, addresses, keys). Either
      publish the history as it is, or squash it into one import commit. Squash loses the per-phase commit messages, which are the
      project's record of what was and was not built; keep them somewhere (the DEFERRALS file already carries the substance).
- [x] **The signing key.** The owner makes it, on a machine the owner controls; it never enters the repository, CI, or an
      environment file. Back it up in two places. Losing it means a new application id on Play and a re-install on F-Droid.
- [x] **Version.** `versionCode = major*1_000_000 + minor*10_000 + patch*100 + abiOffset` (ARD 17), `versionName` from SemVer. v1.0.0
      is `1000000` plus the ABI offset. Tag `v1.0.0`.
- [x] **Run the gate on the tag:** `./gradlew verifyAll`, then the emulator lane (`tools/emulator/README.md`) and the Lite lane.
      For 1.0.0 every part of the gate was run and passes except Android lint beyond the release build's own fatal checks, and
      the Lite lane was not run. Since 2026-11-29 full lint passes (`:app:lintFossDebug` checks every module), every screenshot is
      also an accessibility check (DEFERRALS 1.26-05), and the Lite lane passes again after a memory fix, its export included (DEFERRALS 1.24-02).
- [ ] **Read `docs/DEFERRALS.md` section 8 end to end** and decide, row by row, that it is acceptable to ship with it, or fix it.
      The release notes say what v1.0 does not do, in the same words.

## GitHub Releases (first)

Since 2026-11-29 a release is made from a tag by CI (`.github/workflows/release.yml`), and signed on the owner's machine:

1. Set the version in `build-logic/src/main/kotlin/openscanner.android.application.gradle.kts` (`BASE_VERSION_CODE`, `versionName`;
   the SBOM reads `versionName`), write `docs/release/vX.Y.Z.md`, commit, and push the tag `vX.Y.Z`.
2. The Release workflow runs the whole CI gate on the tag, checks the tag matches `versionName`, builds the foss APKs **unsigned**,
   and drafts the release with them, `mapping.txt.gz`, the SBOM, `licenses.json` and `SHA256SUMS.txt`. Run by hand (Actions >
   Release > Run workflow) it builds the same files on any branch as a workflow artifact, with no release: a rehearsal.
3. On the owner's machine: `tools
elease\sign-release.ps1 -Tag vX.Y.Z` downloads the draft's files, checks them against CI's sums,
   signs each APK with the key in `keystore.properties`, verifies it and prints the certificate's SHA-256 (it must be the one
   every earlier release has), and writes the sums again. Nothing on GitHub changes until it is run again with `-Publish`, which
   puts the signed APKs and sums on the draft, takes the unsigned ones off, and publishes it as the latest release.

The device lanes (the emulator suite and the Lite lane) are not in CI: run them by hand on the tag before step 3.

- [x] Build the signed per-ABI APKs from the tag (`assembleFossRelease`), sign with `apksigner`, publish the four APKs, the
      `mapping.txt` of the build (so a crash report can be read back), the SBOM (`./gradlew sbom`) and the SHA-256 of each file.
      The build signs the APKs itself from `keystore.properties`. The task is `:app:sbom`; 1.0.0 went out without its output
      by mistake, 1.0.1 carries it.
- [x] Release notes: what is in it, what is not (the DEFERRALS list in plain words), how to check the signature.

## F-Droid

- [ ] The recipe is `metadata/app.openscanner.yml` (a draft). It needs: a tag, the pinned submodules, and a build that uses no
      prebuilt binary. **Today the ONNX Runtime library comes from Maven as a prebuilt `.so`, which F-Droid does not accept; the
      from-source build (spike S16) is not done.** Do not open the merge request until it is.
- [ ] Reproducible build checked (`docs/release/reproducible-build.md`) on two machines.
- [ ] Merge request to `fdroiddata`; answer the maintainers' questions about the native libraries and the model files (their
      licences are in `docs/models.md`).

## Google Play

- [ ] Developer account, the application id, the app signing choice (Play App Signing with the owner's upload key).
- [ ] Listing: the privacy policy is "nothing leaves the phone unless you share it" with the Data Safety form set to *no data
      collected, no data shared*; screenshots from the design board; the permission rationale for the camera and for location
      (Evidence mode only).
- [ ] Internal testing first (the AAB from `bundlePlayRelease`), then open testing, then production. Play's pre-launch report is
      read before each step.
- [ ] No store review API is called by the app (decision in M1 1.25-04); the review card links to the store page.

## After release

- [ ] Watch the issue tracker and the crash reports people choose to send (they arrive by hand, scrubbed).
- [ ] The weekly dependency scan (`tools/release/osv.md`) and Renovate's pull requests.
