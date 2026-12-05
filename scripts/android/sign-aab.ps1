<#
.SYNOPSIS
  OWNER ONLY. Downloads the newest Xrero Office Android release AAB (unsigned), checks its SHA-256,
  signs it with YOUR upload key and writes XreroOffice-<version>-signed.aab for Play Console.

.DESCRIPTION
  Windows PowerShell 5.1. Run it in a normal PowerShell window (not PowerShell ISE: jarsigner must be able to
  ask for the password in the console).

  What it does, in order:
    1. finds jarsigner.exe / keytool.exe (the portable JDK under %USERPROFILE%\tools, or JAVA_HOME)
    2. finds the newest GitHub pre-release whose tag starts with "android-aab-" (or the -Tag you give)
    3. downloads its unsigned .aab and the .aab.sha256 file, and stops if the hash does not match
    4. runs jarsigner: jarsigner ASKS YOU for the keystore password itself. This script never reads,
       stores, prints or logs the password, and never puts it on a command line.
    5. checks the result with "jarsigner -verify" and prints the certificate SHA-256 fingerprint
       (compared with upload_cert_sha256.txt written by make-upload-key.ps1, when that file exists)
    6. leaves XreroOffice-<version>-signed.aab next to the download. Drag that file into Play Console.

  Run make-upload-key.ps1 once before the first use.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\scripts\android\sign-aab.ps1

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\scripts\android\sign-aab.ps1 -Tag android-aab-21.0-b2100001-r7
#>
[CmdletBinding()]
param(
    # GitHub repository that holds the release pre-releases
    [string]$Repo = 'xrero01/xrero-office-android',
    # A specific pre-release tag. Empty = the newest pre-release whose tag starts with "android-aab-"
    [string]$Tag = '',
    # Sign a local unsigned .aab instead of downloading one. Its "<file>.sha256" must sit next to it.
    [string]$AabPath = '',
    # Where downloads and the signed .aab go
    [string]$OutDir = (Join-Path $env:USERPROFILE 'Desktop\XreroOffice-Android-upload'),
    # Your upload keystore (made by make-upload-key.ps1)
    [string]$Keystore = (Join-Path $env:USERPROFILE 'XreroSecrets\android\xrero-office-upload.jks'),
    [string]$Alias = 'xrero-office-upload',
    # Folder that contains jarsigner.exe and keytool.exe. Empty = search automatically.
    [string]$JdkBin = '',
    # CI SELF-TEST ONLY (release.yml signs with a throw-away key generated inside the CI job).
    # The NAME of an environment variable that holds the throw-away keystore password; jarsigner reads it
    # through -storepass:env, so the value is never on a command line. The owner never uses this.
    [string]$CiStorePassEnv = ''
)

Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

function Write-Step([string]$text) { Write-Host ''; Write-Host "==> $text" -ForegroundColor Cyan }
function Stop-WithError([string]$text) { Write-Host ''; Write-Host "STOPPED: $text" -ForegroundColor Red; exit 1 }

# Runs a JDK tool and returns its output as one string, without letting PowerShell 5.1 turn the tool's
# stderr lines into terminating errors. Never used for the signing call itself (that one must keep the
# console so jarsigner can ask for the password).
function Invoke-Captured([string]$exe, [string[]]$arguments) {
    $old = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = (& $exe @arguments 2>&1 | ForEach-Object { "$_" }) -join "`n"
        $script:capturedExit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $old
    }
    return $out
}
$script:capturedExit = 0

# ---------------------------------------------------------------------------------------------- 1. JDK tools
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
    foreach ($c in $candidates) {
        if ((Test-Path (Join-Path $c 'jarsigner.exe')) -and (Test-Path (Join-Path $c 'keytool.exe'))) { return $c }
    }
    return $null
}

Write-Step 'Finding jarsigner and keytool'
$bin = Find-JdkBin $JdkBin
if (-not $bin) { Stop-WithError "jarsigner.exe was not found. Pass -JdkBin '<folder with jarsigner.exe>'." }
$jarsigner = Join-Path $bin 'jarsigner.exe'
$keytool = Join-Path $bin 'keytool.exe'
Write-Host "    $jarsigner"

if (-not (Test-Path $Keystore)) {
    Stop-WithError "Upload keystore not found: $Keystore`n         Run make-upload-key.ps1 once first (it creates the key and asks you for a new password)."
}

