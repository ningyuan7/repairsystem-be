param(
    [switch]$SkipJavaTests
)

$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
Push-Location $repoRoot
try {
    if (-not $SkipJavaTests) {
        $mvnCmd = Get-Command mvn.cmd -ErrorAction SilentlyContinue
        if (!$mvnCmd) { $mvnCmd = Get-Command mvn -ErrorAction SilentlyContinue }
        $mvnPath = if ($mvnCmd) {
            $mvnCmd.Source
        } else {
            Get-ChildItem -Path (Join-Path $env:USERPROFILE '.m2/wrapper/dists') -Filter 'mvn.cmd' -Recurse -ErrorAction SilentlyContinue |
                Select-Object -First 1 -ExpandProperty FullName
        }
        if ($mvnPath) {
            & $mvnPath -q '-Dtest=AgentReplayAsOfTest,AgentShadowModeTest' test
            if ($LASTEXITCODE -ne 0) {
                throw "第 8 步历史回放 / 影子模式测试失败，退出码: $LASTEXITCODE"
            }
            Write-Host "[OK] AgentReplayAsOfTest 与 AgentShadowModeTest 通过"
        } else {
            Write-Warning "未检测到 mvn，已跳过 Java 回放与影子模式测试"
        }
    }

    # 运行 50 条完整评测集评分自检并落盘报告到 target/
    $global:LASTEXITCODE = 0
    & (Join-Path $repoRoot 'scripts/score-agent-eval.ps1') `
        -Dataset (Join-Path $repoRoot 'eval/agent-v1/dataset-v1.json') `
        -SelfTest `
        -Output (Join-Path $repoRoot 'target/agent-eval-50-selftest.json')
    if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
        throw "50 条评测集自检失败，退出码: $LASTEXITCODE"
    }
    Write-Host "[OK] 50 条评测集与第 8 步验收脚本执行完成，报告位于 target/"
} finally {
    Pop-Location
}
