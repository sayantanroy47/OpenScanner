<#
  SPDX-License-Identifier: AGPL-3.0-or-later

  Signs a release that CI drafted, on the owner's machine (docs/release/publishing-checklist.md, "GitHub Releases").

  The Release workflow builds the foss APKs unsigned and puts them on a draft GitHub release, because the signing key never
  enters CI. This script finishes the release where the key is:

    1. downloads the draft's files (or takes them from -From, a folder such as a rehearsal's workflow artifact),
    2. checks them against the SHA256SUMS.txt CI wrote,
    3. signs each APK with the key named in keystore.properties and checks the signature (apksigner verify),
    4. writes SHA256SUMS.txt again over the signed files,
    5. with -Publish: puts the signed APKs and the new sums on the draft, takes the unsigned ones off, and publishes it as the
       latest release.

  Without -Publish nothing on GitHub changes: the signed files are left in -Out to look at first.

  Usage:
    tools\release\sign-release.ps1 -Tag v1.0.2               # sign into build\release\v1.0.2, change nothing on GitHub
    tools\release\sign-release.ps1 -Tag v1.0.2 -Publish      # then put them on the draft and publish it
    tools\release\sign-release.ps1 -Tag v1.0.2 -From <dir>   # sign files already downloaded

  keystore.properties (gitignored, at the repository root) is the same file the Gradle release build reads:
    storeFile=<path, relative to the repository root or absolute>
    storePassword=...
    keyAlias=...
    keyPassword=...
#>
param(
    [Parameter(Mandatory = $true)][string]$Tag,
    [string]$From,
    [string]$Out,
    [string]$KeystoreProperties,
    [switch]$Publish
)

$ErrorActionPreference = "Stop"
$repo = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $Out) { $Out = Join-Path $repo "build\release\$Tag" }
if (-not $KeystoreProperties) { $KeystoreProperties = Join-Path $repo "keystore.properties" }
if ($Tag -notmatch '^v(\d+\.\d+\.\d+)$') { throw "The tag is vX.Y.Z, not '$Tag'." }
$version = $Matches[1]

function Read-KeystoreProperties([string]$path) {
    if (-not (Test-Path $path)) { throw "No ${path}: the signing key's properties are needed (see the notes at the top)." }
    $props = @{}
    foreach ($line in Get-Content $path) {
        if ($line -match '^\s*([^#=\s][^=]*?)\s*=\s*(.*)$') { $props[$Matches[1]] = $Matches[2] }
    }
    foreach ($name in "storeFile", "storePassword", "keyAlias", "keyPassword") {
        if (-not $props.ContainsKey($name)) { throw "$path has no $name." }
    }
    $store = $props["storeFile"]
    if (-not [System.IO.Path]::IsPathRooted($store)) { $store = Join-Path $repo $store }
    if (-not (Test-Path $store)) { throw "The keystore $store does not exist." }
    $props["storeFile"] = (Resolve-Path $store).Path
    return $props
}

function Find-ApkSigner {
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (-not $sdk) { throw "Set ANDROID_HOME to the Android SDK." }
    $tools = Get-ChildItem (Join-Path $sdk "build-tools") -Directory |
        Sort-Object { [version]($_.Name -replace '[^\d.].*$', '') } -Descending
    foreach ($dir in $tools) {
        $signer = Join-Path $dir.FullName "apksigner.bat"
        if (Test-Path $signer) { return $signer }
    }
    throw "No apksigner under $sdk\build-tools."
}

# Runs a native command and hands back its output, the error stream as text. Windows PowerShell 5.1 turns a native command's
# stderr into errors, which this script's "Stop" would make fatal: apksigner's JDK prints warnings there on every run. The JDK's
# "restricted method" notices are dropped; the exit code is the caller's to check.
function Invoke-Native([scriptblock]$Command) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & $Command 2>&1 | ForEach-Object { "$_" } | Where-Object {
            $_ -notmatch '^WARNING: .*(restricted method|loadLibrary|native access|enable-native-access)' -and
                $_ -ne '' -and $_ -ne 'System.Management.Automation.RemoteException'
        }
    } finally {
        $ErrorActionPreference = $previous
    }
}

