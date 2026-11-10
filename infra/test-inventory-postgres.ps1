[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$PostgresHome,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$GradleUserHome = $env:GRADLE_USER_HOME,
    [switch]$KeepData,
    [switch]$ExportContracts,
    [switch]$AllBackendChecks
)

$ErrorActionPreference = 'Stop'
$repository = Split-Path $PSScriptRoot -Parent
$qaRoot = [IO.Path]::GetFullPath((Join-Path (Split-Path $repository -Parent) '.local/qa/inventory'))
$runRoot = Join-Path $qaRoot ('inventory-db-' + [guid]::NewGuid().ToString('N'))
$dataRoot = Join-Path $runRoot 'data'
$passwordFile = Join-Path $runRoot 'password.txt'
$pgCtl = Join-Path $PostgresHome 'bin/pg_ctl.exe'
$initDb = Join-Path $PostgresHome 'bin/initdb.exe'
$java = Join-Path $JavaHome 'bin/java.exe'
foreach ($executable in @($pgCtl, $initDb, $java)) {
    if (-not (Test-Path -LiteralPath $executable -PathType Leaf)) { throw "Executable missing: $executable" }
}
if ([string]::IsNullOrWhiteSpace($GradleUserHome)) { throw 'Set GRADLE_USER_HOME or pass -GradleUserHome with a populated Gradle cache.' }
$driver = Get-ChildItem -LiteralPath (Join-Path $GradleUserHome 'caches/modules-2/files-2.1/org.postgresql/postgresql') -Recurse -Filter '*.jar' |
    Where-Object { $_.Name -match '^postgresql-[0-9.]+\.jar$' } | Select-Object -First 1 -ExpandProperty FullName
if (-not $driver) { throw 'PostgreSQL JDBC driver not found in Gradle cache; resolve backend dependencies first.' }

$names = @('JAVA_HOME', 'GRADLE_USER_HOME', 'INVENTORY_TEST_JDBC_URL', 'INVENTORY_TEST_DB_USER', 'INVENTORY_TEST_DB_PASSWORD', 'INVENTORY_BOOTSTRAP_URL')
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$started = $false
$result = 1
New-Item -ItemType Directory -Path $runRoot | Out-Null
try {
    $password = [guid]::NewGuid().ToString('N')
    [IO.File]::WriteAllText($passwordFile, $password, [Text.UTF8Encoding]::new($false))
    & $initDb -D $dataRoot -U inventory_test_admin -A scram-sha-256 --pwfile $passwordFile --no-locale -E UTF8
    if ($LASTEXITCODE -ne 0) { throw 'initdb failed' }
    $probe = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    $probe.Start()
    $testPort = $probe.LocalEndpoint.Port
    $probe.Stop()
    & $pgCtl -D $dataRoot -l (Join-Path $runRoot 'postgres.log') -o "-h 127.0.0.1 -p $testPort" -w start
    if ($LASTEXITCODE -ne 0) { throw 'Test PostgreSQL could not start' }
    $started = $true
    $env:JAVA_HOME = $JavaHome
    $env:GRADLE_USER_HOME = $GradleUserHome
    $env:INVENTORY_TEST_DB_USER = 'inventory_test_admin'
    $env:INVENTORY_TEST_DB_PASSWORD = $password
    $env:INVENTORY_BOOTSTRAP_URL = "jdbc:postgresql://127.0.0.1:$testPort/postgres"
    $env:INVENTORY_TEST_JDBC_URL = "jdbc:postgresql://127.0.0.1:$testPort/inventory_us40_test"
    $source = Join-Path $runRoot 'CreateInventoryTestDatabase.java'
    [IO.File]::WriteAllText($source, @'
import java.sql.DriverManager;
class CreateInventoryTestDatabase {
    public static void main(String[] args) throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("INVENTORY_BOOTSTRAP_URL"),
                System.getenv("INVENTORY_TEST_DB_USER"), System.getenv("INVENTORY_TEST_DB_PASSWORD"));
             var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE inventory_us40_test");
        }
    }
}
'@, [Text.UTF8Encoding]::new($false))
    & $java --class-path $driver $source
    if ($LASTEXITCODE -ne 0) { throw 'Cannot create isolated test database' }
    Push-Location $repository
    try {
        # Rerun all Inventory tests so prior skipped results are never reused.
        $checkTasks = @(':inventory-service:test', ':inventory-service:build', ':cashflow-service:test', ':cashflow-service:build', ':auth-service:test', ':auth-service:build', ':api-gateway:test', ':api-gateway:build')
        if ($AllBackendChecks) { $checkTasks = @('test', 'build') }
        $contractArguments = @()
        if ($ExportContracts) {
            $contractRoot = Join-Path (Split-Path $repository -Parent) 'bf-product-docs/contracts/openapi'
            $contractArguments = @(
                ('-PinventoryOpenApiOutput=' + (Join-Path $contractRoot 'gateway.json')),
                ('-PauthOpenApiOutput=' + (Join-Path $contractRoot 'auth.json')),
                ('-PcashflowOpenApiOutput=' + (Join-Path $contractRoot 'cashflow.json'))
            )
        }
        & .\gradlew.bat @checkTasks @contractArguments --rerun-tasks --offline --console=plain --continue --max-workers=2 --no-parallel
        $result = $LASTEXITCODE
    } finally { Pop-Location }
} finally {
    if ($started) {
        & $pgCtl -D $dataRoot -m fast -w stop
        if ($LASTEXITCODE -ne 0) { throw "Could not stop PostgreSQL; data retained at $runRoot" }
    }
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
    if (Test-Path -LiteralPath $passwordFile) { Remove-Item -LiteralPath $passwordFile -Force }
    if (-not $KeepData) {
        $resolved = Get-Item -LiteralPath $runRoot
        if ($resolved.Parent.FullName -ne $qaRoot -or $resolved.Name -notmatch '^inventory-db-[a-f0-9]{32}$') { throw 'Refusing cleanup outside the task QA directory' }
        Remove-Item -LiteralPath $resolved.FullName -Recurse -Force
    }
}
exit $result
