param([string]$Compiler)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$artifacts = Join-Path $root 'artifacts'
# Use a fresh folder so old outputs cannot end up in the installer.
$publish = Join-Path $artifacts ("publish\" + [guid]::NewGuid().ToString('N'))
if (!$Compiler) {
    $tools = Join-Path $artifacts 'tools\innosetup-6.7.3'
    $Compiler = Join-Path $tools 'tools\ISCC.exe'
    if (!(Test-Path $Compiler)) {
        [IO.Directory]::CreateDirectory((Split-Path $tools)) | Out-Null
        $package = "$tools.nupkg"
        Invoke-WebRequest -UseBasicParsing -Uri 'https://api.nuget.org/v3-flatcontainer/tools.innosetup/6.7.3/tools.innosetup.6.7.3.nupkg' -OutFile $package
        if ((Get-FileHash $package).Hash -ne 'F780898E402FF80612CC8D9FCB8C6E02932BD1CB4C900FFDAA31F9341CFB49F4') {
            throw 'Unexpected Inno Setup package hash.'
        }
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        [IO.Compression.ZipFile]::ExtractToDirectory($package, $tools)
    }
}

& dotnet publish (Join-Path $root 'src\ArchDrop.App') -c Release -r win-x64 --self-contained true `
    -p:WindowsAppSDKSelfContained=true -p:PublishTrimmed=false -p:DebugType=None -o $publish
if ($LASTEXITCODE) { throw 'Release publish failed.' }
foreach ($file in 'ArchDrop.App.exe','Assets\ArchDrop.ico','Assets\ArchDrop.png','ArchDrop.App.pri','App.xbf','MainWindow.xbf',
                  'SettingsDialog.xbf','coreclr.dll','Microsoft.UI.Xaml.dll','Microsoft.WindowsAppRuntime.dll') {
    if (!(Test-Path (Join-Path $publish $file) -PathType Leaf)) { throw "Missing release file: $file" }
}
& $Compiler /Qp "/DPublishDir=$publish" (Join-Path $PSScriptRoot 'ArchDrop.iss')
if ($LASTEXITCODE) { throw 'Installer compilation failed.' }
Get-Item (Join-Path $artifacts 'ArchDrop-Setup-x64.exe')
