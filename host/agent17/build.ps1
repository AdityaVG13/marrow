$ErrorActionPreference = "Stop"
$Agent17Dir = $PSScriptRoot
$HostDir = Split-Path -Parent $Agent17Dir
$BuildDir = Join-Path $Agent17Dir "build"

$PrismRoot = if ($env:MARROW_PRISM_DIR) { $env:MARROW_PRISM_DIR } elseif ($env:APPDATA) { Join-Path $env:APPDATA "PrismLauncher" } else { "" }
$JdkBin = if ($PrismRoot) { Join-Path $PrismRoot "java\java-runtime-epsilon\bin" } else { "" }
if (-not $JdkBin -or -not (Test-Path (Join-Path $JdkBin "javac.exe"))) {
    if ($env:JAVA_HOME) { $JdkBin = Join-Path $env:JAVA_HOME "bin" } else { $JdkBin = "" }
}
$Javac = if ($JdkBin) { Join-Path $JdkBin "javac.exe" } else { "javac" }
$Java = if ($JdkBin) { Join-Path $JdkBin "java.exe" } else { "java" }
$Jar = if ($JdkBin) { Join-Path $JdkBin "jar.exe" } else { "jar" }

$McJar = if ($env:MARROW_MC_1710_JAR) { $env:MARROW_MC_1710_JAR } elseif ($PrismRoot) {
    Join-Path $PrismRoot "libraries\com\mojang\minecraft\1.7.10\minecraft-1.7.10-client.jar"
} else { "" }
$LibsDir = if ($env:MARROW_PRISM_LIBS) { $env:MARROW_PRISM_LIBS } elseif ($PrismRoot) {
    Join-Path $PrismRoot "libraries"
} else { "" }

if (Test-Path $BuildDir) { Remove-Item -Recurse -Force $BuildDir }
$BridgeClasses = Join-Path $BuildDir "classes-bridge17"
$AgentClasses = Join-Path $BuildDir "classes-agent17"
$Test8Classes = Join-Path $BuildDir "classes-test8"
$Test25Classes = Join-Path $BuildDir "classes-test25"
New-Item -ItemType Directory -Force -Path $BridgeClasses, (Join-Path $AgentClasses "META-INF"), $Test8Classes, $Test25Classes | Out-Null

# 1. Compile marrow-bridge17.jar (--release 8, major 52, java.base only).
# Note: -Xlint:-options suppresses JDK 25's "source/target value 8 is obsolete" warning while enforcing all code lints.
$SharedBridge = Join-Path $HostDir "bridge\com\marrow\bridge\MarrowBridge.java"
$Bridge17Src = @(Get-ChildItem -Path (Join-Path $Agent17Dir "com\marrow\bridge") -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName)
& $Javac --release 8 -Xlint:all,-options -Werror -d $BridgeClasses $SharedBridge @Bridge17Src
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$BridgeJar = Join-Path $BuildDir "marrow-bridge17.jar"
& $Jar --create --file $BridgeJar -C $BridgeClasses .
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 2. Compile marrow-agent17.jar (--release 8, major 52, java.base + java.instrument only).
$Agent17Src = @(Get-ChildItem -Path (Join-Path $Agent17Dir "com\marrow\host17") -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName)
& $Javac --release 8 -Xlint:all,-options -Werror -cp $BridgeJar -d $AgentClasses @Agent17Src
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Copy-Item $BridgeJar (Join-Path $AgentClasses "META-INF\marrow-bridge17.jar")

$Manifest = Join-Path $BuildDir "MANIFEST.MF"
@(
    "Manifest-Version: 1.0"
    "Premain-Class: com.marrow.host17.MarrowAgent17"
    "Agent-Class: com.marrow.host17.MarrowAgent17"
    "Can-Retransform-Classes: true"
    "Can-Redefine-Classes: true"
    ""
) | Set-Content -Encoding Ascii $Manifest
$AgentJar = Join-Path $BuildDir "marrow-agent17.jar"
& $Jar --create --file $AgentJar --manifest $Manifest -C $AgentClasses .
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 3. Compile and run Host17SelfTest (--release 8).
$SelfTestSrc = Join-Path $Agent17Dir "test\com\marrow\host17\Host17SelfTest.java"
& $Javac --release 8 -Xlint:all,-options -Werror -cp "$BridgeJar;$AgentJar" -d $Test8Classes $SelfTestSrc
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$TestWork = Join-Path $BuildDir "test-work"
New-Item -ItemType Directory -Force -Path $TestWork | Out-Null
$McArg = if ($McJar -and (Test-Path $McJar)) { $McJar } else { "" }
& $Java -ea -cp "$BridgeJar;$AgentJar;$Test8Classes" com.marrow.host17.Host17SelfTest $TestWork $McArg
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 4. Live -javaagent bootstrap classloader smoke test.
$SmokeDir = Join-Path $BuildDir "smoke-game"
New-Item -ItemType Directory -Force -Path $SmokeDir | Out-Null
& $Java "-javaagent:$AgentJar" "-Dmarrow.gamedir=$SmokeDir" -cp $Test8Classes com.marrow.host17.Host17SelfTest --agent-smoke
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 5. Compile and run Java 25 ClassFile.verify() against real minecraft-1.7.10-client.jar.
$Verify25Src = Join-Path $Agent17Dir "test\com\marrow\host17\Host17Verify25.java"
& $Javac --release 25 -Xlint:all -Werror -cp "$BridgeJar;$AgentJar" -d $Test25Classes $Verify25Src
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $Java -ea -cp "$BridgeJar;$AgentJar;$Test25Classes" com.marrow.host17.Host17Verify25 $McJar $LibsDir $BridgeJar $AgentJar
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output "[build17] OK: $BridgeJar ($((Get-Item $BridgeJar).Length) B), $AgentJar ($((Get-Item $AgentJar).Length) B)"
