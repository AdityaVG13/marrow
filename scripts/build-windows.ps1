<#
.SYNOPSIS
  Bloodstream installer for Windows 11 x86_64 (for example an RTX 5070 Ti desktop).

.DESCRIPTION
  Bloodstream is a standalone, Iris-free Minecraft 1.21.1 shader loader paired with
  the Blood 0.0.13 shader compiler. It works OUT OF THE BOX on Windows with no native
  build step at all:
    * The unified AOT-compiled atlas (atlas.json + blood_tod_atlas.png +
      blood_grade_atlas.png + blood_noise.png + GLSL/MSL shaders) is data-only, so
      the mod loads every pack and renders on Windows as soon as the atlas and the
      .blood packs are installed.
    * Per-frame pack evaluation runs in the pure-Java CpuFrameEvaluator that reads
      atlas.json, so 0.00 ms instant swapping and all 6 cinematic transitions work
      on Windows even without bloodstream.dll.
  If the Blood compiler (blood.exe) is installed, this script OPTIONALLY builds
  bloodstream.exe + bloodstream.dll from compiler/ and uses bloodstream.exe to
  compile the atlas from all 30 .blood shaderpacks. If blood.exe is missing, the
  script reuses the prebuilt atlas in dist\atlas (or an existing build output) and
  installs everything else, so the game still runs out of the box.

  Installs into the Minecraft instance (default %APPDATA%\.minecraft):
    mods\bloodshaders-<loader>-*.jar          chosen loader JAR
    config\bloodshaders\atlas\                AOT atlas (atlas.json, textures, shaders)
    config\bloodshaders\packs\*.blood         all 30 Blood shaderpacks
    config\bloodshaders\native\bloodstream.dll (only when built from blood.exe)
    config\bloodshaders\bin\bloodstream.exe    (only when built from blood.exe)
    config\bloodshaders\config.json           active profile (default: pulse)

.PARAMETER GameDir
  Minecraft instance directory. Alias: -MinecraftDir. Default: %APPDATA%\.minecraft

.PARAMETER Profile
  flash | pulse (default) | artery | crimson | overdrive (or 0..4).
  Use -Profile overdrive on RTX-class GPUs such as the RTX 5070 Ti.

.PARAMETER Loader
  neoforge (default) | fabric | forge. Selects mods\bloodshaders-<loader>-*.jar.

.PARAMETER Jar
  Explicit path to the loader mod JAR (overrides -Loader discovery).

.PARAMETER SkipBuild
  Do not build bloodstream.exe / bloodstream.dll even when blood.exe is available.

.PARAMETER SkipCompile
  Do not run bloodstream.exe compile-atlas; reuse dist\atlas (must already exist).

.PARAMETER SkipJar
  Install atlas, packs and native libraries without touching mods\.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\build-windows.ps1

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\build-windows.ps1 -Profile overdrive -MinecraftDir "D:\Games\MC-1.21.1"

.NOTES
  Clean-room Bloodstream tooling. Does not touch PrismLauncher or any remote machine.
#>

