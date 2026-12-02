param(
    [Parameter(Mandatory)][string]$Jdk,
    [Parameter(Mandatory)][string]$BuildTools,
    [Parameter(Mandatory)][string]$AndroidJar,
    [string]$SigningKey,
    [string]$D8Jar,
    [string]$Output
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$project = $PSScriptRoot
if (!$SigningKey) { $SigningKey = Join-Path $project '.signing\local.p12' }
if (!$Output) { $Output = Join-Path $project 'dist\EmoScroll-Rebuilt.apk' }

function Run([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed with exit code $LASTEXITCODE" }
}

$src = Join-Path $project 'app\src\main'
$env:JAVA_HOME = $Jdk
$work = Join-Path $project ('build\' + [guid]::NewGuid().ToString('N'))
$classes = Join-Path $work 'classes'
$dex = Join-Path $work 'dex'
$package = Join-Path $work 'linked.apk'
$aligned = Join-Path $work 'aligned.apk'
$pdfBoxAar = Join-Path $project 'lib\pdfbox-android-2.0.27.0.aar'
$pdfBoxJar = Join-Path $work 'pdfbox-android.jar'
New-Item -ItemType Directory -Path $classes,$dex,(Split-Path -Parent $Output),(Split-Path -Parent $SigningKey) -Force | Out-Null

Add-Type -AssemblyName System.IO.Compression.FileSystem
$pdfBox = [IO.Compression.ZipFile]::OpenRead($pdfBoxAar)
try {
    [IO.Compression.ZipFileExtensions]::ExtractToFile($pdfBox.GetEntry('classes.jar'), $pdfBoxJar)
} finally { $pdfBox.Dispose() }

$aapt = Join-Path $BuildTools 'aapt2.exe'
$flat = Join-Path $work 'resources.zip'
Run $aapt @('compile', '--dir', (Join-Path $src 'res'), '-o', $flat)
Run $aapt @('link', '-o', $package, '-I', $AndroidJar, '--manifest', (Join-Path $src 'AndroidManifest.xml'), '-R', $flat, '--auto-add-overlay')
$libraries = @('commonmark-0.21.0.jar','commonmark-ext-gfm-tables-0.21.0.jar','commonmark-ext-gfm-strikethrough-0.21.0.jar') |
    ForEach-Object { Join-Path $project ('lib\' + $_) }
foreach ($library in $libraries) {
    if (!(Test-Path -LiteralPath $library)) { throw "Missing dependency: $library" }
}
$libraries += $pdfBoxJar
$classpath = (@($AndroidJar) + $libraries) -join [IO.Path]::PathSeparator
$sources = @(Get-ChildItem -LiteralPath (Join-Path $src 'java') -Filter '*.java' -Recurse | ForEach-Object FullName)
Run (Join-Path $Jdk 'bin\javac.exe') (@('-encoding', 'UTF-8', '--release', '8', '-classpath', $classpath, '-d', $classes) + $sources)
if (!$D8Jar) { $D8Jar = Join-Path $BuildTools 'lib\d8.jar' }
$classFiles = @(Get-ChildItem -LiteralPath $classes -Filter '*.class' -Recurse | ForEach-Object FullName)
Run (Join-Path $Jdk 'bin\java.exe') (@('-cp', $D8Jar, 'com.android.tools.r8.D8', '--lib', $AndroidJar, '--min-api', '23', '--output', $dex) + $classFiles + $libraries)
$apk = [IO.Compression.ZipFile]::Open($package, [IO.Compression.ZipArchiveMode]::Update)
try {
    foreach ($file in Get-ChildItem -LiteralPath $dex -Filter '*.dex') {
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk, $file.FullName, $file.Name)
    }
    $assets = Join-Path $src 'assets'
    foreach ($file in Get-ChildItem -LiteralPath $assets -Recurse -File) {
        $entry = $file.FullName.Substring($assets.Length + 1).Replace('\', '/')
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk, $file.FullName, "assets/$entry")
    }
    $pdfBox = [IO.Compression.ZipFile]::OpenRead($pdfBoxAar)
    try {
        foreach ($entry in $pdfBox.Entries) {
            if (!$entry.Name -or !$entry.FullName.StartsWith('assets/')) { continue }
            $source = $entry.Open()
            try {
                $target = $apk.CreateEntry($entry.FullName).Open()
                try { $source.CopyTo($target) } finally { $target.Dispose() }
            } finally { $source.Dispose() }
        }
    } finally { $pdfBox.Dispose() }
    foreach ($license in @('commonmark-LICENSE.txt','pdfbox-android-LICENSE.txt','pdfbox-NOTICE.txt')) {
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $apk, (Join-Path $project ("lib\" + $license)), "assets/licenses/$license")
    }
} finally { $apk.Dispose() }
Run (Join-Path $BuildTools 'zipalign.exe') @('-f','4',$package,$aligned)

# This password protects a local development key. Keep the keystore to install updates.
if (!(Test-Path -LiteralPath $SigningKey)) {
    Run (Join-Path $Jdk 'bin\keytool.exe') @('-genkeypair','-keystore',$SigningKey,'-storetype','PKCS12',
        '-alias','emoscroll-local','-storepass','android','-keyalg','RSA','-keysize','2048',
        '-validity','10000','-dname','CN=EmoScroll Local')
}
$signer = Join-Path $BuildTools 'lib\apksigner.jar'
$java = Join-Path $Jdk 'bin\java.exe'
Run $java @('-jar',$signer,'sign','--ks',$SigningKey,'--ks-key-alias','emoscroll-local',
    '--ks-pass','pass:android','--out',$Output,$aligned)
Run $java @('-jar',$signer,'verify','--verbose',$Output)
Run (Join-Path $BuildTools 'zipalign.exe') @('-c','4',$Output)
Get-Item -LiteralPath $Output | Select-Object FullName,Length

