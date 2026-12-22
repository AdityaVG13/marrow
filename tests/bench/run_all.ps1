<#
.SYNOPSIS
    Reproducible end-to-end runner for the Marrow benchmark harness.

.DESCRIPTION
    1. Extracts read-only baselines from PrismLauncher + repo bench outputs into tests/bench/receipts/.
    2. Runs the standalone legacy JAR/Mixin/JSON tax auditor.
    3. Runs JavaBlockEntityBench.java (10k-node HashMap<Long, BlockEntity> + direct-ref OOP comparator).
    4. Generates and verifies the synthetic 200-mod 4-layer DAG pack into a temp folder.
    5. Runs `marrow bench --mods <N>` automatically once `marrow.exe` is built (Wave 3/4).
    6. Prints a clean Markdown summary table from the generated JSON receipts.
#>
[CmdletBinding()]
param(
    [switch]$SkipJava,
    [switch]$SkipGen,
    [switch]$SkipMarrow,
    [switch]$AllPrism,
    [int]$ModCount = 200,
    [int]$BenchRuns = 3,
    [string]$ReceiptsDir = "",
    [string]$MarrowBin = ""
)

$ErrorActionPreference = "Stop"
$BenchDir = $PSScriptRoot
$RepoRoot = Split-Path -Parent (Split-Path -Parent $BenchDir)
if (-not $ReceiptsDir) { $ReceiptsDir = Join-Path $BenchDir "receipts" }
New-Item -ItemType Directory -Force -Path $ReceiptsDir | Out-Null

