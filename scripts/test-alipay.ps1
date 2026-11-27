param([switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
$repoPath = Split-Path -Parent $PSScriptRoot
Push-Location -LiteralPath $repoPath
try {
    if (!$SkipBuild) {
        & mvn -pl ruoyi-admin -am -DskipTests package -q
        if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
    }
    $dependencyPath = Join-Path $repoPath 'ruoyi-system/target/alipay-checks'
    New-Item -ItemType Directory -Force -Path $dependencyPath | Out-Null
    Push-Location -LiteralPath $dependencyPath
    try {
        & jar xf (Join-Path $repoPath 'ruoyi-admin/target/ruoyi-admin.jar') BOOT-INF/lib
        if ($LASTEXITCODE -ne 0) { throw 'Could not extract test dependencies' }
    } finally { Pop-Location }
    $testClasspath = @(
        (Join-Path $repoPath 'ruoyi-system/target/test-classes'),
        (Join-Path $repoPath 'ruoyi-system/target/classes'),
        (Join-Path $repoPath 'ruoyi-common/target/classes'),
        (Join-Path $dependencyPath 'BOOT-INF/lib/*')
    ) -join ';'
    $logConfig = '-Dlogback.configurationFile=' + (Join-Path $repoPath 'ruoyi-system/src/test/resources/alipay-checks-logback.xml')
    & java '-Dfile.encoding=UTF-8' $logConfig -cp $testClasspath com.ruoyi.auction.service.AlipayPaymentChecks
    if ($LASTEXITCODE -ne 0) { throw 'Alipay offline checks failed' }
    & java '-Dfile.encoding=UTF-8' $logConfig -cp $testClasspath com.ruoyi.auction.service.PayPalClientChecks
    if ($LASTEXITCODE -ne 0) { throw 'PayPal protocol regression checks failed' }
}
finally { Pop-Location }
