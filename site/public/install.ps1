$ErrorActionPreference = "Stop"

$binDir = Join-Path $env:USERPROFILE ".local\bin"
$dest = Join-Path $binDir "marrow.exe"
New-Item -ItemType Directory -Force $binDir | Out-Null

$blood = Get-Command blood -ErrorAction SilentlyContinue
if (-not $blood) {
  Write-Error "The Blood compiler was not found on PATH. Install Blood first, then re-run this installer."
  exit 1
}

$tmp = Join-Path ([IO.Path]::GetTempPath()) ("marrow-install-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
$db = Join-Path $tmp "db"
$repo = Join-Path $tmp "marrow"
New-Item -ItemType Directory -Force $tmp | Out-Null

try {
  Write-Host "Cloning https://github.com/Hona/marrow.git..."
  & git clone --quiet --depth 1 https://github.com/Hona/marrow.git $repo
  if ($LASTEXITCODE -ne 0) { throw "git clone failed" }

  Write-Host "Building marrow..."
  Push-Location $repo
  try {
    & $blood.Source --no-color --db $db build cli.main --opt=2 -o $dest
    if ($LASTEXITCODE -ne 0) { throw "blood build failed" }
  } finally {
    Pop-Location
  }

  $userPath = [Environment]::GetEnvironmentVariable("Path", "User")
  $entries = @()
  if ($userPath) { $entries = $userPath -split ';' | Where-Object { $_ } }
  if (-not ($entries | Where-Object { $_.TrimEnd('\') -ieq $binDir.TrimEnd('\') })) {
    $nextPath = if ($userPath) { "$binDir;$userPath" } else { $binDir }
    [Environment]::SetEnvironmentVariable("Path", $nextPath, "User")
    $env:Path = "$binDir;$env:Path"
    Write-Host "Added $binDir to your user PATH."
  } elseif (-not (($env:Path -split ';') | Where-Object { $_.TrimEnd('\') -ieq $binDir.TrimEnd('\') })) {
    $env:Path = "$binDir;$env:Path"
  }

  $ver = (& $dest --version 2>&1).Trim()
  Write-Host "Installed $ver -> $dest"
  Write-Host "Run 'marrow doctor' to verify your environment."
} finally {
  Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $tmp
}