# SPDX-License-Identifier: GPL-3.0-only
# Preserve the per-user upgrade identity published in v1.0.0.
param([Parameter(Mandatory)][string]$Jdk,[Parameter(Mandatory)][string]$Wix)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$env:Path="$Wix;$Jdk\bin;$env:SystemRoot\System32;$env:SystemRoot"
$version=(Select-String '^desktopVersion=' gradle.properties).Line.Split('=')[1]
if ($version -notmatch '^\d+\.\d+\.\d+$') {throw 'Invalid version'}
foreach ($notice in @('LICENSE','SOURCE-ACCESS.md','licenses\THIRD_PARTY_NOTICES.md','PLAYER-NOTICES.md',
    'licenses\Temurin-NOTICE.txt','native-licenses\WiX-3.11.2-MS-RL.txt','native-licenses\MuJS-ISC.txt',
    'native-licenses\Player-dependencies.txt','native-licenses\LGPL-3.0.txt','native-licenses\mpv-Copyright','native-licenses\FFmpeg-LICENSE.md',
    'native-licenses\subrandr-MPL-2.0.txt','native-licenses\LuaJIT-COPYRIGHT',
    'player\LICENSE.LGPL','player\LICENSE.txt','player\NOTICE.txt')) {
    $file = Get-Item -LiteralPath "$PSScriptRoot\input\resources\$notice" -ErrorAction Stop
    if ($file.PSIsContainer -or $file.Length -eq 0) { throw "Invalid notice $notice" }
}
function Invoke-Checked([string]$exe,[string[]]$options) {
    & $exe @options
    if ($LASTEXITCODE) {throw "Tool failed ($LASTEXITCODE) $exe"}
}
$dest="$PSScriptRoot\artifacts"
$null=New-Item -Type Directory $dest
$icon="$PSScriptRoot\icon-windows.ico"
$pack="$Jdk\bin\jpackage.exe"
$compiler="$env:SystemRoot\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
& "$PSScriptRoot\Build-CloudStreamWebViewBridge.ps1" -OutputDirectory "$PSScriptRoot\input\resources\webview2" -SdkPackage "$PSScriptRoot\sdk.nupkg"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$skiko=Get-Item 'input\skiko-awt-runtime-windows-x64-*.jar'
$zip=[IO.Compression.ZipFile]::OpenRead($skiko.FullName)
try {
    foreach($entry in 'skiko-windows-x64.dll','skiko-windows-x64.dll.sha256','icudtl.dat'){
        [IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry($entry),"$PSScriptRoot\input\$entry")
    }
} finally { $zip.Dispose() }
if ((Get-FileHash input\skiko-windows-x64.dll).Hash -ne (Get-Content input\skiko-windows-x64.dll.sha256 -Raw).Trim()) {
    throw 'Skiko native payload hash mismatch'
}
foreach($kind in 'portable','msi') {
    $name=if($kind -eq 'portable'){'CloudStream'}else{'CloudStream Desktop'}
    Copy-Item "$kind.jar" 'input\desktopApp-jvm.jar' -Force
    $argsList=@('--type','app-image','--name',$name,'--app-version',$version,'--vendor','snk-016',
        '--dest',$kind,'--icon',$icon,'--input','input','--main-jar','desktopApp-jvm.jar',
        '--main-class','com.lagradost.cloudstream4.MainKt','--java-options','-Dcompose.application.resources.dir=$APPDIR\resources',
        '--java-options','-Dcompose.application.configure.swing.globals=true','--java-options','-Dskiko.library.path=$APPDIR',
        '--java-options','--enable-native-access=ALL-UNNAMED')
    if ($kind -eq 'portable') {
        $argsList+=@('--add-modules','java.desktop,java.net.http,jdk.httpserver,jdk.crypto.ec,jdk.unsupported,java.management,java.sql,java.naming,jdk.unsupported.desktop')
    } else { $argsList+=@('--runtime-image',"$PSScriptRoot\portable\CloudStream\runtime") }
    Invoke-Checked $pack $argsList
}
# Work only on new jpackage output. Reject a different JDK runtime before filtering.
$expected=Get-Content Windows-runtime.sha256
if ($expected.Count -ne 49) { throw 'Unexpected Microsoft runtime inventory' }
foreach ($kind in 'portable\CloudStream','msi\CloudStream Desktop') {
    $bin="$kind\runtime\bin"
    $files=Get-ChildItem $bin -File | Where-Object Name -Match '^(api-ms-|ucrtbase|msvcp|vcruntime)'
    $inventory=@($files | ForEach-Object { (Get-FileHash $_.FullName).Hash+'  '+$_.Name })
    if (Compare-Object $expected $inventory) { throw "Runtime drift in $kind" }
    $stash=New-Item -Type Directory -Path ("excluded-"+($kind.Split('\')[0]))
    foreach ($file in $files) { Move-Item -LiteralPath $file.FullName -Destination $stash.FullName }
}

# Inject native Windows Installer searches before LaunchConditions, including /qn and updater installs.
Invoke-Checked "$Jdk\bin\jmod.exe" @('extract','--dir','template',"$Jdk\jmods\jdk.jpackage.jmod")
$template=Get-Content 'template\classes\jdk\jpackage\internal\resources\main.wxs' -Raw
$marker='<Media Id="1"'
if (!$template.Contains($marker)) { throw 'Unrecognized jpackage WiX template' }
$checks=@'
    <Property Id="CSBUILD">
      <RegistrySearch Id="CSBUILDNumber" Root="HKLM" Win64="yes" Type="raw"
        Key="SOFTWARE\Microsoft\Windows NT\CurrentVersion" Name="CurrentBuildNumber"/>
    </Property>
    <Property Id="CSVC">
      <RegistrySearch Id="CSVCInstalled" Root="HKLM" Win64="yes" Type="raw"
        Key="SOFTWARE\Microsoft\VisualStudio\14.0\VC\Runtimes\x64" Name="Installed"/>
    </Property>
'@
foreach ($name in 'msvcp140','vcruntime140','vcruntime140_1','ucrtbase') {
    # MSI also compares language on equal versions. Use the preceding version as a strict lower bound.
    $minimum=if ($name -eq 'ucrtbase') { '' } else { 'MinVersion="14.40.33809.65535"' }
    $checks+=@"
    <Property Id="CS$($name.ToUpperInvariant())">
      <DirectorySearch Id="Dir$name" Path="[WindowsFolder]System32" Depth="0">
        <FileSearch Id="Find$name" Name="$name.dll" $minimum />
      </DirectorySearch>
    </Property>
"@
}
$checks+=@'
    <Condition Message="Windows 10 build 19044 or later x64 is required.">
      Installed OR (VersionNT64 AND CSBUILD &gt;= 19044)
    </Condition>
    <Condition Message="Install Microsoft Visual C++ x64 14.40.33810.0 or later from https://aka.ms/vc14/vc_redist.x64.exe and check Windows Update.">
      Installed OR (CSVC = "#1" AND CSMSVCP140 AND CSVCRUNTIME140 AND CSVCRUNTIME140_1 AND CSUCRTBASE)
    </Condition>
'@
$null=New-Item -Type Directory overrides
$template.Replace($marker,$checks+$marker) | Set-Content overrides\main.wxs -Encoding UTF8

Invoke-Checked $pack @('--type','msi','--resource-dir',"$PSScriptRoot\overrides",'--app-image','msi\CloudStream Desktop','--name','CloudStream Desktop',
    '--app-version',$version,'--vendor','snk-016','--dest',$dest,'--win-per-user-install','--win-menu',
    '--win-menu-group','CloudStream Desktop','--win-shortcut','--win-upgrade-uuid','85cf160c-b26f-4076-b922-eef58f253c63',
    '--install-dir','CloudStream Desktop','--license-file',"$PSScriptRoot\input\resources\LICENSE",
    '--description','Unofficial community CloudStream desktop adaptation')
$msi="$dest\CloudStream-windows-x64.msi"
Move-Item "$dest\CloudStream Desktop-$version.msi" $msi
# jpackage schedules removal before InstallInitialize. Include it in the rollback transaction.
function Set-UpgradeSequence([string]$databasePath) {
    $engine=New-Object -ComObject WindowsInstaller.Installer
    $db=$engine.OpenDatabase($databasePath,1)
    try {
        function Get-SequenceNumber([string]$action) {
            $query=$db.OpenView("SELECT `Sequence` FROM `InstallExecuteSequence` WHERE `Action`='$action'")
            [void]$query.Execute()
            $row=$query.Fetch()
            $value=$row.IntegerData(1)
            [void]$query.Close()
            return $value
        }
        if ((Get-SequenceNumber InstallInitialize) -ne 1500 -or (Get-SequenceNumber ProcessComponents) -ne 1600) {
            throw 'Unexpected MSI action sequence'
        }
        $query=$db.OpenView("UPDATE `InstallExecuteSequence` SET `Sequence`=1501 WHERE `Action`='RemoveExistingProducts'")
        [void]$query.Execute()
        [void]$query.Close()
        if ((Get-SequenceNumber RemoveExistingProducts) -ne 1501) {throw 'Upgrade sequence was not set'}
        [void]$db.Commit()
    } finally {
        [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($db)
        [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($engine)
    }
}
Set-UpgradeSequence $msi
[GC]::Collect()
[GC]::WaitForPendingFinalizers()
$digest=(Get-FileHash $msi).Hash
"internal static class InstallerIdentity { internal const string Sha256 = ""$digest""; internal const string Version = ""$version""; }" |
    Set-Content InstallerIdentity.cs -Encoding ASCII
Invoke-Checked $compiler @('/nologo','/target:winexe','/platform:x64','/optimize+',"/win32icon:$icon",
    "/out:$dest\CloudStream-Desktop-$version-Setup.exe", "/resource:$msi,Application.msi",
    '/reference:System.Windows.Forms.dll','/reference:System.Drawing.dll','Prerequisites.cs','InstallerIdentity.cs')

# Same detection UI in the portable archive, with no embedded installer.
Invoke-Checked $compiler @('/nologo','/target:winexe','/platform:x64','/optimize+',"/win32icon:$icon",
    '/out:portable\CloudStream\Check requirements.exe',
    '/reference:System.Windows.Forms.dll','/reference:System.Drawing.dll','Prerequisites.cs','InstallerIdentity.cs')
@'
Before starting CloudStream.exe, run Check requirements.exe.
Windows 10 build 19044 or later x64 supplies Universal CRT through Windows Update.
Install or repair Microsoft Visual C++ x64 14.40.33810.0 or newer, then choose Recheck.
https://aka.ms/vc14/vc_redist.x64.exe
'@ | Set-Content 'portable\CloudStream\README-Windows.txt' -Encoding ASCII