function Resolve-Tool($name, [string[]]$candidates) {
    foreach ($c in $candidates) {
        if ($c -and (Test-Path $c)) { return (Resolve-Path $c).Path }
    }
    $cmd = Get-Command $name -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

$BunExe = Resolve-Tool "bun" @(
    "$env:USERPROFILE\.bun\bin\bun.exe"
)
if (-not $BunExe) { throw "bun not found on PATH or $env:USERPROFILE\.bun\bin\bun.exe" }

$JavaExe = Resolve-Tool "java" @(
    "$env:APPDATA\PrismLauncher\java\java-runtime-epsilon\bin\java.exe",
    "$env:APPDATA\PrismLauncher\java\java-runtime-delta\bin\java.exe"
)

$MarrowExe = Resolve-Tool "marrow" @(
    $MarrowBin,
    "$env:USERPROFILE\.local\bin\marrow.exe",
    (Join-Path $RepoRoot "dist\marrow.exe"),
    (Join-Path $RepoRoot "cli\build\marrow.exe"),
    (Join-Path $RepoRoot "build\marrow.exe"),
    (Join-Path $RepoRoot "target\release\marrow.exe")
)

Write-Host "=== Marrow Benchmark Harness ===" -ForegroundColor Cyan
Write-Host "Repo:     $RepoRoot"
Write-Host "Receipts: $ReceiptsDir"
Write-Host "Bun:      $BunExe"
Write-Host "Java:     $(if ($JavaExe) { $JavaExe } else { 'NOT FOUND' })"
Write-Host "Marrow:   $(if ($MarrowExe) { $MarrowExe } else { 'pending_build (Wave 3/4)' })"
Write-Host ""

# 1. Extract baselines (preserving existing Wave 4 measured marrow_200mod fields if present)
Write-Host "[1/5] Extracting PrismLauncher & GPU baselines..." -ForegroundColor Yellow
& $BunExe (Join-Path $BenchDir "extract_baselines.ts") --out $ReceiptsDir --preserve-marrow
if ($LASTEXITCODE -ne 0) { throw "extract_baselines.ts failed ($LASTEXITCODE)" }

# 2. Legacy JAR / Mixin / JSON tax audit
if ($MarrowExe) {
    Write-Host "[2/5] Auditing legacy JAR/Mixin/JSON tax..." -ForegroundColor Yellow
    $auditArgs = @("audit-mods", "--receipt", "--out", (Join-Path $ReceiptsDir "legacy_tax_audit.json"))
    if ($AllPrism) { $auditArgs += "--all-prism" }
    & $MarrowExe @auditArgs
    if ($LASTEXITCODE -ne 0) { throw "marrow audit-mods failed ($LASTEXITCODE)" }
} else {
    Write-Host "[2/5] marrow.exe not yet built; skipping audit-mods (pass -MarrowBin or build cli.main)." -ForegroundColor DarkGray
}

# 3. Java BlockEntity 10k baseline
if (-not $SkipJava) {
    if (-not $JavaExe) { throw "java.exe not found; pass -SkipJava to skip." }
    Write-Host "[3/5] Running JavaBlockEntityBench (10,000 nodes)..." -ForegroundColor Yellow
    & $JavaExe (Join-Path $BenchDir "JavaBlockEntityBench.java") `
        --nodes 10000 --edges 7500 --warmup 200 --ticks 1000 `
        --out (Join-Path $ReceiptsDir "java_blockentity_10k.json")
    if ($LASTEXITCODE -ne 0) { throw "JavaBlockEntityBench.java failed ($LASTEXITCODE)" }
} else {
    Write-Host "[3/5] Skipping JavaBlockEntityBench (-SkipJava)." -ForegroundColor DarkGray
}

# 4. Generate synthetic 200-mod pack into temp dir
$SynthDir = Join-Path ([System.IO.Path]::GetTempPath()) "marrow-bench-$ModCount"
if (-not $SkipGen -and $MarrowExe) {
    Write-Host "[4/5] Generating synthetic $ModCount-mod pack at $SynthDir..." -ForegroundColor Yellow
    & $MarrowExe gen-200-mods --out $SynthDir --count $ModCount --clean
    if ($LASTEXITCODE -ne 0) { throw "marrow gen-200-mods failed ($LASTEXITCODE)" }
} elseif (-not $SkipGen) {
    Write-Host "[4/5] marrow.exe not yet built; skipping synthetic pack generation (pass -MarrowBin or build cli.main)." -ForegroundColor DarkGray
} else {
    Write-Host "[4/5] Skipping synthetic pack generation (-SkipGen)." -ForegroundColor DarkGray
}

function Get-MedianValue([double[]]$values) {
    $sorted = @($values | Sort-Object)
    return $sorted[[math]::Floor($sorted.Count / 2)]
}

function Get-PortableArtifactPath([string]$fullPath, [string]$repoRoot) {
    if (-not $fullPath) { return $null }
    $norm = [System.IO.Path]::GetFullPath($fullPath)
    $normRepo = [System.IO.Path]::GetFullPath($repoRoot).TrimEnd('\', '/')
    if ($norm.StartsWith($normRepo + [System.IO.Path]::DirectorySeparatorChar, [System.StringComparison]::OrdinalIgnoreCase)) {
        return $norm.Substring($normRepo.Length + 1).Replace('\', '/')
    }
    $homeDir = if ($env:USERPROFILE) { $env:USERPROFILE } else { $HOME }
    if ($homeDir) {
        $normHome = [System.IO.Path]::GetFullPath($homeDir).TrimEnd('\', '/')
        if ($norm.StartsWith($normHome + [System.IO.Path]::DirectorySeparatorChar, [System.StringComparison]::OrdinalIgnoreCase)) {
            return "~/" + $norm.Substring($normHome.Length + 1).Replace('\', '/')
        }
    }
    return Split-Path -Leaf $norm
}

function Resolve-ArtifactDiskPath([string]$storedPath, [string]$repoRoot) {
    if (-not $storedPath) { return $null }
    if ($storedPath.StartsWith("~/")) {
        $homeDir = if ($env:USERPROFILE) { $env:USERPROFILE } else { $HOME }
        if (-not $homeDir) { return $null }
        return Join-Path $homeDir ($storedPath.Substring(2).Replace('/', [System.IO.Path]::DirectorySeparatorChar))
    }
    if ([System.IO.Path]::IsPathRooted($storedPath)) { return $storedPath }
    return Join-Path $repoRoot ($storedPath.Replace('/', [System.IO.Path]::DirectorySeparatorChar))
}

function Write-Utf8NoBom([string]$path, [string]$text) {
    [System.IO.File]::WriteAllText($path, $text, [System.Text.UTF8Encoding]::new($false))
}

function Update-BundleHashes([string]$bundlePath, [string]$repoRoot, [string]$repoHead) {
    if (-not (Test-Path $bundlePath)) { return }
    $bunObj = Get-Content $bundlePath -Raw | ConvertFrom-Json
    if ($repoHead) {
        $bunObj | Add-Member -NotePropertyName "repo_head" -NotePropertyValue $repoHead -Force
    }
    foreach ($key in @("marrow_dll", "libmarrow_dylib", "marrow_exe", "marrow_bridge_jar", "marrow_agent_jar", "pack_clot")) {
        $entry = $bunObj.marrow_artifacts.$key
        if ($entry -and $entry.status -eq "measured" -and $entry.path) {
            $diskPath = Resolve-ArtifactDiskPath $entry.path $repoRoot
            if ($diskPath -and (Test-Path $diskPath)) {
                $hash = (Get-FileHash -Algorithm SHA256 $diskPath).Hash.ToLowerInvariant()
                $entry | Add-Member -NotePropertyName "sha256" -NotePropertyValue $hash -Force
            }
        }
    }
    Write-Utf8NoBom $bundlePath (($bunObj | ConvertTo-Json -Depth 16) + "`n")
}

function Merge-Marrow200Receipt([string]$outPath, [object[]]$rawRuns, [string]$repoHead, [string]$marrowExe, [string]$repoRoot) {
    $existing = if (Test-Path $outPath) { Get-Content $outPath -Raw | ConvertFrom-Json } else { $null }
    $indexed = for ($idx = 0; $idx -lt $rawRuns.Count; $idx++) {
        [PSCustomObject]@{ idx = $idx; avg = [double]$rawRuns[$idx].siphon_10k_soa.avg_us_per_tick }
    }
    $ordered = @($indexed | Sort-Object avg, idx)
    $medianIdx = $ordered[[math]::Floor($ordered.Count / 2)].idx
    $primary = $rawRuns[$medianIdx]
    $sp = $primary.synthetic_pack_200
    $exeItem = if ($marrowExe -and (Test-Path $marrowExe)) { Get-Item $marrowExe } else { $null }
    $exeSha = if ($exeItem) { (Get-FileHash -Algorithm SHA256 $exeItem.FullName).Hash.ToLowerInvariant() } else { $null }
    $arch = if ($existing -and $existing.host -and $existing.host.arch) { $existing.host.arch } else { "x64" }
    $toolchain = if ($existing -and $existing.toolchain_baselines) { $existing.toolchain_baselines } else { $null }

    $runList = @()
    for ($idx = 0; $idx -lt $rawRuns.Count; $idx++) {
        $rr = $rawRuns[$idx]
        $runList += [ordered]@{
            run = $idx + 1
            seed = $rr.seed
            synthetic_pack_200 = $rr.synthetic_pack_200
            siphon_10k_soa = $rr.siphon_10k_soa
            trigram_1k = $rr.trigram_1k
        }
    }

    $allParity = ($rawRuns | Where-Object { $_.siphon_10k_soa.parity_verified -ne $true }).Count -eq 0
    $medianStats = [ordered]@{
        fuse_cold_ms = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.fuse_cold_ms })
        clot_mmap_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.clot_mmap_us })
        clot_mmap_warm_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.clot_mmap_warm_us })
        clot_verify_header_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.clot_verify_header_us })
        clot_verify_blake3_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.clot_verify_blake3_us })
        cold_boot_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.cold_boot_us })
        warm_boot_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.warm_boot_us })
        asset_lookup_ns = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.asset_lookup_ns })
        avg_us_per_tick = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.avg_us_per_tick })
        p50_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.p50_us })
        p95_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.p95_us })
        p99_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.p99_us })
        min_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.min_us })
        max_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.max_us })
        nodes_per_sec = [int64](Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.nodes_per_sec }))
        trigram_build_us = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.trigram_1k.build_us })
        trigram_ns_per_query = Get-MedianValue @($rawRuns | ForEach-Object { [double]$_.trigram_1k.ns_per_query })
    }
    $bestStats = [ordered]@{
        fuse_cold_ms = ($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.fuse_cold_ms } | Measure-Object -Minimum).Minimum
        clot_mmap_us = ($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.clot_mmap_us } | Measure-Object -Minimum).Minimum
        clot_mmap_warm_us = ($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.clot_mmap_warm_us } | Measure-Object -Minimum).Minimum
        clot_verify_header_us = ($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.clot_verify_header_us } | Measure-Object -Minimum).Minimum
        clot_verify_blake3_us = ($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.clot_verify_blake3_us } | Measure-Object -Minimum).Minimum
        cold_boot_us = ($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.cold_boot_us } | Measure-Object -Minimum).Minimum
        warm_boot_us = ($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.warm_boot_us } | Measure-Object -Minimum).Minimum
        asset_lookup_ns = ($rawRuns | ForEach-Object { [double]$_.synthetic_pack_200.asset_lookup_ns } | Measure-Object -Minimum).Minimum
        avg_us_per_tick = ($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.avg_us_per_tick } | Measure-Object -Minimum).Minimum
        p50_us = ($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.p50_us } | Measure-Object -Minimum).Minimum
        p95_us = ($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.p95_us } | Measure-Object -Minimum).Minimum
        p99_us = ($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.p99_us } | Measure-Object -Minimum).Minimum
        min_us = ($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.min_us } | Measure-Object -Minimum).Minimum
        max_us = ($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.max_us } | Measure-Object -Minimum).Minimum
        nodes_per_sec = [int64](($rawRuns | ForEach-Object { [double]$_.siphon_10k_soa.nodes_per_sec } | Measure-Object -Maximum).Maximum)
        trigram_build_us = ($rawRuns | ForEach-Object { [double]$_.trigram_1k.build_us } | Measure-Object -Minimum).Minimum
        trigram_ns_per_query = ($rawRuns | ForEach-Object { [double]$_.trigram_1k.ns_per_query } | Measure-Object -Minimum).Minimum
    }

    $merged = [ordered]@{
        schema_version = "marrow.receipt/1"
        receipt_type = "marrow_200mod"
        generated_at = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ss.fffZ")
        generator = "marrow bench"
        repo_head = $repoHead
        seed = $primary.seed
        host = [ordered]@{
            platform = $primary.host.platform
            arch = $arch
            cli_version = $primary.host.cli_version
        }
        marrow_cli = [ordered]@{
            version = $primary.host.cli_version
            path = Get-PortableArtifactPath $marrowExe $repoRoot
            bytes = if ($exeItem) { $exeItem.Length } else { $null }
            sha256 = $exeSha
        }
        notes = @(
            "toolchain_baselines holds verified pre-Wave-1 spike measurements on adais (blood 0.0.12).",
            ("Measured across {0} consecutive run(s) of marrow bench --mods {1} --nodes 10000 --ticks 1000 --json." -f $rawRuns.Count, $sp.mod_count),
            ("Top-level synthetic_pack_200, siphon_10k_soa, and trigram_1k record run {0} (median by siphon_10k_soa.avg_us_per_tick); trial_summary holds per-metric median and best." -f ($medianIdx + 1)),
            "fuse_incremental_ms, dll_bytes (per-pack fused DLL), and dispatch_200_mods_ns are not emitted by marrow bench and remain null."
        )
        toolchain_baselines = $toolchain
        synthetic_pack_200 = [ordered]@{
            status = $sp.status
            mod_count = $sp.mod_count
            asset_count = $sp.asset_count
            breakdown = $sp.breakdown
            max_dag_depth = $sp.max_dag_depth
            fuse_cold_ms = $sp.fuse_cold_ms
            fuse_incremental_ms = $null
            fuse_parse_us = $sp.fuse_parse_us
            fuse_solve_us = $sp.fuse_solve_us
            fuse_build_us = $sp.fuse_build_us
            fuse_codegen_us = $sp.fuse_codegen_us
            clot_bytes = $sp.clot_bytes
            clot_mmap_us = $sp.clot_mmap_us
            clot_mmap_warm_us = $sp.clot_mmap_warm_us
            clot_verify_header_us = $sp.clot_verify_header_us
            clot_verify_blake3_us = $sp.clot_verify_blake3_us
            dll_bytes = $null
            dispatch_200_mods_ns = $null
            cold_boot_us = $sp.cold_boot_us
            warm_boot_us = $sp.warm_boot_us
            asset_lookup_iters = $sp.asset_lookup_iters
            asset_lookup_hits = $sp.asset_lookup_hits
            asset_lookup_bytes = $sp.asset_lookup_bytes
            asset_lookup_ns = $sp.asset_lookup_ns
        }
        siphon_10k_soa = $primary.siphon_10k_soa
        trigram_1k = $primary.trigram_1k
        trial_summary = [ordered]@{
            sample_count = $rawRuns.Count
            primary_selection = "median_run_by_avg_us_per_tick"
            primary_run_index = $medianIdx + 1
            all_runs_parity_verified = $allParity
            median = $medianStats
            best = $bestStats
        }
        runs = $runList
    }
    Write-Utf8NoBom $outPath (($merged | ConvertTo-Json -Depth 16) + "`n")
}

