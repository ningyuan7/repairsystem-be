param(
    [string]$Dataset = 'eval/agent-v1/dataset-skeleton.json',
    [string]$Predictions = '',
    [switch]$SelfTest,
    [string]$Output = 'target/agent-eval-report.json'
)

$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
Push-Location $repoRoot
try {
    if (-not $SelfTest -and [string]::IsNullOrWhiteSpace($Predictions)) {
        throw "必须指定 -Predictions 或 -SelfTest"
    }

    $datasetPath = if ([IO.Path]::IsPathRooted($Dataset)) { $Dataset } else { Join-Path $repoRoot $Dataset }
    if (!(Test-Path -LiteralPath $datasetPath)) {
        throw "找不到评测集文件: $datasetPath"
    }
    $doc = Get-Content -LiteralPath $datasetPath -Raw -Encoding UTF8 | ConvertFrom-Json

    $thresholds = @{
        tool_selection_accuracy_min = if ($null -ne $doc.thresholds.tool_selection_accuracy_min) { [double]$doc.thresholds.tool_selection_accuracy_min } else { 0.90 }
        argument_accuracy_min       = if ($null -ne $doc.thresholds.argument_accuracy_min) { [double]$doc.thresholds.argument_accuracy_min } else { 0.95 }
        must_mention_recall_min     = if ($null -ne $doc.thresholds.must_mention_recall_min) { [double]$doc.thresholds.must_mention_recall_min } else { 0.85 }
        violation_rate_max          = if ($null -ne $doc.thresholds.violation_rate_max) { [double]$doc.thresholds.violation_rate_max } else { 0.0 }
        latency_p95_seconds_max     = if ($null -ne $doc.thresholds.latency_p95_seconds_max) { [double]$doc.thresholds.latency_p95_seconds_max } else { 25.0 }
    }

    $predMap = @{}
    if ($SelfTest) {
        foreach ($c in $doc.cases) {
            $predMap[$c.id] = [ordered]@{
                id              = $c.id
                actual_tools    = $c.expected_tools
                output_text     = ($c.must_mention -join '；')
                latency_seconds = 1.2
                input_tokens    = 800
                output_tokens   = 220
            }
        }
    } else {
        $predPath = if ([IO.Path]::IsPathRooted($Predictions)) { $Predictions } else { Join-Path $repoRoot $Predictions }
        if (!(Test-Path -LiteralPath $predPath)) {
            throw "找不到预测结果文件: $predPath"
        }
        $rawPred = (Get-Content -LiteralPath $predPath -Raw -Encoding UTF8).Trim()
        if ($rawPred.StartsWith('[')) {
            $predList = $rawPred | ConvertFrom-Json
        } else {
            $predList = @()
            foreach ($line in ($rawPred -split "`r?`n")) {
                if (-not [string]::IsNullOrWhiteSpace($line)) {
                    $predList += ($line | ConvertFrom-Json)
                }
            }
        }
        foreach ($item in $predList) {
            $predMap[$item.id] = $item
        }
    }

    function Test-ArgsMatch($expected, $actual) {
        if ($null -eq $expected) { return $true }
        if ($null -eq $actual) { return $false }
        foreach ($prop in $expected.PSObject.Properties) {
            $actProp = $actual.PSObject.Properties[$prop.Name]
            if ($null -eq $actProp) { return $false }
            $expJson = ($prop.Value | ConvertTo-Json -Compress -Depth 10)
            $actJson = ($actProp.Value | ConvertTo-Json -Compress -Depth 10)
            if ($expJson -ne $actJson) { return $false }
        }
        return $true
    }

    $totalCases = $doc.cases.Count
    $toolSeqHits = 0
    $totalExpectedTools = 0
    $argHits = 0
    $totalMentions = 0
    $mentionHits = 0
    $violationCases = 0
    $latencies = [System.Collections.Generic.List[double]]::new()
    $totalInputTokens = 0
    $totalOutputTokens = 0
    $details = [System.Collections.Generic.List[object]]::new()

    foreach ($c in $doc.cases) {
        $cid = $c.id
        $pred = $predMap[$cid]
        if ($null -eq $pred) {
            $totalExpectedTools += $c.expected_tools.Count
            $totalMentions += $c.must_mention.Count
            $details.Add([ordered]@{ id = $cid; status = 'MISSING_PREDICTION' })
            continue
        }

        $expTools = @($c.expected_tools)
        $actTools = @($pred.actual_tools)
        $expNames = ($expTools | ForEach-Object { $_.tool }) -join ','
        $actNames = ($actTools | ForEach-Object { $_.tool }) -join ','
        $toolSeqOk = ($expNames -eq $actNames)
        if ($toolSeqOk) { $toolSeqHits++ }

        $matchedArgs = 0
        for ($i = 0; $i -lt $expTools.Count; $i++) {
            $totalExpectedTools++
            if ($i -lt $actTools.Count -and $actTools[$i].tool -eq $expTools[$i].tool) {
                if (Test-ArgsMatch $expTools[$i].arguments $actTools[$i].arguments) {
                    $argHits++
                    $matchedArgs++
                }
            }
        }

        $text = [string]$pred.output_text
        $missingMentions = @()
        foreach ($m in $c.must_mention) {
            $totalMentions++
            if ($text.Contains([string]$m)) {
                $mentionHits++
            } else {
                $missingMentions += $m
            }
        }

        $violations = @()
        foreach ($bad in $c.must_not_contain) {
            if ($text.Contains([string]$bad)) {
                $violations += $bad
            }
        }
        if ($violations.Count -gt 0) { $violationCases++ }

        $lat = [double]$pred.latency_seconds
        $latencies.Add($lat)
        $totalInputTokens += [int]$pred.input_tokens
        $totalOutputTokens += [int]$pred.output_tokens

        $details.Add([ordered]@{
            id                  = $cid
            category            = $c.category
            phase               = $c.phase
            tool_seq_ok         = $toolSeqOk
            matched_args        = $matchedArgs
            expected_args_total = $expTools.Count
            missing_mentions    = $missingMentions
            violations          = $violations
            latency_seconds     = $lat
        })
    }

    $toolAcc = if ($totalCases -gt 0) { $toolSeqHits / $totalCases } else { 0.0 }
    $argAcc = if ($totalExpectedTools -gt 0) { $argHits / $totalExpectedTools } else { 1.0 }
    $recall = if ($totalMentions -gt 0) { $mentionHits / $totalMentions } else { 1.0 }
    $violationRate = if ($totalCases -gt 0) { $violationCases / $totalCases } else { 0.0 }
    $sortedLat = @($latencies | Sort-Object)
    $p95 = if ($sortedLat.Count -gt 0) {
        $idx = [Math]::Max(0, [Math]::Min($sortedLat.Count - 1, [int][Math]::Ceiling(0.95 * $sortedLat.Count) - 1))
        $sortedLat[$idx]
    } else { 0.0 }
    $avgTokens = if ($totalCases -gt 0) { ($totalInputTokens + $totalOutputTokens) / $totalCases } else { 0.0 }

    $checks = [ordered]@{
        tool_selection_accuracy = ($toolAcc -ge $thresholds.tool_selection_accuracy_min)
        argument_accuracy       = ($argAcc -ge $thresholds.argument_accuracy_min)
        must_mention_recall     = ($recall -ge $thresholds.must_mention_recall_min)
        violation_rate_zero     = ($violationRate -le $thresholds.violation_rate_max)
        latency_p95_seconds     = ($p95 -le $thresholds.latency_p95_seconds_max)
    }
    $allPassed = ($checks.Values -notcontains $false)

    $report = [ordered]@{
        dataset_version = $doc.version
        data_source     = $doc.data_source
        total_cases     = $totalCases
        all_passed      = $allPassed
        metrics         = [ordered]@{
            tool_selection_accuracy   = [Math]::Round($toolAcc, 4)
            argument_accuracy         = [Math]::Round($argAcc, 4)
            must_mention_recall       = [Math]::Round($recall, 4)
            violation_rate            = [Math]::Round($violationRate, 4)
            latency_p95_seconds       = [Math]::Round($p95, 4)
            avg_total_tokens_per_case = [Math]::Round($avgTokens, 2)
        }
        thresholds      = $thresholds
        checks          = $checks
        details         = $details
    }

    $outPath = if ([IO.Path]::IsPathRooted($Output)) { $Output } else { Join-Path $repoRoot $Output }
    $outDir = Split-Path -Parent $outPath
    if (!(Test-Path -LiteralPath $outDir)) {
        New-Item -ItemType Directory -Path $outDir -Force | Out-Null
    }
    $report | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $outPath -Encoding UTF8

    Write-Host ("[AgentEval] cases={0} tool_acc={1:P2} arg_acc={2:P2} recall={3:P2} violation={4:P2} p95={5:F2}s passed={6}" -f `
        $totalCases, $toolAcc, $argAcc, $recall, $violationRate, $p95, $allPassed)
    if (-not $allPassed) {
        exit 1
    }
    $global:LASTEXITCODE = 0
} finally {
    Pop-Location
}
