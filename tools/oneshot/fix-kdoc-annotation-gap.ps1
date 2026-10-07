# Reverses one over-eager transform from tools/oneshot/ktlint-mechanical.ps1 (1.1-05).
#
# That script inserted a blank line before every `@Composable`/`@Test`/... to satisfy ktlint's
# `spacing-between-declarations-with-annotations`. The rule does not apply when the annotation is
# preceded by a KDoc block, and inserting the line there detaches documentation from the declaration
# it documents — the opposite of what this codebase wants. This removes exactly those inserts and
# leaves every legitimate one alone.

$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

$files = Get-ChildItem -Recurse -File -Path (Join-Path $root "core"), (Join-Path $root "engine"), (Join-Path $root "feature"), (Join-Path $root "capture"), (Join-Path $root "app"), (Join-Path $root "build-logic") -Include *.kt, *.kts |
    Where-Object { $_.FullName -notmatch '\\build\\' }

$changed = 0
foreach ($file in $files) {
    $text = [System.IO.File]::ReadAllText($file.FullName)
    # Two shapes, because a KDoc block that fits on one line is written as `/** ... */`:
    #   1. the closing `*/` of a multi-line block, then a blank line, then an annotation;
    #   2. a whole one-line `/** ... */`, then a blank line, then an annotation.
    $fixed = $text
    $fixed = [regex]::Replace($fixed, '(?m)^([ \t]*\*/)[ \t]*\r?\n(?:[ \t]*\r?\n)+([ \t]*@)', "`$1`r`n`$2")
    $fixed = [regex]::Replace($fixed, '(?m)^([ \t]*/\*\*.*\*/)[ \t]*\r?\n(?:[ \t]*\r?\n)+([ \t]*@)', "`$1`r`n`$2")
    if ($fixed -ne $text) {
        [System.IO.File]::WriteAllText($file.FullName, $fixed, $utf8NoBom)
        $changed++
    }
}

Write-Output "files repaired: $changed"