# 5. Run marrow bench once compiled
if (-not $SkipMarrow -and $MarrowExe) {
    $runCount = [math]::Max(1, $BenchRuns)
    Write-Host "[5/5] Running marrow bench --mods $ModCount --nodes 10000 --ticks 1000 ($runCount run(s))..." -ForegroundColor Yellow
    $m200Out = Join-Path $ReceiptsDir "marrow_200mod.json"
    $benchArgs = @("bench", "--mods", "$ModCount", "--nodes", "10000", "--ticks", "1000", "--json")
    if (-not $SkipGen -and (Test-Path $SynthDir)) {
        $benchArgs += @("--pack-dir", $SynthDir)
    }
    $collected = @()
    $benchFailed = $false
    for ($r = 1; $r -le $runCount; $r++) {
        $jsonOut = (& $MarrowExe @benchArgs) -join "`n"
        if ($LASTEXITCODE -ne 0) {
            Write-Warning "marrow bench run $r exited with $LASTEXITCODE; leaving existing marrow_200mod.json untouched."
            $benchFailed = $true
            break
        }
        $collected += ($jsonOut | ConvertFrom-Json)
    }
    if (-not $benchFailed -and $collected.Count -gt 0) {
        $repoHead = (git -C $RepoRoot rev-parse HEAD 2>$null)
        if ($LASTEXITCODE -ne 0) { $repoHead = $null } else { $repoHead = "$repoHead".Trim() }
        # Refresh bundle_sizes.json with newly built marrow.dll / pack.clot sizes, then restore SHA-256 and merged marrow_200mod fields
        & $BunExe (Join-Path $BenchDir "extract_baselines.ts") --out $ReceiptsDir --preserve-marrow
        if ($LASTEXITCODE -ne 0) { throw "extract_baselines.ts failed ($LASTEXITCODE)" }
        Update-BundleHashes (Join-Path $ReceiptsDir "bundle_sizes.json") $RepoRoot $repoHead
        Merge-Marrow200Receipt $m200Out $collected $repoHead $MarrowExe $RepoRoot
    }
} else {
    Write-Host "[5/5] marrow.exe not yet built (or -SkipMarrow); keeping existing marrow_200mod.json." -ForegroundColor DarkGray
}

