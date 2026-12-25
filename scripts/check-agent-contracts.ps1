param(
    [switch]$SkipJavaTests,
    [switch]$SkipPythonSelfTest
)

$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
Push-Location $repoRoot
try {
    $contractsDir = Join-Path $repoRoot 'contracts/agent'
    $requiredFiles = @(
        'README.md',
        'frontend-openapi.json',
        'java-python-openapi.json',
        'tools.schema.json'
    )

    foreach ($file in $requiredFiles) {
        $fullPath = Join-Path $contractsDir $file
        if (!(Test-Path -LiteralPath $fullPath)) {
            throw "缺少契约文件: $fullPath"
        }
        if ($file.EndsWith('.json')) {
            try {
                Get-Content -LiteralPath $fullPath -Raw -Encoding UTF8 | ConvertFrom-Json | Out-Null
            } catch {
                throw "JSON 解析失败: $fullPath -> $($_.Exception.Message)"
            }
        }
    }

    $toolsDoc = Get-Content -LiteralPath (Join-Path $contractsDir 'tools.schema.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($toolsDoc.tools.Count -ne 9) {
        throw "tools.schema.json 应包含 9 个只读工具，实际为 $($toolsDoc.tools.Count)"
    }
    foreach ($tool in $toolsDoc.tools) {
        if (-not $tool.read_only) {
            throw "工具 $($tool.name) 必须为 read_only=true"
        }
        if ($null -ne $tool.input_schema.properties.PSObject.Properties['asOf']) {
            throw "工具 $($tool.name) 不得在入参中声明 asOf（应放于 agent 令牌）"
        }
    }
    Write-Host "[OK] contracts/agent/ 静态契约检查通过（9 个只读工具）"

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
            & $mvnPath -q '-Dtest=AgentContractsTest,AgentEvalSkeletonTest,AgentEvalDatasetV1Test' test
            if ($LASTEXITCODE -ne 0) {
                throw "Java 契约/评测单测失败，退出码: $LASTEXITCODE"
            }
            Write-Host "[OK] Maven 契约与评测集测试通过"
        } else {
            Write-Warning "未检测到 mvn，已跳过 Java 单测（请本地执行 mvn -Dtest=AgentContractsTest,AgentEvalSkeletonTest,AgentEvalDatasetV1Test test）"
        }
    }

    if (-not $SkipPythonSelfTest) {
        $global:LASTEXITCODE = 0
        & (Join-Path $repoRoot 'scripts/score-agent-eval.ps1') `
            -Dataset (Join-Path $repoRoot 'eval/agent-v1/dataset-skeleton.json') `
            -SelfTest `
            -Output (Join-Path $repoRoot 'target/agent-eval-skeleton-selftest.json')
        if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
            throw "评测集骨架评分自检失败，退出码: $LASTEXITCODE"
        }
        $global:LASTEXITCODE = 0
        & (Join-Path $repoRoot 'scripts/score-agent-eval.ps1') `
            -Dataset (Join-Path $repoRoot 'eval/agent-v1/dataset-v1.json') `
            -SelfTest `
            -Output (Join-Path $repoRoot 'target/agent-eval-v1-selftest.json')
        if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
            throw "第 5 步评测集评分自检失败，退出码: $LASTEXITCODE"
        }
        Write-Host "[OK] 评测评分脚本自检通过，报告已写入 target/agent-eval-v1-selftest.json"
    }
} finally {
    Pop-Location
}
