@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
set "PATH=%CD%\release\launcher\node;%PATH%"
node -v 2>nul | findstr /b "v24." >nul
if not errorlevel 1 goto ready
echo Downloading and verifying Node.js 24 for this project...
powershell.exe -NoProfile -Command "$ErrorActionPreference='Stop'; $url='https://nodejs.org/dist/latest-v24.x'; $dir='release/launcher'; $tmp=Join-Path $dir ([guid]::NewGuid().ToString()); New-Item -ItemType Directory -Force $tmp | Out-Null; $arch=if ($env:PROCESSOR_ARCHITECTURE -eq 'ARM64') {'arm64'} else {'x64'}; $sums=(Invoke-WebRequest -UseBasicParsing ($url+'/SHASUMS256.txt')).Content; if ($sums -is [byte[]]) {$sums=[Text.Encoding]::UTF8.GetString($sums)}; if ($sums -notmatch ('(?m)^([a-f0-9]{64})  (node-v24\.[0-9]+\.[0-9]+-win-'+$arch+'\.zip)\s*$')) {throw 'Node archive not found'}; $hash=$Matches[1]; $file=$Matches[2]; $zip=Join-Path $tmp $file; Invoke-WebRequest -UseBasicParsing ($url+'/'+$file) -OutFile $zip; if ((Get-FileHash $zip).Hash -ne $hash) {throw 'Invalid checksum'}; Expand-Archive $zip $tmp; Move-Item (Join-Path $tmp $file.Replace('.zip','')) ($dir+'/node'); Remove-Item -LiteralPath $zip"
if errorlevel 1 goto failed
:ready
node tools\launcher\start.mjs %*
if not errorlevel 1 exit /b 0
:failed
echo Check the launcher window, network and Node.js 24.
pause