# 6. Print clean Markdown summary from JSON receipts
Write-Host ""
Write-Host "## Marrow Benchmark Summary" -ForegroundColor Green

function Read-Json($name) {
    $p = Join-Path $ReceiptsDir $name
    if (Test-Path $p) { return (Get-Content $p -Raw | ConvertFrom-Json) }
    return $null
}

function Fmt-MiB($bytes) {
    if ($null -eq $bytes) { return "-" }
    return ("{0:F2} MiB" -f ($bytes / 1048576.0))
}

function Fmt-KiB($bytes) {
    if ($null -eq $bytes) { return "-" }
    return ("{0:F1} KiB" -f ($bytes / 1024.0))
}

$prism = Read-Json "prism_startup.json"
if ($prism) {
    Write-Host ""
    Write-Host "### PrismLauncher Baselines (Real Instances, Read-Only)"
    Write-Host "| Instance | MC | Loader | Active JARs | Reported Mods | mods/ Size | Startup | Source |"
    Write-Host "|---|---|---|---:|---:|---:|---:|---|"
    foreach ($inst in $prism.instances) {
        if (-not $inst.present) { continue }
        $s = if ($null -ne $inst.startup.canonical_startup_s) { "{0:F2} s" -f $inst.startup.canonical_startup_s } else { "-" }
        $rm = if ($null -ne $inst.startup.reported_mod_count) { $inst.startup.reported_mod_count } else { "-" }
        Write-Host ("| {0} | {1} | {2} {3} | {4} | {5} | {6} | {7} | {8} |" -f `
            $inst.instance_name, $inst.minecraft_version, $inst.loader.name, $inst.loader.version, `
            $inst.mods.top_level_jar_count, $rm, (Fmt-MiB $inst.mods.top_level_jar_bytes), $s, $inst.startup.canonical_startup_source)
    }
}

