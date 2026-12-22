<#
.SYNOPSIS
    Reproducible end-to-end runner for the Marrow benchmark harness.

.DESCRIPTION
    1. Extracts read-only baselines from PrismLauncher + repo bench outputs into marrow/bench/receipts/.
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
    (Join-Path $RepoRoot "dist\marrow.exe"),
    (Join-Path $RepoRoot "marrow\dist\marrow.exe"),
    (Join-Path $RepoRoot "marrow\cli\build\marrow.exe"),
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
Write-Host "[2/5] Auditing legacy JAR/Mixin/JSON tax..." -ForegroundColor Yellow
$auditArgs = @((Join-Path $BenchDir "audit_mods_dir.ts"), "--out", (Join-Path $ReceiptsDir "legacy_tax_audit.json"))
if ($AllPrism) { $auditArgs += "--all-prism" }
& $BunExe @auditArgs
if ($LASTEXITCODE -ne 0) { throw "audit_mods_dir.ts failed ($LASTEXITCODE)" }

# 3. Java BlockEntity 10k baseline
if (-not $SkipJava) {
    if (-not $JavaExe) { throw "java.exe not found; pass -SkipJava to skip." }
    Write-Host "[3/5] Running JavaBlockEntityBench (10,000 nodes)..." -ForegroundColor Yellow
    & $JavaExe (Join-Path $BenchDir "JavaBlockEntityBench.java") `
        --nodes 10000 --warmup 200 --ticks 1000 `
        --out (Join-Path $ReceiptsDir "java_blockentity_10k.json")
    if ($LASTEXITCODE -ne 0) { throw "JavaBlockEntityBench.java failed ($LASTEXITCODE)" }
} else {
    Write-Host "[3/5] Skipping JavaBlockEntityBench (-SkipJava)." -ForegroundColor DarkGray
}

# 4. Generate synthetic 200-mod pack into temp dir
$SynthDir = Join-Path ([System.IO.Path]::GetTempPath()) "marrow-bench-$ModCount"
if (-not $SkipGen) {
    Write-Host "[4/5] Generating synthetic $ModCount-mod pack at $SynthDir..." -ForegroundColor Yellow
    & $BunExe (Join-Path $BenchDir "gen_200_mods.ts") --out $SynthDir --count $ModCount --clean
    if ($LASTEXITCODE -ne 0) { throw "gen_200_mods.ts failed ($LASTEXITCODE)" }
} else {
    Write-Host "[4/5] Skipping synthetic pack generation (-SkipGen)." -ForegroundColor DarkGray
}

# 5. Run marrow bench once compiled
if (-not $SkipMarrow -and $MarrowExe) {
    Write-Host "[5/5] Running marrow bench --mods $ModCount..." -ForegroundColor Yellow
    $m200Out = Join-Path $ReceiptsDir "marrow_200mod.json"
    & $MarrowExe bench --mods $ModCount --pack-dir $SynthDir --out $m200Out
    if ($LASTEXITCODE -ne 0) {
        Write-Warning "marrow bench exited with $LASTEXITCODE; leaving existing marrow_200mod.json untouched."
    } else {
        # Refresh bundle_sizes.json with newly built marrow.dll / pack.clot sizes
        & $BunExe (Join-Path $BenchDir "extract_baselines.ts") --out $ReceiptsDir --preserve-marrow
    }
} else {
    Write-Host "[5/5] marrow.exe not yet built (or -SkipMarrow); marrow_200mod.json stays status=pending_fuse." -ForegroundColor DarkGray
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
    if ($null -eq $bytes) { return "—" }
    return ("{0:F2} MiB" -f ($bytes / 1048576.0))
}

function Fmt-KiB($bytes) {
    if ($null -eq $bytes) { return "—" }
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
        $s = if ($null -ne $inst.startup.canonical_startup_s) { "{0:F2} s" -f $inst.startup.canonical_startup_s } else { "—" }
        $rm = if ($null -ne $inst.startup.reported_mod_count) { $inst.startup.reported_mod_count } else { "—" }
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
            $bs = if ($null -ne $row.bloodstream_avg_fps) { "{0:F1} ({1:F1})" -f $row.bloodstream_avg_fps, $row.bloodstream_p1_low_fps } else { "—" }
            $ir = if ($null -ne $row.iris_avg_fps) { "{0:F1} ({1:F1})" -f $row.iris_avg_fps, $row.iris_p1_low_fps } else { "—" }
            $ld = if ($null -ne $row.iris_load_ms) { "{0:F0} ms" -f $row.iris_load_ms } else { "—" }
            $sp = if ($null -ne $row.speedup_vs_iris) { "{0:F2}x" -f $row.speedup_vs_iris } else { "—" }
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
        Write-Host ("| Marrow siphon SoA (Blood) | {0:F2} | {1:F2} | {2} B | {3:N0} | measured |" -f `
            $ss.avg_us_per_tick, $ss.p95_us, $ss.bytes_allocated, $ss.nodes_per_sec)
    } else {
        Write-Host "| Marrow siphon SoA (Blood) | — | — | — | — | pending_fuse |"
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
    Write-Host ("| Marrow pack.clot | {0} | {1} |" -f `
        (Fmt-MiB $bun.marrow_artifacts.pack_clot.bytes), $bun.marrow_artifacts.pack_clot.status)
}