param(
    [ValidateSet('seed', 'verify')]
    [string]$Mode = 'seed',
    [Nullable[long]]$Seed = $null,
    [Nullable[double]]$NoiseRate = $null,
    [string]$Policy = 'seed/review-policy.json',
    [string]$StorageDir = '',
    [string]$ReferenceTime = '',
    [string]$ReportJson = '',
    [string]$DbUrl = '',
    [switch]$SkipCompile
)

$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
Push-Location $repoRoot
try {
    if ($Mode -eq 'seed' -and [string]::IsNullOrWhiteSpace($env:REPAIR_SEED_DEMO_PASSWORD)) {
        throw "环境变量 REPAIR_SEED_DEMO_PASSWORD 未设置或为空。严禁使用内置默认密码，请先在当前会话中设置后再运行，例如：`$env:REPAIR_SEED_DEMO_PASSWORD = '<你的演示密码>'"
    }
    if ([string]::IsNullOrWhiteSpace($env:REPAIR_SEED_DB_USERNAME)) {
        throw "环境变量 REPAIR_SEED_DB_USERNAME 未设置，请先配置 MySQL 用户名。"
    }
    if ($null -eq $env:REPAIR_SEED_DB_PASSWORD) {
        throw "环境变量 REPAIR_SEED_DB_PASSWORD 未设置，请先配置 MySQL 密码。"
    }

    $javaExe = if ($env:JAVA_HOME) {
        Join-Path $env:JAVA_HOME 'bin/java.exe'
    } else {
        (Get-Command java.exe -ErrorAction Stop).Source
    }
    if (!(Test-Path -LiteralPath $javaExe)) {
        throw "未找到 java.exe，请设置 JAVA_HOME（要求 JDK 21）。"
    }

    $mvnCmd = Get-Command mvn.cmd -ErrorAction SilentlyContinue
    if (!$mvnCmd) {
        $mvnCmd = Get-Command mvn -ErrorAction SilentlyContinue
    }
    $mvnPath = if ($mvnCmd) {
        $mvnCmd.Source
    } else {
        $wrapperMvn = Get-ChildItem -Path (Join-Path $env:USERPROFILE '.m2/wrapper/dists') -Filter 'mvn.cmd' -Recurse -ErrorAction SilentlyContinue |
            Select-Object -First 1 -ExpandProperty FullName
        if (!$wrapperMvn) {
            throw "未找到 Maven（mvn），请将其加入 PATH。"
        }
        $wrapperMvn
    }

    $targetDir = Join-Path $repoRoot 'target'
    $cpFile = Join-Path $targetDir 'seed-runtime-classpath.txt'
    $classesDir = Join-Path $targetDir 'classes'
    if (!$SkipCompile -or !(Test-Path -LiteralPath $classesDir) -or !(Test-Path -LiteralPath $cpFile)) {
        New-Item -ItemType Directory -Path $targetDir -Force | Out-Null
        & $mvnPath -q -DskipTests compile dependency:build-classpath "-Dmdep.outputFile=$cpFile"
        if ($LASTEXITCODE -ne 0) {
            throw "Maven 编译或构建运行类路径失败，退出码: $LASTEXITCODE"
        }
    }

    $depsCp = (Get-Content -LiteralPath $cpFile -Raw).Trim()
    $fullCp = "$classesDir;$depsCp"

    $cliArgs = [System.Collections.Generic.List[string]]::new()
    $cliArgs.Add($Mode)
    if ($null -ne $Seed) { $cliArgs.Add("--seed=$Seed") }
    if ($null -ne $NoiseRate) { $cliArgs.Add("--noise-rate=$NoiseRate") }
    if (![string]::IsNullOrWhiteSpace($Policy)) { $cliArgs.Add("--policy=$Policy") }
    if (![string]::IsNullOrWhiteSpace($StorageDir)) { $cliArgs.Add("--storage-dir=$StorageDir") }
    if (![string]::IsNullOrWhiteSpace($ReferenceTime)) { $cliArgs.Add("--reference-time=$ReferenceTime") }
    if (![string]::IsNullOrWhiteSpace($ReportJson)) { $cliArgs.Add("--report-json=$ReportJson") }
    if (![string]::IsNullOrWhiteSpace($DbUrl)) { $cliArgs.Add("--db-url=$DbUrl") }

    & $javaExe '-Dfile.encoding=UTF-8' -cp $fullCp com.gaofeng.repair.seed.RepairSeedCli @cliArgs
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
} finally {
    Pop-Location
}
