$ErrorActionPreference = 'Stop'
$projectDir = Split-Path $PSScriptRoot -Parent
$testOutput = Join-Path $projectDir 'app\build\core-tests'
New-Item -ItemType Directory -Force $testOutput | Out-Null
& javac --release 17 -encoding UTF-8 -d $testOutput (Join-Path $projectDir 'app\src\main\java\ir\motioncam\EventWindow.java') (Join-Path $projectDir 'app\src\main\java\ir\motioncam\MotionDetector.java') (Join-Path $PSScriptRoot 'CoreChecks.java')
if ($LASTEXITCODE -ne 0) { throw 'Core compilation failed' }
& java -cp $testOutput CoreChecks
if ($LASTEXITCODE -ne 0) { throw 'Core checks failed' }
