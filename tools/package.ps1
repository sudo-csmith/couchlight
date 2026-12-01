# Builds Couchlight Setup and packs the portable zip:
#   CouchlightSetup.exe, payload\couchlight.apk, payload\kodi\ (the player look and its keymap),
#   README.md, licenses\ (this project's license, third-party notices and .NET's notices).
# Releases are built only by .github/workflows/release.yml, which runs this on GitHub's machines.
# usage: tools/package.ps1 -Apk <couchlight.apk> [-Version 1.2.3] [-Out dist]
param(
    [Parameter(Mandatory)][string]$Apk,
    [string]$Version = "0.1.0",
    [string]$Out = "dist"
)
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
$stage = Join-Path ([IO.Path]::GetTempPath()) "couchlight-$Version"
if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }

dotnet publish (Join-Path $root "windows/src/Couchlight.Setup") -c Release "-p:Version=$Version" -o $stage
if ($LASTEXITCODE -ne 0) { throw "dotnet publish failed" }
Get-ChildItem $stage -Filter *.pdb | Remove-Item

$kodi = New-Item -ItemType Directory -Force (Join-Path $stage "payload/kodi/keymaps")
Copy-Item $Apk (Join-Path $stage "payload/couchlight.apk")
Copy-Item -Recurse (Join-Path $root "kodi/skin.estuary.couchlight") (Join-Path $stage "payload/kodi/")
Copy-Item (Join-Path $root "kodi/keymaps/couchlight.xml") $kodi

$licenses = New-Item -ItemType Directory -Force (Join-Path $stage "licenses")
Copy-Item (Join-Path $root "LICENSE") (Join-Path $licenses "LICENSE.txt")
Copy-Item (Join-Path $root "THIRD-PARTY-NOTICES.md") $licenses
$dotnet = Split-Path (Get-Command dotnet).Source -Parent
Copy-Item (Join-Path $dotnet "LICENSE.txt") (Join-Path $licenses "dotnet-LICENSE.txt")
Copy-Item (Join-Path $dotnet "ThirdPartyNotices.txt") (Join-Path $licenses "dotnet-THIRD-PARTY-NOTICES.txt")
Copy-Item (Join-Path $root "README.md") $stage

New-Item -ItemType Directory -Force $Out | Out-Null
$zip = Join-Path $Out "Couchlight-Setup-$Version.zip"
if (Test-Path $zip) { Remove-Item $zip }
Compress-Archive -Path (Join-Path $stage "*") -DestinationPath $zip
$hash = (Get-FileHash $zip -Algorithm SHA256).Hash.ToLowerInvariant()
Set-Content -Path "$zip.sha256" -Value "$hash  $(Split-Path $zip -Leaf)" -Encoding ascii -NoNewline
Remove-Item -Recurse -Force $stage
Write-Output "$zip  sha256 $hash"
