function Add-R3Viet($n) {
 if ($n -notin 'auth','order','gateway') {return}
 if ($cmd -notmatch ' --spring.profiles.active=local(,demo)? ' -or $env:SPRING_PROFILES_ACTIVE -match 'prod') {throw 'VietQR simulator requires local profile'}
 $vf=Join-Path $state 'r3viet.json'
 if(!(Test-Path $vf)){
   $v=@{}
   foreach($field in 'password','callback','internal','forward','key'){$v[$field]=[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))}
   $v|ConvertTo-Json|Set-Content $vf -Encoding ascii
 }
 $v=Get-Content $vf -Raw|ConvertFrom-Json
 $argsFile=Join-Path $state "$n.args"
 $extra=@("-DVIETQR_AUTH_INTERNAL_SECRET=$($v.internal)")
 if($n -in 'gateway','order'){
   $extra+="-DVIETQR_CALLBACK_FORWARD_SECRET=$($v.forward)"
   $extra+='-DAUTH_SERVICE_URL=https://localhost:28083'
   $extra+='-DORDER_SERVICE_URL=https://localhost:28082'
 }else{
   $extra+='-Dauth.vietqr.url=https://localhost:3111'
   $extra+='-Dauth.vietqr.username=r3local'
   $extra+="-Dauth.vietqr.password=$($v.password)"
   $extra+="-Dauth.payment-settings.webhook-key=$($v.key)"
   $extra+='"-Dauth.vietqr.callback-passwords={''01858e3c-6156-443f-a722-821d0a39e6df:e42cb642-01a7-5e28-abb9-95351d30bf93'':'''+$v.callback+'''}"'
 }
 Add-Content $argsFile $extra -Encoding ascii
}
