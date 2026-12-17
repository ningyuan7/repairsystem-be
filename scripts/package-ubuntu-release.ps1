param()
$ErrorActionPreference='Stop'
$repairRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$repairTarget=Join-Path $repairRoot 'target'
$repairJar=Join-Path $repairTarget 'repair-system.jar'
$repairFrontend=Join-Path $repairTarget 'prelaunch/frontend-dist'
if(!(Test-Path -LiteralPath $repairJar) -or !(Test-Path -LiteralPath (Join-Path $repairFrontend 'index.html'))){throw 'Build backend jar and frontend dist under target/prelaunch/frontend-dist first'}
$repairStage=Join-Path $repairTarget ('ubuntu-package-'+[guid]::NewGuid().ToString('N'))
$repairPackage=Join-Path $repairStage 'repair-release'
New-Item -ItemType Directory -Path $repairPackage -Force|Out-Null
Copy-Item -LiteralPath $repairJar -Destination (Join-Path $repairPackage 'repair-system.jar')
Copy-Item -LiteralPath $repairFrontend -Destination (Join-Path $repairPackage 'frontend') -Recurse
New-Item -ItemType Directory -Path (Join-Path $repairPackage 'deploy')|Out-Null
Copy-Item -LiteralPath (Join-Path $repairRoot 'deploy/ubuntu22') -Destination (Join-Path $repairPackage 'deploy/ubuntu22') -Recurse
# ASCII archive paths avoid differing unzip filename decoding across platforms.
Move-Item -LiteralPath (Join-Path $repairPackage 'deploy/ubuntu22/完整上线操作.md') -Destination (Join-Path $repairPackage 'deploy/ubuntu22/deployment-guide.md')
New-Item -ItemType Directory -Path (Join-Path $repairPackage 'docs')|Out-Null
Copy-Item -LiteralPath (Join-Path $repairRoot 'docs/prelaunch-check-2026-10-30.md') -Destination (Join-Path $repairPackage 'docs/prelaunch-check-2026-10-30.md')
$repairTextEncoding=[Text.UTF8Encoding]::new($false)
foreach($repairText in Get-ChildItem -LiteralPath @((Join-Path $repairPackage 'deploy'),(Join-Path $repairPackage 'docs')) -File -Recurse){
    $repairNormalized=[IO.File]::ReadAllText($repairText.FullName).Replace("`r`n","`n").Replace('完整上线操作.md','deployment-guide.md')
    [IO.File]::WriteAllText($repairText.FullName,$repairNormalized,$repairTextEncoding)
}
[IO.File]::WriteAllText((Join-Path $repairPackage 'DEPLOYMENT-STATUS.txt'),"CANDIDATE FOR DEPLOYMENT VALIDATION ONLY`nFull integration regression and dependency security review remain open. See docs/prelaunch-check-2026-10-30.md.`nNo production credentials or keys included.`n",$repairTextEncoding)
$repairManifest=[Collections.Generic.List[string]]::new()
foreach($repairFile in Get-ChildItem -LiteralPath $repairPackage -File -Recurse|Sort-Object FullName){
    $repairRelative=$repairFile.FullName.Substring($repairPackage.Length+1).Replace('\','/')
    if($repairRelative -match '[^\x00-\x7F]'){throw "Non-ASCII archive path: $repairRelative"}
    if($repairRelative -match '(^|/)(config|data|node_modules|\.git)/|\.pem$|(^|/)\.env($|\.(?!example$))'){throw "Private/runtime file unexpectedly selected: $repairRelative"}
    $repairDigest=(Get-FileHash -LiteralPath $repairFile.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $repairManifest.Add($repairDigest+'  '+$repairRelative)
}
[IO.File]::WriteAllText((Join-Path $repairPackage 'SHA256SUMS'),([string]::Join("`n",$repairManifest)+"`n"),$repairTextEncoding)
$repairArchive=Join-Path $repairTarget 'repair-upload.zip'
Compress-Archive -LiteralPath $repairPackage -DestinationPath $repairArchive -CompressionLevel Optimal -Force
$repairArchiveInfo=Get-Item -LiteralPath $repairArchive
[PSCustomObject]@{archive=$repairArchive;sizeMiB=[math]::Round($repairArchiveInfo.Length/1MB,2);files=$repairManifest.Count;sha256=(Get-FileHash -LiteralPath $repairArchive -Algorithm SHA256).Hash}|ConvertTo-Json
