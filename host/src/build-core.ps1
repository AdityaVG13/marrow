$ErrorActionPreference = "Stop"

$SrcDir = $PSScriptRoot
$HostDir = Split-Path -Parent $SrcDir
$RepoRoot = Split-Path -Parent $HostDir
$BuildDir = Join-Path $HostDir "build"

function Test-Jdk25Bin([string]$BinDir) {
    if (-not $BinDir) { return $false }
    $javac = Join-Path $BinDir "javac.exe"
    $jar = Join-Path $BinDir "jar.exe"
    $java = Join-Path $BinDir "java.exe"
    if (-not ((Test-Path $javac) -and (Test-Path $jar) -and (Test-Path $java))) { return $false }
    $ver = (& $javac -version 2>&1 | Out-String)
    return ($ver -match 'javac\s+2[5-9]([.+\s-]|$)')
}

function Find-Jdk25Bin {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($env:MARROW_JDK25_HOME) { $candidates.Add((Join-Path $env:MARROW_JDK25_HOME "bin")) }
    if ($env:JAVA_HOME) { $candidates.Add((Join-Path $env:JAVA_HOME "bin")) }
    $prismRoot = if ($env:MARROW_PRISM_DIR) { $env:MARROW_PRISM_DIR } elseif ($env:APPDATA) { Join-Path $env:APPDATA "PrismLauncher" } else { "" }
    if ($prismRoot) {
        $candidates.Add((Join-Path $prismRoot "java\java-runtime-epsilon\bin"))
    }
    foreach ($base in @($env:ProgramFiles, $env:LOCALAPPDATA)) {
        if (-not $base) { continue }
        foreach ($vendor in @("Eclipse Adoptium", "Microsoft", "Java", "Zulu", "BellSoft", "Programs\Eclipse Adoptium", "Programs\Microsoft")) {
            $dir = Join-Path $base $vendor
            if (Test-Path $dir) {
                Get-ChildItem -Path $dir -Directory -Filter "jdk-25*" -ErrorAction SilentlyContinue | ForEach-Object {
                    $candidates.Add((Join-Path $_.FullName "bin"))
                }
            }
        }
    }
    foreach ($c in $candidates) {
        if (Test-Jdk25Bin $c) { return $c }
    }
    $pathJavac = Get-Command javac -ErrorAction SilentlyContinue
    if ($pathJavac) {
        $bin = Split-Path -Parent $pathJavac.Source
        if (Test-Jdk25Bin $bin) { return $bin }
    }
    throw "JDK 25 not found. Set MARROW_JDK25_HOME or JAVA_HOME to a JDK 25 installation."
}

function Find-Java8Exe {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($env:MARROW_JAVA8_HOME) { $candidates.Add((Join-Path $env:MARROW_JAVA8_HOME "bin\java.exe")) }
    if ($env:JAVA8_HOME) { $candidates.Add((Join-Path $env:JAVA8_HOME "bin\java.exe")) }
    $prismRoot = if ($env:MARROW_PRISM_DIR) { $env:MARROW_PRISM_DIR } elseif ($env:APPDATA) { Join-Path $env:APPDATA "PrismLauncher" } else { "" }
    if ($prismRoot) {
        $candidates.Add((Join-Path $prismRoot "java\jre-legacy\bin\java.exe"))
        $candidates.Add((Join-Path $prismRoot "java\java-runtime-alpha\bin\java.exe"))
    }
    foreach ($tmpBase in @($env:TEMP, $(if ($env:LOCALAPPDATA) { Join-Path $env:LOCALAPPDATA "Temp" } else { "" }))) {
        if (-not $tmpBase) { continue }
        $ocTmp = Join-Path $tmpBase "opencode"
        if (Test-Path $ocTmp) {
            Get-ChildItem -Path $ocTmp -Directory -Filter "jre8*" -ErrorAction SilentlyContinue | ForEach-Object {
                $candidates.Add((Join-Path $_.FullName "bin\java.exe"))
                Get-ChildItem -Path $_.FullName -Directory -Filter "jre1.8*" -ErrorAction SilentlyContinue | ForEach-Object {
                    $candidates.Add((Join-Path $_.FullName "bin\java.exe"))
                }
            }
        }
    }
    foreach ($base in @($env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:LOCALAPPDATA)) {
        if (-not $base) { continue }
        foreach ($vendor in @("Eclipse Adoptium", "Java", "Zulu", "BellSoft", "Amazon Corretto")) {
            $dir = Join-Path $base $vendor
            if (Test-Path $dir) {
                Get-ChildItem -Path $dir -Directory -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '^(jdk|jre)-?(1\.)?8' } | ForEach-Object {
                    $candidates.Add((Join-Path $_.FullName "bin\java.exe"))
                }
            }
        }
    }
    foreach ($c in $candidates) {
        if ($c -and (Test-Path $c)) {
            $ver = (& $c -version 2>&1 | Out-String)
            if ($ver -match 'version\s+"1\.8\.') { return $c }
        }
    }
    return $null
}

