param([string]$JavaHome = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'
$repoPath = Split-Path -Parent $PSScriptRoot
$outputPath = Join-Path $repoPath 'ruoyi-system/target/shouqianba-protocol-checks'
New-Item -ItemType Directory -Force -Path $outputPath | Out-Null
$javac = if ($JavaHome) { Join-Path $JavaHome 'bin/javac.exe' } else { 'javac' }
$java = if ($JavaHome) { Join-Path $JavaHome 'bin/java.exe' } else { 'java' }
$source = Join-Path $repoPath 'ruoyi-system/src/main/java/com/ruoyi/auction/service/ShouqianbaProtocol.java'
$test = Join-Path $repoPath 'ruoyi-system/src/test/java/com/ruoyi/auction/service/ShouqianbaProtocolChecks.java'
& $javac --release 8 -encoding UTF-8 -d $outputPath $source $test
if ($LASTEXITCODE -ne 0) { throw 'Shouqianba protocol compilation failed' }
& $java '-Dfile.encoding=UTF-8' -cp $outputPath com.ruoyi.auction.service.ShouqianbaProtocolChecks
if ($LASTEXITCODE -ne 0) { throw 'Shouqianba protocol checks failed' }
