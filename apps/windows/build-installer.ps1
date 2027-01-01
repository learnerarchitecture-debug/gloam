#requires -Version 5.1
<#
.SYNOPSIS
    Build and code-sign the Gloam Windows browser shell and package it with
    Inno Setup.

.DESCRIPTION
    1. Exports/syncs the Windows .ico from brand/logo/exports.
    2. Runs `cargo build --release --offline -p gloam-windows`
       (produces Gloam.exe with embedded icon + version metadata).
    3. Code-signs Gloam.exe with a Gloam code-signing certificate. When no
       certificate exists yet, a self-signed code-signing certificate is
       created in Cert:\CurrentUser\My and exported (public .cer + password-
       protected .pfx backup) to %LOCALAPPDATA%\GloamSigning. A self-signed
       certificate validates on this PC once trusted (-TrustCertificate) but
       is NOT a public CA certificate, so Windows SmartScreen reputation is
       not established on other PCs.
    4. Compiles apps/windows/installer/gloam.iss with Inno Setup 6, signing
       the setup and uninstaller with the same certificate.
    5. Output: apps/windows/installer/out/GloamSetup-<Version>.exe

    Gloam: The quiet browser. Built for architecture.
    Developed by Ayush Gupta (c) 2026 Ayush Gupta

.EXAMPLE
    .\build-installer.ps1
    .\build-installer.ps1 -Version 1.4.0 -SkipBuild
    .\build-installer.ps1 -TrustCertificate
    .\build-installer.ps1 -SkipSign
#>
[CmdletBinding()]
param(
    [string]$Version = "1.4.0",
    [string]$Build = "0",
    [switch]$SkipBuild,
    [switch]$SkipSign,
    # Thumbprint of a code-signing certificate in Cert:\CurrentUser\My.
    # Defaults to $env:GLOAM_SIGN_THUMBPRINT, then to the newest self-signed
    # "CN=Gloam Code Signing, O=Ayush Gupta, C=IN" certificate, creating one
    # if none exists.
    [string]$CertThumbprint = $env:GLOAM_SIGN_THUMBPRINT,
    [string]$CertSubject = "CN=Gloam Code Signing, O=Ayush Gupta, C=IN",
    # Import the exported self-signed .cer into CurrentUser Root and
    # TrustedPublisher so signatures validate locally on this PC.
    [switch]$TrustCertificate
)

$ErrorActionPreference = "Stop"

$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$installerDir = Join-Path $PSScriptRoot "installer"
$exePath = Join-Path $root "target\release\Gloam.exe"
$icoSrc = Join-Path $root "brand\logo\exports\gloam.ico"
$icoDst = Join-Path $root "apps\windows\shell\resources\gloam.ico"
$certDir = Join-Path $env:LOCALAPPDATA "GloamSigning"
$cerPath = Join-Path $certDir "gloam-codesign.cer"
$pfxPath = Join-Path $certDir "gloam-codesign.pfx"

# --- Locate Inno Setup -------------------------------------------------------
$isccCandidates = @(
    $env:ISCC_EXE,
    (Join-Path $env:LOCALAPPDATA "Programs\Inno Setup 6\ISCC.exe"),
    (Join-Path ${env:ProgramFiles(x86)} "Inno Setup 6\ISCC.exe"),
    (Join-Path $env:ProgramFiles "Inno Setup 6\ISCC.exe")
) | Where-Object { $_ -and (Test-Path -LiteralPath $_) }

$iscc = $isccCandidates | Select-Object -First 1
if (-not $iscc) {
    throw "Inno Setup 6 (ISCC.exe) not found. Install it with: winget install JRSoftware.InnoSetup"
}
Write-Host "Inno Setup : $iscc"

# --- Locate signtool ---------------------------------------------------------
$signtool = $null
if (-not $SkipSign) {
    $candidates = @()
    if ($env:SIGNTOOL_EXE) { $candidates += $env:SIGNTOOL_EXE }
    $kitsDir = Join-Path ${env:ProgramFiles(x86)} "Windows Kits\10\bin"
    if (Test-Path -LiteralPath $kitsDir) {
        $candidates += Get-ChildItem -LiteralPath $kitsDir -Directory -ErrorAction SilentlyContinue |
            Sort-Object Name -Descending |
            ForEach-Object { Join-Path $_.FullName "x64\signtool.exe" }
    }
    $signtool = $candidates | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -First 1
    if (-not $signtool) {
        throw "signtool.exe not found. Install the Windows SDK, set SIGNTOOL_EXE, or pass -SkipSign."
    }
    Write-Host "signtool   : $signtool"
}

