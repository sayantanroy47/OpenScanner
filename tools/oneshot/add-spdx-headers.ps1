# Adds the SPDX licence identifier to every source file (M1 plan 1.1-10).
#
# The identifier goes in the first line a comment can occupy:
#
#   Kotlin / Gradle script   // SPDX-License-Identifier: AGPL-3.0-or-later
#   XML / HTML               <!-- SPDX-License-Identifier: ... -->   (under any <?xml ... ?> line)
#
# Idempotent: a file that already carries the identifier is left untouched. It does not touch binary
# assets (a header would corrupt them) and it does not touch an XML file's declaration order, which is the
# one thing an XML parser is strict about.

$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

$identifier = "SPDX-License-Identifier: AGPL-3.0-or-later"
$kotlinHeader = "// $identifier"
$xmlHeader = "<!-- $identifier -->"

$modules = @("core", "engine", "feature", "capture", "app", "build-logic", "tools")

$added = 0
$skipped = 0
foreach ($module in $modules) {
    $dir = Join-Path $root $module
    if (-not (Test-Path $dir)) { continue }

    $files = Get-ChildItem -Recurse -File -Path $dir |
        Where-Object {
            $_.FullName -notmatch '\\build\\' -and $_.FullName -notmatch '\\\.gradle\\' -and
            ($_.Extension -in @(".kt", ".kts", ".xml", ".html") -or $_.Name -like "*.gradle.kts")
        }

    foreach ($file in $files) {
        $text = [System.IO.File]::ReadAllText($file.FullName)
        if ($text.Contains($identifier)) { $skipped++; continue }

        $isXml = $file.Extension -in @(".xml", ".html")
        if ($isXml) {
            # A comment cannot precede the XML declaration, so it goes directly after it when present.
            if ($text -match '^(<\?xml[^>]*\?>\s*\r?\n)') {
                $declaration = $matches[1]
                $rest = $text.Substring($declaration.Length)
                # Preserve the comment block that may already document the file: the header goes above it.
                $text = $declaration + $xmlHeader + "`r`n" + $rest
            } else {
                $text = $xmlHeader + "`r`n" + $text
            }
        } else {
            $text = $kotlinHeader + "`r`n" + $text
        }

        [System.IO.File]::WriteAllText($file.FullName, $text, $utf8NoBom)
        $added++
    }
}

Write-Output "headers added: $added"
Write-Output "already had one: $skipped"
