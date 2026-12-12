[CmdletBinding()]
param([string]$PythonPath='python')
$ErrorActionPreference='Stop'
. (Join-Path (Split-Path $PSScriptRoot -Parent) 'test-required-auth-identity.ps1') -PythonPath $PythonPath
$state=@{Id=('a'*64);Name='qa';Run=('b'*32);Image=('sha256:'+('c'*64))}
function Info {
    [pscustomobject]@{Id=$state.Id;Name='/qa';Image=$state.Image;
        Config=@{Labels=@{'bf.qa.run'=$state.Run;'bf.qa.suite'='auth-identity'}};
        NetworkSettings=@{Ports=@{'6379/tcp'=@(@{HostIp='127.0.0.1';HostPort='16379'})}};Mounts=@()}
}
Assert-AuthRedis (Info) $state
$checks=1
foreach($field in @('id','name','run','image','port','mount')){
    $bad=Info
    switch($field){
        'id' {$bad.Id='d'*64}
        'name' {$bad.Name='/foreign'}
        'run' {$bad.Config.Labels.'bf.qa.run'='e'*32}
        'image' {$bad.Image='sha256:'+('f'*64)}
        'port' {$bad.NetworkSettings.Ports.'6379/tcp'[0].HostIp='0.0.0.0'}
        'mount' {$bad.Mounts=@(@{Type='bind';Name='existing'})}
    }
    $rejected=$false
    try{Assert-AuthRedis $bad $state}catch{$rejected=$true}
    if(-not $rejected){throw ('Unsafe fixture accepted: '+$field)}
    $checks++
}
Write-Output ("Auth identity fixture guards: "+$checks+" PASS")

