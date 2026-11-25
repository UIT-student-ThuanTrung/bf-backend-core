$ErrorActionPreference = 'Stop'
. (Join-Path (Split-Path $PSScriptRoot -Parent) 'test-required-routing.ps1')
$script:Checks = 0
function Check([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw $Message }
    $script:Checks++
}
function Reject([scriptblock]$Action) {
    $failed=$false
    try { & $Action | Out-Null } catch { $failed=$true }
    Check $failed 'Expected fail-closed guard.'
}

$testRoot=Join-Path $script:QaRepository 'build/qip-routing/safety-fixtures'
$run=[guid]::NewGuid().ToString('N')
$runRoot=Join-Path $testRoot $run
New-Item -ItemType Directory -Path $runRoot -Force | Out-Null
$state=@{RunId=$run;Suite='routing';Name=('bf-postgres-qa-'+$run);QaRoot=$testRoot;RunRoot=$runRoot;PasswordFile=(Join-Path $runRoot 'password.txt');ContainerId=('a'*64);ImageId=('sha256:'+('e'*64));CreateAttempted=$true}
function New-FakeContainer {
    return [pscustomobject]@{
        Id=('a'*64);Name=('/bf-postgres-qa-'+$run);Image=('sha256:'+('e'*64))
        Config=@{Labels=@{'bf.qa.run'=$run;'bf.qa.suite'='routing'}}
        NetworkSettings=@{Ports=@{'5432/tcp'=@(@{HostIp='127.0.0.1';HostPort='15432'})}}
        Mounts=@(@{Type='bind';Source=$state.PasswordFile;Destination='/run/secrets/qa-password';RW=$false},
                 @{Type='volume';Name=('b'*64);Destination='/var/lib/postgresql/data'})
    }
}
$script:FakeInfo=New-FakeContainer
$state.Context='default'
$state.Endpoint='unix:///var/run/docker.sock'
$script:FakeEndpoint=$state.Endpoint
$script:Removed=@()
$script:RemovalFails=$false
function Invoke-QaDocker([string[]]$Arguments) {
    switch ($Arguments[0]) {
        'context' { return (@{Endpoints=@{docker=@{Host=$script:FakeEndpoint}}} | ConvertTo-Json -Depth 5 -Compress) }
        'ps' { return ('a'*64) }
        'inspect' { return ($script:FakeInfo | ConvertTo-Json -Depth 10 -Compress) }
        'rm' {
            if ($script:RemovalFails) { throw 'simulated cleanup failure' }
            $script:Removed += ,$Arguments
        }
        default { throw 'Unexpected fake Docker call.' }
    }
}
try {
    $references=Get-QaBatch 'references'
    Check ($references.Databases.Count -eq 4 -and $references.Databases.RECIPE -eq 'recipe_reference_test') 'References require four exact QA databases.'
    Check ($references.Tasks.Count -eq 1 -and $references.Tasks[0] -eq 'order-service:referenceProvidersTest') 'References require their dedicated task.'
    Check ((Get-QaBatch 'routing').Databases.Count -eq 3) 'Existing routing fixture remains three-provider.'
    Reject { Get-QaBatch 'unrecognized' }
    Assert-QaLocalEndpoint 'unix:///var/run/docker.sock'
    Assert-QaLocalEndpoint 'npipe:////./pipe/docker_engine'
    Assert-QaJavaVersion 'openjdk version "21.0.12"'
    Reject { Assert-QaJavaVersion 'java version "25.0.4"' }
    Reject { Assert-QaJavaVersion 'unavailable' }
    foreach($endpoint in @('tcp://127.0.0.1:2375','ssh://host','tcp://remote:2376','')) { Reject { Assert-QaLocalEndpoint $endpoint } }
    Assert-QaDirectory $testRoot $runRoot $run
    Reject { Assert-QaDirectory $testRoot (Join-Path $testRoot '../outside') $run }
    Reject { Assert-QaDirectory $testRoot $runRoot 'not-a-guid' }
    Assert-QaContainer (New-FakeContainer) $state
    foreach($field in @('id','image','name','run','suite','port','mount','writable','volume')) {
        $bad=New-FakeContainer
        switch($field) {
            'id' {$bad.Id='c'*64}
            'image' {$bad.Image='sha256:'+('f'*64)}
            'name' {$bad.Name='/unrelated'}
            'run' {$bad.Config.Labels.'bf.qa.run'='d'*32}
            'suite' {$bad.Config.Labels.'bf.qa.suite'='catalog'}
            'port' {$bad.NetworkSettings.Ports.'5432/tcp'[0].HostIp='0.0.0.0'}
            'mount' {$bad.Mounts[0].Source=Join-Path $testRoot 'other.txt'}
            'writable' {$bad.Mounts[0].RW=$true}
            'volume' {$bad.Mounts[1].Name='existing-shared-volume'}
        }
        Reject { Assert-QaContainer $bad $state }
    }
    $script:FakeInfo=New-FakeContainer
    $script:FakeEndpoint='tcp://remote:2375'
    Reject { Remove-QaOwnedFixture $state }
    Check ($script:Removed.Count -eq 0) 'Remote context must not reach removal.'
    $script:FakeEndpoint=$state.Endpoint
    $script:FakeInfo.Name='/wrong'
    Reject { Remove-QaOwnedFixture $state }
    Check ($script:Removed.Count -eq 0 -and (Test-Path -LiteralPath $runRoot)) 'Refusal must retain resources.'
    $script:FakeInfo=New-FakeContainer
    $script:RemovalFails=$true
    Reject { Remove-QaOwnedFixture $state }
    Check (Test-Path -LiteralPath $runRoot) 'Cleanup failure must retain secret directory.'
    $script:RemovalFails=$false
    Reject { Use-QaOwnedFixture $state { throw 'simulated Gradle/test failure' } }
    Check ($script:Removed.Count -eq 1 -and -not (Test-Path -LiteralPath $runRoot)) 'Failed tests must clean only owned resources.'
    Check (($script:Removed[0] -join ' ') -eq ('rm --force --volumes '+('a'*64))) 'Cleanup must use exact owned ID.'
    # Exercise a real reparse/symlink in test-owned empty directories only.
    $targetId=[guid]::NewGuid().ToString('N')
    $target=Join-Path $testRoot $targetId
    New-Item -ItemType Directory -Path $target | Out-Null
    try {
        $linkType=if([IO.Path]::DirectorySeparatorChar -eq '\'){'Junction'}else{'SymbolicLink'}
        New-Item -ItemType $linkType -Path $runRoot -Target $target | Out-Null
        Reject { Assert-QaDirectory $testRoot $runRoot $run }
        Reject { Remove-QaOwnedFixture $state }
        Check ((Test-Path -LiteralPath $target) -and $script:Removed.Count -eq 1) 'Reparse refusal must not delete the target.'
    } finally {
        # Non-recursive link/empty-directory deletion, never traversing the link.
        if(Test-Path -LiteralPath $runRoot){[IO.Directory]::Delete($runRoot)}
        Assert-QaDirectory $testRoot $target $targetId
        [IO.Directory]::Delete($target)
    }
    $safe=Get-QaSafeLog "password 'ephemeral-secret'; spring.datasource.password=another-secret" 'ephemeral-secret'
    Check (-not $safe.Contains('ephemeral-secret') -and -not $safe.Contains('another-secret')) 'Secrets must be redacted.'
    Reject { Invoke-QaGradle 'module:task&evil' @{} '' $false }
    $realRepository=$script:QaRepository
    New-Item -ItemType Directory -Path (Join-Path $runRoot 'repo with spaces') -Force | Out-Null
    try {
        $script:QaRepository=Join-Path $runRoot 'repo with spaces'
        if([IO.Path]::DirectorySeparatorChar -eq '\'){
            $fake=@('@echo off','echo simulated Gradle','echo bound=%SERVER_ADDRESS%','echo password ''unseen-fake'' 1>&2','echo adapter-only-fake 1>&2','exit /b 7') -join [Environment]::NewLine
            $file=Join-Path $script:QaRepository 'gradlew.bat'
        }else{
            $fake=@('printf "%s\n" "simulated Gradle"','printf "%s\n" "bound=$SERVER_ADDRESS"','printf "%s\n" "password ''unseen-fake'' adapter-only-fake" >&2','exit 7') -join [Environment]::NewLine
            $file=Join-Path $script:QaRepository 'gradlew'
        }
        [IO.File]::WriteAllText($file,$fake,[Text.UTF8Encoding]::new($false))
        $log=Join-Path $runRoot 'adapter.log'
        $result=Invoke-QaGradle 'order-service:tenantIsolationTest' @{QA_PASSWORD='adapter-only-fake';SERVER_ADDRESS='0.0.0.0'} $log $false
        $text=[IO.File]::ReadAllText($log)
        Check ($result.exitCode -eq 7) 'Adapter must preserve nonzero native exit.'
        Check ($text.Contains('simulated Gradle')) 'Adapter must capture stdout with space-containing wrapper paths.'
        Check ($text.Contains('bound=127.0.0.1')) 'Adapter must force loopback HTTP binding.'
        Check (-not $text.Contains('unseen-fake') -and -not $text.Contains('adapter-only-fake')) 'Adapter must redact stdout/stderr secrets.'
        Check ($result.startUtc -and $result.endUtc) 'Adapter must record task times.'
        $xmlDir=Join-Path $script:QaRepository 'order-service/build/test-results/tenantIsolationTest'
        New-Item -ItemType Directory -Path $xmlDir -Force | Out-Null
        $fresh=Join-Path $xmlDir 'TEST-fresh.xml'
        $stale=Join-Path $xmlDir 'TEST-stale.xml'
        [IO.File]::WriteAllText($fresh,'<testsuite><system-out>password ''unseen-fake''</system-out></testsuite>')
        [IO.File]::WriteAllText($stale,'<testsuite/>')
        (Get-Item -LiteralPath $stale).LastWriteTimeUtc=[DateTime]::UtcNow.AddDays(-1)
        $exported=@(Export-QaReports 'order-service:tenantIsolationTest' $result.startUtc $runRoot '')
        Check ($exported.Count -eq 1 -and $exported[0].source -eq 'TEST-fresh.xml') 'Export must omit stale XML.'
        $copy=Join-Path $runRoot 'reports/order-service-tenantIsolationTest/TEST-fresh.xml'
        Check (-not ([IO.File]::ReadAllText($copy)).Contains('unseen-fake')) 'Failed-suite XML copies must be redacted.'
        Check ($exported[0].sourceSha256.Length -eq 64 -and $exported[0].redacted) 'Redacted copies must retain original hash provenance.'
    }finally{$script:QaRepository=$realRepository}
    $batch=Get-QaBatch 'routing'
    Check ($batch.Tasks.Count -eq 1 -and $batch.Databases.Count -eq 3) 'Routing manifest must have one task and three databases.'
    Reject { Get-QaBatch 'unknown' }
    Write-Output ("PASS: "+$script:Checks+" safety assertions (fake Docker only; no database evidence).")
} finally {
    # Test-owned GUID directory only; no Docker is invoked by this test.
    Assert-QaDirectory $testRoot $runRoot $run
    if(Test-Path -LiteralPath $runRoot){Remove-Item -LiteralPath $runRoot -Recurse -Force}
}
