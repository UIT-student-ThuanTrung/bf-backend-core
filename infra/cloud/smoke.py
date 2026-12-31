"""QA only. Two pre-provisioned synthetic owners. Write requires --write."""
import http.client,json,os,ssl,sys,uuid
from pathlib import Path
context=ssl.create_default_context(cafile=str(Path(__file__).parent/'state/team-local-config/.state/localhost.crt'))
def call(path,token=None,body=None,expect=(200,)):
    client=http.client.HTTPSConnection('127.0.0.1',28080,context=context,timeout=20)
    headers={'Content-Type':'application/json','X-Correlation-Id':str(uuid.uuid4())}
    if token:headers['Authorization']='Bearer '+token
    try:
        client.request('POST' if body else 'GET','/api/v1/'+path,json.dumps(body) if body else None,headers)
        r=client.getresponse()
        raw=r.read()
        print(path.split('/')[0],r.status,flush=True)
        if r.status not in expect:raise RuntimeError('Unexpected status '+str(r.status))
        if r.status<300:return json.loads(raw)['data']
    finally:client.close()
def login(i):
    return call('auth/login',body=dict(email=os.environ['QA_EMAIL_'+i],password=os.environ['QA_PASSWORD_'+i]))['accessToken']
call('products',expect=(401,403))
a,b=map(login,'12')
for token in (a,b):
    for path in ('stock-balances','stock-receipts','orders/owner-activity'):
        call(path,token)
if sys.argv[1:]==['--write']:
    code='PAUSE-'+uuid.uuid4().hex[:12].upper()
    item=call('ingredients',a,dict(ingredientCode=code,name=code,baseUnit='g',minStock=0,units=[],allowDuplicateName=False,kind='RAW'),(201,))
    path='ingredients/'+item['ingredientId']
    if call(path,a)['ingredientCode']!=code:raise RuntimeError('Wrong item')
    call(path,b,expect=(403,404))
