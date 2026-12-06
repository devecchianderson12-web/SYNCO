# Compila el receptor de Windows con el compilador de C# que ya trae Windows (.NET Framework 4.8).
# Uso: powershell -ExecutionPolicy Bypass -File build.ps1 [-Version 7] [-Out ruta\SYNCO-Receptor.exe]
param([int]$Version = 0, [string]$Out = "$PSScriptRoot\dist\SYNCO-Receptor.exe")

$ErrorActionPreference = "Stop"
$csc = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if (-not (Test-Path $csc)) { $csc = "$env:WINDIR\Microsoft.NET\Framework\v4.0.30319\csc.exe" }

$gen = Join-Path $env:TEMP "SYNCO-version.cs"
@"
using System.Reflection;
[assembly: AssemblyTitle("SYNCO Receptor")]
[assembly: AssemblyProduct("SYNCO")]
[assembly: AssemblyVersion("$Version.0.0.0")]
[assembly: AssemblyFileVersion("$Version.0.0.0")]
"@ | Set-Content -Encoding UTF8 $gen

New-Item -ItemType Directory -Force (Split-Path $Out) | Out-Null
$src = Get-ChildItem "$PSScriptRoot\src\*.cs" | ForEach-Object { $_.FullName }
$ico = "$PSScriptRoot\src\synco.ico"
& $csc /nologo /target:winexe /platform:anycpu /optimize+ /codepage:65001 /out:$Out `
    "/win32icon:$ico" "/resource:$ico,SYNCO.synco.ico" `
    /r:System.dll /r:System.Core.dll /r:System.Drawing.dll /r:System.Windows.Forms.dll /r:System.Web.Extensions.dll `
    $src $gen
if ($LASTEXITCODE -ne 0) { throw "Falló la compilación" }
Remove-Item $gen -ErrorAction SilentlyContinue
Write-Host "Listo: $Out"
