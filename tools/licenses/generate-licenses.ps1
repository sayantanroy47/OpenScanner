# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Regenerates `app/src/main/assets/licenses.json`, the bundle the Licences screen reads (NFR-LEGAL-001).
#
# ## Why this is a script and not the raw `licensee` output
#
# `licensee` reads the **Gradle dependency graph**, so it sees every Maven artefact and nothing else. The
# vendored native libraries under `third_party/` are C sources compiled by CMake — no POM, no Gradle
# module, invisible to `licensee` and to `checkFossClasspath` alike.
#
# That matters because the attribution is a licence obligation, not a nicety: libjpeg-turbo's IJG licence
# requires a binary that links it to carry the notice, and this app links it statically. So the entries in
# `tools/licenses/vendored.json` are **appended** to licensee's output here. Run this instead of copying
# `artifacts.json` by hand — the hand-copy is how the vendored entry would be silently lost the next time
# somebody refreshes the bundle.
#
# Usage, from the repository root, after `:app:licensee` has produced the report:
#
#     powershell -NoProfile -ExecutionPolicy Bypass -File tools/licenses/generate-licenses.ps1
#
# `powershell`, not `pwsh`: this repository's tooling runs on Windows PowerShell 5.1, which is what is
# installed. The script uses nothing from PowerShell 7, so it runs on either.
#
# Proven by corrupting `licenses.json` and regenerating it: the output is byte-for-byte the committed file.

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$artifacts = Join-Path $repoRoot 'app/build/reports/licensee/androidFossDebug/artifacts.json'
$vendored = Join-Path $PSScriptRoot 'vendored.json'
$output = Join-Path $repoRoot 'app/src/main/assets/licenses.json'

foreach ($path in @($artifacts, $vendored)) {
    if (-not (Test-Path $path)) {
        throw "missing $path. Run ``./gradlew :app:licensee`` first, then this script."
    }
}

# The foss variant deliberately: finding the Play build's artefacts in the FOSS app's notices would be a
# licensing statement the app cannot make.
$fromLicensee = Get-Content $artifacts -Raw | ConvertFrom-Json
$fromVendored = Get-Content $vendored -Raw | ConvertFrom-Json

$entries = @()
foreach ($artifact in $fromLicensee) {
    $licences = @()
    if ($artifact.spdxLicenses) {
        $licences += $artifact.spdxLicenses | ForEach-Object {
            [ordered]@{ id = $_.identifier; name = $_.name; url = $_.url }
        }
    }
    # Unknown licences are kept rather than dropped: a dependency whose licence licensee could not map to an
    # SPDX identifier is exactly the case a reader needs to see, and OpenCV is the current example.
    if ($artifact.unknownLicenses) {
        $licences += $artifact.unknownLicenses | ForEach-Object {
            [ordered]@{ id = $null; name = $_.name; url = $_.url }
        }
    }
    $entries += [ordered]@{
        group    = $artifact.groupId
        name     = $artifact.artifactId
        version  = $artifact.version
        title    = $artifact.name
        scm      = $artifact.scm.url
        licences = $licences
    }
}

$licenseeCount = $entries.Count
# A library that licensee now reports is taken from licensee's entry. A vendored entry for the same group and name is
# skipped, so a rerun cannot list it twice once the Gradle report catches up with tools/licenses/vendored.json.
$licenseeKeys = @{}
foreach ($entry in $entries) { $licenseeKeys["$($entry.group):$($entry.name)"] = $true }
$vendoredAdded = @()
foreach ($vendoredEntry in $fromVendored) {
    if ($licenseeKeys.ContainsKey("$($vendoredEntry.group):$($vendoredEntry.name)")) { continue }
    $vendoredAdded += $vendoredEntry
    $entries += [ordered]@{
        group    = $vendoredEntry.group
        name     = $vendoredEntry.name
        version  = $vendoredEntry.version
        title    = $vendoredEntry.title
        scm      = $vendoredEntry.scm
        licences = @($vendoredEntry.licences | ForEach-Object {
            [ordered]@{ id = $_.id; name = $_.name; url = $_.url }
        })
    }
}

# No BOM, matching how the previous version of this file was written.
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($output, ($entries | ConvertTo-Json -Depth 6 -Compress), $utf8NoBom)

Write-Output "wrote $($entries.Count) entries: $licenseeCount from licensee, $($vendoredAdded.Count) vendored"
foreach ($vendoredEntry in $vendoredAdded) {
    Write-Output "  + $($vendoredEntry.name) $($vendoredEntry.version)"
}
