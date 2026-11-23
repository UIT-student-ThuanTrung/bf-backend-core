[CmdletBinding()]
param(
    [string]$DockerPath='docker',
    [string]$Image='redis@sha256:858f009f9709ce576febc734aa78b8f6d624b82571f9ddb6bda4377c833b3499',
    [string]$JavaHome=$env:JAVA_HOME,
    [string]$GradleUserHome=$env:GRADLE_USER_HOME,
    [string]$TestFilter,
    [switch]$Online
)

$script:LockRepository=Split-Path $PSScriptRoot -Parent
$script:LockDocker=$DockerPath
$script:LockContextArgs=@()

function Assert-LockEndpoint([string]$Endpoint) {
    if($Endpoint -notmatch '^(unix:///[^\r\n]+|npipe:////[^\r\n]+)$'){throw 'Refusing nonlocal Docker endpoint'}
}
function Assert-LockDirectory([string]$Root,[string]$Directory,[string]$RunId) {
    if($RunId -notmatch '^[a-f0-9]{32}$'){throw 'Invalid owned runId'}
    $full=[IO.Path]::GetFullPath($Directory)
    if([IO.Path]::GetDirectoryName($full) -cne [IO.Path]::GetFullPath($Root) -or [IO.Path]::GetFileName($full) -cne $RunId){throw 'Unowned evidence path'}
    $cursor=$full
    while($cursor){
        if((Test-Path -LiteralPath $cursor) -and ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Refusing reparse path'}
        $parent=[IO.Path]::GetDirectoryName($cursor);if($parent -eq $cursor){break};$cursor=$parent
    }
}
function Assert-LockContainer($Info,$State) {
    if($Info.Id -notmatch '^[a-f0-9]{64}$' -or ($State.containerId -and $Info.Id -cne $State.containerId) -or
        $Info.Name -cne ('/'+$State.name) -or $Info.Image -cne $State.imageId -or
        $Info.Config.Labels.'bf.qa.run' -cne $State.runId -or $Info.Config.Labels.'bf.qa.suite' -cne 'table-lock' -or
        $Info.HostConfig.Privileged -or !$Info.HostConfig.ReadonlyRootfs -or $Info.HostConfig.NetworkMode -eq 'host') {throw 'Refusing unrelated or unsafe container'}
    $ports=@($Info.NetworkSettings.Ports.'6379/tcp')
    if($ports.Count -ne 1 -or $ports[0].HostIp -cne '127.0.0.1' -or $ports[0].HostPort -notmatch '^[0-9]+$' -or
        [int]$ports[0].HostPort -lt 1 -or [int]$ports[0].HostPort -gt 65535 -or
        ($State.port -and [int]$State.port -ne [int]$ports[0].HostPort)){throw 'Refusing nonloopback/changed Redis port'}
    if(@($Info.HostConfig.Tmpfs.PSObject.Properties).Count -ne 1 -or !$Info.HostConfig.Tmpfs.'/data'){throw 'Expected only owned memory data mount'}
    foreach($mount in @($Info.Mounts)){if($null -ne $mount -and ($mount.Type -ne 'tmpfs' -or $mount.Destination -ne '/data')){throw 'Refusing persistent/host mount'}}
}
function Invoke-LockDocker([string[]]$Arguments) {
    $output=& $script:LockDocker @script:LockContextArgs @Arguments 2>$null
    if($LASTEXITCODE -ne 0){throw 'Docker operation failed'}
    return ($output|Out-String).Trim()
}
function Get-LockOwnedContainer($State) {
    $context=Invoke-LockDocker @('context','inspect',$State.context)
    $endpoint=(@($context|ConvertFrom-Json)[0]).Endpoints.docker.Host
    Assert-LockEndpoint $endpoint
    if($endpoint -cne $State.endpoint){throw 'Docker endpoint changed'}
    $info=@((Invoke-LockDocker @('inspect',$State.name))|ConvertFrom-Json)[0]
    Assert-LockContainer $info $State
    return $info
}
function Remove-LockOwnedContainer($State) {
    if($State.runId -notmatch '^[a-f0-9]{32}$' -or $State.name -cne ('bf-table-lock-qa-'+$State.runId)){throw 'Invalid cleanup identity'}
    $present=Invoke-LockDocker @('ps','-a','--no-trunc','--filter',('name=^/'+$State.name+'$'),'--format','{{.ID}}')
    if(!$present){return}
    $info=Get-LockOwnedContainer $State
    Invoke-LockDocker @('rm','--force',$info.Id)|Out-Null
    $remaining=Invoke-LockDocker @('ps','-a','--no-trunc','--format','{{.ID}}')
    if(@($remaining -split '\s+') -ccontains $info.Id){throw 'Owned container cleanup unconfirmed'}
}
function Read-LockResults([string]$Directory,[DateTime]$Started) {
    $files=@(Get-ChildItem -LiteralPath $Directory -Filter 'TEST-*.xml' -File -ErrorAction SilentlyContinue)
    if(!$files.Count){throw 'Missing fresh required Redis XML'}
    $tests=0;$skips=0;$failures=0;$errors=0
    foreach($file in $files){
        if($file.LastWriteTimeUtc -lt $Started){throw 'Stale required Redis XML'}
        $settings=New-Object System.Xml.XmlReaderSettings;$settings.DtdProcessing=[System.Xml.DtdProcessing]::Prohibit;$settings.XmlResolver=$null
        $reader=[System.Xml.XmlReader]::Create($file.FullName,$settings)
        try{$doc=New-Object System.Xml.XmlDocument;$doc.XmlResolver=$null;$doc.Load($reader)}finally{$reader.Dispose()}
        $tests += [int]$doc.testsuite.tests;$skips += [int]$doc.testsuite.skipped
        if([int]$doc.testsuite.tests -le 0){throw 'Empty required Redis suite'}
        $failures += [int]$doc.testsuite.failures;$errors += [int]$doc.testsuite.errors
    }
    if($tests -le 0 -or $skips -gt 0 -or $failures -gt 0 -or $errors -gt 0){throw 'Required Redis suite needs positive discovery and zero failure/error/skip'}
    return @{tests=$tests;failures=$failures;errors=$errors;skipped=$skips}
}
function Wait-LockRedis($State,[int]$Attempts=50) {
    for($i=0;$i -lt $Attempts;$i++){
        try{Get-LockOwnedContainer $State|Out-Null;if((Invoke-LockDocker @('exec',$State.containerId,'redis-cli','--no-auth-warning','-a',$script:LockPassword,'PING')) -eq 'PONG'){return}}catch{}
        Start-Sleep -Milliseconds 200
    }
    throw 'Owned Redis readiness failed'
}
function Invoke-LockMain {
    $ErrorActionPreference='Stop'
    $ciOnline=$Online -and $env:GITHUB_ACTIONS -eq 'true'
    if($Online -and !$ciOnline){throw 'Online bootstrap is limited to explicitly approved ephemeral CI'}
    $keep=@('PATH','PATHEXT','SYSTEMROOT','WINDIR','COMSPEC','OS','PROCESSOR_ARCHITECTURE','NUMBER_OF_PROCESSORS','TEMP','TMP','USERPROFILE','HOMEDRIVE','HOMEPATH','APPDATA','LOCALAPPDATA','PROGRAMFILES','PROGRAMFILES(X86)','PROGRAMDATA','USERNAME','USERDOMAIN')
    Get-ChildItem Env:|ForEach-Object{if($_.Name.ToUpperInvariant() -notin $keep){Remove-Item -LiteralPath ('Env:'+$_.Name)}}
    if(!(Get-Command $DockerPath -ErrorAction SilentlyContinue)){throw 'BLOCKED_ENV Docker CLI missing'}
    $java=Join-Path $JavaHome 'bin/java';if($env:OS -eq 'Windows_NT'){$java+='.exe'}
    if(!(Test-Path -LiteralPath $java)){throw 'BLOCKED_ENV JDK21 required'}
    if(!(Test-Path -LiteralPath $GradleUserHome)){
        if(!$ciOnline){throw 'BLOCKED_ENV existing local Gradle cache required'}
        New-Item -ItemType Directory -Force -Path $GradleUserHome|Out-Null
    }
    $ErrorActionPreference='Continue';$version=(& $java -version 2>&1|Out-String);$ErrorActionPreference='Stop'
    if($version -notmatch '\bversion\s+"21(?:[.\-"])'){throw 'JDK21 required'}
    $context=Invoke-LockDocker @('context','show')
    $script:LockContextArgs=@('--context',$context)
    $endpoint=(@((Invoke-LockDocker @('context','inspect',$context))|ConvertFrom-Json)[0]).Endpoints.docker.Host
    Assert-LockEndpoint $endpoint
    try{$img=@((Invoke-LockDocker @('image','inspect',$Image))|ConvertFrom-Json)[0]}catch{
        if(!$ciOnline){throw 'BLOCKED_ENV cached official Redis image required'}
        if($Image -notmatch '^redis@sha256:[a-f0-9]{64}$'){throw 'CI requires pinned official Redis digest'}
        Invoke-LockDocker @('pull',$Image)|Out-Null
        $img=@((Invoke-LockDocker @('image','inspect',$Image))|ConvertFrom-Json)[0]
    }
    if($img.Id -notmatch '^sha256:[a-f0-9]{64}$' -or !(@($img.RepoDigests)|Where-Object {$_ -match '^redis@sha256:[a-f0-9]{64}$'})){throw 'Unverified official Redis image'}
    if($img.Os -ne 'linux' -or $img.Architecture -ne 'amd64'){throw 'Verified Linux amd64 Redis image required for local/CI parity'}
    $run=[Guid]::NewGuid().ToString('N');$root=Join-Path $script:LockRepository 'build/qip-lock-redis';$dir=Join-Path $root $run
    Assert-LockDirectory $root $dir $run;New-Item -ItemType Directory -Force -Path $dir|Out-Null
    $state=[ordered]@{runId=$run;name=('bf-table-lock-qa-'+$run);context=$context;endpoint=$endpoint;imageId=$img.Id;repoDigests=$img.RepoDigests;platform=($img.Os+'/'+$img.Architecture);startUtc=[DateTime]::UtcNow.ToString('o');status='IN_PROGRESS';cleanup='NOT_CREATED'}
    $state|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $dir 'ledger.json') -Encoding UTF8
    $script:LockPassword=[Guid]::NewGuid().ToString('N')+[Guid]::NewGuid().ToString('N')
    $created=$false;$result=1
    try{
        $created=$true
        $emptySave=if($env:OS -eq 'Windows_NT'){'""'}else{''}
        Invoke-LockDocker @('run','-d','--pull=never','--name',$state.name,'--label',('bf.qa.run='+$run),'--label','bf.qa.suite=table-lock',
            '--read-only','--tmpfs','/data:rw,noexec,nosuid,size=64m','--publish','127.0.0.1::6379',$img.Id,
            'redis-server','--save',$emptySave,'--appendonly','no','--bind','0.0.0.0','--protected-mode','yes','--requirepass',$script:LockPassword)|Out-Null
        $info=Get-LockOwnedContainer $state;$state.containerId=$info.Id;$state.port=[int]$info.NetworkSettings.Ports.'6379/tcp'[0].HostPort
        $state.cleanup='PENDING';$state|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $dir 'ledger.json') -Encoding UTF8
        Wait-LockRedis $state
        if((Invoke-LockDocker @('exec',$state.containerId,'redis-cli','--no-auth-warning','-a',$script:LockPassword,'--raw','CONFIG','GET','save')) -ne 'save'){throw 'Redis persistence must be disabled'}
        $env:JAVA_HOME=$JavaHome;$env:GRADLE_USER_HOME=$GradleUserHome;$env:SERVER_ADDRESS='127.0.0.1'
        $env:TABLE_LOCK_TEST_REDIS_HOST='127.0.0.1';$env:TABLE_LOCK_TEST_REDIS_PORT=[string]$state.port;$env:TABLE_LOCK_TEST_RUN_ID=$run
        $env:TABLE_LOCK_TEST_REDIS_PASSWORD=$script:LockPassword
        $env:REDIS_HOST='127.0.0.1';$env:REDIS_PORT=[string]$state.port
        $env:SPRING_DATA_REDIS_HOST='127.0.0.1';$env:SPRING_DATA_REDIS_PORT=[string]$state.port
        $env:SPRING_DATA_REDIS_PASSWORD=$script:LockPassword
        $wrapper=Join-Path $script:LockRepository 'gradlew';if($env:OS -eq 'Windows_NT'){$wrapper+='.bat'}
        $args=@(':table-service:redisLockTest','--no-build-cache','--rerun-tasks','--console=plain','--no-daemon','--max-workers=2','--no-parallel')
        if(!$ciOnline){$args+='--offline'};if($TestFilter){$args+=@('--tests',$TestFilter)}
        $started=[DateTime]::UtcNow;$ErrorActionPreference='Continue'
        & $wrapper @args *> (Join-Path $dir 'gradle.log');$result=$LASTEXITCODE;$ErrorActionPreference='Stop'
        $state.taskExitCode=$result
        $xml=Join-Path $script:LockRepository 'table-service/build/test-results/redisLockTest'
        $reports=Join-Path $dir 'reports';New-Item -ItemType Directory -Force -Path $reports|Out-Null
        $state.reports=@(Get-ChildItem -LiteralPath $xml -Filter 'TEST-*.xml' -File -ErrorAction SilentlyContinue|Where-Object {$_.LastWriteTimeUtc -ge $started}|ForEach-Object{
            $target=Join-Path $reports $_.Name
            [IO.File]::WriteAllText($target,[IO.File]::ReadAllText($_.FullName).Replace($script:LockPassword,'[redacted]'))
            @{name=$_.Name;sha256=(Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash;mtimeUtc=$_.LastWriteTimeUtc.ToString('o');redacted=$true}
        })
        if($result -ne 0){throw 'Required Redis Gradle task failed'}
        $state.results=Read-LockResults $xml $started
        if(!$TestFilter){
            foreach($name in @('TEST-com.bf.table.security.TableLockSecurityHttpIntegrationTest.xml','TEST-com.bf.table.service.TableLockRedisIntegrationTest.xml')){
                if(!(Test-Path -LiteralPath (Join-Path $xml $name))){throw 'Both HTTP and Redis integration suites must discover tests'}
            }
        }
        $state.status='PASS'
    }catch{$state.status='FAILED';$result=1;Write-Warning $_.Exception.Message}
    finally{
        if($created){try{Remove-LockOwnedContainer $state;$state.cleanup='PASS'}catch{$state.cleanup='FAILED';$state.status='FAILED';$result=1;Write-Warning 'Owned cleanup requires inspection'}}
        $state.endUtc=[DateTime]::UtcNow.ToString('o');$state|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $dir 'ledger.json') -Encoding UTF8
        $log=Join-Path $dir 'gradle.log';if(Test-Path -LiteralPath $log){[IO.File]::WriteAllText($log,[IO.File]::ReadAllText($log).Replace($script:LockPassword,'[redacted]'))}
        Write-Output ('Redis lock '+$state.status+'; evidence: '+$dir)
    }
    return $result
}
if($MyInvocation.InvocationName -ne '.'){
    try {
        $result=Invoke-LockMain
        # Main writes a small status line followed by the numeric process result.
        $code=@($result)[-1];@($result)|Select-Object -SkipLast 1|Write-Output
        exit [int]$code
    } catch {Write-Warning $_.Exception.Message;exit 1}
}
