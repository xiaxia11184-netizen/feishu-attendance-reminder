param(
    [Parameter(Mandatory = $true)][string]$Version,
    [int]$VersionCode = 0,
    [string]$Notes = ""
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$repoOwner = 'xiaxia11184-netizen'
$repoName = 'feishu-attendance-reminder'
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

function Test-ProxyOpen {
    try {
        $client = New-Object System.Net.Sockets.TcpClient
        $ar = $client.BeginConnect('127.0.0.1', 7897, $null, $null)
        $ok = $ar.AsyncWaitHandle.WaitOne(200) -and $client.Connected
        $client.Close()
        return $ok
    }
    catch {
        return $false
    }
}

$androidBuild = Join-Path $root 'android\build.ps1'
$buildContent = [IO.File]::ReadAllText($androidBuild, $utf8NoBom)
$codeMatch = [regex]::Match($buildContent, "'--version-code','(\d+)'")
$nameMatch = [regex]::Match($buildContent, "'--version-name','([^']+)'")
if (-not $codeMatch.Success -or -not $nameMatch.Success) {
    throw "Could not parse version fields in $androidBuild"
}
$currentCode = [int]$codeMatch.Groups[1].Value
$currentName = $nameMatch.Groups[1].Value
$nextCode = if ($VersionCode -gt 0) { $VersionCode } elseif ($currentName -eq $Version) { $currentCode } else { $currentCode + 1 }

$buildContent = [regex]::Replace($buildContent, "'--version-code','\d+'", "'--version-code','$nextCode'")
$buildContent = [regex]::Replace($buildContent, "'--version-name','[^']+'", "'--version-name','$Version'")
[IO.File]::WriteAllText($androidBuild, $buildContent, $utf8NoBom)

$docPath = Join-Path $root '使用说明.md'
$docContent = [IO.File]::ReadAllText($docPath, $utf8NoBom)
$docContent = [regex]::Replace($docContent, '^# 飞书考勤助手 [^\r\n]*', "# 飞书考勤助手 $Version")
[IO.File]::WriteAllText($docPath, $docContent, $utf8NoBom)

Write-Host "Building Windows app and running tests..."
& (Join-Path $root 'build.ps1') -Test

Write-Host "Building Android APK v$Version (code $nextCode)..."
& $androidBuild

$distDir = Join-Path $root 'dist'
New-Item -ItemType Directory -Force -Path $distDir | Out-Null
$zipPath = Join-Path $distDir ("飞书考勤助手-最终版-$Version.zip")
if (Test-Path -LiteralPath $zipPath) { Remove-Item -LiteralPath $zipPath -Force }
Compress-Archive -LiteralPath (Join-Path $root 'FeishuAttendanceReminder.exe'), (Join-Path $root 'FeishuAttendanceBridge.apk'), $docPath -DestinationPath $zipPath

$proxyOpen = Test-ProxyOpen
$gitProxyArgs = if ($proxyOpen) { @('-c', 'http.proxy=http://127.0.0.1:7897', '-c', 'https.proxy=http://127.0.0.1:7897') } else { @('-c', 'http.proxy=', '-c', 'https.proxy=') }
$curlProxyArgs = if ($proxyOpen) { @('-x', 'http://127.0.0.1:7897') } else { @('--noproxy', '*') }

Push-Location -LiteralPath $root
try {
    $commitTitle = if ([string]::IsNullOrWhiteSpace($Notes)) { "v${Version}: 发布版本 $Version" } else { "v${Version}: $Notes" }
    git add -A
    $dirty = git status --porcelain
    if ($dirty) {
        git commit -m $commitTitle
        if ($LASTEXITCODE -ne 0) { throw 'git commit failed' }
    }
    $tagName = "v$Version"
    $existingTag = git rev-parse -q --verify "refs/tags/$tagName" 2>$null
    $headCommit = git rev-parse HEAD
    if (-not $existingTag) {
        git tag $tagName
    } elseif ($existingTag -ne $headCommit) {
        git tag -f $tagName
    }

    & git @gitProxyArgs push origin main
    if ($LASTEXITCODE -ne 0) { throw 'git push main failed' }
    & git @gitProxyArgs push origin $tagName
    if ($LASTEXITCODE -ne 0) { throw "git push tag $tagName failed" }
}
finally {
    Pop-Location
}

$credPath = Join-Path $env:USERPROFILE '.git-credentials'
if (-not (Test-Path -LiteralPath $credPath)) {
    Write-Warning "No $credPath found; skipped GitHub Release creation."
    exit 0
}
$credLine = Get-Content -LiteralPath $credPath | Where-Object { $_ -match '^https://([^:]+):([^@]+)@github\.com' } | Select-Object -First 1
if (-not ($credLine -match '^https://([^:]+):([^@]+)@github\.com')) {
    Write-Warning "No GitHub credentials found; skipped GitHub Release creation."
    exit 0
}
$token = $Matches[2]

$tmpJson = [IO.Path]::GetTempFileName()
try {
    $releaseNotes = if ([string]::IsNullOrWhiteSpace($Notes)) { "飞书考勤助手 v$Version 发布包（含 Windows 端与 Android 端）。" } else { $Notes }
    $relBody = @{
        tag_name = "v$Version"
        name = "飞书考勤助手 v$Version"
        body = $releaseNotes
    } | ConvertTo-Json -Compress
    [IO.File]::WriteAllText($tmpJson, $relBody, $utf8NoBom)

    $relResp = & curl.exe -s @curlProxyArgs -w "`nHTTP:%{http_code}" `
        -H "Authorization: Bearer $token" `
        -H "Accept: application/vnd.github+json" `
        -H "User-Agent: feishu-publisher" `
        -H "Content-Type: application/json; charset=utf-8" `
        --data-binary "@$tmpJson" `
        "https://api.github.com/repos/$repoOwner/$repoName/releases"
    $relCode = ($relResp | Select-String '^HTTP:(\d+)').Matches.Groups[1].Value
    $relJson = ($relResp | Where-Object { $_ -notmatch '^HTTP:' }) -join "`n"
    if ($relCode -eq '422') {
        $relJson = (& curl.exe -s @curlProxyArgs `
            -H "Authorization: Bearer $token" `
            -H "Accept: application/vnd.github+json" `
            -H "User-Agent: feishu-publisher" `
            "https://api.github.com/repos/$repoOwner/$repoName/releases/tags/v$Version") -join "`n"
    } elseif ($relCode -ne '201') {
        throw "Create GitHub Release failed (HTTP $relCode): $relJson"
    }
    $relObj = $relJson | ConvertFrom-Json
    $relId = $relObj.id

    $assets = @(
        @{ Path = $zipPath; UploadName = "FeishuAttendanceAssistant-$Version.zip"; Label = [IO.Path]::GetFileName($zipPath); Mime = 'application/zip' },
        @{ Path = (Join-Path $root 'FeishuAttendanceBridge.apk'); UploadName = 'FeishuAttendanceBridge.apk'; Label = ''; Mime = 'application/vnd.android.package-archive' }
    )
    foreach ($asset in $assets) {
        $existingAsset = $relObj.assets | Where-Object { $_.name -eq $asset.UploadName -or ($asset.Label -and $_.label -eq $asset.Label) } | Select-Object -First 1
        if ($existingAsset) {
            & curl.exe -s @curlProxyArgs -X DELETE `
                -H "Authorization: Bearer $token" `
                -H "Accept: application/vnd.github+json" `
                -H "User-Agent: feishu-publisher" `
                "https://api.github.com/repos/$repoOwner/$repoName/releases/assets/$($existingAsset.id)" | Out-Null
        }
        $encName = [Uri]::EscapeDataString($asset.UploadName)
        $query = if ($asset.Label) { "name=$encName&label=$([Uri]::EscapeDataString($asset.Label))" } else { "name=$encName" }
        $upResp = & curl.exe -s @curlProxyArgs -w "`nHTTP:%{http_code}" `
            -H "Authorization: Bearer $token" `
            -H "Accept: application/vnd.github+json" `
            -H "User-Agent: feishu-publisher" `
            -H "Content-Type: $($asset.Mime)" `
            --data-binary "@$($asset.Path)" `
            "https://uploads.github.com/repos/$repoOwner/$repoName/releases/$relId/assets?$query"
        $upCode = ($upResp | Select-String '^HTTP:(\d+)').Matches.Groups[1].Value
        if ($upCode -ne '201') {
            throw "Asset upload failed for $($asset.UploadName) (HTTP $upCode)"
        }
        Write-Host "Uploaded release asset: $($asset.UploadName)"
    }
    Write-Host "Published v$Version to https://github.com/$repoOwner/$repoName/releases/tag/v$Version"
}
finally {
    if (Test-Path -LiteralPath $tmpJson) { Remove-Item -LiteralPath $tmpJson -Force }
}
