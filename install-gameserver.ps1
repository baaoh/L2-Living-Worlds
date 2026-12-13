# Local fork install: puts ..\build\GameServer.jar and this fork's autopilot module into the pack. Stop the server first.
# The pack's own jar is kept once as GameServer.jar.official (restore it with -Restore). Your ZoneLevelBonus is kept.
param(
	[string]$Pack = 'M:\L2J-Offline-OneClick',
	[switch]$Restore
)
$ErrorActionPreference = 'Stop'
if (Get-Process java -ErrorAction SilentlyContinue) { throw 'A java process is running: stop the server first.' }
$libs = Join-Path $Pack 'libs'
$live = Join-Path $libs 'GameServer.jar'
$official = Join-Path $libs 'GameServer.jar.official'
if ($Restore)
{
	Copy-Item -Force $official $live
	$m = Join-Path $Pack 'game\modules\autopilot\scripts\AutopilotModule.java'
	if (Test-Path "$m.official") { Copy-Item -Force "$m.official" $m }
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
$bonus = $null
if (Test-Path $ini) { $m = Select-String -Path $ini -Pattern '^\s*ZoneLevelBonus\s*=\s*(\d+)' | Select-Object -First 1; if ($m) { $bonus = $m.Matches[0].Groups[1].Value } }
$script = Join-Path $module 'scripts\AutopilotModule.java'
if (-not $isOurs) { Copy-Item -Force $script "$script.official" }
$src = Join-Path $PSScriptRoot 'L2J_Mobius_CT_0_Interlude github\dist\game\modules\autopilot'
Copy-Item -Force (Join-Path $src 'scripts\AutopilotModule.java') (Join-Path $module 'scripts\AutopilotModule.java')
Copy-Item -Force (Join-Path $src 'config\module.ini') $ini
if ($bonus) { [IO.File]::WriteAllText($ini, ((Get-Content -Raw $ini) -replace '(?m)^ZoneLevelBonus = \d+', "ZoneLevelBonus = $bonus")) }
Write-Host "Installed the fork's GameServer.jar and autopilot module (ZoneLevelBonus = $(if ($bonus) { $bonus } else { 0 }))."