function Write-Sums([string]$dir) {
    $lines = Get-ChildItem $dir -File | Where-Object { $_.Name -ne "SHA256SUMS.txt" } | Sort-Object Name | ForEach-Object {
        "{0}  {1}" -f (Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant(), $_.Name
    }
    # sha256sum's own format, LF line ends, so `sha256sum -c SHA256SUMS.txt` checks it on any system.
    [System.IO.File]::WriteAllText((Join-Path $dir "SHA256SUMS.txt"), (($lines -join "`n") + "`n"))
}

$keys = Read-KeystoreProperties $KeystoreProperties
$apksigner = Find-ApkSigner

# 1. The draft's files.
$incoming = Join-Path $Out "unsigned"
if (Test-Path $Out) { Remove-Item $Out -Recurse -Force }
New-Item -ItemType Directory -Force $incoming | Out-Null
if ($From) {
    Copy-Item (Join-Path $From "*") $incoming
} else {
    Invoke-Native { gh release download $Tag --dir $incoming } | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "Could not download the files of $Tag (is the draft there? is gh signed in?)." }
}

# 2. What CI wrote is what arrived.
$sumsFile = Join-Path $incoming "SHA256SUMS.txt"
if (-not (Test-Path $sumsFile)) { throw "The release has no SHA256SUMS.txt." }
foreach ($line in Get-Content $sumsFile) {
    if ($line -notmatch '^([0-9a-f]{64})\s+\*?(.+)$') { continue }
    $file = Join-Path $incoming $Matches[2]
    if (-not (Test-Path $file)) { throw "SHA256SUMS.txt names $($Matches[2]), which is missing." }
    if ((Get-FileHash $file -Algorithm SHA256).Hash.ToLowerInvariant() -ne $Matches[1]) { throw "$($Matches[2]) does not match its sum." }
}
Write-Host "The files match the sums CI wrote."

# 3. Sign and check each APK. The passwords go to apksigner through the environment, never on a command line.
$signed = Join-Path $Out "signed"
New-Item -ItemType Directory -Force $signed | Out-Null
$unsignedApks = @(Get-ChildItem $incoming -Filter "OpenScanner-$version-*-unsigned.apk")
if ($unsignedApks.Count -lt 4) { throw "Expected four unsigned APKs for $version, found $($unsignedApks.Count)." }
$env:OS_RELEASE_STORE_PASS = $keys["storePassword"]
$env:OS_RELEASE_KEY_PASS = $keys["keyPassword"]
try {
    foreach ($apk in $unsignedApks) {
        $target = Join-Path $signed ($apk.Name -replace '-unsigned\.apk$', '.apk')
        Invoke-Native {
            & $apksigner sign --ks $keys["storeFile"] --ks-key-alias $keys["keyAlias"] `
                --ks-pass env:OS_RELEASE_STORE_PASS --key-pass env:OS_RELEASE_KEY_PASS --v4-signing-enabled false `
                --out $target $apk.FullName
        } | Out-Host
        if ($LASTEXITCODE -ne 0) { throw "apksigner could not sign $($apk.Name)." }
        $certs = Invoke-Native { & $apksigner verify --print-certs $target }
        if ($LASTEXITCODE -ne 0) { throw "$target does not verify." }
        $digest = ($certs | Select-String "certificate SHA-256 digest: (.+)$" | Select-Object -First 1).Matches.Groups[1].Value
        Write-Host ("signed {0}  (certificate SHA-256 {1})" -f (Split-Path $target -Leaf), $digest)
    }
} finally {
    Remove-Item Env:OS_RELEASE_STORE_PASS, Env:OS_RELEASE_KEY_PASS -ErrorAction SilentlyContinue
}
Get-ChildItem $incoming -File | Where-Object { $_.Name -notlike "*.apk" -and $_.Name -ne "SHA256SUMS.txt" } |
    Copy-Item -Destination $signed

# 4. The sums of what is published.
Write-Sums $signed
Write-Host "Signed release files: $signed"

# 5. Onto the draft, and published.
if (-not $Publish) {
    Write-Host "Nothing on GitHub was changed. Check the files, then run again with -Publish."
    return
}
$uploads = @(Get-ChildItem $signed -Filter "*.apk" | ForEach-Object FullName) + (Join-Path $signed "SHA256SUMS.txt")
Invoke-Native { gh release upload $Tag @uploads --clobber } | Out-Host
if ($LASTEXITCODE -ne 0) { throw "Could not upload the signed files to $Tag." }
foreach ($apk in $unsignedApks) {
    Invoke-Native { gh release delete-asset $Tag $apk.Name --yes } | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "Could not take $($apk.Name) off $Tag." }
}
Invoke-Native { gh release edit $Tag --draft=false --latest } | Out-Host
if ($LASTEXITCODE -ne 0) { throw "Could not publish $Tag." }
Write-Host "Published $Tag."