function Get-GloamSigningCert {
    param([string]$Thumbprint, [string]$Subject)

    $codeSigningEku = "1.3.6.1.5.5.7.3.3"
    $certs = Get-ChildItem Cert:\CurrentUser\My | Where-Object {
        $_.HasPrivateKey -and (($_.EnhancedKeyUsageList | ForEach-Object { $_.ObjectId }) -contains $codeSigningEku)
    }
    if ($Thumbprint) {
        $wanted = ($Thumbprint -replace "\s", "").ToUpperInvariant()
        $hit = $certs | Where-Object { $_.Thumbprint -eq $wanted } | Select-Object -First 1
        if (-not $hit) {
            throw "No code-signing certificate with private key found in Cert:\CurrentUser\My for thumbprint $Thumbprint."
        }
        return $hit
    }
    return $certs | Where-Object { $_.Subject -eq $Subject } | Sort-Object NotAfter -Descending | Select-Object -First 1
}

function Export-GloamSigningCert {
    param($Cert, [string]$Directory, [string]$CerFile, [string]$PfxFile)

    if (-not (Test-Path -LiteralPath $Directory)) {
        New-Item -ItemType Directory -Path $Directory -Force | Out-Null
    }
    Export-Certificate -Cert $Cert -FilePath $CerFile -Type CERT -Force | Out-Null
    if (-not (Test-Path -LiteralPath $PfxFile)) {
        $bytes = New-Object byte[] 24
        $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
        $password = -join ($bytes | ForEach-Object { $_.ToString("X2") })
        Export-PfxCertificate -Cert $Cert -FilePath $PfxFile -Password (ConvertTo-SecureString -String $password -AsPlainText -Force) | Out-Null
        # Backup password for this local self-signed key only; never commit it.
        Set-Content -LiteralPath (Join-Path $Directory "pfx-password.txt") -Value $password -Encoding ASCII
    }
}

# --- Sync icon ---------------------------------------------------------------
if (-not (Test-Path -LiteralPath $icoSrc)) {
    throw "Missing $icoSrc. Run: python brand\tools\export_raster.py"
}
Copy-Item -LiteralPath $icoSrc -Destination $icoDst -Force

# --- Build Gloam.exe ---------------------------------------------------------
if (-not $SkipBuild) {
    Write-Host "Building Gloam.exe (release)..."
    Push-Location $root
    try {
        & cargo build --release --offline -p gloam-windows
        if ($LASTEXITCODE -ne 0) { throw "cargo build failed ($LASTEXITCODE)" }
    }
    finally { Pop-Location }
}
if (-not (Test-Path -LiteralPath $exePath)) {
    throw "Missing release binary: $exePath"
}

# --- Code-signing certificate + Gloam.exe signature --------------------------
$signCert = $null
if (-not $SkipSign) {
    $signCert = Get-GloamSigningCert -Thumbprint $CertThumbprint -Subject $CertSubject
    if (-not $signCert) {
        if ($CertThumbprint) { throw "Code-signing certificate $CertThumbprint was not found." }
        Write-Host "No Gloam code-signing certificate found; creating a self-signed one..."
        $signCert = New-SelfSignedCertificate `
            -Type CodeSigningCert `
            -Subject $CertSubject `
            -FriendlyName "Gloam Code Signing (self-signed)" `
            -CertStoreLocation "Cert:\CurrentUser\My" `
            -KeyAlgorithm RSA `
            -KeyLength 3072 `
            -HashAlgorithm SHA256 `
            -NotAfter (Get-Date).AddYears(3)
    }
    Export-GloamSigningCert -Cert $signCert -Directory $certDir -CerFile $cerPath -PfxFile $pfxPath

    if ($TrustCertificate) {
        & certutil -user -f -addstore Root $cerPath | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "certutil could not add the certificate to CurrentUser\Root ($LASTEXITCODE)" }
        & certutil -user -f -addstore TrustedPublisher $cerPath | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "certutil could not add the certificate to CurrentUser\TrustedPublisher ($LASTEXITCODE)" }
    }

    Write-Host "Signing Gloam.exe with $($signCert.Subject) [$($signCert.Thumbprint)]..."
    & $signtool sign /sha1 $signCert.Thumbprint /fd SHA256 /d "Gloam" /du "https://github.com/learnerarchitecture-debug/gloam" $exePath
    if ($LASTEXITCODE -ne 0) { throw "signtool failed signing Gloam.exe ($LASTEXITCODE)" }
}

