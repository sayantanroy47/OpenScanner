# Fixes the ktlint violations that are unambiguous text transforms (1.1-05).
#
# Only rules where the correct output is unambiguous are handled here; anything needing a judgement
# about wrapping is left for a human pass:
#
#   final-newline                          a file must end with exactly one \n
#   no-empty-first-line-in-class-body      no blank line straight after a class/object/interface brace
#   no-consecutive-blank-lines             collapse runs of blank lines to one
#   no-blank-line-before-rbrace            no blank line straight before a closing brace
#   spacing-between-declarations-with-annotations   one blank line before an annotated declaration
#
# It is idempotent: running it twice changes nothing the second time.

$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

$files = Get-ChildItem -Recurse -File -Path (Join-Path $root "core"), (Join-Path $root "engine"), (Join-Path $root "feature"), (Join-Path $root "capture"), (Join-Path $root "app"), (Join-Path $root "build-logic") -Include *.kt, *.kts |
    Where-Object { $_.FullName -notmatch '\\build\\' }

$changed = 0
foreach ($file in $files) {
    $text = [System.IO.File]::ReadAllText($file.FullName)
    $original = $text

    # A file ends with exactly one newline.
    $text = $text.TrimEnd("`r", "`n") + "`n"

    # No blank line straight after a class-like opening brace.
    $text = [regex]::Replace($text, '(?m)^((?:class|object|interface|enum class|data class|sealed class|abstract class|value class)\b[^\r\n]*\{\r?\n)(?:\r?\n)+', '$1')

    # No blank line straight before a closing brace.
    $text = [regex]::Replace($text, '(?m)(?:\r?\n){2,}(\s*\})', "`r`n`$1")

    # One blank line before an annotated declaration, never two and never none.
    $text = [regex]::Replace($text, '(?m)(?<!\r?\n\r?\n)(\r?\n)(\s*@(?:Test|Composable|Preview|Rule|Before|After|JvmStatic|Serializable|Inject)\b)', "`r`n`$1`$2")

    # Collapse any remaining run of blank lines.
    $text = [regex]::Replace($text, '(?:\r?\n){3,}', "`r`n`r`n")

    if ($text -ne $original) {
        [System.IO.File]::WriteAllText($file.FullName, $text, $utf8NoBom)
        $changed++
    }
}

Write-Output "files changed: $changed of $($files.Count)"
