[CmdletBinding()]
param(
    [string]$DockerPath = 'docker',
    [string]$Image = 'postgres:15-alpine',
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$GradleUserHome = $env:GRADLE_USER_HOME,
    [switch]$AllBackendChecks
)
$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe'))) { throw 'Java 21 is required.' }
if ([string]::IsNullOrWhiteSpace($GradleUserHome)) { throw 'A populated Gradle cache is required.' }
& $DockerPath version --format '{{.Server.Version}}'
if ($LASTEXITCODE -ne 0) { throw 'Start Docker Desktop before running Order QA.' }
$repository = Split-Path $PSScriptRoot -Parent
$qaRoot = [IO.Path]::GetFullPath((Join-Path (Split-Path $repository -Parent) '.local/qa/order'))
$runId = [guid]::NewGuid().ToString('N')
$runRoot = Join-Path $qaRoot ('order-docker-' + $runId)
$passwordFile = Join-Path $runRoot 'password.txt'
$containerName = 'bf-order-qa-' + $runId
$previous = @{}
foreach ($name in @('JAVA_HOME','GRADLE_USER_HOME','ORDER_TEST_JDBC_URL','ORDER_TEST_DB_USER','ORDER_TEST_DB_PASSWORD')) {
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
        --env POSTGRES_USER=order_qa_admin --env POSTGRES_DB=order_us19_test `
        --env POSTGRES_PASSWORD_FILE=/run/secrets/qa-password --env POSTGRES_HOST_AUTH_METHOD=scram-sha-256 $imageId
    if ($LASTEXITCODE -ne 0) { throw 'Cannot create isolated Order PostgreSQL.' }
    $ready = $false
    for ($attempt=0; $attempt -lt 60; $attempt++) {
        & $DockerPath exec $container pg_isready -h 127.0.0.1 -U order_qa_admin -d order_us19_test | Out-Null
        if ($LASTEXITCODE -eq 0) { $ready=$true;break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'PostgreSQL did not become ready.' }
    $binding = (& $DockerPath port $container 5432/tcp).Trim()
    if ($LASTEXITCODE -ne 0 -or $binding -notmatch '^127\.0\.0\.1:([0-9]+)$') { throw 'Expected loopback-only QA port.' }
    $env:ORDER_TEST_JDBC_URL = "jdbc:postgresql://127.0.0.1:$($Matches[1])/order_us19_test"
    $env:ORDER_TEST_DB_USER = 'order_qa_admin'
    $env:ORDER_TEST_DB_PASSWORD = $password
    $env:JAVA_HOME = $JavaHome
    $env:GRADLE_USER_HOME = $GradleUserHome
    & $DockerPath exec $container psql -U order_qa_admin -d order_us19_test -tAc 'select version()'
    if ($LASTEXITCODE -ne 0) { throw 'Cannot query isolated QA database.' }
    Write-Output "Order QA image: $imageId"
    $tasks = ':order-service:test :order-service:build :order-service:tenantIsolationTest'
    if ($AllBackendChecks) { $tasks = 'test build :order-service:tenantIsolationTest' }
    Push-Location $repository
    try {
        & $env:ComSpec /d /c ".\gradlew.bat $tasks --rerun-tasks --offline --console=plain --continue --max-workers=2 --no-parallel 2>&1"
        $result = $LASTEXITCODE
    } finally { Pop-Location }
} finally {
    foreach ($name in $previous.Keys) { [Environment]::SetEnvironmentVariable($name,$previous[$name],'Process') }
    $owned = & $DockerPath ps -aq --filter "name=^/$containerName`$"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect QA cleanup target.' }
    if ($owned) {
        $labelsJson = & $DockerPath inspect $owned --format '{{json .Config.Labels}}'
        if ($LASTEXITCODE -ne 0) { throw 'Cannot verify QA container ownership.' }
        $labels = $labelsJson | ConvertFrom-Json
        $actualName = & $DockerPath inspect $owned --format '{{.Name}}'
        if ($LASTEXITCODE -ne 0 -or $labels.'bf.qa.run' -ne $runId -or $actualName -ne "/$containerName") { throw 'Refusing unrelated container cleanup.' }
        & $DockerPath rm --force --volumes $owned | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'QA container cleanup failed.' }
    }
    $resolved = Get-Item -LiteralPath $runRoot
    if ($resolved.Parent.FullName -ne $qaRoot -or $resolved.Name -notmatch '^order-docker-[a-f0-9]{32}$') { throw 'Refusing cleanup outside Order QA directory.' }
    Remove-Item -LiteralPath $resolved.FullName -Recurse -Force
    Write-Output 'Removed isolated Order QA container, volumes and temporary password.'
}
exit $result
