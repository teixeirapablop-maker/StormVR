$ErrorActionPreference = "Stop"
$driverPath = (Resolve-Path $PSScriptRoot).Path
$steamRoots = @()
foreach ($key in @(
  "HKCU:\Software\Valve\Steam",
  "HKLM:\SOFTWARE\WOW6432Node\Valve\Steam",
  "HKLM:\SOFTWARE\Valve\Steam"
)) {
  try {
    $value = (Get-ItemProperty -Path $key -Name SteamPath -ErrorAction Stop).SteamPath
    if ($value) { $steamRoots += $value }
  } catch {}
}
$candidates = foreach ($root in ($steamRoots | Select-Object -Unique)) {
  Join-Path $root "steamapps\common\SteamVR\bin\win64\vrpathreg.exe"
  Join-Path $root "steamapps\common\SteamVR\bin\vrpathreg.exe"
}
$vrpathreg = $candidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $vrpathreg) { throw "SteamVR vrpathreg.exe não encontrado." }
& $vrpathreg removedriver $driverPath
if ($LASTEXITCODE -ne 0) { throw "Falha ao remover o driver StormVR do SteamVR." }
Write-Host "Driver StormVR removido do SteamVR." -ForegroundColor Green
