<#
.SYNOPSIS
    Runs Marrow's deterministic seeded property-based test suite.

.DESCRIPTION
    Delegates to `tests/e2e/prop_suite.ts` using Bun, exercising 200+ seeded PRNG
    cases across Tier 0/1 Blood packages (`wire`, `pack`, `manifest`, `math`, `image`,
    `text`, `noise`, `graph`) inside an isolated temp workspace copy, plus workspace DAG checks and
    live `marrow.exe fuse` / `inspect` property tests when `marrow.exe` is built.
#>
[CmdletBinding()]
param(
    [string]$Seed = "0x6D6172726F77",
    [int]$Cases = 285,
    [switch]$RequireCli,
    [string]$MarrowExe = "",
    [switch]$KeepTemp,
    [switch]$Json
)

$ErrorActionPreference = "Stop"
$ScriptDir = $PSScriptRoot
$PropSuite = Join-Path $ScriptDir "prop_suite.ts"

$BunCmd = Get-Command bun -ErrorAction SilentlyContinue
$BunExe = if ($BunCmd) { $BunCmd.Source } elseif (Test-Path "$env:USERPROFILE\.bun\bin\bun.exe") { "$env:USERPROFILE\.bun\bin\bun.exe" } else { $null }
if (-not $BunExe) {
    throw "bun not found on PATH or $env:USERPROFILE\.bun\bin\bun.exe"
}

$argsList = @($PropSuite, "--seed", "$Seed", "--cases", "$Cases")
if ($RequireCli) { $argsList += "--require-cli" }
if ($MarrowExe) { $argsList += @("--marrow-exe", $MarrowExe) }
if ($KeepTemp) { $argsList += "--keep-temp" }
if ($Json) { $argsList += "--json" }

$prevAlsoft = $env:ALSOFT_DRIVERS
$env:ALSOFT_DRIVERS = "null"
$exitCode = 1
try {
    & $BunExe @argsList
    $exitCode = $LASTEXITCODE
} finally {
    if ($null -eq $prevAlsoft) {
        Remove-Item Env:ALSOFT_DRIVERS -ErrorAction SilentlyContinue
    } else {
        $env:ALSOFT_DRIVERS = $prevAlsoft
    }
}
exit $exitCode