# ---------------------------------------------------------------------------------- 2. which release to sign
function Get-ReleaseList([string]$repo) {
    $uri = "https://api.github.com/repos/$repo/releases?per_page=50"
    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
        $headers = @{ 'User-Agent' = 'xrero-sign-aab'; 'Accept' = 'application/vnd.github+json' }
        # (PowerShell 5.1 writes a JSON array as ONE object; storing it first and returning it unrolls it)
        $list = Invoke-RestMethod -UseBasicParsing -Headers $headers -Uri $uri
        return $list
    } catch {
        Write-Host "    GitHub API without login failed ($($_.Exception.Message)); trying the gh command line." -ForegroundColor Yellow
        $gh = Get-Command gh -ErrorAction SilentlyContinue
        if (-not $gh) { throw 'Cannot list releases: no internet access to api.github.com and no gh command.' }
        $json = Invoke-Captured $gh.Source @('api', "repos/$repo/releases?per_page=50")
        if ($script:capturedExit -ne 0) { throw "gh api failed: $json" }
        $list = $json | ConvertFrom-Json
        return $list
    }
}

function Save-Asset($asset, [string]$dest) {
    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
        $wc = New-Object System.Net.WebClient
        $wc.Headers.Add('User-Agent', 'xrero-sign-aab')
        $wc.DownloadFile($asset.browser_download_url, $dest)
    } catch {
        Write-Host "    Direct download failed ($($_.Exception.Message)); trying the gh command line." -ForegroundColor Yellow
        $gh = Get-Command gh -ErrorAction SilentlyContinue
        if (-not $gh) { throw "Download failed: $($asset.browser_download_url)" }
        $msg = Invoke-Captured $gh.Source @('release', 'download', $script:releaseTag, '-R', $Repo, '-p', $asset.name, '-D', (Split-Path $dest), '--clobber')
        if ($script:capturedExit -ne 0) { throw "gh release download failed: $msg" }
    }
}

if (-not (Test-Path $OutDir)) { New-Item -ItemType Directory -Path $OutDir | Out-Null }

if ($AabPath) {
    Write-Step "Using the local file $AabPath"
    if (-not (Test-Path $AabPath)) { Stop-WithError "File not found: $AabPath" }
    $aab = (Resolve-Path $AabPath).Path
    $shaFile = "$aab.sha256"
    if (-not (Test-Path $shaFile)) { Stop-WithError "The hash file is missing: $shaFile" }
} else {
    Write-Step "Looking for the newest release AAB in $Repo"
    $releases = @(Get-ReleaseList $Repo)
    if ($Tag) {
        $rel = $releases | Where-Object { $_.tag_name -eq $Tag } | Select-Object -First 1
    } else {
        $rel = $releases | Where-Object { $_.tag_name -like 'android-aab-*' -and -not $_.draft } |
            Sort-Object { [datetime]$_.created_at } -Descending | Select-Object -First 1
    }
    if (-not $rel) { Stop-WithError 'No release with tag android-aab-* was found. Run the "release" workflow in GitHub Actions first.' }
    $script:releaseTag = $rel.tag_name
    $aabAsset = @($rel.assets | Where-Object { $_.name -like '*-unsigned.aab' }) | Select-Object -First 1
    if (-not $aabAsset) { Stop-WithError "Release $($rel.tag_name) has no *-unsigned.aab file." }
    $shaAsset = @($rel.assets | Where-Object { $_.name -eq ($aabAsset.name + '.sha256') }) | Select-Object -First 1
    if (-not $shaAsset) { Stop-WithError "Release $($rel.tag_name) has no $($aabAsset.name).sha256 file." }
    Write-Host "    release : $($rel.tag_name)  ($($rel.created_at))"
    Write-Host "    file    : $($aabAsset.name)  ($([math]::Round($aabAsset.size / 1MB, 1)) MB)"

    $aab = Join-Path $OutDir $aabAsset.name
    $shaFile = Join-Path $OutDir $shaAsset.name
    Write-Step 'Downloading'
    Save-Asset $shaAsset $shaFile
    Save-Asset $aabAsset $aab
}

# ------------------------------------------------------------------------------------------ 3. hash check
Write-Step 'Checking the SHA-256 of the download'
$expected = ((Get-Content -Path $shaFile -TotalCount 1) -split '\s+')[0].Trim().ToUpperInvariant()
if ($expected -notmatch '^[0-9A-F]{64}$') { Stop-WithError "The hash file does not hold a SHA-256 value: $shaFile" }
$actual = (Get-FileHash -Algorithm SHA256 -Path $aab).Hash.ToUpperInvariant()
Write-Host "    expected: $expected"
Write-Host "    actual  : $actual"
if ($expected -ne $actual) {
    Remove-Item -Force $aab
    Stop-WithError 'The file is damaged or was changed (hash mismatch). It was deleted. Run the script again.'
}
Write-Host '    OK: the file is exactly the one CI built.' -ForegroundColor Green