[CmdletBinding()]
param(
    [Alias("MinecraftDir")]
    [string]$GameDir = "",
    [ValidateSet("flash", "turbo", "pulse", "zerocost", "artery", "air60", "crimson", "faithful", "overdrive", "0", "1", "2", "3", "4")]
    [string]$Profile = "pulse",
    [ValidateSet("neoforge", "fabric", "forge")]
    [string]$Loader = "neoforge",
    [string]$Jar = "",
    [string]$RepoDir = "",
    [string]$BloodExe = "",
    [string]$ShadersDir = "",
    [string]$OutDir = "",
    [switch]$SkipBuild,
    [switch]$SkipCompile,
    [switch]$SkipJar
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = "Stop"

$script:Warnings = 0

function Write-Head([string]$Text) {
    Write-Host ""
    Write-Host ("== " + $Text + " ==") -ForegroundColor White
}
function Write-Step([string]$Text) {
    Write-Host ("  -> " + $Text) -ForegroundColor Cyan
}
function Write-Ok([string]$Text) {
    Write-Host ("  OK " + $Text) -ForegroundColor Green
}
function Write-Warn([string]$Text) {
    $script:Warnings++
    Write-Host ("  !! " + $Text) -ForegroundColor Yellow
}
function Write-Note([string]$Text) {
    Write-Host ("     " + $Text) -ForegroundColor DarkGray
}

function Resolve-ProfileInfo([string]$Raw) {
    $key = $Raw.Trim().ToLowerInvariant()
    $map = @{
        "flash" = 0; "turbo" = 0; "0" = 0
        "pulse" = 1; "zerocost" = 1; "1" = 1
        "artery" = 2; "air60" = 2; "2" = 2
        "crimson" = 3; "faithful" = 3; "3" = 3
        "overdrive" = 4; "4" = 4
    }
    $names = @("flash", "pulse", "artery", "crimson", "overdrive")
    if (-not $map.ContainsKey($key)) {
        throw "Unknown profile '$Raw'. Use flash, pulse, artery, crimson or overdrive."
    }
    $idx = [int]$map[$key]
    return @{ Index = $idx; Name = $names[$idx] }
}

function Remove-DirIfExists([string]$Path) {
    if (Test-Path -LiteralPath $Path) {
        Remove-Item -LiteralPath $Path -Recurse -Force
    }
}

function Copy-TreeClean([string]$Source, [string]$Destination) {
    Remove-DirIfExists $Destination
    $parent = Split-Path -Parent $Destination
    if ($parent -and -not (Test-Path -LiteralPath $parent)) {
        New-Item -ItemType Directory -Path $parent -Force | Out-Null
    }
    Copy-Item -LiteralPath $Source -Destination $Destination -Recurse -Force
}

function Invoke-Native([string]$Exe, [string[]]$Arguments, [string]$WorkDir, [string]$Label) {
    Write-Step ($Label + ": " + (Split-Path -Leaf $Exe) + " " + ($Arguments -join " "))
    Push-Location -LiteralPath $WorkDir
    try {
        & $Exe @Arguments
        $code = $LASTEXITCODE
    } finally {
        Pop-Location
    }
    if ($null -eq $code) { $code = 0 }
    if ($code -ne 0) {
        throw ("{0} failed with exit code {1}" -f $Label, $code)
    }
}

function Find-BloodCompiler {
    if ($BloodExe -and (Test-Path -LiteralPath $BloodExe)) {
        return (Resolve-Path -LiteralPath $BloodExe).Path
    }
    if ($env:BLOOD_EXE -and (Test-Path -LiteralPath $env:BLOOD_EXE)) {
        return (Resolve-Path -LiteralPath $env:BLOOD_EXE).Path
    }
    $cmd = Get-Command "blood.exe" -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $cmd = Get-Command "blood" -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $local = Join-Path $repoDir ".toolchain\blood\blood.exe"
    if (Test-Path -LiteralPath $local) { return $local }
    return ""
}

function Find-FirstJar([string[]]$Patterns) {
    $candidates = @()
    foreach ($pat in $Patterns) {
        $hits = @(Get-ChildItem -Path $pat -File -ErrorAction SilentlyContinue | Where-Object {
            $n = $_.Name.ToLowerInvariant()
            ($n -notlike "*-sources.jar") -and ($n -notlike "*-javadoc.jar") -and
            ($n -notlike "*-dev.jar") -and ($n -notlike "*-plain.jar") -and
            ($n -notlike "*-slim.jar") -and ($n -notlike "original-*.jar")
        })
        $candidates += $hits
    }
    if ($candidates.Count -eq 0) { return $null }
    return ($candidates | Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1).FullName
}

try {
    if (-not $RepoDir) {
        if ($PSScriptRoot) { $RepoDir = Split-Path -Parent $PSScriptRoot } else { $RepoDir = (Get-Location).Path }
    }
    $repoDir = (Resolve-Path -LiteralPath $RepoDir).Path

    if (-not $GameDir) {
        if ($env:APPDATA) {
            $GameDir = Join-Path $env:APPDATA ".minecraft"
        } else {
            $GameDir = Join-Path $env:USERPROFILE "AppData\Roaming\.minecraft"
        }
    }
    $gameDir = $GameDir
    if (-not $ShadersDir) { $ShadersDir = Join-Path $repoDir "shaders" }
    if (-not $OutDir) { $OutDir = Join-Path $repoDir "dist\atlas" }

    $profileInfo = Resolve-ProfileInfo $Profile
    $profileName = $profileInfo.Name
    $profileIndex = $profileInfo.Index

    Write-Head "Bloodstream for Windows 11 x86_64"
    Write-Host "  Repo:        $repoDir"
    Write-Host "  Minecraft:   $gameDir"
    Write-Host "  Loader:      $Loader"
    Write-Host ("  Profile:     {0} (index {1})" -f $profileName, $profileIndex)
    Write-Host ""
    Write-Host "  Works out of the box on Windows:" -ForegroundColor Green
    Write-Host "    The AOT-compiled atlas is pure data and the Java CpuFrameEvaluator evaluates"
    Write-Host "    every pack from atlas.json, so instant swapping works even without a DLL."
    Write-Host "    bloodstream.exe + bloodstream.dll are optional speedups built from blood.exe."

    # ------------------------------------------------------------------
    Write-Head "1/5 Optional native build (bloodstream.exe + bloodstream.dll)"
    $compilerBuild = Join-Path $repoDir "compiler\build"
    $cliOut = Join-Path $compilerBuild "bloodstream.exe"
    $dllOut = Join-Path $compilerBuild "bloodstream.dll"
    $blood = Find-BloodCompiler

    if ($SkipBuild) {
        Write-Note "Skipped (-SkipBuild). Using existing native binaries if present."
    } elseif (-not $blood) {
        Write-Warn "blood.exe not found (set -BloodExe or BLOOD_EXE). Skipping native build; Java CpuFrameEvaluator covers Windows."
    } else {
        Write-Ok "Found Blood compiler: $blood"
        $dbDir = Join-Path $env:TEMP "bloodstream-windows-blood-db"
        if (-not (Test-Path -LiteralPath $compilerBuild)) {
            New-Item -ItemType Directory -Path $compilerBuild -Force | Out-Null
        }
        try {
            Invoke-Native -Exe $blood -Arguments @("--db", $dbDir, "build", "bshader_cli.main", "--release", "--opt=3", "-o", "build/bloodstream.exe") -WorkDir (Join-Path $repoDir "compiler") -Label "Build bloodstream.exe"
            if (Test-Path -LiteralPath $cliOut) { Write-Ok "Built $cliOut" } else { Write-Warn "blood.exe exited 0 but $cliOut is missing" }
        } catch {
            Write-Warn ("Could not build bloodstream.exe: " + $_.Exception.Message)
        }
        try {
            Invoke-Native -Exe $blood -Arguments @("--db", $dbDir, "build", "bshader_core", "--cdylib", "--opt=3", "--emit-header", "../build/bloodstream.h", "-o", "../build/bloodstream.dll") -WorkDir (Join-Path $repoDir "compiler\core") -Label "Build bloodstream.dll"
            if (Test-Path -LiteralPath $dllOut) { Write-Ok "Built $dllOut" } else { Write-Warn "blood.exe exited 0 but $dllOut is missing" }
        } catch {
            Write-Warn ("Could not build bloodstream.dll: " + $_.Exception.Message)
        }
    }

    # ------------------------------------------------------------------
    Write-Head "2/5 Compile all 30 .blood shaderpacks into the unified atlas"
    if (-not (Test-Path -LiteralPath $ShadersDir)) {
        throw "Shaders directory not found: $ShadersDir"
    }
    $packs = @(Get-ChildItem -LiteralPath $ShadersDir -Filter "*.blood" -File | Sort-Object Name)
    if ($packs.Count -eq 0) {
        throw "No .blood shaderpacks found in $ShadersDir"
    }
    Write-Note ("Discovered {0} .blood pack(s) in {1}" -f $packs.Count, $ShadersDir)
    if ($packs.Count -lt 30) {
        Write-Warn ("Expected 30 .blood packs, found {0}. Install will continue with what exists." -f $packs.Count)
    }

    $bloodstreamCli = ""
    foreach ($candidate in @($cliOut, (Join-Path $repoDir "dist\bloodstream.exe"), (Join-Path $repoDir "compiler\build\bloodstream"))) {
        if (Test-Path -LiteralPath $candidate) { $bloodstreamCli = $candidate; break }
    }
    if (-not $bloodstreamCli) {
        $cmdB = Get-Command "bloodstream.exe" -ErrorAction SilentlyContinue
        if ($cmdB) { $bloodstreamCli = $cmdB.Source }
    }

    $atlasReady = $false
    if ($SkipCompile) {
        Write-Note "Atlas compile skipped (-SkipCompile); expecting atlas.json in $OutDir"
        if (Test-Path -LiteralPath (Join-Path $OutDir "atlas.json")) { $atlasReady = $true }
    } elseif ($bloodstreamCli) {
        Write-Ok "Using bloodstream CLI: $bloodstreamCli"
        $parent = Split-Path -Parent $OutDir
        if ($parent -and -not (Test-Path -LiteralPath $parent)) { New-Item -ItemType Directory -Path $parent -Force | Out-Null }
        Invoke-Native -Exe $bloodstreamCli -Arguments @("compile-atlas", $ShadersDir, "-o", $OutDir) -WorkDir $repoDir -Label "Compile atlas"
        $atlasJson = Join-Path $OutDir "atlas.json"
        if (Test-Path -LiteralPath $atlasJson) {
            $atlasReady = $true
            $atlasCount = $null
            try {
                $parsed = Get-Content -LiteralPath $atlasJson -Raw | ConvertFrom-Json
                if ($parsed -is [System.Array]) { $atlasCount = $parsed.Count } elseif ($parsed -and $parsed.PSObject.Properties.Name -contains "packs") { $atlasCount = @($parsed.packs).Count }
            } catch { }
            if ($null -ne $atlasCount) { Write-Ok ("Compiled atlas: {0} -> {1} ({2} slots)" -f $ShadersDir, $OutDir, $atlasCount) }
            else { Write-Ok "Compiled atlas to $OutDir" }
        } else {
            Write-Warn "compile-atlas finished without writing $atlasJson"
        }
    } else {
        Write-Warn "bloodstream.exe not available. Falling back to AOT-compiled atlas (no native build needed)."
    }

    if (-not $atlasReady) {
        $fallbackAtlas = Join-Path $repoDir "dist\atlas"
        if ((Test-Path -LiteralPath (Join-Path $fallbackAtlas "atlas.json")) -and ($fallbackAtlas -ne $OutDir)) {
            Write-Note "Using prebuilt AOT atlas from $fallbackAtlas"
            $OutDir = $fallbackAtlas
            $atlasReady = $true
        }
    }
    if (-not $atlasReady) {
        throw "No atlas available. Install blood.exe (or build bloodstream.exe) so 'bloodstream compile-atlas shaders -o dist\atlas' can run, or place a prebuilt atlas in dist\atlas."
    }
    $atlasJsonPath = Join-Path $OutDir "atlas.json"
    foreach ($required in @("atlas.json", "textures\blood_tod_atlas.png", "textures\blood_grade_atlas.png", "textures\blood_noise.png")) {
        $rp = Join-Path $OutDir $required
        if (-not (Test-Path -LiteralPath $rp)) { Write-Warn ("Atlas is missing expected file: {0}" -f $required) }
    }
    Write-Ok "Atlas ready: $OutDir"

    # ------------------------------------------------------------------
    Write-Head "3/5 Install atlas, .blood packs and optional native artifacts"
    $cfgRoot = Join-Path $gameDir "config\bloodshaders"
    $packsDst = Join-Path $cfgRoot "packs"
    $atlasDst = Join-Path $cfgRoot "atlas"
    $nativeDst = Join-Path $cfgRoot "native"
    $binDst = Join-Path $cfgRoot "bin"
    $modsDst = Join-Path $gameDir "mods"
    $shaderpacksDst = Join-Path $gameDir "shaderpacks"

    foreach ($d in @($gameDir, $cfgRoot, $packsDst, $modsDst, $shaderpacksDst)) {
        if (-not (Test-Path -LiteralPath $d)) { New-Item -ItemType Directory -Path $d -Force | Out-Null }
    }

    # Packs: replace with the current clean-room set.
    Remove-DirIfExists $packsDst
    New-Item -ItemType Directory -Path $packsDst -Force | Out-Null
    foreach ($p in $packs) {
        Copy-Item -LiteralPath $p.FullName -Destination (Join-Path $packsDst $p.Name) -Force
    }
    Write-Ok ("Installed {0} .blood pack(s) -> {1}" -f $packs.Count, $packsDst)

    Copy-TreeClean $OutDir $atlasDst
    Write-Ok "Installed atlas -> $atlasDst"

    if (Test-Path -LiteralPath $dllOut) {
        if (-not (Test-Path -LiteralPath $nativeDst)) { New-Item -ItemType Directory -Path $nativeDst -Force | Out-Null }
        Copy-Item -LiteralPath $dllOut -Destination (Join-Path $nativeDst "bloodstream.dll") -Force
        $hdr = Join-Path $compilerBuild "bloodstream.h"
        if (Test-Path -LiteralPath $hdr) { Copy-Item -LiteralPath $hdr -Destination (Join-Path $nativeDst "bloodstream.h") -Force }
        Write-Ok "Installed bloodstream.dll -> $nativeDst"
    } else {
        Write-Note "bloodstream.dll not present: the Java CpuFrameEvaluator will evaluate atlas.json per frame (still instant)."
    }
    if (Test-Path -LiteralPath $cliOut) {
        if (-not (Test-Path -LiteralPath $binDst)) { New-Item -ItemType Directory -Path $binDst -Force | Out-Null }
        Copy-Item -LiteralPath $cliOut -Destination (Join-Path $binDst "bloodstream.exe") -Force
        Write-Ok "Installed bloodstream.exe -> $binDst"
    }

    # ------------------------------------------------------------------
    Write-Head "4/5 Install loader mod JAR"
    $jarPath = ""
    if ($SkipJar) {
        Write-Note "Skipped mod JAR install (-SkipJar)."
    } else {
        if ($Jar) {
            if (-not (Test-Path -LiteralPath $Jar)) { throw "Mod JAR not found: $Jar" }
            $jarPath = (Resolve-Path -LiteralPath $Jar).Path
        } else {
            $patterns = @(
                (Join-Path $repoDir ("mod\{0}\build\libs\bloodshaders-{0}-*.jar" -f $Loader)),
                (Join-Path $repoDir ("mod\{0}\build\libs\*.jar" -f $Loader)),
                (Join-Path $repoDir ("mod\dist\bloodshaders-{0}-*.jar" -f $Loader)),
                (Join-Path $repoDir ("dist\bloodshaders-{0}-*.jar" -f $Loader))
            )
            $jarPath = Find-FirstJar $patterns
        }
        if (-not $jarPath) {
            throw ("No Bloodstream {0} JAR found. Build it first (gradle :{0}:build) or pass -Jar <path> (use -SkipJar to skip)." -f $Loader)
        }
        Get-ChildItem -LiteralPath $modsDst -Filter ("bloodshaders-{0}-*.jar" -f $Loader) -File -ErrorAction SilentlyContinue | Remove-Item -Force
        $jarLeaf = Split-Path -Leaf $jarPath
        Copy-Item -LiteralPath $jarPath -Destination (Join-Path $modsDst $jarLeaf) -Force
        Write-Ok ("Installed {0} -> {1}" -f $jarLeaf, $modsDst)
    }

    # ------------------------------------------------------------------
    Write-Head "5/5 Write config and summarize"
    $configPath = Join-Path $cfgRoot "config.json"
    $config = [ordered]@{
        schema = "bloodstream.install/1"
        loader = $Loader
        profile = $profileName
        profileIndex = $profileIndex
        enabled = $true
        standalonePass = $true
        atlasDir = $atlasDst
        atlasJson = (Join-Path $atlasDst "atlas.json")
        packsDir = $packsDst
        nativeDir = $nativeDst
        modJar = $(if ($jarPath) { Split-Path -Leaf $jarPath } else { "" })
        packCount = $packs.Count
        installedAtUtc = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
        installedBy = "scripts/build-windows.ps1"
    }
    $jsonText = ($config | ConvertTo-Json -Depth 4) + [Environment]::NewLine
    [System.IO.File]::WriteAllText($configPath, $jsonText, (New-Object System.Text.UTF8Encoding($false)))
    Write-Ok "Wrote $configPath"

    Write-Host ""
    Write-Host "Bloodstream is installed." -ForegroundColor Green
    Write-Host ("  Profile:  {0} ({1})" -f $profileName, $profileIndex)
    if ($profileName -eq "overdrive") {
        Write-Host "  Overdrive: 16-step SSCS, 12-tap SSAO, ultra clouds, full-res SSR, 0.5x bloom, FXAA + CAS (RTX class)."
    } else {
        Write-Host "  Tip: pass -Profile overdrive on an RTX 5070 Ti for the desktop showcase profile."
    }
    Write-Host "  Launch Minecraft 1.21.1 with the installed loader. In game press B to open the drawer."
    Write-Host ("  atlas.json: {0}" -f $atlasJsonPath)
    if ($script:Warnings -gt 0) {
        Write-Host ("  Completed with {0} warning(s)." -f $script:Warnings) -ForegroundColor Yellow
    }
    exit 0
}
catch {
    Write-Host ""
    Write-Host ("build-windows: error: " + $_.Exception.Message) -ForegroundColor Red
    exit 1
}
