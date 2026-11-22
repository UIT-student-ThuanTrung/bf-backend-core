[CmdletBinding()]
param(
    [ValidateSet('order','cashflow-income','order-cashflow','inventory-receipts-recipe','catalog')]
    [string]$Suite = 'order',
    [string]$DockerPath = 'docker',
    [string]$Image = 'postgres:15-alpine',
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$GradleUserHome = $env:GRADLE_USER_HOME,
    [string]$PythonPath = 'python3',
    [switch]$Online
)

$script:QaRepository = Split-Path $PSScriptRoot -Parent
$script:QaDockerPath = $DockerPath
$script:QaContextArguments = @()

function Get-QaBatch([string]$Name) {
    switch ($Name) {
        'order' { return @{ Databases=@{ORDER='order_us19_test'}; Tasks=@('order-service:tenantIsolationTest') } }
        'cashflow-income' { return @{ Databases=@{CASHFLOW='cashflow_order_test'}; Tasks=@('cashflow-service:orderPaymentPostgresTest') } }
        'order-cashflow' { return @{ Databases=@{ORDER='order_us19_test';CASHFLOW='cashflow_order_test'}; Tasks=@('cashflow-service:orderCashflowPostgresTest') } }
        'inventory-receipts-recipe' { return @{ Databases=@{INVENTORY='inventory_us40_test'}; Tasks=@('inventory-service:postgresTest','auth-service:receiptApprovalPostgresTest','cashflow-service:receiptExpensePostgresTest','recipe-service:postgresTest') } }
        'catalog' { return @{ Databases=@{CATALOG='catalog_evidence_test'}; Tasks=@('catalog-service:evidencePostgresTest') } }
        default { throw 'Unknown required PostgreSQL suite.' }
    }
}

function Assert-QaLocalEndpoint([string]$Endpoint) {
    if ($Endpoint -notmatch '^(unix:///[^\r\n]+|npipe:////[^\r\n]+)$') { throw 'Refusing a non-local Docker endpoint.' }
}

function Assert-QaJavaVersion([string]$Version) {
    if($Version -notmatch '\bversion\s+"21(?:[.\-"])'){throw 'BLOCKED_ENV: launcher JDK21 required.'}
}

function Assert-QaDirectory([string]$Root, [string]$Directory, [string]$RunId) {
    if ($RunId -notmatch '^[a-f0-9]{32}$') { throw 'Invalid QA run id.' }
    $fullRoot = [IO.Path]::GetFullPath($Root).TrimEnd([IO.Path]::DirectorySeparatorChar)
    $full = [IO.Path]::GetFullPath($Directory)
    if ([IO.Path]::GetDirectoryName($full) -ne $fullRoot -or [IO.Path]::GetFileName($full) -cne $RunId) {
        throw 'Refusing path outside the owned QA run directory.'
    }
    $cursor = $full
    while ($cursor) {
        if (Test-Path -LiteralPath $cursor) {
            $item = Get-Item -LiteralPath $cursor -Force
            if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw 'Refusing reparse/symlink QA path.' }
        }
        $parent = [IO.Path]::GetDirectoryName($cursor)
        if ($parent -eq $cursor) { break }
        $cursor = $parent
    }
}

