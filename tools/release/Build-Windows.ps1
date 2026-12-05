param([ValidateSet('Checker','Image','Installer','All')][string]$Stage='All')
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$output=Join-Path $root 'build\release'
$imageRoot=Join-Path $output 'image'
$image=Join-Path $imageRoot 'CloudStream Desktop'
$assets=Join-Path $output 'artifacts'
$msi=Join-Path $assets 'CloudStream-Desktop-1.0.0-windows-x64.msi'
$compiler=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$jpackage=Join-Path $env:JAVA_HOME 'bin\jpackage.exe'
$icon=Join-Path $root 'desktopApp\src\desktop-icons\icon-windows.ico'
$identity=Join-Path $output 'InstallerIdentity.cs'
New-Item -ItemType Directory -Path $output -Force | Out-Null

function Build-Checker([string]$destination,[string]$digest) {
    ('internal static class InstallerIdentity { internal const string Sha256 = "' + $digest + '"; }') |
        Set-Content -LiteralPath $identity -Encoding ASCII
    $source=Join-Path $PSScriptRoot 'Prerequisites.cs'
    & $compiler /nologo /target:winexe /platform:x64 /optimize+ "/win32icon:$icon" "/out:$destination" /reference:System.Windows.Forms.dll /reference:System.Drawing.dll $source $identity
    if ($LASTEXITCODE -ne 0) { throw 'Prerequisite checker compilation failed.' }
}
if ($Stage -in 'All','Checker') { Build-Checker (Join-Path $output 'Prerequisites.exe') '' }
if ($Stage -in 'All','Image') {
    $base=Join-Path $root 'build\windows\desktopApp\compose\binaries\main\app\CloudStream'
    & python (Join-Path $PSScriptRoot 'package-image.py') windows $base $root $imageRoot
    if ($LASTEXITCODE -ne 0) { throw 'Windows portable image assembly failed.' }
}
if ($Stage -in 'All','Installer') {
    foreach ($dir in @($env:WIX,$env:WIX_BIN)) {
        if ($dir) {
            foreach ($candidate in @($dir,(Join-Path $dir 'bin'))) {
                if (Test-Path (Join-Path $candidate 'candle.exe')) { $env:PATH="$candidate;$env:PATH" }
            }
        }
    }
    if (!(Get-Command candle.exe -ErrorAction SilentlyContinue) -or !(Get-Command light.exe -ErrorAction SilentlyContinue)) {
        throw 'WiX 3 build tools are required for jpackage MSI assembly.'
    }
    if ((Test-Path $msi) -or (Test-Path (Join-Path $assets 'CloudStream Desktop-1.0.0.msi'))) {
        throw 'Use a fresh release output directory.'
    }
    $jvmLauncher=Join-Path $image 'CloudStream Desktop JVM.exe'
    if (!(Test-Path -LiteralPath $jvmLauncher)) {
        Move-Item -LiteralPath (Join-Path $image 'CloudStream Desktop.exe') -Destination $jvmLauncher
        Copy-Item -LiteralPath (Join-Path $image 'app\CloudStream Desktop.cfg') -Destination (Join-Path $image 'app\CloudStream Desktop JVM.cfg')
    }
    Build-Checker (Join-Path $image 'CloudStream Desktop.exe') ''
    Build-Checker (Join-Path $image 'app\resources\Prerequisites.exe') ''
    # The supported Windows editions provide their own UCRT and API-set forwarders.
    # Use Microsoft's centrally serviced x64 v14 runtime for the remaining C++ imports.
    $runtime=Join-Path $image 'runtime\bin'
    $systemRuntimePattern='^(api-ms-win-(core|crt)-.+|msvcp140|vcruntime140(_1)?|ucrtbase)\.dll$'
    Get-ChildItem -LiteralPath $runtime -File | Where-Object Name -match $systemRuntimePattern |
        Remove-Item
    if (Get-ChildItem -LiteralPath $image -Recurse -File | Where-Object Name -match $systemRuntimePattern) {
        throw 'A Microsoft system runtime binary remains in the public image.'
    }
    New-Item -ItemType Directory -Path $assets -Force | Out-Null
    # jpackage 17 includes the vendor in the per-version ProductCode derivation.
    # Keep this vendor and UpgradeCode stable for future public releases.
    $arguments=@('--type','msi','--app-image',$image,'--name','CloudStream Desktop','--app-version','1.0.0',
        '--vendor','snk-016','--dest',$assets,'--win-per-user-install','--win-menu',
        '--win-menu-group','CloudStream Desktop (Public)','--win-shortcut','--win-upgrade-uuid','85cf160c-b26f-4076-b922-eef58f253c63',
        '--install-dir','CloudStream Desktop','--license-file',(Join-Path $root 'LICENSE'),
        '--description','Unofficial community CloudStream desktop adaptation')
    & $jpackage @arguments
    if ($LASTEXITCODE -ne 0) { throw 'MSI assembly failed.' }
    Move-Item -LiteralPath (Join-Path $assets 'CloudStream Desktop-1.0.0.msi') -Destination $msi
    $packageCode=[Guid]::NewGuid().ToString('B').ToUpperInvariant()
    & "$env:WINDIR\System32\cscript.exe" //nologo (Join-Path $PSScriptRoot 'Set-PublicInstallerIdentity.vbs') $msi $packageCode
    if ($LASTEXITCODE -ne 0) { throw 'Public installer identity authoring failed.' }
    Build-Checker (Join-Path $assets 'CloudStream-Desktop-1.0.0-Setup.exe') (Get-FileHash -LiteralPath $msi).Hash
    & python (Join-Path $PSScriptRoot 'archive.py') windows $image (Join-Path $assets 'CloudStream-Desktop-1.0.0-windows-x64.zip')
    if ($LASTEXITCODE -ne 0) { throw 'Windows archive verification failed.' }
}