function Find-BloodExe([string]$Root) {
    if ($env:MARROW_BLOOD -and (Test-Path -Path $env:MARROW_BLOOD -PathType Leaf)) {
        return $env:MARROW_BLOOD
    }
    $roots = New-Object System.Collections.Generic.List[string]
    if ($Root) {
        $roots.Add($Root)
        $dotGit = Join-Path $Root ".git"
        if (Test-Path -Path $dotGit -PathType Leaf) {
            $line = ([IO.File]::ReadAllText($dotGit, [Text.Encoding]::UTF8)).Trim()
            if ($line.StartsWith("gitdir:")) {
                $rawGitDir = $line.Substring(7).Trim()
                $gitDir = [IO.Path]::GetFullPath([IO.Path]::Combine($Root, $rawGitDir))
                $commonFile = Join-Path $gitDir "commondir"
                if (Test-Path -Path $commonFile -PathType Leaf) {
                    $rel = ([IO.File]::ReadAllText($commonFile, [Text.Encoding]::UTF8)).Trim()
                    $commonDir = [IO.Path]::GetFullPath([IO.Path]::Combine($gitDir, $rel))
                    $parent = Split-Path -Parent $commonDir
                    if ($parent) { $roots.Add($parent) }
                }
            }
        }
    }
    foreach ($r in $roots) {
        foreach ($rel in @(".toolchain\blood-win\bin\blood.exe", ".toolchain\blood\blood", ".toolchain\blood\bin\blood")) {
            $c = Join-Path $r $rel
            if (Test-Path -Path $c -PathType Leaf) { return $c }
        }
    }
    $pathBlood = Get-Command blood -ErrorAction SilentlyContinue
    if ($pathBlood -and $pathBlood.Source -and (Test-Path -Path $pathBlood.Source -PathType Leaf)) {
        return $pathBlood.Source
    }
    return $null
}

