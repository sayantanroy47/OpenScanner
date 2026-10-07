# The two ktlint rules whose fix is an unambiguous text transform (1.1-05).
#
#   import-ordering                     sort the import block, java/javax/kotlin last
#   no-empty-first-line-in-class-body   no blank line straight after a class-like opening brace
#
# Deliberately conservative: it touches nothing else, rewrites no other line, and is idempotent. The
# import sort is by (group, full import path) where the group puts `java`/`javax`/`kotlin` last, which is
# the order ktlint's own message names.

$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

function Get-ImportGroup([string]$line) {
    # 2 = java/javax/kotlin (last), 3 = an alias (`as`), 0 = everything else (first).
    if ($line -match '^import\s+(java|javax|kotlin)\.') { return 2 }
    if ($line -match '\s+as\s+') { return 3 }
    return 0
}

$files = Get-ChildItem -Recurse -File -Path (Join-Path $root "core"), (Join-Path $root "engine"), (Join-Path $root "feature"), (Join-Path $root "capture"), (Join-Path $root "app"), (Join-Path $root "build-logic") -Include *.kt, *.kts |
    Where-Object { $_.FullName -notmatch '\\build\\' }

$sorted = 0
$trimmed = 0
foreach ($file in $files) {
    $text = [System.IO.File]::ReadAllText($file.FullName)
    $original = $text
    $lines = [System.Collections.Generic.List[string]]($text -split "`r?`n")

    # --- import-ordering ----------------------------------------------------------------
    # The import block is the maximal run of `import` lines, which must be contiguous: ktlint also
    # rejects an empty line inside it, so any blank line among them goes.
    $first = -1
    $last = -1
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match '^import\s') {
            if ($first -lt 0) { $first = $i }
            $last = $i
        }
    }
    if ($first -ge 0) {
        $block = @()
        for ($i = $first; $i -le $last; $i++) {
            if ($lines[$i] -match '^import\s') { $block += $lines[$i] }
        }
        # Two tiers, each sorted case-SENSITIVE ORDINAL, which is what ktlint means by lexicographic and
        # what `Sort-Object` does not do: PowerShell's default is culture-aware, so it puts `draw` before
        # `Modifier` and `blur` before `HazeInput`. Ordinal puts every capital before every lowercase,
        # because 'M' is 0x4D and 'd' is 0x64.
        #
        #   tier 0  every other import
        #   tier 1  `java.`, `javax.`, bare `kotlin.` and aliased imports — ktlint's message says these
        #           go "in the end", which a whole-line ordinal sort does *not* achieve: `kotlinx.` sorts
        #           after `java.` ('k' > 'j'), so kotlinx must stay in tier 0 for `kotlin.time` to land
        #           after it. That is exactly the case CapturePersistence.kt was failing on.
        #
        # Getting the comparison wrong *increases* the violation count; that is how it was noticed.
        $sortedBlock = [System.Linq.Enumerable]::ToArray(
            [System.Linq.Enumerable]::OrderBy(
                [System.Linq.Enumerable]::OrderBy(
                    [string[]]$block,
                    [Func[string, string]] { param($s) $s },
                    [System.StringComparer]::Ordinal
                ),
                [Func[string, int]] { param($s) (Get-ImportGroup $s) },
                [System.Collections.Generic.Comparer[int]]::Default
            )
        )
        if (($sortedBlock -join "`n") -ne ($block -join "`n")) {
            $lines.RemoveRange($first, $last - $first + 1)
            $lines.InsertRange($first, [string[]]$sortedBlock)
            $sorted++
        }
    }

    # --- no-empty-first-line-in-class-body ----------------------------------------------
    # A class-like declaration whose brace ends a line, then one or more blank lines. The brace may be on
    # a continuation line (`) : Clock() {`), so this matches the brace rather than the keyword.
    $text = ($lines -join "`r`n")
    $before = $text
    $text = [regex]::Replace(
        $text,
        '(?m)^((?:(?:@\w+[^\r\n]*|(?:public|internal|private|abstract|open|sealed|data|value|annotation|enum)\s+)*class|object|interface)\b[^\r\n]*\{)\r?\n(?:\s*\r?\n)+',
        "`$1`r`n"
    )
    # The same, for a declaration whose brace is the last character of a multi-line header.
    $text = [regex]::Replace(
        $text,
        '(?m)^(\)[^\r\n]*\{)\r?\n(?:\s*\r?\n)+(?=\s+\S)',
        "`$1`r`n"
    )
    if ($text -ne $before) { $trimmed++ }

    if ($text -ne $original) {
        [System.IO.File]::WriteAllText($file.FullName, $text, $utf8NoBom)
    }
}

Write-Output "files with imports re-sorted: $sorted"
Write-Output "files with a blank first class-body line removed: $trimmed"
