<#
.SYNOPSIS
  OWNER ONLY, ONCE. Creates the Xrero Office Android UPLOAD key on this PC.

.DESCRIPTION
  Windows PowerShell 5.1. Run it in a normal PowerShell window (not PowerShell ISE).

  - Runs keytool from the portable JDK (%USERPROFILE%\tools\jdk17 or JAVA_HOME): RSA 4096, 30 years,
    alias "xrero-office-upload", PKCS12 keystore.
  - keytool itself ASKS YOU for a new password (twice) and once more to export the public certificate.
    This script never reads, stores, prints or logs the password and never puts it on a command line.
  - The keystore goes OUTSIDE every git folder: %USERPROFILE%\XreroSecrets\android\xrero-office-upload.jks
  - Writes the PUBLIC certificate (upload_cert.pem) and its SHA-256 (upload_cert_sha256.txt) next to it.
    Those two are not secret. sign-aab.ps1 uses upload_cert_sha256.txt to check every signature.
  - Never overwrites an existing keystore (a lost or replaced upload key needs a Google support reset).
  - Nothing is sent anywhere: no GitHub secret, no upload. The key stays on this PC.

  After it finishes: back up the .jks file AND the password in two places (for example a USB stick and your
  password manager). Google keeps the real app-signing key (Play App Signing); this is only the upload key.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\scripts\android\make-upload-key.ps1
#>
[CmdletBinding()]
param(
    [string]$Dir = (Join-Path $env:USERPROFILE 'XreroSecrets\android'),
    [string]$Alias = 'xrero-office-upload',
    [string]$JdkBin = ''
)

Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'

function Write-Step([string]$text) { Write-Host ''; Write-Host "==> $text" -ForegroundColor Cyan }
function Stop-WithError([string]$text) { Write-Host ''; Write-Host "STOPPED: $text" -ForegroundColor Red; exit 1 }

function Find-JdkBin([string]$preferred) {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($preferred) { $candidates.Add($preferred) }
    if ($env:JAVA_HOME) { $candidates.Add((Join-Path $env:JAVA_HOME 'bin')) }
    $tools = Join-Path $env:USERPROFILE 'tools'
    $candidates.Add((Join-Path $tools 'jdk17\bin'))
    if (Test-Path $tools) {
        Get-ChildItem -Path $tools -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending |
            ForEach-Object { $candidates.Add((Join-Path $_.FullName 'bin')) }
    }
    foreach ($c in $candidates) { if (Test-Path (Join-Path $c 'keytool.exe')) { return $c } }
    return $null
}

function Get-CertSha256([string]$pemPath) {
    $text = [IO.File]::ReadAllText($pemPath)
    $b64 = ($text -replace '-----(BEGIN|END) CERTIFICATE-----', '') -replace '\s', ''
    $der = [Convert]::FromBase64String($b64)
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $hash = $sha.ComputeHash($der) } finally { $sha.Dispose() }
    return (($hash | ForEach-Object { $_.ToString('X2') }) -join ':')
}

Write-Step 'Finding keytool'
$bin = Find-JdkBin $JdkBin
if (-not $bin) { Stop-WithError "keytool.exe was not found. Pass -JdkBin '<folder with keytool.exe>'." }
$keytool = Join-Path $bin 'keytool.exe'
Write-Host "    $keytool"

$ks = Join-Path $Dir 'xrero-office-upload.jks'
$pem = Join-Path $Dir 'upload_cert.pem'
$fpFile = Join-Path $Dir 'upload_cert_sha256.txt'

# The keystore must never land inside a git working tree (it could be committed and pushed by mistake).
$probe = $Dir
while ($probe) {
    if (Test-Path (Join-Path $probe '.git')) { Stop-WithError "$Dir is inside a git folder ($probe). Choose a folder outside any repository." }
    $parent = Split-Path $probe -Parent
    if ($parent -eq $probe) { break }
    $probe = $parent
}

if (Test-Path $ks) {
    Write-Host ''
    Write-Host "An upload keystore already exists: $ks" -ForegroundColor Yellow
    Write-Host 'It was NOT changed. (Replacing an upload key needs a Google support request, so this script never does it.)' -ForegroundColor Yellow
    if (Test-Path $fpFile) { Write-Host "Its certificate SHA-256: $((Get-Content -Path $fpFile -TotalCount 1).Trim())" }
    Write-Host 'Next step: sign-aab.ps1'
    exit 0
}

if (-not (Test-Path $Dir)) { New-Item -ItemType Directory -Path $Dir | Out-Null }

Write-Step 'Creating the upload key'
Write-Host '    keytool will ask: "Enter keystore password:" and then "Re-enter new password:".' -ForegroundColor Yellow
Write-Host '    Choose a NEW strong password (at least 12 characters). Nothing is shown while you type.' -ForegroundColor Yellow
Write-Host '    Write it into your password manager now: without it the key cannot be used.' -ForegroundColor Yellow
& $keytool -genkeypair -v -storetype PKCS12 -keystore $ks -alias $Alias -keyalg RSA -keysize 4096 -validity 10950 `
    -dname 'CN=Xrero Office Upload Key, O=Xrero Technologies, C=AE'
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $ks)) {
    if (Test-Path $ks) { Remove-Item -Force $ks }
    Stop-WithError 'keytool did not create the keystore. Nothing was kept. Run the script again.'
}

Write-Step 'Exporting the PUBLIC upload certificate'
Write-Host '    keytool asks for the same password once more ("Enter keystore password:").' -ForegroundColor Yellow
& $keytool -exportcert -rfc -keystore $ks -alias $Alias -file $pem
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $pem)) {
    Stop-WithError "The key was created ($ks) but the certificate export failed. Run: `"$keytool`" -exportcert -rfc -keystore `"$ks`" -alias $Alias -file `"$pem`""
}
$fp = Get-CertSha256 $pem
Set-Content -Path $fpFile -Value $fp -Encoding ASCII

Write-Host ''
Write-Host '============================================================================' -ForegroundColor Green
Write-Host ' UPLOAD KEY CREATED' -ForegroundColor Green
Write-Host "   keystore (SECRET, keep it private): $ks"
Write-Host "   alias                              : $Alias"
Write-Host "   public certificate                 : $pem"
Write-Host "   certificate SHA-256 (public)       : $fp"
Write-Host ''
Write-Host ' NOW: copy the .jks file to a USB stick, and keep the password in your password manager.'
Write-Host ' Next step: sign-aab.ps1'
Write-Host '============================================================================' -ForegroundColor Green
exit 0
