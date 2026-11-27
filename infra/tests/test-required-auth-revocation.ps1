$ErrorActionPreference='Stop'
. (Join-Path (Split-Path $PSScriptRoot -Parent) 'test-required-auth-revocation.ps1')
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
Write-Output ("Auth revocation fixture guards: "+$checks+" PASS")
