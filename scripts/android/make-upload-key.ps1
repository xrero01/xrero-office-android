<#
.SYNOPSIS
  OWNER ONLY, ONCE. Creates the Xrero Office Android UPLOAD key on this PC and prints its fingerprints.

.DESCRIPTION
  Windows PowerShell 5.1. Run it yourself in a normal PowerShell window (not PowerShell ISE, not through any
  automation): keytool must be able to ask YOU for the password in the console.

  What it does:
    1. Finds keytool.exe of the portable JDK 17: %USERPROFILE%\tools\jdk17\bin\keytool.exe
       (on this PC: C:\Users\Moustafa\tools\jdk17\bin\keytool.exe), else JAVA_HOME, else -JdkBin.
    2. Creates a NEW upload keystore OUTSIDE every git folder (it refuses a folder inside a repository):
         %USERPROFILE%\XreroSecrets\android\xrero-office-upload.jks
       RSA 4096, valid 30 years, alias "xrero-office-upload", PKCS12. sign-aab.ps1 uses the same path and alias.
    3. keytool ITSELF asks you for a new password (twice), and once more to export the public certificate.
       This script never reads, stores, prints or logs the password and never puts it on a command line.
    4. Writes next to the keystore the PUBLIC certificate (upload_cert.pem), its SHA-256 (upload_cert_sha256.txt,
       read by sign-aab.ps1) and both fingerprints (upload_cert_fingerprints.txt). These three files are not secret.
    5. Prints the certificate's SHA-1 and SHA-256 fingerprints and reminds you to make TWO OFFLINE BACKUPS.

  It never overwrites an existing keystore (a lost or replaced upload key needs a Google support request), never
  sends anything anywhere (no upload, no GitHub secret) and never touches Play Console.
  Google keeps the real app-signing key (Play App Signing). This is only the key you upload with.

.PARAMETER Dir
  Folder for the keystore. Default %USERPROFILE%\XreroSecrets\android (not synced by OneDrive by default).
.PARAMETER DryRun
  Checks everything (keytool, folder, git, OneDrive) and prints the keytool commands, but creates nothing.
.PARAMETER PrintFingerprints
  Prints SHA-1 and SHA-256 of an existing PUBLIC certificate file (.pem), for example upload_cert.pem. No password.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\scripts\android\make-upload-key.ps1
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\scripts\android\make-upload-key.ps1 -DryRun
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\scripts\android\make-upload-key.ps1 -PrintFingerprints "$env:USERPROFILE\XreroSecrets\android\upload_cert.pem"
#>
[CmdletBinding()]
param(
    [string]$Dir = (Join-Path $env:USERPROFILE 'XreroSecrets\android'),
    [string]$Alias = 'xrero-office-upload',
    [string]$JdkBin = '',
    [switch]$DryRun,
    [string]$PrintFingerprints = ''
)

Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'

function Write-Step([string]$text) { Write-Host ''; Write-Host "==> $text" -ForegroundColor Cyan }
function Stop-WithError([string]$text) { Write-Host ''; Write-Host "STOPPED: $text" -ForegroundColor Red; exit 1 }

function Find-JdkBin([string]$preferred) {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($preferred) { $candidates.Add($preferred) }
    $candidates.Add((Join-Path $env:USERPROFILE 'tools\jdk17\bin'))
    if ($env:JAVA_HOME) { $candidates.Add((Join-Path $env:JAVA_HOME 'bin')) }
    $tools = Join-Path $env:USERPROFILE 'tools'
    if (Test-Path $tools) {
        Get-ChildItem -Path $tools -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending |
            ForEach-Object { $candidates.Add((Join-Path $_.FullName 'bin')) }
    }
    foreach ($c in $candidates) { if (Test-Path (Join-Path $c 'keytool.exe')) { return $c } }
    return $null
}

