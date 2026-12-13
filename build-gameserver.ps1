# Local fork build: compiles GameServer.jar with the pack's bundled JDK 25 (no Ant needed), the same way build.xml does.
# Output: ..\build\GameServer.jar (outside the repo). Install it with install-gameserver.ps1.
param(
	[string]$Jdk = 'M:\L2J-Offline-OneClick\jre'
)
$ErrorActionPreference = 'Stop'
$src = Join-Path $PSScriptRoot 'L2J_Mobius_CT_0_Interlude github'
$out = Join-Path (Split-Path $PSScriptRoot) 'build'
$bin = Join-Path $out 'bin'
if (Test-Path $bin) { Remove-Item -Recurse -Force $bin }
New-Item -ItemType Directory -Force $bin | Out-Null

$libs = Get-ChildItem (Join-Path $src 'dist\libs') -Filter *.jar | Where-Object { $_.Name -notlike '*-sources.jar' }
$cp = ($libs.FullName) -join ';'
$list = Join-Path $out 'sources.txt'
Get-ChildItem (Join-Path $src 'java') -Recurse -Filter *.java | ForEach-Object { '"' + ($_.FullName -replace '\\', '/') + '"' } | Set-Content -Encoding ascii $list

& "$Jdk\bin\javac.exe" -proc:none -nowarn -encoding UTF-8 --release 25 -g:lines,vars,source -cp $cp -d $bin "@$list"
if ($LASTEXITCODE -ne 0) { throw "javac failed ($LASTEXITCODE)" }

# The jar takes every class but the login server's and the login-only tools, as build.xml does.
$stage = Join-Path $out 'stage'
if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }
Copy-Item -Recurse $bin $stage
Remove-Item -Recurse -Force (Join-Path $stage 'org\l2jmobius\loginserver') -ErrorAction SilentlyContinue
Get-ChildItem (Join-Path $stage 'org\l2jmobius\tools') -ErrorAction SilentlyContinue |
	Where-Object { $_.Name -match '^(AccountManager|DatabaseInstaller|GameServerRegister)' } | Remove-Item -Recurse -Force

$commit = (git -c safe.directory=* -C $PSScriptRoot rev-parse --short HEAD)
$manifest = Join-Path $out 'MANIFEST.MF'
@(
	'Build-By: local fork'
	"Build-Date: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')"
	"Build-Commit: $commit"
	'Implementation-URL: http://www.l2jmobius.org/'
	('Class-Path: ' + (($libs | ForEach-Object { '../libs/' + $_.Name }) -join ' '))
	'Main-Class: org.l2jmobius.gameserver.GameServer'
	''
) | Set-Content -Encoding ascii $manifest

$jar = Join-Path $out 'GameServer.jar'
if (Test-Path $jar) { Remove-Item -Force $jar }
& "$Jdk\bin\jar.exe" --create --file $jar --manifest $manifest -C $stage .
if ($LASTEXITCODE -ne 0) { throw "jar failed ($LASTEXITCODE)" }
Remove-Item -Recurse -Force $stage
Write-Host "Built $jar from $commit"
