# Invoked only by cloud.ps1 in an isolated process.
if(!$Mode){throw 'Select neon-qa or cloud-demo explicitly'}
if($Mode -eq 'cloud-demo' -and ($env:BF_REDIS_HOST -cnotmatch '^[a-z0-9-]+([.][a-z0-9-]+)*[.]upstash[.]io$' -or !$env:BF_REDIS_PASSWORD)){throw 'Missing or invalid BF_REDIS_HOST / BF_REDIS_PASSWORD'}
if($endpoint -cnotmatch '^ep-[a-z0-9-]+([.][a-z0-9-]+)+[.]neon[.]tech$' -or $endpoint.Contains('-pooler.') -or $endpoint -cne $env:BF_CONFIRM_DIRECT_HOST){throw 'Check BF_NEON_DIRECT_HOST and BF_CONFIRM_DIRECT_HOST (Direct only)'}
foreach($n in $names[1..8]){if(![Environment]::GetEnvironmentVariable("P32_$n")){throw "Missing P32_$n"}}
if($env:BF_NEON_MIGRATOR_PASSWORD){throw 'Remove migration credentials before runtime'}
if($Mode -eq 'cloud-demo' -or $env:BF_PHOTOS_ENDPOINT -or $env:BF_PHOTOS_ACCESS -or $env:BF_PHOTOS_SECRET -or $env:BF_PHOTOS_BUCKET){
 if($env:BF_PHOTOS_ENDPOINT -cnotmatch '^https://[a-f0-9]{32}[.]r2[.]cloudflarestorage[.]com$' -or !$env:BF_PHOTOS_ACCESS -or !$env:BF_PHOTOS_SECRET -or !$env:BF_PHOTOS_BUCKET){throw 'Incomplete BF_PHOTOS configuration'}
}
foreach($entry in Get-ChildItem Env:){if($entry.Name -match '^(SPRING_|SERVER_|JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS|ORDER_DB_|REDIS_|BF_NEON_MIGRATOR_PASSWORD)'){throw "Conflicting environment $($entry.Name)"}}
if($Action -eq 'check'){return}
if($Action -eq 'prepare'){
 foreach($name in $names){if(Get-CloudProcess $name){throw 'Stop QA before prepare'}}
 $tenant=([guid]::Parse($env:BF_QA_TENANT)).ToString()
 $branch=([guid]::Parse($env:BF_QA_BRANCH)).ToString()
 if(Test-Path "$state/ready"){throw 'Already prepared'}
 if(Test-Path "$state/localhost.p12"){throw 'Partial setup, preserve state and inspect before retrying'}
 Copy-Item "$root/settings.gradle" $p
 Copy-Item "$base/bundle" "$p/team-local-config" -Recurse
 $keys=@{}
 foreach($f in Get-ChildItem "$p/team-local-config/templates/*.properties"){
  $data=[regex]::Replace((Get-Content $f -Raw),'@@(tls|s[0-9]+)@@',{
    param($match)
    $key=$match.Groups[1].Value
    if(!$keys[$key]){$keys[$key]=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))}
    return $keys[$key]
  })
  Set-Content $f $data -Encoding utf8
 }
 $env:BF_TLS_PASS=$keys.tls
 try{
 & ./team-local-config/tools/Prepare-Local.ps1 -TenantId $tenant -BranchId $branch
 . "$base/trust.ps1"
 Get-PhotoTrustStore $state $env:BF_TLS_PASS|Out-Null
 }finally{$env:BF_TLS_PASS=$null}
 [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))|Set-Content "$state/branch.key"
 "$endpoint|$tenant|$branch"|Set-Content "$state/ready"
 return
}
if(!(Test-Path "$state/ready") -or (Get-Content "$state/ready") -cne "$endpoint|$env:BF_QA_TENANT|$env:BF_QA_BRANCH"){throw 'Run prepare with matching host and QA scope'}
if(!(Test-Path "$base/Phase32.class")){throw 'Build verification tools first'}
Push-Location $base
try{& java -cp '.;p31/lib/*' Phase32 verify;if($LASTEXITCODE){throw 'Runtime database guards failed'}}finally{Pop-Location}
foreach($name in $names){if(Get-CloudProcess $name){if($Action -ne 'manual'){throw 'Stop active QA stack before switching'}}}
if($Mode -eq 'neon-qa'){
 $redis='bf-neon-p32-redis'
 if(!(docker ps -a --filter "name=^/$redis$" --format '{{.Names}}')){
  docker create --name $redis --label bf.qa=p32 -p 127.0.0.1:26380:6379 redis:7-alpine redis-server --appendonly no --save ''
 }
 if((docker inspect --format '{{index .Config.Labels "bf.qa"}}' $redis) -ne 'p32'){throw 'Foreign container'}
 if((docker inspect --format '{{.State.Running}}' $redis) -ne 'true'){
  docker start $redis
  if($LASTEXITCODE){throw 'Redis startup failed'}
  (docker inspect --format '{{.Id}}' $redis)|Set-Content "$p/redis.id"
  Start-Sleep 1
 }
 if((docker port $redis 6379) -ne '127.0.0.1:26380'){throw 'Redis binding mismatch'}
}