# SHA-1 and SHA-256 of a PEM certificate (the DER bytes between the BEGIN/END lines), as AA:BB:... like keytool.
function Get-CertFingerprints([string]$pemPath) {
    $text = [IO.File]::ReadAllText($pemPath)
    $m = [regex]::Match($text, '-----BEGIN CERTIFICATE-----(.+?)-----END CERTIFICATE-----', 'Singleline')
    if (-not $m.Success) { throw "No certificate found in $pemPath" }
    $der = [Convert]::FromBase64String(($m.Groups[1].Value -replace '\s', ''))
    $result = @{}
    foreach ($name in @('SHA1', 'SHA256')) {
        if ($name -eq 'SHA1') { $alg = [Security.Cryptography.SHA1]::Create() } else { $alg = [Security.Cryptography.SHA256]::Create() }
        try { $hash = $alg.ComputeHash($der) } finally { $alg.Dispose() }
        $result[$name] = (($hash | ForEach-Object { $_.ToString('X2') }) -join ':')
    }
    return $result
}

function Show-Fingerprints([hashtable]$fp) {
    Write-Host "   SHA-1  : $($fp['SHA1'])"
    Write-Host "   SHA-256: $($fp['SHA256'])"
}

function Show-BackupReminder([string]$ks) {
    Write-Host ''
    Write-Host ' NOW MAKE TWO OFFLINE BACKUPS (without them a lost PC means a Google support reset):' -ForegroundColor Yellow
    Write-Host "   1. Copy $ks to a USB stick and keep the stick somewhere safe (not with the PC)." -ForegroundColor Yellow
    Write-Host '   2. Copy it to a second offline place (a second USB stick or an external disk).' -ForegroundColor Yellow
    Write-Host '   3. Keep the password in your password manager AND written on paper with backup 1 or 2.' -ForegroundColor Yellow
    Write-Host '   Never e-mail the .jks file, never put it in a git folder, never send it or the password to anyone.' -ForegroundColor Yellow
}

# ------------------------------------------------------------------------------------- fingerprints only
if ($PrintFingerprints) {
    if (-not (Test-Path $PrintFingerprints)) { Stop-WithError "File not found: $PrintFingerprints" }
    Write-Step "Fingerprints of $PrintFingerprints (public certificate)"
    Show-Fingerprints (Get-CertFingerprints $PrintFingerprints)
    exit 0
}

# ------------------------------------------------------------------------------------- safety checks
Write-Step 'Checking where this runs'
if ($Host.Name -match 'ISE') { Stop-WithError 'Run it in a normal PowerShell window, not PowerShell ISE (keytool must ask for the password in the console).' }
if ([Console]::IsInputRedirected -and -not $DryRun) {
    Stop-WithError 'The keyboard input is redirected. Run this script yourself in a PowerShell window so that only you type the password.'
}
if ([Console]::IsInputRedirected) { Write-Host '    (dry run: input is redirected; a real run would stop here)' } else { Write-Host '    OK: interactive console' }

Write-Step 'Finding keytool'
$bin = Find-JdkBin $JdkBin
if (-not $bin) { Stop-WithError "keytool.exe was not found. Expected $env:USERPROFILE\tools\jdk17\bin\keytool.exe, or pass -JdkBin '<folder with keytool.exe>'." }
$keytool = Join-Path $bin 'keytool.exe'
Write-Host "    $keytool"

$Dir = [IO.Path]::GetFullPath($Dir)
$ks = Join-Path $Dir 'xrero-office-upload.jks'
$pem = Join-Path $Dir 'upload_cert.pem'
$fpFile = Join-Path $Dir 'upload_cert_sha256.txt'
$fpBoth = Join-Path $Dir 'upload_cert_fingerprints.txt'

