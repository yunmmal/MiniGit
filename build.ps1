param([switch]$RunTests, [switch]$RunBenchmarks)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$outClasses = Join-Path $root "build\classes"
$testClasses = Join-Path $root "build\test-classes"
if (Test-Path $outClasses) { Remove-Item $outClasses -Recurse -Force }
if (Test-Path $testClasses) { Remove-Item $testClasses -Recurse -Force }
New-Item -ItemType Directory -Path $outClasses -Force | Out-Null

$srcFiles = Get-ChildItem (Join-Path $root "src") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
& javac --release 21 -encoding UTF-8 -d $outClasses $srcFiles
if ($LASTEXITCODE -ne 0) { throw "javac src failed" }

$jarPath = Join-Path $root "minigit.jar"
& jar --create --file $jarPath --main-class com.yunmmal.minigit.Main -C $outClasses .
if ($LASTEXITCODE -ne 0) { throw "jar create failed" }
Write-Host "Built: $jarPath ($((Get-Item $jarPath).Length) bytes)"

if ($RunTests) {
    New-Item -ItemType Directory -Path $testClasses -Force | Out-Null
    $testFiles = Get-ChildItem (Join-Path $root "tests") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
    & javac --release 21 -encoding UTF-8 -cp $outClasses -d $testClasses $testFiles
    if ($LASTEXITCODE -ne 0) { throw "javac tests failed" }
    & java -cp "$outClasses;$testClasses" com.yunmmal.minigit.MiniGitTests
    if ($LASTEXITCODE -ne 0) { throw "MiniGit tests failed" }
}

if ($RunBenchmarks) {
    & java -jar $jarPath benchmark 1000
    if ($LASTEXITCODE -ne 0) { throw "MiniGit benchmark failed" }
}