# --- Compile installer (and sign setup + uninstaller) ------------------------
$iss = Join-Path $installerDir "gloam.iss"
$signToolName = "gloam"
$signtoolDir = if ($signtool) { Split-Path -Parent $signtool } else { $null }
$oldPath = $env:PATH
Push-Location $installerDir
try {
    $isccArgs = @("/DAppVersion=$Version", "/DAppBuild=$Build")
    if (-not $SkipSign) {
        # Put signtool.exe on PATH for Inno Setup so the sign command has no spaces.
        $env:PATH = "$signtoolDir;$oldPath"
        $isccArgs += "/DSignToolName=$signToolName"
        $signCommand = "-s${signToolName}=signtool.exe sign /sha1 $($signCert.Thumbprint) /fd SHA256 /d `$qGloam`$q /du `$qhttps://github.com/learnerarchitecture-debug/gloam`$q `$f"
        $isccArgs += $signCommand
    }
    $isccArgs += $iss
    Write-Host "Arguments  : /DAppVersion=$Version /DAppBuild=$Build $(if (-not $SkipSign) { "/DSignToolName=$signToolName -s${signToolName}=signtool sign ..." } else { '(unsigned)' }) $iss"
    & $iscc @isccArgs
    if ($LASTEXITCODE -ne 0) { throw "ISCC failed ($LASTEXITCODE)" }
}
finally {
    $env:PATH = $oldPath
    Pop-Location
}

$setup = Join-Path $installerDir "out\GloamSetup-$Version.exe"
if (-not (Test-Path -LiteralPath $setup)) {
    throw "Expected installer not found: $setup"
}
$exeInfo = Get-Item -LiteralPath $exePath
$setupInfo = Get-Item -LiteralPath $setup

# --- Report signatures -------------------------------------------------------
$artifacts = @($exePath, $setup)
$allValid = $true
foreach ($artifact in $artifacts) {
    $sig = Get-AuthenticodeSignature -LiteralPath $artifact
    $name = Split-Path -Leaf $artifact
    Write-Host ("Signature  : {0} - {1}" -f $name, $sig.Status)
    if ($sig.Status -ne "Valid") {
        $allValid = $false
        if ($sig.StatusMessage) { Write-Host ("             {0}" -f $sig.StatusMessage) }
    }
}
if (-not $SkipSign) {
    Write-Host "Certificate: $($signCert.Subject) [$($signCert.Thumbprint)] (self-signed, valid 3 years)"
    Write-Host "Trust file : $cerPath"
    Write-Host "PFX backup : $pfxPath (password in pfx-password.txt beside it)"
    if (-not $allValid) {
        Write-Host "Note       : the self-signed certificate is not trusted on this PC yet."
        Write-Host "             Re-run with -TrustCertificate (CurrentUser Root + TrustedPublisher),"
        Write-Host "             or import $cerPath on a PC before verifying the signature."
    }
    Write-Host "Honesty    : a self-signed certificate is not a public CA certificate; Windows"
    Write-Host "             SmartScreen may still warn on other PCs until a CA/EV certificate is used."
}

Write-Host ""
Write-Host "Gloam.exe     : $($exeInfo.FullName) ($([math]::Round($exeInfo.Length / 1KB, 1)) KB)"
Write-Host "Installer     : $($setupInfo.FullName) ($([math]::Round($setupInfo.Length / 1MB, 2)) MB)"
Write-Host "Attribution   : Developed by Ayush Gupta - (c) 2026 Ayush Gupta"
