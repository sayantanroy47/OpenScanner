# Weekly vulnerability watch (M1 1.26-09)

The SBOM (`./gradlew :app:sbom`) lists every component. To check it against the OSV database:

```bash
osv-scanner scan --sbom app/build/reports/sbom/openscanner-foss-release.cdx.json
```

Run weekly. A CI job for it is not written: the workflow files are deferred by the owner (M1 plan 1.1-12). Renovate (`renovate.json`)
proposes updates to Maven dependencies and, since 1.26, to the git submodules under `third_party/`.