$audit = Read-Json "legacy_tax_audit.json"
if ($audit) {
    Write-Host ""
    Write-Host "### Legacy JAR / Mixin / JSON Tax"
    Write-Host "| Instance | JARs (+JiJ) | Zip / Raw | .class | .json | Mixin Cfgs (Classes) |"
    Write-Host "|---|---:|---:|---:|---:|---:|"
    foreach ($a in $audit.audits) {
        if (-not $a.present) { continue }
        $t = $a.totals
        Write-Host ("| {0} | {1} (+{2}) | {3} / {4} | {5} | {6} | {7} ({8}) |" -f `
            $a.label, $t.active_jar_count, $t.nested_jars, (Fmt-MiB $t.jar_bytes), (Fmt-MiB $t.uncompressed_bytes), `
            $t.class_files, $t.json_files, $t.mixin_config_count, $t.mixin_class_count)
    }
}

$rtx = Read-Json "rtx5070ti_fps.json"
if ($rtx) {
    Write-Host ""
    Write-Host "### RTX 5070 Ti (adais, MC 1.21.1 NeoForge)"
    Write-Host "| Resolution (Actual GL) | RD | Pack | Bloodstream Avg (1% low) | Iris Avg (1% low) | Iris Load | Speedup |"
    Write-Host "|---|---:|---|---:|---:|---:|---:|"
    foreach ($cmp in $rtx.comparisons) {
        foreach ($row in $cmp.rows) {
            $bs = if ($null -ne $row.bloodstream_avg_fps) { "{0:F1} ({1:F1})" -f $row.bloodstream_avg_fps, $row.bloodstream_p1_low_fps } else { "-" }
            $ir = if ($null -ne $row.iris_avg_fps) { "{0:F1} ({1:F1})" -f $row.iris_avg_fps, $row.iris_p1_low_fps } else { "-" }
            $ld = if ($null -ne $row.iris_load_ms) { "{0:F0} ms" -f $row.iris_load_ms } else { "-" }
            $sp = if ($null -ne $row.speedup_vs_iris) { "{0:F2}x" -f $row.speedup_vs_iris } else { "-" }
            $act = if ($cmp.actual_gl_resolution_bs) { $cmp.actual_gl_resolution_bs } else { $cmp.actual_gl_resolution_iris }
            Write-Host ("| {0} ({1}) | {2} | {3} | {4} | {5} | {6} | {7} |" -f `
                $cmp.requested_resolution, $act, $cmp.render_distance, $row.pack_name, $bs, $ir, $ld, $sp)
        }
    }
}

$m4 = Read-Json "m4_air_fps.json"
if ($m4) {
    Write-Host ""
    Write-Host "### Apple M4 Air (air, MC 1.21.1 NeoForge)"
    Write-Host "| Suite | Pack / Scope | Bloodstream | Iris | Speedup / Note |"
    Write-Host "|---|---|---:|---:|---|"
    foreach ($r in $m4.cool_idle_1080p_4mod.rd12_static) {
        $ir = if ($null -ne $r.iris_avg_fps) { "{0:F1} FPS" -f $r.iris_avg_fps } else { "-" }
        $sp = if ($null -ne $r.speedup_vs_iris) { "{0:F2}x (recorded air run)" -f $r.speedup_vs_iris } else { "baseline (recorded air run)" }
        Write-Host ("| 1080p rd=12 cool-idle | {0} | {1:F1} FPS | {2} | {3} |" -f $r.pack_name, $r.bloodstream_avg_fps, $ir, $sp)
    }
    $s16 = $m4.cool_idle_1080p_4mod.rd16_sunset_pan
    Write-Host ("| 1080p rd=16 sunset pan | 4-mod pan | {0:F1} ({1:F1} 1% low) | {2:F1} ({3:F1} 1% low) | {4:F2}x avg / {5:F2}x 1% low |" -f $s16.bloodstream_avg_fps, $s16.bloodstream_p1_low_fps, $s16.iris_avg_fps, $s16.iris_p1_low_fps, $s16.speedup_vs_iris, $s16.p1_low_ratio_vs_iris)
    $s24 = $m4.cool_idle_1080p_4mod.rd24_sunset_pan
    Write-Host ("| 1080p rd=24 sunset pan | 4-mod pan | {0:F1} FPS | {1:F1} FPS | {2:F2}x |" -f $s24.bloodstream_avg_fps, $s24.iris_avg_fps, $s24.speedup_vs_iris)
    $t30 = $m4.retina_2560x1664_top30
    Write-Host ("| 2560x1664 rd=12 top-30 | Compatibility | {0}/30 | {1}/30 | Iris: {2} GL4.1, {3} ClosedFS, {4} SIGSEGV |" -f $t30.bloodstream_ok, $t30.iris_ok, $t30.iris_failure_breakdown.gl41_or_api_error, $t30.iris_failure_breakdown.closed_file_system_exception, $t30.iris_failure_breakdown.native_sigsegv_crash)
    Write-Host ("| 2560x1664 rd=12 top-30 | Paired 15 mean | {0:F2} FPS | {1:F2} FPS | {2:F2}x (14/15 faster; #09 Mellow {3:F2}x) |" -f $t30.paired_15_iris_ok_summary.bloodstream_avg_fps_mean, $t30.paired_15_iris_ok_summary.iris_avg_fps_mean, $t30.paired_15_iris_ok_summary.ratio_of_means, $t30.mellow_honesty_note.speedup_vs_iris)
}

$jbe = Read-Json "java_blockentity_10k.json"
$m200 = Read-Json "marrow_200mod.json"
if ($jbe) {
    Write-Host ""
    Write-Host "### 10,000-Node Factory Tick (200 warmup + 1,000 measured ticks)"
    Write-Host "| Implementation | Avg us/tick | p95 us | Alloc (total / per tick) | Nodes/sec | Status |"
    Write-Host "|---|---:|---:|---:|---:|---|"
    $hm = $jbe.modes.hashmap_blockentity
    $dr = $jbe.modes.direct_ref_oop
    Write-Host ("| Java HashMap<Long, BlockEntity> | {0:F2} | {1:F2} | {2} / {3:F1} B | {4:N0} | measured |" -f `
        $hm.avg_us_per_tick, $hm.p95_us, (Fmt-MiB $hm.bytes_allocated), $hm.bytes_allocated_per_tick, $hm.nodes_per_sec)
    Write-Host ("| Java Direct-Ref OOP (cached) | {0:F2} | {1:F2} | {2} / {3:F1} B | {4:N0} | measured |" -f `
        $dr.avg_us_per_tick, $dr.p95_us, (Fmt-MiB $dr.bytes_allocated), $dr.bytes_allocated_per_tick, $dr.nodes_per_sec)
    if ($m200 -and $m200.siphon_10k_soa.status -eq "measured") {
        $ss = $m200.siphon_10k_soa
        $st = if ($ss.parity_verified -eq $true) { "measured (parity ok)" } elseif ($ss.parity_verified -eq $false) { "measured (parity FAIL)" } else { "measured" }
        Write-Host ("| Marrow siphon SoA (Blood) | {0:F2} | {1:F2} | {2} B | {3:N0} | {4} |" -f `
            $ss.avg_us_per_tick, $ss.p95_us, $ss.bytes_allocated, $ss.nodes_per_sec, $st)
    } else {
        Write-Host "| Marrow siphon SoA (Blood) | - | - | - | - | pending_fuse |"
    }
}

$bun = Read-Json "bundle_sizes.json"
if ($bun) {
    Write-Host ""
    Write-Host "### Bundle Sizes (Disk Bytes)"
    Write-Host "| Artifact / Stack | Size | Status |"
    Write-Host "|---|---:|---|"
    if ($bun.loaders.fabric_0_19_3) {
        Write-Host ("| Fabric Loader 0.19.3 (runtime libs) | {0} | measured |" -f (Fmt-MiB $bun.loaders.fabric_0_19_3.runtime_libraries_bytes))
    }
    if ($bun.representative_stacks.fabric_26_1_2_loader_api_iris_sodium_bytes) {
        Write-Host ("| Fabric + Fabric API + Iris + Sodium (26.1.2) | {0} | measured |" -f (Fmt-MiB $bun.representative_stacks.fabric_26_1_2_loader_api_iris_sodium_bytes))
    }
    if ($bun.loaders.neoforge_21_1_250) {
        Write-Host ("| NeoForge 21.1.250 (libs + universal) | {0} | measured |" -f (Fmt-MiB $bun.loaders.neoforge_21_1_250.runtime_plus_universal_bytes))
    }
    if ($bun.representative_stacks.neoforge_21_1_250_loader_iris_sodium_bytes) {
        Write-Host ("| NeoForge + Iris + Sodium (1.21.1) | {0} | measured |" -f (Fmt-MiB $bun.representative_stacks.neoforge_21_1_250_loader_iris_sodium_bytes))
    }
    Write-Host ("| Top-30 Modrinth Shaders (raw zips) | {0} | measured |" -f (Fmt-MiB $bun.shader_packs_top30.modrinth_compressed_bytes))
    Write-Host ("| Bloodstream Top-30 (.blood zip) | {0} ({1:F0}x smaller) | measured |" -f `
        (Fmt-KiB $bun.shader_packs_top30.bloodstream_shaders_30_zip_bytes), $bun.shader_packs_top30.ratio_modrinth_zip_vs_bloodstream_zip)
    Write-Host ("| Marrow runtime core (dll + bridge + agent) | {0} | {1} |" -f `
        (Fmt-MiB $bun.marrow_artifacts.runtime_core_win_bytes), $(if ($bun.marrow_artifacts.runtime_core_win_bytes) { "measured" } else { "pending_build" }))
    Write-Host ("| Marrow CLI (marrow.exe) | {0} | {1} |" -f `
        (Fmt-MiB $bun.marrow_artifacts.marrow_exe.bytes), $bun.marrow_artifacts.marrow_exe.status)
    Write-Host ("| Marrow pack.clot | {0} | {1} |" -f `
        (Fmt-MiB $bun.marrow_artifacts.pack_clot.bytes), $bun.marrow_artifacts.pack_clot.status)
}