Push-Location -LiteralPath $RepoRoot
try {
    $Jdk25Bin = Find-Jdk25Bin
    $Javac = Join-Path $Jdk25Bin "javac.exe"
    $Java = Join-Path $Jdk25Bin "java.exe"
    $Jar = Join-Path $Jdk25Bin "jar.exe"
    Write-Output "[build-core] JDK 25: $Jdk25Bin"

    # Static hygiene gate (zero LOC golf cap).
    $AllSrc = @(Get-ChildItem -Path $SrcDir -Recurse -File)
    foreach ($f in $AllSrc) {
        $raw = [IO.File]::ReadAllText($f.FullName, [Text.Encoding]::UTF8)
        if ($raw.IndexOf([char]0x2014) -ge 0) {
            throw "Hygiene failure: U+2014 em dash found in $($f.FullName)"
        }
        if ($f.Extension -eq ".java") {
            if ($raw -match 'catch\s*\(\s*Throwable\s+\w+\s*\)\s*\{\s*\}') {
                throw "Hygiene failure: empty catch (Throwable) block in $($f.FullName)"
            }
            if ($raw -match '[A-Za-z]:\\Users\\') {
                throw "Hygiene failure: hardcoded user path in $($f.FullName)"
            }
        }
        if ($f.Name -eq "build-core.ps1" -or $f.Name -eq "build-core.sh") {
            if ($raw.IndexOf("`r") -ge 0) {
                throw "Hygiene failure: CRLF line ending found in $($f.FullName)"
            }
        }
    }

    # Clean only core artifacts so legacy host/build outputs remain untouched.
    $BridgeClasses = Join-Path $BuildDir "core-classes-bridge"
    $AgentClasses = Join-Path $BuildDir "core-classes-agent"
    $Agent25Classes = Join-Path $AgentClasses "META-INF\versions\25"
    $TestClasses = Join-Path $BuildDir "core-classes-test"
    $BridgeJar = Join-Path $BuildDir "marrow-bridge-core.jar"
    $AgentJar = Join-Path $BuildDir "marrow-agent-core.jar"
    $Manifest = Join-Path $BuildDir "core-MANIFEST.MF"

    foreach ($p in @($BridgeClasses, $AgentClasses, $TestClasses, $BridgeJar, $AgentJar, $Manifest)) {
        if (Test-Path $p) { Remove-Item -Recurse -Force $p }
    }
    New-Item -ItemType Directory -Force -Path $BridgeClasses, $Agent25Classes, $TestClasses | Out-Null

    # 1. Compile marrow-bridge-core.jar (--release 8, java.base only).
    $BridgeSrc = @(Get-ChildItem -Path (Join-Path $SrcDir "bridge") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    & $Javac --release 8 -Xlint:all,-options -Werror -d $BridgeClasses @BridgeSrc
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $Jar --create --file $BridgeJar -C $BridgeClasses .
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $Jar --validate --file $BridgeJar
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # 2. Compile base hostcore classes (--release 8).
    $Main8Src = @(Get-ChildItem -Path (Join-Path $SrcDir "main\java") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    & $Javac --release 8 -Xlint:all,-options -Werror -cp $BridgeJar -d $AgentClasses @Main8Src
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # 3. Compile Java 25 FFM overlay into META-INF/versions/25 (--release 25).
    $Main25Src = @(Get-ChildItem -Path (Join-Path $SrcDir "main\java25") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    & $Javac --release 25 -Xlint:all -Werror -cp "$BridgeJar;$AgentClasses" -d $Agent25Classes @Main25Src
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # 4. Package multi-release marrow-agent-core.jar and validate it.
    Copy-Item $BridgeJar (Join-Path $AgentClasses "META-INF\marrow-bridge-core.jar")
    $ManifestText = @(
        "Manifest-Version: 1.0",
        "Multi-Release: true",
        "Premain-Class: com.marrow.hostcore.HostCoreAgent",
        "Agent-Class: com.marrow.hostcore.HostCoreAgent",
        "Main-Class: com.marrow.hostcore.HostCoreAgent",
        "Boot-Class-Path: marrow-bridge-core.jar",
        "Class-Path: marrow-bridge-core.jar",
        "Enable-Native-Access: ALL-UNNAMED",
        "",
        ""
    ) -join "`n"
    [IO.File]::WriteAllText($Manifest, $ManifestText, (New-Object Text.ASCIIEncoding))
    & $Jar --create --file $AgentJar --manifest $Manifest -C $AgentClasses .
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $Jar --validate --file $AgentJar
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # 5. Compile all 41 hostcore test suites (--release 8).
    $TestSrc = @(Get-ChildItem -Path (Join-Path $SrcDir "test") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    & $Javac --release 8 -Xlint:all,-options -Werror -cp "$BridgeJar;$AgentJar" -d $TestClasses @TestSrc
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $Suites = @(
        "com.marrow.hostcore.HostCoreRingTest",
        "com.marrow.hostcore.SymbolTableTest",
        "com.marrow.hostcore.PatcherV2Test",
        "com.marrow.hostcore.McptLowererTest",
        "com.marrow.hostcore.EventAndComponentTest",
        "com.marrow.hostcore.McComponentSerializersTest",
        "com.marrow.hostcore.ProxyHelpersTest",
        "com.marrow.hostcore.ProxyFactoryTest",
        "com.marrow.hostcore.ProxyEntityFactoryTest",
        "com.marrow.hostcore.InputDpiSyncTest",
        "com.marrow.hostcore.VesselAotRuntimeTest",
        "com.marrow.hostcore.VesselRuntimeTest",
        "com.marrow.hostcore.VesselPatchHooksTest",
        "com.marrow.hostcore.VesselConfigBridgeTest",
        "com.marrow.hostcore.VesselChunkIoTest",
        "com.marrow.hostcore.VesselStartupAccelTest",
        "com.marrow.hostcore.VesselCullBridgeTest",
        "com.marrow.hostcore.VesselHudCacheBridgeTest",
        "com.marrow.hostcore.VesselSimIoBridgeTest",
        "com.marrow.hostcore.VesselMmdl2ExporterTest",
        "com.marrow.hostcore.VesselChunkRenderDriverTest",
        "com.marrow.hostcore.VesselPerfBenchTest",
        "com.marrow.hostcore.VesselServerAccelTest",
        "com.marrow.hostcore.VesselLightSimTest",
        "com.marrow.hostcore.VesselSuiteTest",
        "com.marrow.hostcore.VirtualPackV2Test",
        "com.marrow.hostcore.CreativeTabBridgeTest",
        "com.marrow.hostcore.VanillaJeiTransferBridgeTest",
        "com.marrow.hostcore.VanillaPortBusBridgeTest",
        "com.marrow.hostcore.VanillaRegistryCatalogTest",
        "com.marrow.hostcore.ShaderGbufferBridgeTest",
        "com.marrow.hostcore.ShaderShadowPassDriverTest",
        "com.marrow.hostcore.NativeShaderBridgeTest",
        "com.marrow.hostcore.MinecraftAdapter17Test",
        "com.marrow.hostcore.MinecraftAdapter21Test",
        "com.marrow.hostcore.MinecraftAdapter26Test",
        "com.marrow.hostcore.HostWorldActionsTest",
        "com.marrow.hostcore.HostCoreRuntimeTest",
        "com.marrow.hostcore.HostCoreIntegrationTest",
        "com.marrow.hostcore.HostCoreLifecycleStressTest",
        "com.marrow.hostcore.CrossLangWireTest"
    )

    $Registered = New-Object 'System.Collections.Generic.HashSet[string]'
    foreach ($suite in $Suites) { [void]$Registered.Add($suite) }
    $Unregistered = New-Object System.Collections.Generic.List[string]
    $HostcoreTestDir = Join-Path $SrcDir "test\com\marrow\hostcore"
    if (Test-Path $HostcoreTestDir) {
        Get-ChildItem -Path $HostcoreTestDir -File -Filter "*Test.java" | Sort-Object Name | ForEach-Object {
            $raw = [IO.File]::ReadAllText($_.FullName, [Text.Encoding]::UTF8)
            if ($raw -match '\bpublic\s+static\s+void\s+main\s*\(') {
                $cls = "com.marrow.hostcore." + $_.BaseName
                if (-not $Registered.Contains($cls)) {
                    $Unregistered.Add($_.Name)
                }
            }
        }
    }
    if ($Unregistered.Count -gt 0) {
        Write-Output ("[build-core] unregistered *Test.java: " + ($Unregistered -join ", "))
    }

    $BloodExe = Find-BloodExe $RepoRoot
    $CrossArgs = @("--repo", $RepoRoot)
    if ($BloodExe) {
        Write-Output "[build-core] Blood: $BloodExe (CrossLangWireTest --require-real)"
        $CrossArgs = @("--require-real", "--repo", $RepoRoot, "--blood", $BloodExe)
    } else {
        Write-Output "[build-core] Blood not found; CrossLangWireTest will skip Blood dump"
    }

    # 6. Run all 41 test suites on JDK 25 (default FFM) plus forced JNI checks and --self-test.
    $TestCp = "$BridgeJar;$AgentJar;$TestClasses"
    foreach ($suite in $Suites) {
        if ($suite -eq "com.marrow.hostcore.CrossLangWireTest") {
            & $Java --enable-native-access=ALL-UNNAMED -ea -cp $TestCp $suite @CrossArgs
        } else {
            & $Java --enable-native-access=ALL-UNNAMED -ea -cp $TestCp $suite
        }
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    foreach ($suite in @("com.marrow.hostcore.HostCoreRingTest", "com.marrow.hostcore.HostCoreIntegrationTest", "com.marrow.hostcore.HostCoreLifecycleStressTest")) {
        & $Java --enable-native-access=ALL-UNNAMED -ea "-Dmarrow.backend=jni" -cp $TestCp $suite
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    & $Java --enable-native-access=ALL-UNNAMED -jar $AgentJar --self-test
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # 7. Run all 41 test suites and --self-test on JRE 8 if available.
    $Java8 = Find-Java8Exe
    if ($Java8) {
        Write-Output "[build-core] JRE 8: $Java8"
        foreach ($suite in $Suites) {
            if ($suite -eq "com.marrow.hostcore.CrossLangWireTest") {
                & $Java8 -ea -cp $TestCp $suite @CrossArgs
            } else {
                & $Java8 -ea -cp $TestCp $suite
            }
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        }
        & $Java8 -jar $AgentJar --self-test
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    } elseif ($env:MARROW_REQUIRE_JAVA8 -eq "1") {
        throw "JRE 8 required (MARROW_REQUIRE_JAVA8=1) but not found. Set MARROW_JAVA8_HOME."
    } else {
        Write-Output "[build-core] JRE 8 not found; skipping Java 8 runtime tests (set MARROW_JAVA8_HOME to enable)."
    }

    $agentBytes = (Get-Item $AgentJar).Length
    $bridgeBytes = (Get-Item $BridgeJar).Length
    Write-Output "[build-core] OK: $BridgeJar ($bridgeBytes B), $AgentJar ($agentBytes B)"
} finally {
    Pop-Location
}