function Assert-QaContainer($Info, $State) {
    if ($Info.Id -notmatch '^[a-f0-9]{64}$' -or ($State.ContainerId -and $Info.Id -cne $State.ContainerId) -or
        $Info.Name -cne ('/'+$State.Name) -or $Info.Config.Labels.'bf.qa.run' -cne $State.RunId -or
        $Info.Config.Labels.'bf.qa.suite' -cne $State.Suite -or
        ($State.ImageId -and $Info.Image -cne $State.ImageId)) { throw 'Refusing unrelated container.' }
    $ports = @($Info.NetworkSettings.Ports.'5432/tcp')
    if ($ports.Count -ne 1 -or $ports[0].HostIp -ne '127.0.0.1' -or
        $ports[0].HostPort -notmatch '^[0-9]+$' -or [int]$ports[0].HostPort -lt 1 -or [int]$ports[0].HostPort -gt 65535) {
        throw 'Expected one loopback-only database binding.'
    }
    $sources = @([IO.Path]::GetFullPath($State.PasswordFile).Replace('\','/'))
    if ($sources[0] -match '^([A-Za-z]):/(.*)$') {
        $sources += '/run/desktop/mnt/host/'+$Matches[1].ToLower()+'/'+$Matches[2]
        $sources += '/host_mnt/'+$Matches[1].ToLower()+'/'+$Matches[2]
    }
    $binds = @($Info.Mounts | Where-Object Type -eq 'bind')
    if ($binds.Count -ne 1 -or $binds[0].Source.Replace('\','/') -notin $sources -or
        $binds[0].Destination -ne '/run/secrets/qa-password' -or $binds[0].RW) { throw 'Unexpected secret/data bind mount.' }
    foreach ($mount in @($Info.Mounts | Where-Object Type -ne 'bind')) {
        if ($mount.Type -ne 'volume' -or $mount.Name -notmatch '^[a-f0-9]{64}$' -or
            $mount.Destination -ne '/var/lib/postgresql/data') { throw 'Refusing existing/named data mount.' }
    }
}

function Invoke-QaDocker([string[]]$Arguments) {
    $output = & $script:QaDockerPath @script:QaContextArguments @Arguments 2>$null
    if ($LASTEXITCODE -ne 0) { throw ('Docker operation failed: '+$Arguments[0]) }
    return $output
}

function Remove-QaOwnedFixture($State) {
    Assert-QaDirectory $State.QaRoot $State.RunRoot $State.RunId
    if ($State.CreateAttempted) {
        $contextInfo=@((Invoke-QaDocker @('context','inspect',$State.Context) | Out-String | ConvertFrom-Json))[0]
        Assert-QaLocalEndpoint $contextInfo.Endpoints.docker.Host
        if($contextInfo.Endpoints.docker.Host -cne $State.Endpoint){throw 'Docker context changed; refusing cleanup.'}
        $ids = @(Invoke-QaDocker @('ps','-aq','--filter',('name=^/'+$State.Name+'$')))
        if ($ids.Count -gt 1) { throw 'Ambiguous QA cleanup target.' }
        if ($ids.Count -eq 1 -and $ids[0]) {
            $info = @((Invoke-QaDocker @('inspect',$ids[0]) | Out-String | ConvertFrom-Json))[0]
            Assert-QaContainer $info $State
            Invoke-QaDocker @('rm','--force','--volumes',$info.Id) | Out-Null
        }
    }
    if (Test-Path -LiteralPath $State.RunRoot) { Remove-Item -LiteralPath $State.RunRoot -Recurse -Force }
}

function Use-QaOwnedFixture($State, [scriptblock]$Action) {
    try { & $Action } finally { Remove-QaOwnedFixture $State }
}

function Protect-QaSecret([string]$Directory, [string]$File) {
    if ([IO.Path]::DirectorySeparatorChar -eq '\') {
        foreach ($path in @($Directory,$File)) {
            $acl = Get-Acl -LiteralPath $path
            $acl.SetAccessRuleProtection($true,$false)
            $rule = [Security.AccessControl.FileSystemAccessRule]::new(
                [Security.Principal.WindowsIdentity]::GetCurrent().Name,'FullControl','Allow')
            $acl.SetAccessRule($rule)
            Set-Acl -LiteralPath $path -AclObject $acl
        }
    } else {
        & chmod 700 $Directory
        if ($LASTEXITCODE -ne 0) { throw 'Cannot restrict QA directory.' }
        & chmod 600 $File
        if ($LASTEXITCODE -ne 0) { throw 'Cannot restrict QA secret.' }
    }
}

function Get-QaSafeLog([string]$Text, [string]$Password) {
    if ($Password) { $Text = $Text.Replace($Password,'[REDACTED]') }
    return [regex]::Replace($Text, '(?i)(\b(?:password|secret(?:-key)?)\b\s*(?:[:=]\s*|\s+))(?:''[^'']*''|[^\s,;]+)', '$1[REDACTED]')
}

function Invoke-QaGradle([string]$Task, $Environment, [string]$Log, [bool]$AllowOnline) {
    # Fixed manifest task/flags; credentials are exclusively in the child environment.
    if ($Task -notmatch '^[a-z-]+:[A-Za-z]+$') { throw 'Invalid internal Gradle task.' }
    if ($script:QaRepository -match '["%!\r\n]') { throw 'Unsupported wrapper path.' }
    $flags = @('--no-build-cache','--rerun-tasks','--console=plain','--no-daemon','--max-workers=2','--no-parallel')
    if (-not $AllowOnline) { $flags += '--offline' }
    $start = [DateTime]::UtcNow.ToString('o')
    $psi = New-Object Diagnostics.ProcessStartInfo
    $psi.WorkingDirectory = $script:QaRepository
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    if ([IO.Path]::DirectorySeparatorChar -eq '\') {
        $psi.FileName = $env:ComSpec
        $psi.Arguments = '/d /s /c ""'+(Join-Path $script:QaRepository 'gradlew.bat')+'" :'+$Task+' '+($flags -join ' ')+'"'
    } else {
        $psi.FileName = '/bin/sh'
        $psi.Arguments = '"'+(Join-Path $script:QaRepository 'gradlew')+'" :'+$Task+' '+($flags -join ' ')
    }
    $psi.EnvironmentVariables.Clear()
    foreach ($name in @('PATH','PATHEXT','SYSTEMROOT','WINDIR','COMSPEC','OS','PROCESSOR_ARCHITECTURE','NUMBER_OF_PROCESSORS','TEMP','TMP','USERPROFILE','HOMEDRIVE','HOMEPATH','APPDATA','LOCALAPPDATA','PROGRAMFILES','PROGRAMFILES(X86)','PROGRAMDATA','USERNAME','USERDOMAIN','HOME')) {
        $value = [Environment]::GetEnvironmentVariable($name,'Process')
        if ($null -ne $value) { $psi.EnvironmentVariables[$name] = $value }
    }
    foreach ($name in $Environment.Keys) { if ($name -ne 'QA_PASSWORD') { $psi.EnvironmentVariables[$name] = $Environment[$name] } }
    # Test applications must not expose their random HTTP ports on public interfaces.
    $psi.EnvironmentVariables['SERVER_ADDRESS'] = '127.0.0.1'
    $process = New-Object Diagnostics.Process
    $process.StartInfo = $psi
    if (-not $process.Start()) { throw 'Cannot start Gradle.' }
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $safe = Get-QaSafeLog ($stdout.Result+[Environment]::NewLine+$stderr.Result) $Environment.QA_PASSWORD
    [IO.File]::WriteAllText($Log,$safe,[Text.UTF8Encoding]::new($false))
    $result = @{task=$Task;startUtc=$start;endUtc=[DateTime]::UtcNow.ToString('o');exitCode=$process.ExitCode}
    $process.Dispose()
    return $result
}

function Export-QaReports([string]$Task, [string]$Started, [string]$Output, [string]$Password) {
    $parts=$Task.Split(':')
    $directory=Join-Path $script:QaRepository ($parts[0]+'/build/test-results/'+$parts[1])
    $start=[DateTimeOffset]::Parse($Started).UtcDateTime
    foreach($file in @(Get-ChildItem -LiteralPath $directory -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)) {
        if($file.LastWriteTimeUtc -lt $start){continue}
        $target=Join-Path $Output ('reports/'+$Task.Replace(':','-'))
        New-Item -ItemType Directory -Path $target -Force | Out-Null
        $hash=(Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash
        $safe=Get-QaSafeLog ([IO.File]::ReadAllText($file.FullName)) $Password
        [IO.File]::WriteAllText((Join-Path $target $file.Name),$safe,[Text.UTF8Encoding]::new($false))
        @{source=$file.Name;sourceMtimeUtc=$file.LastWriteTimeUtc.ToString('o');sourceSha256=$hash;redacted=$true}
    }
}

function Invoke-QaRequiredPostgres {
    $ErrorActionPreference = 'Stop'
    $batch = Get-QaBatch $Suite
    if (-not (Get-Command $script:QaDockerPath -ErrorAction SilentlyContinue)) { throw 'BLOCKED_ENV: Docker executable not available.' }
    if ($env:DOCKER_HOST) { throw 'Refusing Docker host override; select a verified local context.' }
    if (-not $JavaHome) { throw 'BLOCKED_ENV: existing JDK21 required.' }
    $java=Join-Path $JavaHome 'bin/java'
    if (-not (Test-Path -LiteralPath $java)) { $java=Join-Path $JavaHome 'bin/java.exe' }
    if (-not (Test-Path -LiteralPath $java)) { throw 'BLOCKED_ENV: existing JDK21 required.' }
    $versionProcess=New-Object Diagnostics.Process
    $versionProcess.StartInfo=New-Object Diagnostics.ProcessStartInfo
    $versionProcess.StartInfo.FileName=$java
    $versionProcess.StartInfo.Arguments='-version'
    $versionProcess.StartInfo.UseShellExecute=$false
    $versionProcess.StartInfo.CreateNoWindow=$true
    $versionProcess.StartInfo.RedirectStandardOutput=$true
    $versionProcess.StartInfo.RedirectStandardError=$true
    if(-not $versionProcess.Start()){throw 'Cannot read JDK version.'}
    $versionOut=$versionProcess.StandardOutput.ReadToEndAsync()
    $versionErr=$versionProcess.StandardError.ReadToEndAsync()
    $versionProcess.WaitForExit()
    $javaVersion=$versionOut.Result+$versionErr.Result
    $javaExit=$versionProcess.ExitCode
    $versionProcess.Dispose()
    if($javaExit -ne 0){throw 'Cannot read JDK version.'}
    Assert-QaJavaVersion $javaVersion
    if (-not $GradleUserHome) { throw 'BLOCKED_ENV: Gradle cache path required.' }
    if (-not (Get-Command $PythonPath -ErrorAction SilentlyContinue)) { throw 'BLOCKED_ENV: Python3 required.' }
    if ($Online -and ($env:GITHUB_ACTIONS -ne 'true' -or -not $env:RUNNER_TEMP)) { throw 'Online resolution is only allowed on the CI runner.' }
    if (-not (Test-Path -LiteralPath $GradleUserHome)) {
        if (-not $Online) { throw 'BLOCKED_ENV: existing Gradle cache required.' }
        New-Item -ItemType Directory -Path $GradleUserHome -Force | Out-Null
    }
    $context = (Invoke-QaDocker @('context','show') | Out-String).Trim()
    if ($context -notmatch '^[A-Za-z0-9_.-]+$') { throw 'Unexpected Docker context.' }
    $ctx = @((Invoke-QaDocker @('context','inspect',$context) | Out-String | ConvertFrom-Json))[0]
    Assert-QaLocalEndpoint $ctx.Endpoints.docker.Host
    $script:QaContextArguments = @('--context',$context)
    Invoke-QaDocker @('version','--format','{{.Server.Version}}') | Out-Null
    if ($Online) { Invoke-QaDocker @('pull','docker.io/library/postgres:15-alpine') | Out-Null; $Image = 'docker.io/library/postgres:15-alpine' }
    $imageInfo = @((Invoke-QaDocker @('image','inspect',$Image) | Out-String | ConvertFrom-Json))[0]
    if ($imageInfo.Id -notmatch '^sha256:[a-f0-9]{64}$' -or
        -not (@($imageInfo.RepoTags) | Where-Object { $_ -in @('postgres:15-alpine','docker.io/library/postgres:15-alpine') })) { throw 'BLOCKED_ENV: verified official PostgreSQL15 local image required.' }
    $qaRoot = if ($env:GITHUB_ACTIONS -eq 'true') { Join-Path $env:RUNNER_TEMP 'bf-postgres-qa' } else { Join-Path (Split-Path $script:QaRepository -Parent) '.local/qa/postgres' }
    $run = [guid]::NewGuid().ToString('N')
    $runRoot = Join-Path $qaRoot $run
    Assert-QaDirectory $qaRoot $runRoot $run
    $state = @{RunId=$run;Suite=$Suite;Name=('bf-postgres-qa-'+$run);QaRoot=$qaRoot;RunRoot=$runRoot;PasswordFile=(Join-Path $runRoot 'password.txt');ContainerId='';ImageId=$imageInfo.Id;Context=$context;Endpoint=$ctx.Endpoints.docker.Host;CreateAttempted=$false}
    if (@(Invoke-QaDocker @('ps','-aq','--filter',('name=^/'+$state.Name+'$'))).Count -ne 0) { throw 'QA name already exists.' }
    $output = Join-Path $script:QaRepository ('build/qip-postgres/'+$run)
    New-Item -ItemType Directory -Path $output -Force | Out-Null
    $ledger = @{runId=$run;suite=$Suite;javaVersion=$javaVersion.Trim();image=$imageInfo.Id;digests=@($imageInfo.RepoDigests);context=$context;endpoint=$ctx.Endpoints.docker.Host;tasks=@();status='FAILED';cleanup='PENDING';startUtc=[DateTime]::UtcNow.ToString('o')}
    New-Item -ItemType Directory -Path $runRoot | Out-Null
    try {
        Use-QaOwnedFixture $state {
            $password = [guid]::NewGuid().ToString('N')+[guid]::NewGuid().ToString('N')
            [IO.File]::WriteAllText($state.PasswordFile,$password,[Text.UTF8Encoding]::new($false))
            Protect-QaSecret $runRoot $state.PasswordFile
            if ($env:GITHUB_ACTIONS -eq 'true') { Write-Output ('::add-mask::'+$password) }
            $database = @($batch.Databases.Values)[0]
            $state.CreateAttempted = $true
            $id = (Invoke-QaDocker @('run','--detach','--name',$state.Name,'--label',('bf.qa.run='+$run),'--label',('bf.qa.suite='+$Suite),
                '--publish','127.0.0.1::5432','--mount',('type=bind,source='+$state.PasswordFile+',target=/run/secrets/qa-password,readonly'),
                '--env','POSTGRES_USER=qa_admin','--env',('POSTGRES_DB='+$database),'--env','POSTGRES_PASSWORD_FILE=/run/secrets/qa-password',
                '--env','POSTGRES_HOST_AUTH_METHOD=scram-sha-256',$imageInfo.Id) | Out-String).Trim()
            if ($id -notmatch '^[a-f0-9]{64}$') { throw 'Unexpected new container ID.' }
            $state.ContainerId=$id; $ledger.containerId=$id
            $info=@((Invoke-QaDocker @('inspect',$id) | Out-String | ConvertFrom-Json))[0]
            Assert-QaContainer $info $state
            $port=$info.NetworkSettings.Ports.'5432/tcp'[0].HostPort
            $ready=$false
            for ($attempt=0;$attempt -lt 60;$attempt++) {
                try { Invoke-QaDocker @('exec',$id,'pg_isready','-h','127.0.0.1','-U','qa_admin','-d',$database) | Out-Null; $ready=$true;break } catch { Start-Sleep -Seconds 1 }
            }
            if (-not $ready) { throw 'PostgreSQL readiness failed.' }
            foreach ($db in @($batch.Databases.Values | Where-Object { $_ -ne $database })) {
                Invoke-QaDocker @('exec',$id,'psql','-U','qa_admin','-d',$database,'-v','ON_ERROR_STOP=1','-c',('CREATE DATABASE '+$db)) | Out-Null
            }
            $ledger.serverVersion=(Invoke-QaDocker @('exec',$id,'psql','-U','qa_admin','-d',$database,'-tAc','select version()') | Out-String).Trim()
            if($ledger.serverVersion -notmatch '^PostgreSQL 15[.]'){throw 'Unexpected fixture PostgreSQL version.'}
            $environment=@{JAVA_HOME=$JavaHome;GRADLE_USER_HOME=$GradleUserHome;BF_QA_RUN_ID=$run;QA_PASSWORD=$password}
            foreach ($prefix in $batch.Databases.Keys) {
                $environment[$prefix+'_TEST_JDBC_URL']='jdbc:postgresql://127.0.0.1:'+$port+'/'+$batch.Databases[$prefix]
                $environment[$prefix+'_TEST_DB_USER']='qa_admin';$environment[$prefix+'_TEST_DB_PASSWORD']=$password
            }
            foreach ($task in $batch.Tasks) {
                $result=Invoke-QaGradle $task $environment (Join-Path $output ($task.Replace(':','-')+'.log')) ([bool]$Online)
                $result.reports=@(Export-QaReports $task $result.startUtc $output $password)
                $ledger.tasks += $result
                if ($result.exitCode -ne 0) { continue }
                $oldPreference=$ErrorActionPreference
                try {
                    $ErrorActionPreference='Continue'
                    $validation=& $PythonPath -B (Join-Path $script:QaRepository '.github/scripts/verify_postgres_results.py') --root $script:QaRepository --suite $Suite --task $task --started $result.startUtc 2>$null
                    $validationExit=$LASTEXITCODE
                }finally{$ErrorActionPreference=$oldPreference}
                if ($validationExit -ne 0) { $result.validation='FAILED';continue }
                $result.validation='PASS'; $result.results=($validation | ConvertFrom-Json)
            }
            if (@($ledger.tasks | Where-Object { $_.exitCode -ne 0 -or $_.validation -ne 'PASS' }).Count -ne 0 -or $ledger.tasks.Count -ne $batch.Tasks.Count) { throw 'Required suite/task validation failed.' }
            $ledger.status='PASS'
        }
        $ledger.cleanup='PASS'
    } catch {
        $ledger.status='FAILED';$ledger.error=Get-QaSafeLog $_.Exception.Message $password
        $ledger.cleanup=if(Test-Path -LiteralPath $runRoot){'FAILED_OR_REFUSED'}else{'PASS'}
    } finally {
        $ledger.endUtc=[DateTime]::UtcNow.ToString('o')
        [IO.File]::WriteAllText((Join-Path $output 'ledger.json'),($ledger | ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))
    }
    if ($ledger.status -ne 'PASS' -or $ledger.cleanup -ne 'PASS') { throw ('Required PostgreSQL batch failed; redacted ledger: '+$output) }
    Write-Output ('Required PostgreSQL batch PASS; evidence: '+$output)
}

if ($MyInvocation.InvocationName -ne '.') {
    try { Invoke-QaRequiredPostgres } catch { Write-Error $_.Exception.Message; exit 1 }
}
