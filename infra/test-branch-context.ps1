[CmdletBinding()]
param(
    [string]$DockerPath='C:/Users/ThuanDev/AppData/Local/Programs/DockerDesktop/resources/bin/docker.exe',
    [string]$JavaHome='C:/Program Files/Eclipse Adoptium/jdk-21.0.13.10002-hotspot',
    [string]$GradleUserHome='C:/Users/ThuanDev/.gradle',
    [string]$PythonPath='python'
)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'test-required-auth-identity.ps1') -Slice All -DockerPath $DockerPath -JavaHome $JavaHome -GradleUserHome $GradleUserHome -PythonPath $PythonPath
# Reuse only owned fixture lifecycle. This is a distinct branch acceptance suite;
# existing required identity manifests/verifiers and their expected counts are unchanged.
function Invoke-AuthIdentityTasks($Environment,[string]$Output,[string]$Password,$Ledger) {
    $task='auth-service:branchContextProvidersTest'
    $Ledger.suite='branch-context'
    $Ledger.baseline='ceef4bb4c291c2c4a4f31bc7bef97ef5cf5fdf81'
    $result=Invoke-QaGradle $task $Environment (Join-Path $Output 'branch-context.log') $false
    $result.reports=@(Export-QaReports $task $result.startUtc $Output $Password)
    $Ledger.tasks=@($result)
    if($result.exitCode -ne 0){throw 'Branch context provider execution failed.'}
    $xml=Join-Path $script:QaRepository 'auth-service/build/test-results/branchContextProvidersTest/TEST-com.bf.auth.identity.BranchContextProvidersPostgresTest.xml'
    if(-not (Test-Path -LiteralPath $xml -PathType Leaf)){throw 'Branch context XML missing.'}
    [xml]$report=Get-Content -LiteralPath $xml -Raw
    if([int]$report.testsuite.tests -ne 12 -or [int]$report.testsuite.failures -ne 0 -or
       [int]$report.testsuite.errors -ne 0 -or [int]$report.testsuite.skipped -ne 0){throw 'Expected all 12 branch acceptance cases, zero failures/skips.'}
    $cleanup=Join-Path $script:QaRepository ('build/qip-d02/providers/'+$Ledger.runId+'/process-cleanup.json')
    Save-AuthProviderEvidence $result $Ledger.runId $Output $cleanup
    $receipt=Get-Content -LiteralPath $cleanup -Raw | ConvertFrom-Json
    if($receipt.allStopped -ne $true){throw 'Provider cleanup did not pass.'}
    $result.validation='PASS'
}
function Complete-AuthIdentitySuite($Ledger,[string]$Output) {
    if($Ledger.tasks.Count -ne 1 -or $Ledger.tasks[0].validation -ne 'PASS' -or $Ledger.cleanup -ne 'PASS') {throw 'Incomplete branch suite.'}
    $Ledger.status='PASS'
    $Ledger.requiredIdentitySuiteClaim=$false
    [IO.File]::WriteAllText((Join-Path $Output 'ledger.json'),($Ledger|ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))
    Write-Output ('Branch context acceptance PASS: '+$Output)
}
Invoke-AuthIdentity
