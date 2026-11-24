param([switch]$Test)

$ErrorActionPreference = 'Stop'
$attendanceCompiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$attendanceSources = @('Program.cs', 'Reminder.cs', 'Data.cs', 'MainWindow.cs', 'AttendanceState.cs') | ForEach-Object { Join-Path $PSScriptRoot $_ }
$attendanceReferences = @('/r:System.Windows.Forms.dll', '/r:System.Drawing.dll', '/r:System.Net.Http.dll', '/r:System.Security.dll', '/r:System.Web.Extensions.dll')
$attendanceExe = Join-Path $PSScriptRoot 'FeishuAttendanceReminder.exe'

& $attendanceCompiler /nologo /codepage:65001 /target:winexe /optimize+ "/out:$attendanceExe" $attendanceReferences $attendanceSources
if ($LASTEXITCODE -ne 0) { throw 'Application compilation failed.' }

if ($Test) {
    $attendanceTestExe = Join-Path ([IO.Path]::GetTempPath()) ('AttendanceTests-' + [Guid]::NewGuid().ToString('N') + '.exe')
    try {
        & $attendanceCompiler /nologo /codepage:65001 /target:exe /main:AttendanceReminder.Tests "/out:$attendanceTestExe" $attendanceReferences $attendanceSources (Join-Path $PSScriptRoot 'Tests.cs')
        if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed.' }
        & $attendanceTestExe
        if ($LASTEXITCODE -ne 0) { throw 'Tests failed.' }
    }
    finally {
        if (Test-Path -LiteralPath $attendanceTestExe) { Remove-Item -LiteralPath $attendanceTestExe }
    }
}

Get-Item -LiteralPath $attendanceExe
