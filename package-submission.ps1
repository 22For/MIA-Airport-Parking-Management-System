# Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067)
param(
    [Parameter(Mandatory=$true)][string]$OutputDirectory,
    [string]$DbSql,
    [string]$Maven = 'mvn',
    [switch]$SkipTests,
    [string]$SampleDbSql
)
$ErrorActionPreference = 'Stop'
$miaRoot = $PSScriptRoot
$miaOutput = [System.IO.Path]::GetFullPath($OutputDirectory)
if (Test-Path -LiteralPath $miaOutput) { throw 'OutputDirectory already exists; choose a NEW folder.' }
if ($DbSql -and $SampleDbSql) { throw 'Supply either DbSql or SampleDbSql.' }
if ($DbSql -and !(Test-Path -LiteralPath $DbSql -PathType Leaf)) { throw 'DbSql file does not exist.' }
if ($DbSql) { $DbSql = (Resolve-Path -LiteralPath $DbSql).Path }
if ($SampleDbSql -and !(Test-Path -LiteralPath $SampleDbSql -PathType Leaf)) { throw 'SampleDbSql file does not exist.' }
if ($SampleDbSql) { $SampleDbSql = (Resolve-Path -LiteralPath $SampleDbSql).Path }
Push-Location $miaRoot
try {
    $untracked = @(git ls-files --others --exclude-standard -- src/main/java src/test/java src/main/resources src/test/resources files/config files/resources)
    if ($LASTEXITCODE -ne 0) { throw 'Could not verify the Git file list.' }
    if ($untracked.Count) { throw ("Review untracked application files before packaging. " + ($untracked -join ', ')) }
    $miaArgs = @('clean', 'package', '-Dstyle.color=never')
    if ($SkipTests) { $miaArgs += '-DskipTests' }
    & $Maven @miaArgs
    if ($LASTEXITCODE -ne 0) { throw 'Maven package failed.' }
    $miaTracked = @(git ls-files)
    if ($LASTEXITCODE -ne 0) { throw 'Packaging needs a Git checkout to exclude private/untracked files.' }
    Add-Type -AssemblyName System.IO.Compression
    New-Item -ItemType Directory -Path $miaOutput | Out-Null
    Copy-Item -LiteralPath (Join-Path $miaRoot 'target/project.jar') -Destination (Join-Path $miaOutput 'project.jar')
    Copy-Item -LiteralPath (Join-Path $miaRoot 'README.txt') -Destination (Join-Path $miaOutput 'README.txt')
    function Write-MiaZip([string]$name, [string[]]$paths, [string[]]$supportPaths = @()) {
        $stream = [System.IO.File]::Open((Join-Path $miaOutput $name), [System.IO.FileMode]::CreateNew)
        $zip = [System.IO.Compression.ZipArchive]::new($stream, [System.IO.Compression.ZipArchiveMode]::Create)
        try {
            foreach ($path in (@($paths) + @($supportPaths))) {
                $archivePath = if ($path -in $supportPaths) { "files/resources/source-support/$path" } else { $path }
                $entry = $zip.CreateEntry($archivePath.Replace('\','/'), [System.IO.Compression.CompressionLevel]::Optimal)
                $source = [System.IO.File]::OpenRead((Join-Path $miaRoot $path))
                $destination = $entry.Open()
                try { $source.CopyTo($destination) } finally { $source.Dispose(); $destination.Dispose() }
            }
        } finally { $zip.Dispose(); $stream.Dispose() }
    }
    $miaSources = @($miaTracked | Where-Object { $_ -match '^src/(main|test)/java/.+\.java$' })
    $miaSupport = @($miaTracked | Where-Object { $_ -match '^src/(main|test)/resources/|^docs/.+\.(md|patch)$|^(pom.xml|README.md|README.txt|FIELD_REFERENCE.md|package-submission.ps1)$' })
    $miaResources = @($miaTracked | Where-Object { $_ -match '^files/((config|resources)/|TEAM\.txt$)' })
    if (!$miaSources -or !$miaResources) { throw 'No tracked source/configuration files found.' }
    if ($miaSources | Where-Object { $_ -in $miaResources }) { throw 'Archive paths must be disjoint for extraction into one folder.' }
    Write-MiaZip 'sources.zip' $miaSources
    Write-MiaZip 'files.zip' $miaResources $miaSupport
    if ($DbSql) { Copy-Item -LiteralPath $DbSql -Destination (Join-Path $miaOutput 'db.sql') }
    if ($SampleDbSql) {
        $miaSampleOutput = Join-Path $miaOutput 'db.sql'
        Copy-Item -LiteralPath $SampleDbSql -Destination $miaSampleOutput
        $miaFlightSetup = [IO.File]::ReadAllText((Join-Path $miaRoot 'files/resources/sample-timetable-on-import.sql'))
        [IO.File]::AppendAllText($miaSampleOutput, [Environment]::NewLine + $miaFlightSetup, [Text.UTF8Encoding]::new($false))
    }
    if ($DbSql -or $SampleDbSql) {
        $sqlFile = Join-Path $miaOutput 'db.sql'
        $text = [IO.File]::ReadAllText($sqlFile)
        $header = '-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067)'
        if (!$text.StartsWith($header)) {
            [IO.File]::WriteAllText($sqlFile, $header + [Environment]::NewLine + $text, [Text.UTF8Encoding]::new($false))
        }
    }
    Write-Output "Prepared: $miaOutput"
    Write-Output 'Still required: final project-report.pdf with the Youku video URL.'
} finally { Pop-Location }
