$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot '../test-required-table-lock-redis.ps1')
$script:Assertions=0
function Reject([scriptblock]$Action){$rejected=$false;try{& $Action}catch{$rejected=$true};if(!$rejected){throw 'Expected safety refusal'};$script:Assertions++}
$run='1'*32
$state=@{runId=$run;name=('bf-table-lock-qa-'+$run);containerId=('a'*64);imageId=('sha256:'+('b'*64));context='default';endpoint='unix:///var/run/docker.sock'}
function New-FakeInfo {
    return @{Id=('a'*64);Name=('/'+$state.name);Image=$state.imageId;Config=@{Labels=@{'bf.qa.run'=$run;'bf.qa.suite'='table-lock'}};
        HostConfig=@{Privileged=$false;ReadonlyRootfs=$true;NetworkMode='default';Tmpfs=[pscustomobject]@{'/data'='rw,noexec,nosuid,size=64m'}};
        NetworkSettings=@{Ports=@{'6379/tcp'=@(@{HostIp='127.0.0.1';HostPort='16379'})}};
        Mounts=@(@{Type='tmpfs';Destination='/data'})}
}
$script:Info=New-FakeInfo;$script:Endpoint=$state.endpoint;$script:Removed=@();$script:Present=$true;$script:Ready=$true
function Invoke-LockDocker([string[]]$Arguments){
    switch($Arguments[0]){
        'context' {return (@{Endpoints=@{docker=@{Host=$script:Endpoint}}}|ConvertTo-Json -Depth 5 -Compress)}
        'inspect' {return ($script:Info|ConvertTo-Json -Depth 8 -Compress)}
        'ps' {if($script:Present){return ('a'*64)};return ''}
        'exec' {if(!$script:Ready){throw 'simulated readiness failure'};return 'PONG'}
        'rm' {$script:Removed+=,$Arguments;$script:Present=$false;return ''}
        default {throw 'Unapproved fake command'}
    }
}
Assert-LockEndpoint 'unix:///var/run/docker.sock';Assert-LockEndpoint 'npipe:////./pipe/docker_engine'
foreach($endpoint in @('','ssh://host','tcp://remote:2376','tcp://127.0.0.1:2375')){Reject {Assert-LockEndpoint $endpoint}}
$root=Join-Path $script:LockRepository 'build/qip-lock-safety'
Assert-LockDirectory $root (Join-Path $root $run) $run
Reject {Assert-LockDirectory $root (Join-Path $root '../outside') $run}
Reject {Assert-LockDirectory $root (Join-Path $root $run) 'bad-run'}
Assert-LockContainer (New-FakeInfo) $state
$emptyMounts=New-FakeInfo;$emptyMounts.Mounts=@();Assert-LockContainer $emptyMounts $state;$script:Assertions++
$badMemory=New-FakeInfo;$badMemory.HostConfig.Tmpfs=[pscustomobject]@{'/foreign'='rw'};Reject {Assert-LockContainer $badMemory $state}
$state.port=16380;Reject {Assert-LockContainer (New-FakeInfo) $state};$state.Remove('port')
foreach($field in @('id','name','image','run','suite','host','port','mount','privileged','writable','network')){
    $bad=New-FakeInfo
    switch($field){
        'id' {$bad.Id='c'*64}
        'name' {$bad.Name='/user-container'}
        'image' {$bad.Image='other'}
        'run' {$bad.Config.Labels.'bf.qa.run'='other'}
        'suite' {$bad.Config.Labels.'bf.qa.suite'='other'}
        'host' {$bad.NetworkSettings.Ports.'6379/tcp'[0].HostIp='0.0.0.0'}
        'port' {$bad.NetworkSettings.Ports.'6379/tcp'[0].HostPort='0'}
        'mount' {$bad.Mounts=@(@{Type='bind';Destination='/data'})}
        'privileged' {$bad.HostConfig.Privileged=$true}
        'writable' {$bad.HostConfig.ReadonlyRootfs=$false}
        'network' {$bad.HostConfig.NetworkMode='host'}
    }
    Reject {Assert-LockContainer $bad $state}
}
$script:Endpoint='ssh://remote';Reject {Remove-LockOwnedContainer $state};$script:Endpoint=$state.endpoint
$script:Endpoint='unix:///var/run/other.sock';Reject {Remove-LockOwnedContainer $state};$script:Endpoint=$state.endpoint
$script:Info=New-FakeInfo;$script:Info.Config.Labels.'bf.qa.run'='foreign';Reject {Remove-LockOwnedContainer $state}
if($script:Removed.Count){throw 'Foreign cleanup executed'}
$script:Info=New-FakeInfo;$script:Ready=$false;Reject {Wait-LockRedis $state 1};$script:Ready=$true
Wait-LockRedis $state 1
Remove-LockOwnedContainer $state
if($script:Removed.Count -ne 1 -or $script:Removed[0][2] -cne $state.containerId){throw 'Cleanup must use exact owned ID'}
$script:Assertions++
Remove-LockOwnedContainer $state
if($script:Removed.Count -ne 1){throw 'Absent container cleanup was not idempotent'}
$script:Assertions++
$xmlDir=Join-Path $root $run;New-Item -ItemType Directory -Force -Path $xmlDir|Out-Null
$xml=Join-Path $xmlDir 'TEST-safety.xml'
foreach($text in @('<testsuite tests="0" skipped="0" failures="0" errors="0"/>','<testsuite tests="1" skipped="1" failures="0" errors="0"/>','<testsuite tests="1" skipped="0" failures="1" errors="0"/>','<testsuite tests="1" skipped="0" failures="0" errors="1"/>')){
    Set-Content -LiteralPath $xml -Value $text;Reject {Read-LockResults $xmlDir ([DateTime]::UtcNow.AddMinutes(-1))}
}
Set-Content -LiteralPath $xml -Value '<testsuite tests="1" skipped="0" failures="0" errors="0"/>'
Read-LockResults $xmlDir ([DateTime]::UtcNow.AddMinutes(-1))|Out-Null;$script:Assertions++
Reject {Read-LockResults $xmlDir ([DateTime]::UtcNow.AddMinutes(1))}
Write-Output ('PASS: '+$script:Assertions+' safety assertions;fake Docker only,no Redis runtime proof.')
