[CmdletBinding()]
param(
    [string]$DockerPath = 'docker',
    [string]$Image = 'postgres:15-alpine',
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$GradleUserHome = $env:GRADLE_USER_HOME,
    [string]$ContractOutputDirectory = '',
    [string]$ReconciliationOutputDirectory = '',
    [switch]$KeepContainer
)
$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe'))) { throw 'Java 21 is required.' }
if ([string]::IsNullOrWhiteSpace($GradleUserHome)) { throw 'A populated Gradle cache is required.' }
& $DockerPath version --format '{{.Server.Version}}'
if ($LASTEXITCODE -ne 0) { throw 'Start Docker Desktop before financial QA.' }
$repository = Split-Path $PSScriptRoot -Parent
$qaRoot = [IO.Path]::GetFullPath((Join-Path (Split-Path $repository -Parent) '.local/qa/order'))
$runId = [guid]::NewGuid().ToString('N')
$runRoot = Join-Path $qaRoot ('financial-docker-' + $runId)
$passwordFile = Join-Path $runRoot 'password.txt'
$containerName = 'bf-financial-qa-' + $runId
$previous = @{}
foreach ($name in @('JAVA_HOME','GRADLE_USER_HOME','ORDER_TEST_JDBC_URL','ORDER_TEST_DB_USER','ORDER_TEST_DB_PASSWORD',
        'CASHFLOW_TEST_JDBC_URL','CASHFLOW_TEST_DB_USER','CASHFLOW_TEST_DB_PASSWORD',
        'INVENTORY_TEST_JDBC_URL','INVENTORY_TEST_DB_USER','INVENTORY_TEST_DB_PASSWORD')) {
    $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}
$result = 1
New-Item -ItemType Directory -Path $runRoot | Out-Null
try {
    $password = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
    [IO.File]::WriteAllText($passwordFile, $password, [Text.UTF8Encoding]::new($false))
    $imageId = & $DockerPath image inspect $Image --format '{{.Id}}'
    if ($LASTEXITCODE -ne 0) { throw 'Official PostgreSQL QA image must be available locally.' }
    $container = & $DockerPath run --detach --rm --name $containerName --label "bf.qa.run=$runId" `
        --publish '127.0.0.1::5432' --mount "type=bind,source=$passwordFile,target=/run/secrets/qa-password,readonly" `
        --env POSTGRES_USER=financial_qa_admin --env POSTGRES_DB=order_us19_test `
        --env POSTGRES_PASSWORD_FILE=/run/secrets/qa-password --env POSTGRES_HOST_AUTH_METHOD=scram-sha-256 $imageId
    if ($LASTEXITCODE -ne 0) { throw 'Cannot create isolated financial PostgreSQL.' }
    $ready = $false
    for ($attempt=0; $attempt -lt 60; $attempt++) {
        & $DockerPath exec $container pg_isready -h 127.0.0.1 -U financial_qa_admin -d order_us19_test | Out-Null
        if ($LASTEXITCODE -eq 0) { $ready=$true;break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'PostgreSQL did not become ready.' }
    foreach ($database in @('cashflow_order_test','inventory_us40_test')) {
        & $DockerPath exec $container psql -U financial_qa_admin -d order_us19_test -v ON_ERROR_STOP=1 -c "CREATE DATABASE $database"
        if ($LASTEXITCODE -ne 0) { throw 'Cannot create isolated Cashflow QA database.' }
    }
    $binding = (& $DockerPath port $container 5432/tcp).Trim()
    if ($LASTEXITCODE -ne 0 -or $binding -notmatch '^127\.0\.0\.1:([0-9]+)$') { throw 'Expected loopback-only QA port.' }
    $port = $Matches[1]
    foreach ($entry in @(@('ORDER','order_us19_test'),@('CASHFLOW','cashflow_order_test'),@('INVENTORY','inventory_us40_test'))) {
        [Environment]::SetEnvironmentVariable($entry[0]+'_TEST_JDBC_URL',"jdbc:postgresql://127.0.0.1:$port/"+$entry[1],'Process')
        [Environment]::SetEnvironmentVariable($entry[0]+'_TEST_DB_USER','financial_qa_admin','Process')
        [Environment]::SetEnvironmentVariable($entry[0]+'_TEST_DB_PASSWORD',$password,'Process')
    }
    $env:JAVA_HOME=$JavaHome; $env:GRADLE_USER_HOME=$GradleUserHome
    $arguments = @(':order-service:test', ':order-service:tenantIsolationTest', ':cashflow-service:test',
        ':cashflow-service:orderPaymentPostgresTest', ':cashflow-service:orderCashflowPostgresTest', ':order-service:build', ':cashflow-service:build',
        '--rerun-tasks', '--offline', '--console=plain', '--continue', '--max-workers=2', '--no-parallel')
    if ($ContractOutputDirectory) {
        $output = [IO.Path]::GetFullPath($ContractOutputDirectory)
        if (-not (Test-Path -LiteralPath $output -PathType Container)) { throw 'Contract staging directory must already exist.' }
        $arguments += '-PorderOpenApiOutput='+(Join-Path $output 'order-runtime.json')
        $arguments += '-PcashflowOpenApiOutput='+(Join-Path $output 'cashflow.json')
    }
    Write-Output "Financial QA image: $imageId; loopback port: $port"
    if ($ReconciliationOutputDirectory) {
        $snapshotOutput = [IO.Path]::GetFullPath($ReconciliationOutputDirectory)
        if (-not (Test-Path -LiteralPath $snapshotOutput -PathType Container)) { throw 'Reconciliation staging directory must already exist.' }
        $arguments += '-PfinancialReconciliationOutput='+$snapshotOutput
    }
    Push-Location $repository
    try {
        $quotedArguments = ($arguments | ForEach-Object { '"' + $_ + '"' }) -join ' '
        & $env:ComSpec /d /c ".\gradlew.bat $quotedArguments 2>&1"
        $result=$LASTEXITCODE
    } finally { Pop-Location }
} finally {
    foreach ($name in $previous.Keys) { [Environment]::SetEnvironmentVariable($name,$previous[$name],'Process') }
    # KeepContainer is for local investigation only; credentials remain in the owned QA run folder.
    if (-not $KeepContainer) {
        $owned = & $DockerPath ps -aq --filter "name=^/$containerName`$"
        if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect QA cleanup target.' }
        if ($owned) {
            $labels = (& $DockerPath inspect $owned --format '{{json .Config.Labels}}') | ConvertFrom-Json
            if ($LASTEXITCODE -ne 0 -or $labels.'bf.qa.run' -ne $runId) { throw 'Refusing unrelated container cleanup.' }
            & $DockerPath rm --force --volumes $owned | Out-Null
            if ($LASTEXITCODE -ne 0) { throw 'QA container cleanup failed.' }
        }
        $resolved = Get-Item -LiteralPath $runRoot
        if ($resolved.Parent.FullName -ne $qaRoot -or $resolved.Name -notmatch '^financial-docker-[a-f0-9]{32}$') { throw 'Refusing cleanup outside financial QA directory.' }
        Remove-Item -LiteralPath $resolved.FullName -Recurse -Force
        Write-Output 'Removed isolated financial QA container, volumes and temporary password.'
    }
}
exit $result
