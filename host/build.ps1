$ErrorActionPreference = "Stop"
$HostDir = $PSScriptRoot
$BuildDir = Join-Path $HostDir "build"
$PrismRoot = if ($env:MARROW_PRISM_DIR) { $env:MARROW_PRISM_DIR } elseif ($env:APPDATA) { Join-Path $env:APPDATA "PrismLauncher" } else { "" }
$JdkBin = if ($PrismRoot) { Join-Path $PrismRoot "java\java-runtime-epsilon\bin" } else { "" }
if (-not $JdkBin -or -not (Test-Path (Join-Path $JdkBin "javac.exe"))) {
    if ($env:JAVA_HOME) { $JdkBin = Join-Path $env:JAVA_HOME "bin" } else { $JdkBin = "" }
}
$Javac = if ($JdkBin) { Join-Path $JdkBin "javac.exe" } else { "javac" }
$Java = if ($JdkBin) { Join-Path $JdkBin "java.exe" } else { "java" }
$Jar = if ($JdkBin) { Join-Path $JdkBin "jar.exe" } else { "jar" }

if (Test-Path $BuildDir) { Remove-Item -Recurse -Force $BuildDir }
$BridgeClasses = Join-Path $BuildDir "classes-bridge"
$AgentClasses = Join-Path $BuildDir "classes-agent"
$TestClasses = Join-Path $BuildDir "classes-test"
New-Item -ItemType Directory -Force -Path $BridgeClasses, (Join-Path $AgentClasses "META-INF"), $TestClasses | Out-Null

# 1. Compile marrow-bridge.jar (--release 8, java.base only)
$BridgeSrc = @(Get-ChildItem -Path (Join-Path $HostDir "bridge") -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName)
& $Javac --release 8 -Xlint:-options -d $BridgeClasses @BridgeSrc
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$BridgeJar = Join-Path $BuildDir "marrow-bridge.jar"
& $Jar --create --file $BridgeJar -C $BridgeClasses .
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 2. Compile marrow-agent.jar (--release 25, embeds META-INF/marrow-bridge.jar)
$AgentSrc = @(Get-ChildItem -Path (Join-Path $HostDir "agent") -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName)
& $Javac --release 25 -cp $BridgeJar -d $AgentClasses @AgentSrc
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Copy-Item $BridgeJar (Join-Path $AgentClasses "META-INF\marrow-bridge.jar")
$Manifest = Join-Path $BuildDir "MANIFEST.MF"
@(
    "Manifest-Version: 1.0"
    "Premain-Class: com.marrow.host.MarrowAgent"
    "Agent-Class: com.marrow.host.MarrowAgent"
    "Can-Retransform-Classes: true"
    "Can-Redefine-Classes: true"
    "Enable-Native-Access: ALL-UNNAMED"
    ""
) | Set-Content -Encoding Ascii $Manifest
$AgentJar = Join-Path $BuildDir "marrow-agent.jar"
& $Jar --create --file $AgentJar --manifest $Manifest -C $AgentClasses .
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 3. Compile & run HostSelfTest
$TestSrc = Join-Path $HostDir "test\com\marrow\host\HostSelfTest.java"
& $Javac --release 25 -cp "$BridgeJar;$AgentJar" -d $TestClasses $TestSrc
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 4. Informational LOC summary (excluding HostSelfTest.java)
$TotalLoc = 0
foreach ($f in ($BridgeSrc + $AgentSrc)) {
    $n = (Get-Content $f).Count
    $TotalLoc += $n
    Write-Output ("  {0,4}  {1}" -f $n, [IO.Path]::GetRelativePath($HostDir, $f))
}
Write-Output ("  ----")
Write-Output ("  {0,4}  TOTAL (informational)" -f $TotalLoc)

& $Java --enable-native-access=ALL-UNNAMED -ea -cp "$BridgeJar;$AgentJar;$TestClasses" com.marrow.host.HostSelfTest $BuildDir
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 5. Live -javaagent bootstrap classloader smoke test
$SmokeDir = Join-Path $BuildDir "smoke-game"
New-Item -ItemType Directory -Force -Path $SmokeDir | Out-Null
& $Java --enable-native-access=ALL-UNNAMED "-javaagent:$AgentJar" "-Dmarrow.gamedir=$SmokeDir" -cp $TestClasses com.marrow.host.HostSelfTest --agent-smoke
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output "[build] OK: $BridgeJar ($((Get-Item $BridgeJar).Length) B), $AgentJar ($((Get-Item $AgentJar).Length) B)"

# 6. Build and test unified multi-release host-core JARs
$BuildCore = Join-Path $HostDir "src\build-core.ps1"
& $BuildCore
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 7. Build and test bench-probe.jar when not already present
$BuildProbe = Join-Path $HostDir "probe\build.ps1"
$ProbeJar = Join-Path $BuildDir "bench-probe.jar"
if ((Test-Path $BuildProbe) -and -not (Test-Path $ProbeJar)) {
    & $BuildProbe
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

$CoreBridgeJar = Join-Path $BuildDir "marrow-bridge-core.jar"
$CoreAgentJar = Join-Path $BuildDir "marrow-agent-core.jar"
$Summary = "[build] OK (all): marrow-bridge.jar ($((Get-Item $BridgeJar).Length) B), marrow-agent.jar ($((Get-Item $AgentJar).Length) B), marrow-bridge-core.jar ($((Get-Item $CoreBridgeJar).Length) B), marrow-agent-core.jar ($((Get-Item $CoreAgentJar).Length) B)"
if (Test-Path $ProbeJar) {
    $Summary += ", bench-probe.jar ($((Get-Item $ProbeJar).Length) B)"
}
Write-Output $Summary
