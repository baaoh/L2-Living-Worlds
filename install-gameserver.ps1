# Local fork install. Stop the server first. Puts into the pack:
#  - ..\build\GameServer.jar (the pack's own jar is kept once as libs\GameServer.jar.official)
#  - this fork's autopilot and gm-tools modules (your module.ini values are kept)
#  - the Alt+B buffer page with the Full buff buttons, and the GM Shop (gmshop\gen_gmshop.py: NPCs, multisells, board page)
# -Restore puts back the official jar, autopilot script and board pages (gm-tools and the GM Shop files stay; they need nothing from the jar).
param(
	[string]$Pack = 'M:\L2J-Offline-OneClick',
	[switch]$Restore
)
$ErrorActionPreference = 'Stop'
$running = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -match 'GameServer|LoginServer' }
if ($running) { throw 'The game or login server is running: stop the server first.' }
$dist = Join-Path $PSScriptRoot 'L2J_Mobius_CT_0_Interlude github\dist\game'
$game = Join-Path $Pack 'game'
$libs = Join-Path $Pack 'libs'
$live = Join-Path $libs 'GameServer.jar'
$official = Join-Path $libs 'GameServer.jar.official'
$boardPages = @('data\html\CommunityBoard\Custom\buffer\main.html', 'data\html\CommunityBoard\Custom\buffer\main2.html')

if ($Restore)
{
	Copy-Item -Force $official $live
	$m = Join-Path $game 'modules\autopilot'
	if (Test-Path "$m\AutopilotModule.java.official") { Copy-Item -Force "$m\AutopilotModule.java.official" "$m\scripts\AutopilotModule.java" }
	foreach ($page in $boardPages + 'data\html\CommunityBoard\Custom\merchant\main.html')
	{
		$p = Join-Path $game $page
		if (Test-Path "$p.official") { Copy-Item -Force "$p.official" $p }
	}
	Write-Host 'Restored the official GameServer.jar, autopilot module script and board pages.'
	return
}

# Keep the pack's jar the first time, and again whenever a Living Worlds update has replaced it with a newer one.
$built = Join-Path (Split-Path $PSScriptRoot) 'build\GameServer.jar'
$isOurs = (& "$Pack\jre\bin\jar.exe" tf $live) -contains 'org/l2jmobius/gameserver/livingpop/PilotTuning.class'
if (-not $isOurs) { Copy-Item -Force $live $official; Write-Host "Kept the official jar as $official" }
Copy-Item -Force $built $live

function Install-Module([string]$id, [string]$scriptName)
{
	$module = Join-Path $game "modules\$id"
	$src = Join-Path $dist "modules\$id"
	New-Item -ItemType Directory -Force "$module\config", "$module\scripts" | Out-Null
	$ini = Join-Path $module 'config\module.ini'
	# Your values (any Key = Value already set in the pack's module.ini) are carried over into the new file.
	$kept = @{}
	if (Test-Path $ini) { Get-Content $ini | Where-Object { $_ -match '^\s*([A-Za-z]\w*)\s*=\s*(.*)$' } | ForEach-Object { $kept[$Matches[1]] = $Matches[2].Trim() } }
	$script = Join-Path $module "scripts\$scriptName"
	$backup = Join-Path $module "$scriptName.official" # outside scripts\, where the server compiles every file
	if ((Test-Path $script) -and -not (Test-Path $backup)) { Copy-Item -Force $script $backup }
	Copy-Item -Force (Join-Path $src "scripts\$scriptName") $script
	Copy-Item -Force (Join-Path $src 'module.json') (Join-Path $module 'module.json')
	Copy-Item -Force (Join-Path $src 'config\module.ini') $ini
	$text = Get-Content -Raw $ini
	foreach ($key in $kept.Keys) { $text = $text -replace "(?m)^$key\s*=.*?(\r?)$", ("$key = " + $kept[$key].Replace('$', '$$') + '$1') }
	[IO.File]::WriteAllText($ini, $text)
}
Install-Module 'autopilot' 'AutopilotModule.java'
Install-Module 'gm-tools' 'GmToolsModule.java'

foreach ($page in $boardPages)
{
	$p = Join-Path $game $page
	if (-not (Test-Path "$p.official")) { Copy-Item -Force $p "$p.official" }
	Copy-Item -Force (Join-Path $dist $page) $p
}
& python -I (Join-Path $PSScriptRoot 'gmshop\gen_gmshop.py') $Pack | Select-Object -Last 3
if ($LASTEXITCODE -ne 0) { throw 'GM Shop generation failed' }
Write-Host "Installed the fork's GameServer.jar, autopilot and gm-tools modules, Alt+B buttons and GM Shop."