# The AAB from CI must still be unsigned (a second signature would make Play reject the upload).
$preCheck = Invoke-Captured $jarsigner @('-verify', $aab)
if ($preCheck -notmatch 'jar is unsigned') {
    Stop-WithError "This AAB already carries a signature, so it is not the unsigned CI build:`n$preCheck"
}

# ------------------------------------------------------------------------------------------------- 4. sign
$name = Split-Path $aab -Leaf
$version = $name -replace '^XreroOffice-', '' -replace '-unsigned\.aab$', ''
if ($version -eq $name) { $version = [IO.Path]::GetFileNameWithoutExtension($name) }
$signed = Join-Path (Split-Path $aab) ("XreroOffice-$version-signed.aab")
if (Test-Path $signed) { Remove-Item -Force $signed }

Write-Step 'Signing with your upload key'
Write-Host "    keystore: $Keystore"
Write-Host "    alias   : $Alias"
if (-not $CiStorePassEnv) {
    Write-Host '    jarsigner will now ask: "Enter Passphrase for keystore:". Type your upload-key password and press Enter.' -ForegroundColor Yellow
    Write-Host '    (Nothing is shown while you type. This script never sees the password.)' -ForegroundColor Yellow
    & $jarsigner -keystore $Keystore -sigalg SHA256withRSA -digestalg SHA-256 -signedjar $signed $aab $Alias
} else {
    & $jarsigner -keystore $Keystore -storepass:env $CiStorePassEnv -sigalg SHA256withRSA -digestalg SHA-256 -signedjar $signed $aab $Alias
}
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $signed)) {
    if (Test-Path $signed) { Remove-Item -Force $signed }
    Stop-WithError 'jarsigner did not sign the file (wrong password, or wrong alias). Nothing was written.'
}

# ----------------------------------------------------------------------------------------------- 5. verify
Write-Step 'Verifying the signed AAB (jarsigner -verify)'
$verify = Invoke-Captured $jarsigner @('-verify', '-verbose:summary', '-certs', $signed)
$verifyCode = $script:capturedExit
if ($verifyCode -ne 0 -or $verify -notmatch 'jar verified') {
    Write-Host $verify
    Stop-WithError 'jarsigner -verify did not report "jar verified".'
}
Write-Host '    jar verified.' -ForegroundColor Green

$certText = Invoke-Captured $keytool @('-printcert', '-jarfile', $signed)
$fingerprint = ''
foreach ($line in ($certText -split "`r?`n")) {
    if ($line -match '^\s*SHA256:\s*([0-9A-Fa-f:]{95})') { $fingerprint = $Matches[1].ToUpperInvariant(); break }
}
if (-not $fingerprint) { Write-Host $certText; Stop-WithError 'Could not read the certificate SHA-256 from the signed AAB.' }
Write-Host "    certificate SHA-256: $fingerprint"

$knownFile = Join-Path (Split-Path $Keystore) 'upload_cert_sha256.txt'
if (Test-Path $knownFile) {
    $known = ((Get-Content -Path $knownFile -TotalCount 1) -replace '\s', '').ToUpperInvariant()
    if ($known -and $known -ne $fingerprint) {
        Remove-Item -Force $signed
        Stop-WithError "The signature is not from the upload key recorded in $knownFile. The signed file was deleted."
    }
    Write-Host '    matches upload_cert_sha256.txt (your upload key).' -ForegroundColor Green
}

# ----------------------------------------------------------------------------------------------- 6. done
$signedHash = (Get-FileHash -Algorithm SHA256 -Path $signed).Hash
Write-Host ''
Write-Host '============================================================================' -ForegroundColor Green
Write-Host ' READY FOR PLAY CONSOLE' -ForegroundColor Green
Write-Host "   file   : $signed"
Write-Host "   size   : $([math]::Round((Get-Item $signed).Length / 1MB, 1)) MB"
Write-Host "   SHA-256: $signedHash"
Write-Host "   upload certificate SHA-256: $fingerprint"
Write-Host ' Drag this file into Play Console > Test and release > Closed testing > Create new release.'
Write-Host '============================================================================' -ForegroundColor Green
exit 0
