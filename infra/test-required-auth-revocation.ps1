[CmdletBinding()]
param(
    [ValidateSet('Store','All')][string]$Slice='All',
    [string]$DockerPath='C:/Users/ThuanDev/AppData/Local/Programs/DockerDesktop/resources/bin/docker.exe',
    [string]$JavaHome='C:/Program Files/Java/jdk-21.0.12.1',
    [string]$GradleUserHome='C:/Users/ThuanDev/.gradle',
    [string]$PythonPath='python',
    [switch]$Online
)
# Reuse the existing target/ACL/process guards, without running its fixture or changing its manifest.
. (Join-Path $PSScriptRoot 'test-required-postgres.ps1') -DockerPath $DockerPath -JavaHome $JavaHome -GradleUserHome $GradleUserHome -PythonPath $PythonPath -Online:$Online
$script:QaDockerPath=$DockerPath
$script:QaContextArguments=@()
$script:QaRepository=Split-Path $PSScriptRoot -Parent
$ErrorActionPreference='Stop'

function Assert-AuthRedis($Info,$State) {
    if($Info.Id -cne $State.Id -or $Info.Name -cne ('/'+$State.Name) -or
       $Info.Config.Labels.'bf.qa.run' -cne $State.Run -or $Info.Config.Labels.'bf.qa.suite' -cne 'auth-identity' -or
       $Info.Image -cne $State.Image) { throw 'Refusing unrelated Redis fixture.' }
    $ports=@($Info.NetworkSettings.Ports.'6379/tcp')
    if($ports.Count -ne 1 -or $ports[0].HostIp -cne '127.0.0.1' -or $ports[0].HostPort -notmatch '^[0-9]+$') {
        throw 'Redis fixture must have one loopback binding.'
    }
    if(@($Info.Mounts | Where-Object { $_.Type -eq 'bind' -or $_.Name -notmatch '^[a-f0-9]{64}$' }).Count) {
        throw 'Redis fixture has unexpected mounts.'
    }
}
function Invoke-AuthRevocation {
    if($Online -and $env:GITHUB_ACTIONS -ne 'true'){throw 'Online resolution allowed only on CI.'}
    # Read-only seed of ordinary Maven artifacts; never copy user settings or credentials.
    $cacheSource=Join-Path (Split-Path $GradleUserHome -Parent) '.m2/repository'
    $cacheTarget=Join-Path $script:QaRepository 'build/qip-d02/m2'
    if(Test-Path -LiteralPath $cacheSource){
        foreach($artifact in @(Get-ChildItem -LiteralPath $cacheSource -Recurse -File | Where-Object { $_.Extension -in @('.pom','.jar','.module','.xml','.sha1','.md5','.sha256','.sha512') })){
            $relative=$artifact.FullName.Substring(([IO.Path]::GetFullPath($cacheSource)).TrimEnd('\','/').Length).TrimStart('\','/')
            $destination=Join-Path $cacheTarget $relative
            if(-not (Test-Path -LiteralPath $destination)){
                New-Item -ItemType Directory -Path ([IO.Path]::GetDirectoryName($destination)) -Force | Out-Null
                Copy-Item -LiteralPath $artifact.FullName -Destination $destination
            }
        }
    }
    $run=[guid]::NewGuid().ToString('N')
    $qaRoot=Join-Path $script:QaRepository 'build/qip-d03/private'
    $runRoot=Join-Path $qaRoot $run
    Assert-QaDirectory $qaRoot $runRoot $run
    $output=Join-Path $script:QaRepository ('build/qip-d03/'+$Slice.ToLower()+'/'+$run)
    New-Item -ItemType Directory -Path $output -Force | Out-Null
    $ledger=@{runId=$run;slice=$Slice;status='FAILED';cleanup='PENDING';tasks=@();baseline='e70f234f5a6585a86da66376179cd4849bae01f6'}
    $ledger.sourceManifest=@{}
    $paths=@(& git -C $script:QaRepository ls-files --cached --others --exclude-standard)
    if($LASTEXITCODE -ne 0){throw 'Cannot fingerprint verification source.'}
    foreach($path in $paths){
        if($path -match '\.(java|gradle|sql|yml|yaml|ps1|py|properties)$'){
            $full=Join-Path $script:QaRepository $path
            if(Test-Path -LiteralPath $full -PathType Leaf){$ledger.sourceManifest[$path]=(Get-FileHash -LiteralPath $full -Algorithm SHA256).Hash}
        }
    }
    $pg=$null;$redis=$null;$password=$null
    $pgPort=0;$redisPort=0
    try {
        $context=(Invoke-QaDocker @('context','show') | Out-String).Trim()
        $ctx=@((Invoke-QaDocker @('context','inspect',$context) | Out-String | ConvertFrom-Json))[0]
        Assert-QaLocalEndpoint $ctx.Endpoints.docker.Host
        $script:QaContextArguments=@('--context',$context)
        $pgImage=@((Invoke-QaDocker @('image','inspect','postgres:15-alpine') | Out-String | ConvertFrom-Json))[0]
        $redisImage=@((Invoke-QaDocker @('image','inspect','redis:7-alpine') | Out-String | ConvertFrom-Json))[0]
        New-Item -ItemType Directory -Path $runRoot -Force | Out-Null
        $password=[guid]::NewGuid().ToString('N')+[guid]::NewGuid().ToString('N')
        $secret=Join-Path $runRoot 'password.txt'
        [IO.File]::WriteAllText($secret,$password,[Text.UTF8Encoding]::new($false))
        Protect-QaSecret $runRoot $secret
        if($env:GITHUB_ACTIONS -eq 'true'){Write-Output ('::add-mask::'+$password)}
        $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0);$listener.Start();$pgPort=$listener.LocalEndpoint.Port;$listener.Stop()
        $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0);$listener.Start();$redisPort=$listener.LocalEndpoint.Port;$listener.Stop()
        if($pgPort -eq $redisPort){throw 'Fixture ports collided; retry with a new run.'}
        $pg=@{RunId=$run;Suite='auth-identity';Name=('bf-auth-pg-'+$run);QaRoot=$qaRoot;RunRoot=$runRoot;PasswordFile=$secret;ContainerId='';ImageId=$pgImage.Id;Context=$context;Endpoint=$ctx.Endpoints.docker.Host;CreateAttempted=$true}
        $id=(Invoke-QaDocker @('run','--detach','--name',$pg.Name,'--label',('bf.qa.run='+$run),'--label','bf.qa.suite=auth-identity',
            '--publish',('127.0.0.1:'+$pgPort+':5432'),'--mount',('type=bind,source='+$secret+',target=/run/secrets/qa-password,readonly'),
            '--env','POSTGRES_USER=qa_admin','--env','POSTGRES_DB=auth_identity_test','--env','POSTGRES_PASSWORD_FILE=/run/secrets/qa-password',
            '--env','POSTGRES_HOST_AUTH_METHOD=scram-sha-256',$pgImage.Id) | Out-String).Trim()
        $pg.ContainerId=$id
        $pgInfo=@((Invoke-QaDocker @('inspect',$id) | Out-String | ConvertFrom-Json))[0]
        Assert-QaContainer $pgInfo $pg
        $redis=@{Id='';Name=('bf-auth-redis-'+$run);Run=$run;Image=$redisImage.Id}
        $redis.Id=(Invoke-QaDocker @('run','--detach','--name',$redis.Name,'--label',('bf.qa.run='+$run),'--label','bf.qa.suite=auth-identity',
            '--publish',('127.0.0.1:'+$redisPort+':6379'),$redisImage.Id) | Out-String).Trim()
        $redisInfo=@((Invoke-QaDocker @('inspect',$redis.Id) | Out-String | ConvertFrom-Json))[0]
        Assert-AuthRedis $redisInfo $redis
        $ready=$false
        for($i=0;$i -lt 60;$i++){
            try {Invoke-QaDocker @('exec',$id,'pg_isready','-U','qa_admin','-d','auth_identity_test') | Out-Null;$ready=$true;break}
            catch {Start-Sleep -Milliseconds 500}
        }
        if(-not $ready){throw 'PostgreSQL readiness failed.'}
        $envs=@{JAVA_HOME=$JavaHome;GRADLE_USER_HOME=$GradleUserHome;BF_QA_RUN_ID=$run;QA_PASSWORD=$password;
            AUTH_TEST_JDBC_URL=('jdbc:postgresql://127.0.0.1:'+$pgInfo.NetworkSettings.Ports.'5432/tcp'[0].HostPort+'/auth_identity_test');
            AUTH_TEST_DB_USER='qa_admin';AUTH_TEST_DB_PASSWORD=$password;
            AUTH_TEST_REDIS_PORT=$redisInfo.NetworkSettings.Ports.'6379/tcp'[0].HostPort;AUTH_TEST_SECRET_DIR=$runRoot;AUTH_IDENTITY_SLICE=$Slice;AUTH_REVOCATION_RUN='true';
            AUTH_TEST_DOCKER_PATH=$DockerPath;AUTH_TEST_DOCKER_CONTEXT=$context;AUTH_TEST_DOCKER_ENDPOINT=$ctx.Endpoints.docker.Host;
            AUTH_TEST_PG_CONTAINER_ID=$pg.ContainerId;AUTH_TEST_REDIS_CONTAINER_ID=$redis.Id;
            AUTH_TEST_PG_IMAGE_ID=$pgImage.Id;AUTH_TEST_REDIS_IMAGE_ID=$redisImage.Id;
            GRADLE_OPTS=('-Dmaven.repo.local='+ (Join-Path $script:QaRepository 'build/qip-d02/m2'))}
        $tasks=@('auth-service:revocationStorePostgresTest')
        if($Slice -eq 'All'){$tasks+= 'auth-service:revocationProvidersPostgresTest'}
        foreach($task in $tasks){
            $result=Invoke-QaGradle $task $envs (Join-Path $output ($task.Replace(':','-')+'.log')) ([bool]$Online)
            $result.reports=@(Export-QaReports $task $result.startUtc $output $password)
            $ledger.tasks+= $result
            if($result.exitCode -ne 0){throw ('Required revocation task failed: '+$task)}
            & $PythonPath -B (Join-Path $script:QaRepository '.github/scripts/verify_auth_revocation_results.py') --root $script:QaRepository --task $task --started $result.startUtc --slice $Slice --run-id $run
            if($LASTEXITCODE -ne 0){throw 'Required revocation XML manifest failed.'}
        }
        foreach($path in $ledger.sourceManifest.Keys){
            if((Get-FileHash -LiteralPath (Join-Path $script:QaRepository $path) -Algorithm SHA256).Hash -cne $ledger.sourceManifest[$path]){
                throw ('Verification inputs changed during execution: '+$path)
            }
        }
        $ledger.status='PASS'
    } catch {
        $ledger.error=Get-QaSafeLog $_.Exception.Message $password
    } finally {
        try {
            if($redis -and $redis.Id){
                $info=@((Invoke-QaDocker @('inspect',$redis.Id) | Out-String | ConvertFrom-Json))[0]
                Assert-AuthRedis $info $redis
                Invoke-QaDocker @('rm','--force','--volumes',$redis.Id) | Out-Null
            }
            if($pg){Remove-QaOwnedFixture $pg}
            elseif(Test-Path -LiteralPath $runRoot){Assert-QaDirectory $qaRoot $runRoot $run;Remove-Item -LiteralPath $runRoot -Recurse -Force}
            $ledger.cleanup='PASS'
        } catch {$ledger.cleanup='FAILED_OR_REFUSED';$ledger.status='FAILED'}
        [IO.File]::WriteAllText((Join-Path $output 'ledger.json'),($ledger | ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))
    }
    if($ledger.status -ne 'PASS' -or $ledger.cleanup -ne 'PASS'){
        throw ('Access revocation QA failed: '+$ledger.error+'; cleanup='+$ledger.cleanup+'; redacted evidence: '+$output)
    }
    Write-Output ('Access revocation QA PASS: '+$output)
}
if($MyInvocation.InvocationName -ne '.'){Invoke-AuthRevocation}
