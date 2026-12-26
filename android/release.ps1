[CmdletBinding()]
param(
    [string]$Sdk,
    [string]$KeyStore,
    [string]$BackupTo
)

$ErrorActionPreference = 'Stop'
$signing = Join-Path $env:LOCALAPPDATA 'ArchDrop\AndroidSigning'
$localKey = Join-Path $signing 'archdrop-release.p12'
$expected = 'b7dbc1398e9b6aaa3985e3eccbae561fab65638fc933dcde3420de1f5818e02c'

function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed with exit code $LASTEXITCODE" }
}

function Invoke-WithKey([scriptblock]$Action) {
    if ($KeyStore) {
        $secret = Read-Host 'Keystore password' -AsSecureString
    } else {
        $secret = Get-Content (Join-Path $signing 'password.dpapi') | ConvertTo-SecureString
    }
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
    try {
        $env:ARCHDROP_STORE_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr)
        & $Action
    } finally {
        $env:ARCHDROP_STORE_PASSWORD = $null
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
        $secret.Dispose()
    }
}

if ($BackupTo) {
    if ($KeyStore) { throw 'Backup uses the original Windows-protected keystore.' }
    $backup = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($BackupTo)
    if ([IO.Path]::GetExtension($backup) -ne '.p12' -or (Test-Path $backup)) {
        throw 'Choose a new .p12 file on secure offline storage.'
    }
    $java = & { $ErrorActionPreference = 'Continue'; java -XshowSettings:properties -version 2>&1 } | Out-String
    if ($java -notmatch 'java.home\s*=\s*([^\r\n]+)') { throw 'Could not locate JDK.' }
    $keytool = Join-Path $Matches[1].Trim() 'bin\keytool.exe'
    [IO.File]::Copy($localKey, $backup, $false)
    Invoke-WithKey {
        Invoke-Checked $keytool @('-storepasswd', '-keystore', $backup, '-storetype', 'PKCS12',
            '-storepass:env', 'ARCHDROP_STORE_PASSWORD')
    }
    Write-Host 'Confirm your new password to verify the backup.'
    Invoke-Checked $keytool @('-list', '-keystore', $backup, '-alias', 'archdrop')
    return
}

$key = if ($KeyStore) { (Resolve-Path $KeyStore).Path } else { $localKey }
if (!(Test-Path $key -PathType Leaf)) { throw 'Release key missing. Restore the original signing key.' }
if (!$Sdk -and (Test-Path "$PSScriptRoot\local.properties")) {
    $line = Get-Content "$PSScriptRoot\local.properties" | Where-Object { $_ -match '^sdk.dir=' } | Select-Object -First 1
    if ($line) { $Sdk = $line.Substring(8).Replace('\:', ':').Replace('\\', '\') }
}
if (!$Sdk) { $Sdk = $env:ANDROID_HOME }
if (!$Sdk) { throw 'Set ANDROID_HOME or pass -Sdk.' }
$tools = Join-Path $Sdk 'build-tools\37.0.0'
$signer = Join-Path $tools 'apksigner.bat'
$align = Join-Path $tools 'zipalign.exe'
$aapt = Join-Path $tools 'aapt.exe'
$output = Join-Path $PSScriptRoot 'app\build\outputs\apk\release'
$artifacts = Join-Path (Split-Path $PSScriptRoot) 'artifacts'

Invoke-Checked "$PSScriptRoot\gradlew.bat" @('-p', $PSScriptRoot, 'assembleRelease', 'testDebugUnitTest', 'lintRelease', '--quiet')
$metadata = Get-Content "$output\output-metadata.json" -Raw | ConvertFrom-Json
if ($metadata.applicationId -ne 'app.archdrop.mobile' -or $metadata.elements.Count -ne 1) {
    throw 'Expected a single ArchDrop mobile APK.'
}
$version = $metadata.elements[0].versionName
$unsigned = Join-Path $output $metadata.elements[0].outputFile
$work = Join-Path $PSScriptRoot 'app\build\signing'
$null = New-Item $work -ItemType Directory -Force
$null = New-Item $artifacts -ItemType Directory -Force
$signed = Join-Path $work 'signed.apk'
$name = "ArchDrop-$version.apk"
$destination = Join-Path $artifacts $name
Invoke-Checked $align @('-f', '-P', '16', '4', $unsigned, "$work\aligned.apk")
Invoke-WithKey {
    Invoke-Checked $signer @('sign', '--ks', $key, '--ks-type', 'PKCS12', '--ks-key-alias', 'archdrop',
        '--ks-pass', 'env:ARCHDROP_STORE_PASSWORD', '--v4-signing-enabled', 'false',
        '--out', $signed, "$work\aligned.apk")
}
$result = Invoke-Checked $signer @('verify', '--verbose', '--print-certs', $signed)
$result | Write-Host
$digests = @($result -match 'certificate SHA-256 digest:')
if ($digests.Count -ne 1 -or $digests[0] -notmatch "certificate SHA-256 digest: $expected$" -or
    $result -notcontains 'Number of signers: 1') { throw 'Unexpected signing identity.' }
Invoke-Checked $align @('-c', '-P', '16', '4', $signed)
$badging = Invoke-Checked $aapt @('dump', 'badging', $signed)
if ($badging -match '^application-debuggable' -or !($badging -match "^package: name='app\.archdrop\.mobile'")) {
    throw 'APK is debuggable or has the wrong package ID.'
}
Copy-Item $signed $destination -Force
$hash = (Get-FileHash $destination -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  $name" | Set-Content "$destination.sha256" -Encoding Ascii
Write-Host "Verified $destination (SHA-256 $hash)"
