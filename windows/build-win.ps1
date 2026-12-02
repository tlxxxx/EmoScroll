param([string]$RuntimeZip, [string]$OutputDirectory)
$ErrorActionPreference='Stop'
$project = $PSScriptRoot
$root = Split-Path -Parent $project
$package = Get-Content (Join-Path $project 'package.json') -Raw | ConvertFrom-Json
$runtime = $package.devDependencies.electron
$release = "electron-v$runtime-win32-x64.zip"
if (!$OutputDirectory) { $OutputDirectory = Join-Path $root 'dist' }
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null

$checksumFile = Join-Path $project 'node_modules/electron/checksums.json'
$modules = Join-Path $project 'node_modules'
$markdownIt = Join-Path $modules 'markdown-it/dist/browser/markdown-it.umd.min.js'
$fflate = Join-Path $modules 'fflate/umd/index.js'
$pdfLib = Join-Path $modules 'pdf-lib/dist/pdf-lib.min.js'
if (@($checksumFile,$markdownIt,$fflate,$pdfLib).Where({ !(Test-Path -LiteralPath $_) }).Count) {
    Push-Location $project
    try {
        npm.cmd ci --ignore-scripts --no-audit --no-fund
        if ($LASTEXITCODE) { throw 'Windows build dependency installation failed' }
    } finally { Pop-Location }
}
$checksums = Get-Content $checksumFile -Raw | ConvertFrom-Json
if (!$RuntimeZip) {
    $RuntimeZip = Join-Path $env:TEMP $release
    if (!(Test-Path -LiteralPath $RuntimeZip)) {
        & curl.exe --fail --location --retry 2 --output $RuntimeZip "https://github.com/electron/electron/releases/download/v$runtime/$release"
        if ($LASTEXITCODE) { throw 'Electron download failed' }
    }
}
if ((Get-FileHash -LiteralPath $RuntimeZip).Hash -ne $checksums.$release) { throw 'Electron checksum mismatch' }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$stage = Join-Path $OutputDirectory ('windows-stage-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage | Out-Null
[IO.Compression.ZipFile]::ExtractToDirectory([IO.Path]::GetFullPath($RuntimeZip), $stage)
$sourceExe = Join-Path $stage 'electron.exe'
$binary = [IO.File]::ReadAllBytes($sourceExe)
$header = [BitConverter]::ToInt32($binary, 0x3c)
if ([BitConverter]::ToUInt16($binary, $header + 4) -ne 0x8664) { throw 'Runtime is not Windows x64' }
$exe = Join-Path $stage '心事卷轴.exe'
Move-Item -LiteralPath $sourceExe -Destination $exe

$application = Join-Path $stage 'resources/app'
New-Item -ItemType Directory -Path $application | Out-Null
foreach($file in @('main.cjs','preload.cjs','vault.cjs','sync.cjs','writing-export.cjs','package.json','ui')) {
    Copy-Item -LiteralPath (Join-Path $project $file) -Destination $application -Recurse
}
foreach ($assets in @('markdown','writing')) {
    Copy-Item -LiteralPath (Join-Path $root ('app/src/main/assets/' + $assets)) -Destination $application -Recurse
}
$vendor = Join-Path $application 'writing-vendor'
New-Item -ItemType Directory -Path $vendor | Out-Null
Copy-Item -LiteralPath $markdownIt -Destination (Join-Path $vendor 'markdown-it.cjs')
Copy-Item -LiteralPath $fflate -Destination (Join-Path $vendor 'fflate.cjs')
Copy-Item -LiteralPath $pdfLib -Destination (Join-Path $vendor 'pdf-lib.cjs')
Copy-Item -LiteralPath (Join-Path $modules 'markdown-it/LICENSE') -Destination (Join-Path $vendor 'markdown-it-LICENSE.txt')
Copy-Item -LiteralPath (Join-Path $modules 'fflate/LICENSE') -Destination (Join-Path $vendor 'fflate-LICENSE.txt')
Copy-Item -LiteralPath (Join-Path $modules 'pdf-lib/LICENSE.md') -Destination (Join-Path $vendor 'pdf-lib-LICENSE.txt')
Copy-Item -LiteralPath (Join-Path $project '使用说明.txt') -Destination $stage
$archiveFile = Join-Path $OutputDirectory "心事卷轴_Windows_x64_$($package.version).zip"
$pendingArchive = $archiveFile + '.' + [guid]::NewGuid().ToString('N') + '.tmp'
$archive = [IO.Compression.ZipFile]::Open($pendingArchive, [IO.Compression.ZipArchiveMode]::Create)
try {
    foreach($file in Get-ChildItem -LiteralPath $stage -Recurse -File) {
        $entry = $file.FullName.Substring($stage.Length + 1).Replace('\','/')
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$file.FullName,$entry)
    }
} finally { $archive.Dispose() }
Move-Item -LiteralPath $pendingArchive -Destination $archiveFile -Force
Get-Item -LiteralPath $archiveFile | Select-Object FullName,Length
$exe