Write-Step "Checking the folder $Dir"
# The keystore must never land inside a git working tree (it could be committed and pushed by mistake).
$probe = $Dir
while ($probe) {
    if (Test-Path (Join-Path $probe '.git')) { Stop-WithError "$Dir is inside a git folder ($probe). Choose a folder outside any repository with -Dir." }
    $parent = Split-Path $probe -Parent
    if (-not $parent -or $parent -eq $probe) { break }
    $probe = $parent
}
$synced = @($env:OneDrive, $env:OneDriveConsumer, $env:OneDriveCommercial) | Where-Object { $_ }
foreach ($s in $synced) {
    if ($Dir.StartsWith([IO.Path]::GetFullPath($s), [StringComparison]::OrdinalIgnoreCase)) {
        Write-Host "    WARNING: $Dir is inside OneDrive ($s): the key would be copied to the cloud." -ForegroundColor Yellow
        Write-Host '    Stop now (Ctrl+C) and pass -Dir with a local folder, unless you want that.' -ForegroundColor Yellow
    }
}
Write-Host '    OK: not inside a git folder'

if (Test-Path $ks) {
    Write-Host ''
    Write-Host "An upload keystore already exists: $ks" -ForegroundColor Yellow
    Write-Host 'It was NOT changed. (Replacing an upload key needs a Google support request, so this script never does it.)' -ForegroundColor Yellow
    if (Test-Path $pem) {
        Write-Host 'Its certificate:'
        Show-Fingerprints (Get-CertFingerprints $pem)
    }
    Write-Host 'Next step: sign-aab.ps1'
    exit 0
}

$genArgs = @('-genkeypair', '-v', '-storetype', 'PKCS12', '-keystore', $ks, '-alias', $Alias, '-keyalg', 'RSA',
             '-keysize', '4096', '-validity', '10950', '-dname', 'CN=Xrero Office Upload Key, O=Xrero Technologies, C=AE')
$expArgs = @('-exportcert', '-rfc', '-keystore', $ks, '-alias', $Alias, '-file', $pem)

if ($DryRun) {
    Write-Step 'DRY RUN: nothing was created. These are the two commands the real run uses (no password in them):'
    Write-Host "    `"$keytool`" $($genArgs -join ' ')"
    Write-Host "    `"$keytool`" $($expArgs -join ' ')"
    exit 0
}

if (-not (Test-Path $Dir)) { New-Item -ItemType Directory -Path $Dir | Out-Null }

Write-Step 'Creating the upload key'
Write-Host '    keytool will ask: "Enter keystore password:" and then "Re-enter new password:".' -ForegroundColor Yellow
Write-Host '    Choose a NEW strong password (at least 12 characters). Nothing is shown while you type.' -ForegroundColor Yellow
Write-Host '    Write it into your password manager now: without it the key cannot be used.' -ForegroundColor Yellow
& $keytool @genArgs
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $ks)) {
    if (Test-Path $ks) { Remove-Item -Force $ks }
    Stop-WithError 'keytool did not create the keystore. Nothing was kept. Run the script again.'
}

Write-Step 'Exporting the PUBLIC upload certificate'
Write-Host '    keytool asks for the same password once more ("Enter keystore password:").' -ForegroundColor Yellow
& $keytool @expArgs
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $pem)) {
    Stop-WithError "The key was created ($ks) but the certificate export failed. Run: `"$keytool`" $($expArgs -join ' ')"
}
$fp = Get-CertFingerprints $pem
Set-Content -Path $fpFile -Value $fp['SHA256'] -Encoding ASCII
Set-Content -Path $fpBoth -Value @("SHA-1:   $($fp['SHA1'])", "SHA-256: $($fp['SHA256'])") -Encoding ASCII

Write-Host ''
Write-Host '============================================================================' -ForegroundColor Green
Write-Host ' UPLOAD KEY CREATED' -ForegroundColor Green
Write-Host "   keystore (SECRET, keep it private): $ks"
Write-Host "   alias                              : $Alias"
Write-Host "   public certificate                 : $pem"
Write-Host '   certificate fingerprints (public, safe to share):'
Show-Fingerprints $fp
Write-Host "   (also saved in $fpBoth)"
Show-BackupReminder $ks
Write-Host ''
Write-Host ' Next step: sign-aab.ps1 (signs the release file with this key).'
Write-Host '============================================================================' -ForegroundColor Green
exit 0