# Exercise the actual task loop, exports, verifier CLI and suite completion with synthetic
# process/XML controls. Actual PostgreSQL/Redis/provider acceptance runs separately.
$savedRepository = $script:QaRepository
$savedSlice = $Slice
$savedGradle = (Get-Item Function:Invoke-QaGradle).ScriptBlock
$savedTasks = (Get-Item Function:Get-AuthIdentityTasks).ScriptBlock
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('bf-identity-harness-guards-'+[guid]::NewGuid().ToString('N'))
$resolvedRoot = [IO.Path]::GetFullPath($testRoot)
$expectedParent = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\','/')
if ([IO.Path]::GetDirectoryName($resolvedRoot).TrimEnd('\','/') -ne $expectedParent -or
    [IO.Path]::GetFileName($resolvedRoot) -notmatch '^bf-identity-harness-guards-[a-f0-9]{32}$') {
    throw 'Refusing unexpected harness test directory.'
}
try {
    New-Item -ItemType Directory -Path (Join-Path $testRoot '.github/scripts') -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $savedRepository '.github/scripts/verify_auth_identity_results.py') `
        -Destination (Join-Path $testRoot '.github/scripts/verify_auth_identity_results.py')
    $script:QaRepository = $testRoot
    $manifestCode = @'
import importlib.util,json,sys
s=importlib.util.spec_from_file_location('verifier',sys.argv[1]);v=importlib.util.module_from_spec(s);s.loader.exec_module(v)
print(json.dumps({mode:{t:[v.TASKS[t][0],sorted(v.TASKS[t][1] | (v.MFA_PROVIDERS if t=='auth-service:identityProvidersTest' and mode=='All' else set()))] for t in v.expected_tasks(mode)} for mode in ['Registration','All']}))
'@
    $manifest = & $PythonPath -B -c $manifestCode (Join-Path $testRoot '.github/scripts/verify_auth_identity_results.py')
    if ($LASTEXITCODE -ne 0) { throw 'Cannot load verifier fixture manifest.' }
    $script:GuardManifest = $manifest | ConvertFrom-Json -AsHashtable
    $script:GuardCalls = @()
    $script:OmitCleanupTask = $null
    # Synthetic task intervals use a deterministic clock; filesystem mtime may be
    # coarser than UtcNow on Linux. Real acceptance freshness checks stay unchanged.
    $script:GuardClock = [DateTime]::UtcNow.AddMinutes(-10)
    $script:GuardClock = $script:GuardClock.AddTicks(-($script:GuardClock.Ticks % [TimeSpan]::TicksPerSecond))
    $entryCalls = (Get-Item Function:Invoke-AuthIdentity).ScriptBlock.Ast.FindAll({
        param($node)
        $node -is [System.Management.Automation.Language.CommandAst] -and
            $node.GetCommandName() -in @('Invoke-AuthIdentityTasks','Complete-AuthIdentitySuite')
    },$true)
    if ((($entryCalls | ForEach-Object { $_.GetCommandName() }) -join ',') -cne
        'Invoke-AuthIdentityTasks,Complete-AuthIdentitySuite') {
        throw 'Harness entry point bypasses mandatory task/suite verification.'
    }
    function Invoke-QaGradle([string]$Task,$Environment,[string]$Log,[bool]$AllowOnline) {
        $startedAt = $script:GuardClock
        $script:GuardClock = $script:GuardClock.AddSeconds(10)
        $started = $startedAt.ToString('o')
        $script:GuardCalls += $Task
        $entry = $script:GuardManifest[$Slice][$Task]
        $parts = $Task.Split(':')
        $directory = Join-Path $script:QaRepository ($parts[0]+'/build/test-results/'+$parts[1])
        New-Item -ItemType Directory -Path $directory -Force | Out-Null
        $doc = [xml]('<testsuite name="'+$entry[0]+'" tests="'+$entry[1].Count+'" errors="0" failures="0" skipped="0"/>')
        foreach ($method in $entry[1]) {
            $case = $doc.CreateElement('testcase')
            $case.SetAttribute('name',$method+'()')
            $case.SetAttribute('classname',$entry[0])
            [void]$doc.DocumentElement.AppendChild($case)
        }
        $xmlPath = Join-Path $directory ('TEST-'+$entry[0]+'.xml')
        $doc.Save($xmlPath)
        (Get-Item -LiteralPath $xmlPath).LastWriteTimeUtc = $startedAt.AddSeconds(1)
        if ($Task -in @('auth-service:identityProvidersTest','auth-service:staffLoginProvidersTest','auth-service:platformTenantProvidersTest','auth-service:branchContextProvidersTest')) {
            $cleanup = Join-Path $script:QaRepository ('build/qip-d02/providers/'+$Environment.BF_QA_RUN_ID+'/process-cleanup.json')
            if (Test-Path -LiteralPath $cleanup) { throw 'Previous provider cleanup was not consumed before launch.' }
            if ($script:OmitCleanupTask -ne $Task) {
                New-Item -ItemType Directory -Path (Split-Path $cleanup -Parent) -Force | Out-Null
                [IO.File]::WriteAllText($cleanup,(@{runId=$Environment.BF_QA_RUN_ID;allStopped=$true;processIds=@(1,2,3,4)} | ConvertTo-Json))
                (Get-Item -LiteralPath $cleanup).LastWriteTimeUtc = $startedAt.AddSeconds(2)
            }
        }
        return @{task=$Task;startUtc=$started;endUtc=$startedAt.AddSeconds(5).ToString('o');exitCode=0}
    }
    function New-GuardLedger {
        return @{runId=[guid]::NewGuid().ToString('N');slice=$Slice;status='VERIFIED_TASKS';cleanup='PASS';tasks=@()}
    }
    $guardChecks = 1
    foreach ($mode in @('All','Registration')) {
        $Slice = $mode
        $ledger = New-GuardLedger
        $output = Join-Path $testRoot ('results/'+$ledger.runId)
        New-Item -ItemType Directory -Path $output -Force | Out-Null
        $script:GuardCalls = @()
        Invoke-AuthIdentityTasks @{BF_QA_RUN_ID=$ledger.runId} $output 'synthetic-fixture-password' $ledger
        Complete-AuthIdentitySuite $ledger $output
        if ($ledger.status -ne 'PASS' -or
            ($script:GuardCalls -join ',') -cne ((& $savedTasks $mode) -join ',')) { throw 'Harness task routing differs.' }
        if ($mode -eq 'All') {
            foreach ($task in @('auth-service:identityProvidersTest','auth-service:staffLoginProvidersTest','auth-service:platformTenantProvidersTest','auth-service:branchContextProvidersTest')) {
                if (-not (Test-Path -LiteralPath (Join-Path $output ('evidence/'+$task.Replace(':','-')+'/process-cleanup.json')))) {
                    throw 'Task-specific cleanup archive missing.'
                }
            }
        }
        $guardChecks++
    }
    # All remaining tasks passing must never hide any omitted provider task.
    $Slice = 'All'
    foreach ($missing in @('auth-service:staffLoginProvidersTest','auth-service:platformTenantProvidersTest','auth-service:branchContextProvidersTest')) {
        $script:GuardOmittedTask = $missing
        function Get-AuthIdentityTasks([string]$Mode) {
            return @(& $savedTasks $Mode | Where-Object { $_ -ne $script:GuardOmittedTask })
        }
        $ledger = New-GuardLedger
        $output = Join-Path $testRoot ('results/'+$ledger.runId)
        New-Item -ItemType Directory -Path $output -Force | Out-Null
        Invoke-AuthIdentityTasks @{BF_QA_RUN_ID=$ledger.runId} $output 'synthetic-fixture-password' $ledger
        $rejected = $false
        try { Complete-AuthIdentitySuite $ledger $output } catch { $rejected = $true }
        if (-not $rejected -or $ledger.status -ne 'FAILED') { throw ('Suite accepted missing task: '+$missing) }
        $guardChecks++
    }
    Set-Item Function:Get-AuthIdentityTasks -Value $savedTasks
    foreach ($missing in @('auth-service:staffLoginProvidersTest','auth-service:platformTenantProvidersTest','auth-service:branchContextProvidersTest')) {
        $script:OmitCleanupTask = $missing
        $ledger = New-GuardLedger
        $output = Join-Path $testRoot ('results/'+$ledger.runId)
        New-Item -ItemType Directory -Path $output -Force | Out-Null
        $rejected = $false
        try { Invoke-AuthIdentityTasks @{BF_QA_RUN_ID=$ledger.runId} $output 'synthetic-fixture-password' $ledger } catch {
            if ($_.Exception.Message -notmatch 'Fresh provider cleanup evidence missing') { throw }
            $rejected = $true
        }
        if (-not $rejected) { throw ('Task borrowed preceding provider cleanup: '+$missing) }
        $guardChecks++
    }
    Write-Output ("Auth identity harness execution controls: "+$guardChecks+" PASS (synthetic evidence)")
} finally {
    $script:QaRepository = $savedRepository
    $Slice = $savedSlice
    Set-Item Function:Invoke-QaGradle -Value $savedGradle
    Set-Item Function:Get-AuthIdentityTasks -Value $savedTasks
    if ([IO.Path]::GetFullPath($testRoot) -ne $resolvedRoot) { throw 'Refusing changed harness cleanup target.' }
    if (Test-Path -LiteralPath $resolvedRoot) { Remove-Item -LiteralPath $resolvedRoot -Recurse -Force }
}
