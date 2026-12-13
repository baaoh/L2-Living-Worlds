# Local fork install: puts ..\build\GameServer.jar and this fork's autopilot module into the pack. Stop the server first.
# The pack's own jar is kept once as GameServer.jar.official (restore it with -Restore). Your ZoneLevelBonus is kept.
param(
	[string]$Pack = 'M:\L2J-Offline-OneClick',
	[switch]$Restore
)
$ErrorActionPreference = 'Stop'
$running = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -match 'GameServer|LoginServer' }
if ($running) { throw 'The game or login server is running: stop the server first.' }
$libs = Join-Path $Pack 'libs'
$live = Join-Path $libs 'GameServer.jar'
$official = Join-Path $libs 'GameServer.jar.official'
if ($Restore)
{
	Copy-Item -Force $official $live
	$m = Join-Path $Pack 'game\modules\autopilot'
	if (Test-Path "$m\AutopilotModule.java.official") { Copy-Item -Force "$m\AutopilotModule.java.official" "$m\scripts\AutopilotModule.java" }
	Write-Host 'Restored the official GameServer.jar and autopilot module script.'
	return
}
# Keep the pack's jar the first time, and again whenever a Living Worlds update has replaced it with a newer one.
$built = Join-Path (Split-Path $PSScriptRoot) 'build\GameServer.jar'
$isOurs = (& "$Pack\jre\bin\jar.exe" tf $live) -contains 'org/l2jmobius/gameserver/livingpop/PilotTuning.class'
if (-not $isOurs) { Copy-Item -Force $live $official; Write-Host "Kept the official jar as $official" }
Copy-Item -Force $built $live

$module = Join-Path $Pack 'game\modules\autopilot'
$ini = Join-Path $module 'config\module.ini'
# Your values (any Key = Value already set in the pack's module.ini) are carried over into the new file.
$kept = @{}
if (Test-Path $ini) { Get-Content $ini | Where-Object { $_ -match '^\s*([A-Za-z]\w*)\s*=\s*(.*)$' } | ForEach-Object { $kept[$Matches[1]] = $Matches[2].Trim() } }
$script = Join-Path $module 'scripts\AutopilotModule.java'
$backup = Join-Path $module 'AutopilotModule.java.official' # outside scripts\, where the server compiles every file
if (-not $isOurs) { Copy-Item -Force $script $backup }
$src = Join-Path $PSScriptRoot 'L2J_Mobius_CT_0_Interlude github\dist\game\modules\autopilot'
Copy-Item -Force (Join-Path $src 'scripts\AutopilotModule.java') (Join-Path $module 'scripts\AutopilotModule.java')
Copy-Item -Force (Join-Path $src 'config\module.ini') $ini
$text = Get-Content -Raw $ini
foreach ($key in $kept.Keys) { $text = $text -replace "(?m)^$key\s*=.*?(\r?)$", ("$key = " + $kept[$key].Replace('$', '$$') + '$1') }
[IO.File]::WriteAllText($ini, $text)
Write-Host "Installed the fork's GameServer.jar and autopilot module."
Get-Content $ini | Where-Object { $_ -match '^ZoneLevelBonus' } | ForEach-Object { Write-Host "  $_" }
