param([ValidateSet('start','status','stop','check','prepare','manual')]$Action='status',
 [ValidateSet('neon-qa','cloud-demo')]$Mode,[string]$Service)
$ErrorActionPreference='Stop'
$root=(Resolve-Path "$PSScriptRoot/../..").Path
$base=$PSScriptRoot
$p="$PSScriptRoot/state"
$state="$p/team-local-config/.state"
$ports=Get-Content "$base/ports.json" -Raw|ConvertFrom-Json -AsHashtable
$names=@('grants','auth','catalog','recipe','table','cashflow','inventory','kitchen','order','ai','gateway')
$env:JAVA_HOME=Split-Path (Split-Path (Get-Command java.exe).Source)
$java="$env:JAVA_HOME/bin/java.exe"
$endpoint=$env:BF_NEON_DIRECT_HOST
New-Item -ItemType Directory -Force "$p/logs"|Out-Null
Set-Location $p
function Get-CloudProcess($n){
 if(Test-Path "$p/$n.pid.json"){
  $meta=Get-Content "$p/$n.pid.json" -Raw|ConvertFrom-Json
  $proc=Get-Process -Id $meta.id -ErrorAction SilentlyContinue
  if($proc -and $proc.StartTime.ToFileTimeUtc().ToString() -eq $meta.created){return $proc}
 }
}
function Test-CloudService($n){
 if(!(Get-CloudProcess $n)){return $false}
 if($n -eq 'grants'){return (Get-Item "$state/trust-auth-service.json").LastWriteTime -gt (Get-Date).AddMinutes(-3)}
 $path=switch($n){auth{'/.well-known/jwks.json'} gateway{'/v3/api-docs/auth-service'} default{'/v3/api-docs'}}
 $body=curl.exe --noproxy '*' --cacert "$state/localhost.crt" -fs --max-time 8 "https://localhost:$($ports[$n])$path"|Out-String
 if($n -eq 'auth'){return $body -match '"keys"' -and $body -match 'RSA'}
 return $body -match '"openapi"'
}
function Start-CloudWorker($n){
 if(Get-CloudProcess $n){return}
 $vars=@{}
 $exe=$java
 if($n -eq 'grants'){
  $exe="$PSHOME/pwsh.exe"
  $cmd='-NoProfile -File ./team-local-config/tools/Refresh-Grants.ps1'
 }else{
  $module=if($n -eq 'gateway'){'api-gateway'}else{"$n-service"}
  $jar="$root/$module/build/libs/$module-0.0.1-SNAPSHOT.jar"
  $yaml="$base/config/$module.yml.template"
  $raw=Get-Content $yaml -Raw
  if($raw -notmatch 'server.address: "127.0.0.1"' -or $raw -notmatch 'server.ssl.enabled: true' -or !(Test-Path $jar)){throw "Bad local service $n"}
  $pass=((Get-Content "$state/$module.properties"|Where-Object {$_ -like 'server.ssl.key-store-password=*'}) -split '=',2)[1]
  if(!$pass){throw "No TLS password $n"}
  Set-Content "$state/$n.args" "-Djavax.net.ssl.trustStorePassword=$pass" -Encoding ascii
  $cmd='"-Djavax.net.ssl.trustStore='+$state+'/catalog-r2-trust.p12" -Djavax.net.ssl.trustStoreType=PKCS12 @team-local-config/.state/'+$n+'.args -XX:TieredStopAtLevel=1 -Xmx256m -jar "'+$jar+'" --spring.profiles.active=local "--spring.config.additional-location=file:'+$p+'/'+$n+'.yml"'
  $vars.SPRING_DATA_REDIS_URL='redis://127.0.0.1:26380'
  $vars.SPRING_DATA_REDIS_PORT='26380'
  $vars.SPRING_DATA_REDIS_HOST='127.0.0.1'
  $vars.SPRING_FLYWAY_ENABLED='false'
  $vars.JWT_PRIVATE_KEY_PATH="$state/jwt-private.pem"
  $vars.JWT_PUBLIC_KEY_PATH="$state/jwt-public.pem"
  $vars.TABLE_SERVICE_WS_URL="https://localhost:$($ports.table)"
  $vars.KITCHEN_SERVICE_WS_URL="https://localhost:$($ports.kitchen)"
  $vars.CASHFLOW_SERVICE_URL="https://localhost:$($ports.cashflow)"
  $raw=$raw.Replace('26379','26380').Replace('spring.flyway.enabled: true','spring.flyway.enabled: false')
  if($n -notin 'gateway','ai'){
   $url="jdbc:postgresql://$endpoint/${n}_db?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&ApplicationName=cloud-$n"
   $raw=$raw.Replace("jdbc:postgresql://localhost:25432/${n}_db",$url)
   if($raw.Contains('25432') -or !$raw.Contains($url)){throw "Bad database $n"}
   $vars.SPRING_DATASOURCE_URL=$url
   $vars.SPRING_DATASOURCE_USERNAME="${n}_runtime"
   $vars.SPRING_DATASOURCE_PASSWORD=[Environment]::GetEnvironmentVariable("P32_$n")
   if($n -in 'cashflow','inventory'){
    # These two JDBC pools were first opened from a user request. Check the
    # actual runtime connection at startup and reuse it within the QA session.
    $probe=Join-Path $p "$n-ready.sql"
    $sql="SELECT 1 / ((current_database() = '${n}_db' AND current_user = '${n}_runtime' AND current_setting('row_security') = 'on')::int);"
    Set-Content -LiteralPath $probe -Value $sql -Encoding ascii
    $vars.SPRING_DATASOURCE_HIKARI_MINIMUMIDLE='1'
    $vars.SPRING_SQL_INIT_MODE='always'
    $vars.SPRING_SQL_INIT_SCHEMALOCATIONS=([uri]$probe).AbsoluteUri
    $vars.SPRING_SQL_INIT_DATALOCATIONS='optional:classpath:/cloud-no-seed.sql'
    $vars.SPRING_SQL_INIT_CONTINUEONERROR='false'
   }
  }
  Set-Content "$p/$n.yml" $raw -Encoding utf8
  if($n -in 'auth','order','gateway'){. "$base/viet.ps1";Add-R3Viet $n}
  if($n -in 'order','auth'){$vars.ORDER_DEP_BRANCH_SECRET=(Get-Content "$state/branch.key" -Raw).Trim()}
  if($n -eq 'order'){
   $vars.ORDER_DB_URL=$url
   $vars.ORDER_DB_USER=$vars.SPRING_DATASOURCE_USERNAME
   $vars.ORDER_DB_PASSWORD=$vars.SPRING_DATASOURCE_PASSWORD
   $vars.ORDER_MIGRATIONS_ENABLED='false'
   $cmd+=" --order.dependencies.branch.takeaway-policy-url=https://localhost:$($ports.auth)/internal/order/takeaway-policy --services.auth.url=https://localhost:$($ports.auth)"
   $vars.ORDER_DEP_INVENTORY_CONSUME_URL="https://localhost:$($ports.inventory)/internal/inventory/consumptions"
   $vars.ORDER_DEP_INVENTORY_CONSUME_SEQUENCED_URL=$vars.ORDER_DEP_INVENTORY_CONSUME_URL+'/sequenced'
   $vars.ORDER_DEP_CASHFLOW_REFUND_URL=$vars.CASHFLOW_SERVICE_URL+'/internal/cashflow/refund'
   foreach($op in 'reverse','waste','refund-waste'){$vars['ORDER_DEP_INVENTORY_'+$op.Replace('-','_').ToUpper()+'_URL']="https://localhost:$($ports.inventory)/internal/inventory/consumptions/$op"}
   $vars.ORDER_DEP_INVENTORY_SECRET=((Get-Content "$state/inventory-service.properties"|Where-Object {$_ -like 'ORDER_INVENTORY_SECRET=*'}) -split '=',2)[1]
  }
  if($n -eq 'catalog' -and $env:BF_PHOTOS_ENDPOINT){$vars.BF_PHOTOS_REGION='auto'}
  if($Mode -eq 'cloud-demo'){

   $vars.SPRING_DATA_REDIS_HOST=$env:BF_REDIS_HOST
   $vars.SPRING_DATA_REDIS_PORT='6379'
   $vars.SPRING_DATA_REDIS_SSL_ENABLED='true'
   $vars.SPRING_DATA_REDIS_PASSWORD=$env:BF_REDIS_PASSWORD
   $vars.SPRING_DATA_REDIS_USERNAME='default'
   $vars.SPRING_DATA_REDIS_URL="rediss://default:$([uri]::EscapeDataString($env:BF_REDIS_PASSWORD))@$($env:BF_REDIS_HOST):6379"
  }
 }
 if($Action -eq 'manual'){
    foreach($key in $vars.Keys){[Environment]::SetEnvironmentVariable($key,$vars[$key])}
    Write-Output ('& "'+$exe+'" '+$cmd.Replace('@team-local-config/.state/'+$n+'.args','"@team-local-config/.state/'+$n+'.args"'))
    return
 }
 foreach($item in Get-ChildItem Env:){if($item.Name -match '^(P32_|BF_REDIS_|BF_PHOTOS_)' -and !($n -eq 'catalog' -and $item.Name -like 'BF_PHOTOS_*')){$vars[$item.Name]=$null}}
 $proc=Start-Process $exe -ArgumentList $cmd -WorkingDirectory $p -Environment $vars -WindowStyle Hidden -RedirectStandardOutput "$p/logs/$n.log" -RedirectStandardError "$p/logs/$n.err.log" -PassThru
 @{id=$proc.Id;created=$proc.StartTime.ToFileTimeUtc().ToString()}|ConvertTo-Json|Set-Content "$p/$n.pid.json"
 Write-Output "START $n $($proc.Id)"
}
if($Action -eq 'stop'){
 [array]::Reverse($names)
 foreach($n in $names){$proc=Get-CloudProcess $n;if($proc){Stop-Process -InputObject $proc;Write-Output "STOP $n"}}
 if((Test-Path "$p/redis.id") -and (docker inspect --format '{{.Id}}' bf-neon-p32-redis) -eq (Get-Content "$p/redis.id") -and (docker inspect --format '{{index .Config.Labels "bf.qa"}}' bf-neon-p32-redis) -eq 'p32'){
  docker stop bf-neon-p32-redis
  if(!$LASTEXITCODE){Remove-Item -LiteralPath "$p/redis.id"}
 }
 exit 0
}
if($Action -eq 'status'){
 foreach($n in $names){Write-Output "$n $($ports[$n]) $(Test-CloudService $n)"}
 exit 0
}
. "$base/init.ps1"
if($Action -in 'check','prepare'){return}
if($Action -eq 'manual'){if($Service -notin $names){throw 'Unknown service'};Start-CloudWorker $Service;return}
if($Mode -eq 'neon-qa' -and (docker exec bf-neon-p32-redis redis-cli ping) -ne 'PONG'){throw 'Missing QA Redis'}
foreach($entry in Get-ChildItem Env:){if($entry.Name -match '^(SPRING_|SERVER_|JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS|ORDER_DB_|BF_NEON_MIGRATOR_PASSWORD)'){throw "Unexpected environment $($entry.Name)"}}
$listen=Get-NetTCPConnection -State Listen
foreach($n in $names[1..10]){
 if($listen.LocalPort -contains $ports[$n] -and !(Get-CloudProcess $n)){throw "Conflict $n"}
}
foreach($group in 'grants auth','catalog recipe table','cashflow inventory kitchen','order ai','gateway'){
 $pending=@($group.Split(' '))
 foreach($n in $pending){Start-CloudWorker $n}
 $limit=(Get-Date).AddSeconds(160)
 while($pending.Count){
  foreach($n in @($pending)){
   if(!(Get-CloudProcess $n)){throw "Exited $n"}
   if(Test-CloudService $n){Write-Output "READY $n"; $pending=@($pending -ne $n)}
  }
  if((Get-Date) -gt $limit){throw "Not ready $pending"}
  if($pending.Count){Start-Sleep 2}
 }
}
