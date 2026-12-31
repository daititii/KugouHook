# 一键发版脚本：push main -> 触发 release.yml -> 静默等待完成 -> 同步 LSPosed 模块仓库。
#
# 相比手动跑 `gh run watch`（每 3 秒刷屏重绘）和分步执行，本脚本只在状态变化时输出单行摘要，
# 整次发版输出控制在 15 行以内，适合本地或 Agent 直接调用。
#
# 用法（在仓库根目录）：
#   pwsh scripts/release.ps1               # 发布正式版（stable=true）并同步 LSPosed 镜像仓库
#   pwsh scripts/release.ps1 -Prerelease   # 发布预发布版（stable=false，镜像同标 prerelease）
#   pwsh scripts/release.ps1 -Force        # 同 tag 已有 Release 时强制覆盖
#   pwsh scripts/release.ps1 -SkipPush     # 跳过 git push（已手动推过时）
#   pwsh scripts/release.ps1 -DryRun       # 仅校验版本、工作区与 CHANGELOG，不推送不触发

[CmdletBinding()]
param(
    [switch]$Prerelease,
    [switch]$Force,
    [switch]$SkipPush,
    [switch]$DryRun,
    [int]$PollSeconds = 10,
    [int]$TimeoutSeconds = 900
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$UpstreamRepo = 'daititii/KugouHook'
$WorkflowFile = 'release.yml'

function Get-Gh {
    $cmd = Get-Command gh -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($p in @(
            "$env:ProgramFiles\GitHub CLI\gh.exe",
            "$env:LOCALAPPDATA\Microsoft\WinGet\Links\gh.exe")) {
        if (Test-Path $p) { return $p }
    }
    throw '找不到 gh。装好 GitHub CLI 后重跑（winget install GitHub.cli）。'
}

$gh = Get-Gh
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root

try {
    # 1. 基础校验：分支、工作区、版本号、CHANGELOG
    $branch = (git rev-parse --abbrev-ref HEAD).Trim()
    if ($branch -ne 'main') {
        throw "当前分支为 '$branch'，请在 main 分支执行发版。"
    }
    $dirty = git status --porcelain
    if ($dirty) {
        throw "工作区有未提交改动，请先提交或清理后再发版：`n$($dirty -join "`n")"
    }

    $propPath = Join-Path $root 'app/src/main/resources/META-INF/xposed/module.prop'
    if (-not (Test-Path $propPath)) { throw "找不到 $propPath" }
    $prop = [IO.File]::ReadAllText($propPath, [Text.Encoding]::UTF8)
    $fields = @{}
    foreach ($line in ($prop -split "`r?`n")) {
        if ($line -match '^\s*([A-Za-z][A-Za-z0-9_]*)\s*=\s*(.*)$') {
            $fields[$matches[1]] = $matches[2].Trim()
        }
    }
    $versionName = ($fields['version'] -replace '^v', '')
    $versionCode = $fields['versionCode']
    if (-not $versionName -or -not $versionCode) {
        throw 'module.prop 缺少 version 或 versionCode'
    }
    $tag = "v$versionName"
    $headSha = (git rev-parse --short HEAD).Trim()

    $changelogPath = Join-Path $root 'CHANGELOG.md'
    $hasChangelog = $false
    if (Test-Path $changelogPath) {
        $cl = [IO.File]::ReadAllText($changelogPath, [Text.Encoding]::UTF8)
        $hasChangelog = [regex]::IsMatch($cl, "(?m)^##\s+v?$([regex]::Escape($versionName))\s*$")
    }
    if (-not $hasChangelog) {
        throw "CHANGELOG.md 中未找到 '## $versionName' 段落，请补齐更新日志后再发版。"
    }

    $modeLabel = if ($Prerelease) { 'prerelease' } else { 'stable' }
    Write-Host "[prep] $tag (versionCode=$versionCode, sha=$headSha, mode=$modeLabel)" -ForegroundColor Cyan

    if (-not $Force) {
        $prevPref = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        try {
            & $gh release view $tag --repo $UpstreamRepo 2>$null | Out-Null
            $existsExit = $LASTEXITCODE
        } finally {
            $ErrorActionPreference = $prevPref
        }
        if ($existsExit -eq 0) {
            throw "上游已存在 Release $tag。如需覆盖请加 -Force；发新版本请先递增 module.prop。"
        }
    }

    $aheadRaw = (git rev-list --count "origin/main..HEAD" 2>$null)
    $ahead = if ($aheadRaw) { [int]$aheadRaw.Trim() } else { 0 }
    if ($DryRun) {
        Write-Host "[dry-run] branch=main ahead=$ahead changelog=OK tag=$tag mirror=$versionCode-$versionName" -ForegroundColor Yellow
        return
    }

    # 2. 推送 main（仅当领先远端时）
    if (-not $SkipPush) {
        if ($ahead -gt 0) {
            $env:GIT_TERMINAL_PROMPT = '0'
            git push origin main --quiet
            if ($LASTEXITCODE -ne 0) { throw 'git push origin main 失败' }
            Write-Host "[push] origin/main updated (+$ahead commit(s) -> $headSha)" -ForegroundColor Green
        } else {
            Write-Host "[push] origin/main already up-to-date ($headSha)" -ForegroundColor DarkGray
        }
    }

    # 3. 触发 release.yml 并记录触发前的最新 run ID
    $beforeRuns = (& $gh run list --repo $UpstreamRepo --workflow $WorkflowFile --event workflow_dispatch --limit 1 --json databaseId | ConvertFrom-Json)
    $beforeId = if ($beforeRuns -and $beforeRuns.Count -gt 0) { [long]$beforeRuns[0].databaseId } else { 0L }

    $stableVal = if ($Prerelease) { 'false' } else { 'true' }
    $forceVal = if ($Force) { 'true' } else { 'false' }
    & $gh workflow run $WorkflowFile --repo $UpstreamRepo -f "stable=$stableVal" -f "force=$forceVal" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "触发 $WorkflowFile 失败" }

    # 查找新创建的 run ID（最多等 30 秒）
    $runId = 0L
    $runUrl = ''
    for ($i = 0; $i -lt 10; $i++) {
        Start-Sleep -Seconds 3
        $runs = (& $gh run list --repo $UpstreamRepo --workflow $WorkflowFile --event workflow_dispatch --limit 3 --json databaseId,url | ConvertFrom-Json)
        foreach ($r in $runs) {
            if ([long]$r.databaseId -gt $beforeId) {
                $runId = [long]$r.databaseId
                $runUrl = $r.url
                break
            }
        }
        if ($runId -gt 0) { break }
    }
    if ($runId -eq 0) { throw "已触发 $WorkflowFile，但 30 秒内未检索到新 run ID" }
    Write-Host "[ci] triggered run $runId ($runUrl)" -ForegroundColor Cyan

    # 4. 静默轮询状态变化（无刷屏）
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $lastState = ''
    while ($true) {
        $info = (& $gh run view $runId --repo $UpstreamRepo --json status,conclusion,jobs | ConvertFrom-Json)
        $state = "$($info.status)"
        if ($state -ne $lastState) {
            Write-Host ("[ci] status={0} ({1:mm\:ss})" -f $state, $sw.Elapsed) -ForegroundColor DarkCyan
            $lastState = $state
        }
        if ($state -eq 'completed') {
            if ($info.conclusion -ne 'success') {
                $failedJobs = @($info.jobs | Where-Object { $_.conclusion -ne 'success' } | ForEach-Object { "$($_.name):$($_.conclusion)" })
                throw "CI 失败 (conclusion=$($info.conclusion), jobs=$($failedJobs -join ', ')) -> $runUrl"
            }
            Write-Host ("[ci] success in {0:mm\:ss} -> https://github.com/{1}/releases/tag/{2}" -f $sw.Elapsed, $UpstreamRepo, $tag) -ForegroundColor Green
            break
        }
        if ($sw.Elapsed.TotalSeconds -ge $TimeoutSeconds) {
            throw "等待 CI 超时 (${TimeoutSeconds}s) -> $runUrl"
        }
        Start-Sleep -Seconds $PollSeconds
    }

    # 5. 同步到 LSPosed 模块仓库
    $pubArgs = @()
    if ($Prerelease) { $pubArgs += '-Prerelease' }
    & (Join-Path $PSScriptRoot 'publish-lsposed.ps1') @pubArgs
    if ($LASTEXITCODE -ne 0) { throw 'publish-lsposed.ps1 执行失败' }
}
finally {
    Pop-Location
}
