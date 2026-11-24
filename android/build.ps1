param([string]$Sdk = 'D:\dev-tools\android-sdk')

$ErrorActionPreference = 'Stop'
$attendanceBuildTools = Join-Path $Sdk 'build-tools\36.0.0'
$attendanceAndroidJar = Join-Path $Sdk 'platforms\android-36\android.jar'
$attendanceApk = Join-Path (Split-Path -Parent $PSScriptRoot) 'FeishuAttendanceBridge.apk'
$attendanceSigningKey = Join-Path $env:USERPROFILE '.android\debug.keystore'
$attendanceTempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
$attendanceTemp = Join-Path $attendanceTempBase ('AttendanceBridge-' + [Guid]::NewGuid().ToString('N'))

function Invoke-AttendanceBuildStep([string]$Tool, [string[]]$ToolArgs) {
    & $Tool @ToolArgs
    if ($LASTEXITCODE -ne 0) { throw "Build failed in $Tool" }
}

try {
    $attendanceClasses = Join-Path $attendanceTemp 'classes'
    $attendanceDex = Join-Path $attendanceTemp 'dex'
    [void][IO.Directory]::CreateDirectory($attendanceClasses)
    [void][IO.Directory]::CreateDirectory($attendanceDex)
    $attendanceResources = Join-Path $attendanceTemp 'resources.zip'
    $attendanceExtraZip = Join-Path $attendanceTemp 'extra-resources.zip'
    $attendanceUnsigned = Join-Path $attendanceTemp 'unsigned.apk'
    $attendanceAligned = Join-Path $attendanceTemp 'aligned.apk'
    $attendanceClassJar = Join-Path $attendanceTemp 'classes.jar'

    $baiduAk = ''
    $localProps = Join-Path (Split-Path -Parent $PSScriptRoot) 'local.properties'
    if (Test-Path -LiteralPath $localProps) {
        foreach ($line in [IO.File]::ReadAllLines($localProps)) {
            if ($line -match '^\s*BAIDU_MAP_AK\s*=\s*(.+?)\s*$') {
                $baiduAk = $Matches[1]
                break
            }
        }
    }
    $extraResDir = Join-Path $attendanceTemp 'extra-res'
    $extraValuesDir = Join-Path $extraResDir 'values'
    [void][IO.Directory]::CreateDirectory($extraValuesDir)
    $escapedAk = [Security.SecurityElement]::Escape($baiduAk)
    $secretsXml = "<?xml version=`"1.0`" encoding=`"utf-8`"?>`n<resources>`n    <string name=`"baidu_map_ak`">$escapedAk</string>`n</resources>`n"
    [IO.File]::WriteAllText((Join-Path $extraValuesDir 'secrets.xml'), $secretsXml, (New-Object System.Text.UTF8Encoding($false)))

    Invoke-AttendanceBuildStep (Join-Path $attendanceBuildTools 'aapt2.exe') @('compile','--dir',(Join-Path $PSScriptRoot 'res'),'-o',$attendanceResources)
    Invoke-AttendanceBuildStep (Join-Path $attendanceBuildTools 'aapt2.exe') @('compile','--dir',$extraResDir,'-o',$attendanceExtraZip)
    Invoke-AttendanceBuildStep (Join-Path $attendanceBuildTools 'aapt2.exe') @('link','-I',$attendanceAndroidJar,'--manifest',(Join-Path $PSScriptRoot 'AndroidManifest.xml'),'-A',(Join-Path $PSScriptRoot 'assets'),'--min-sdk-version','26','--target-sdk-version','35','--version-code','8','--version-name','2.6','-o',$attendanceUnsigned,$attendanceResources,$attendanceExtraZip)
    $attendanceJava = Get-ChildItem -Path $PSScriptRoot -Filter '*.java' -File | ForEach-Object FullName
    Invoke-AttendanceBuildStep 'javac.exe' (@('-encoding','UTF-8','--release','8','-classpath',$attendanceAndroidJar,'-d',$attendanceClasses) + @($attendanceJava))
    Invoke-AttendanceBuildStep 'jar.exe' @('cf',$attendanceClassJar,'-C',$attendanceClasses,'.')
    Invoke-AttendanceBuildStep (Join-Path $attendanceBuildTools 'd8.bat') @('--min-api','26','--lib',$attendanceAndroidJar,'--output',$attendanceDex,$attendanceClassJar)
    Invoke-AttendanceBuildStep 'jar.exe' @('uf',$attendanceUnsigned,'-C',$attendanceDex,'classes.dex')
    Invoke-AttendanceBuildStep (Join-Path $attendanceBuildTools 'zipalign.exe') @('-p','-f','4',$attendanceUnsigned,$attendanceAligned)
    Invoke-AttendanceBuildStep (Join-Path $attendanceBuildTools 'apksigner.bat') @('sign','--ks',$attendanceSigningKey,'--ks-key-alias','androiddebugkey','--ks-pass','pass:android','--key-pass','pass:android','--out',$attendanceApk,$attendanceAligned)
    Invoke-AttendanceBuildStep (Join-Path $attendanceBuildTools 'apksigner.bat') @('verify',$attendanceApk)
    Get-Item -LiteralPath $attendanceApk
}
finally {
    if (Test-Path -LiteralPath $attendanceTemp) {
        $attendanceResolved = (Resolve-Path -LiteralPath $attendanceTemp).Path
        if ([IO.Path]::GetDirectoryName($attendanceResolved).TrimEnd('\') -eq $attendanceTempBase.TrimEnd('\') -and [IO.Path]::GetFileName($attendanceResolved) -like 'AttendanceBridge-*') {
            Remove-Item -LiteralPath $attendanceResolved -Recurse -Force
        }
    }
}
