<#
.SYNOPSIS
Makes the public source archive of one release: the tree of a git tag, as a zip named after its version (A11c-020).

.DESCRIPTION
The repository stays private. The AGPL-3.0 licence asks whoever hands out an APK to offer its Corresponding Source, so each release
carries this archive of the tag it was built from. Attach the zip to the release page, then build with the gradle property
openscanner.sourceUrl set to that page: the About row and the licence notices link to it.

.EXAMPLE
powershell -File tools/release/source-archive.ps1 -Tag v1.2.0
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string] $Tag,

    [string] $OutDir = (Join-Path $PSScriptRoot '..\..\dist')
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path

git -C $repo rev-parse --verify --quiet "refs/tags/$Tag" | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw "There is no tag named $Tag. Tag the release first (git tag $Tag), so the archive is of exactly the build's source."
}

$version = $Tag -replace '^v', ''
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$zip = Join-Path (Resolve-Path $OutDir).Path "OpenScanner-$version-source.zip"

# The tree of the tag only: uncommitted work and ignored files are not in it, so the archive is what was built.
git -C $repo archive --format=zip "--prefix=OpenScanner-$version/" "--output=$zip" $Tag
if ($LASTEXITCODE -ne 0) {
    throw "git archive failed for $Tag."
}

Write-Output "Wrote $zip"
Write-Output "Attach it to the release page, then build with -Popenscanner.sourceUrl=<release page address> so the app links to it."
