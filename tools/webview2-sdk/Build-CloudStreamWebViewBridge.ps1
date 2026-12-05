param(
    [Parameter(Mandatory = $true)]
    [string]$OutputDirectory,
    [string]$SdkPackage
)

$ErrorActionPreference = 'Stop'
$destination = [IO.Path]::GetFullPath($OutputDirectory)
$source = Join-Path $PSScriptRoot 'CloudStreamWebViewBridge.cs'
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$version = '1.0.2903.40'
$expectedHash = 'ef128016dd1e51c59178c827ed5b8aa3322c57afa8675d930f8109505542ad74'
$temp = Join-Path ([IO.Path]::GetTempPath()) ('cloudstream-webview2-' + [Guid]::NewGuid())
New-Item -ItemType Directory -Path $temp | Out-Null

try {
    if (-not $SdkPackage) {
        $SdkPackage = Join-Path $temp 'webview2.nupkg'
        $url = "https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/$version/microsoft.web.webview2.$version.nupkg"
        [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
        Invoke-WebRequest -Uri $url -UseBasicParsing -OutFile $SdkPackage
    }
    if ((Get-FileHash -LiteralPath $SdkPackage -Algorithm SHA256).Hash -ne $expectedHash) {
        throw "WebView2 SDK $version package SHA-256 did not match."
    }

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $sdk = Join-Path $temp 'sdk'
    [IO.Compression.ZipFile]::ExtractToDirectory((Resolve-Path -LiteralPath $SdkPackage).Path, $sdk)
    $core = Join-Path $sdk 'lib\net462\Microsoft.Web.WebView2.Core.dll'
    $forms = Join-Path $sdk 'lib\net462\Microsoft.Web.WebView2.WinForms.dll'
    $loader = Join-Path $sdk 'runtimes\win-x64\native\WebView2Loader.dll'
    $executable = Join-Path $temp 'CloudStreamWebViewBridge.exe'
    & $compiler /nologo /target:exe /platform:x64 /optimize+ "/out:$executable" /reference:System.Web.Extensions.dll /reference:System.Security.dll "/reference:$core" "/reference:$forms" $source
    if ($LASTEXITCODE -ne 0) {
        throw "WebView2 bridge compilation failed with exit code $LASTEXITCODE."
    }

    New-Item -ItemType Directory -Force -Path $destination | Out-Null
    Copy-Item -LiteralPath $executable, $core, $forms, $loader -Destination $destination -Force
    Copy-Item -LiteralPath (Join-Path $sdk 'LICENSE.txt') -Destination (Join-Path $destination 'WebView2-LICENSE.txt') -Force
    Copy-Item -LiteralPath (Join-Path $sdk 'NOTICE.txt') -Destination (Join-Path $destination 'WebView2-NOTICE.txt') -Force
    Get-Item -LiteralPath (Join-Path $destination 'CloudStreamWebViewBridge.exe')
} finally {
    Remove-Item -LiteralPath $temp -Recurse -Force
}
