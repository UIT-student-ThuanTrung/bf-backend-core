"""Prepare pinned, additive Flyway baselines for two empty QA databases only."""
from pathlib import Path
import subprocess, zipfile, os, sys, getpass

here = Path(__file__).resolve().parent
repo = here.parents[1]
commit = '8d99ea9e275794c61a05d19267f9c598a02f54c4'

def replace(sql, marker, value):
    if sql.count(marker) != 1:
        raise ValueError(marker)
    return sql.replace(marker, value)

def adapt(service, version, sql):
    if service=='auth' and version in (28,29):
        key, ret = ('bf.revision_tenant','NEW') if version==28 else ('bf.auth_subject','NULL')
        sql=replace(sql, f" SET {key} = '' AS $$", " AS $$")
        decl=f"prior_scope text := current_setting('{key}',true);"
        if version==28:
            sql=replace(sql,'AS $$\nBEGIN','AS $$\nDECLARE '+decl+'\nBEGIN')
        else:
            sql=replace(sql,'DECLARE actor UUID;', 'DECLARE actor UUID; '+decl)
        return replace(sql,'RETURN '+ret+';',f"PERFORM set_config('{key}',coalesce(prior_scope,''),true);\n    RETURN {ret};")
    if service=='catalog' and version==12:
        begin=sql.index('RETURNS SETOF product_branch_settings LANGUAGE sql VOLATILE SECURITY INVOKER')
        end=sql.index('REVOKE ALL ON FUNCTION catalog_quote_setting', begin)
        return sql[:begin]+"""RETURNS SETOF public.product_branch_settings LANGUAGE plpgsql VOLATILE SECURITY INVOKER
SET search_path = pg_catalog, pg_temp
AS $quote$
DECLARE prior_scope text := current_setting('app.tenant_id',true);
BEGIN
    PERFORM set_config('app.tenant_id', $1::text, true);
    RETURN QUERY SELECT s.* FROM public.product_branch_settings s
        WHERE s.tenant_id = $1 AND s.branch_id = $2 AND s.product_id = $3;
    PERFORM set_config('app.tenant_id',coalesce(prior_scope,''),true);
END;
$quote$;
"""+sql[end:]
    return sql

for service,top in [('auth',29),('catalog',12)]:
    root=repo/(service+'-service')/'src/main/resources/db/migration'
    dest=here/'p31'/service
    dest.mkdir(parents=True,exist_ok=True)
    parts=[]
    names=subprocess.check_output(['git','-C',repo,'ls-tree','--name-only',commit+':'+root.relative_to(repo).as_posix()],text=True).splitlines()
    for name in sorted(names,key=lambda n:int(n.split('_')[0][1:])):
        f=root/name
        version=int(name.split('_')[0][1:])
        data=subprocess.check_output(['git','-C',repo,'show',commit+':'+f.relative_to(repo).as_posix()]).decode('utf-8-sig').replace('\r\n','\n')
        if f.read_text('utf-8-sig')!=data: raise ValueError(name)
        if version<=top: parts.append('-- '+name+'\n'+adapt(service,version,data))
        else: (dest/name).write_text(data,encoding='utf8',newline='\n')
    (dest/f'B{top}__neon_qa.sql').write_text('\n\n'.join(parts)+'\n',encoding='utf8',newline='\n')
    expected={n for n in names if int(n.split('_')[0][1:])>top}|{f'B{top}__neon_qa.sql'}
    if {p.name for p in dest.iterdir()}!=expected: raise ValueError('unexpected migration')
lib=here/'p31/lib'
lib.mkdir(exist_ok=True)
with zipfile.ZipFile(repo/'auth-service/build/libs/auth-service-0.0.1-SNAPSHOT.jar') as jar:
    for path in jar.namelist():
        if path.startswith('BOOT-INF/lib/') and Path(path).name.startswith(('spring-security-crypto-','spring-core-','commons-logging-','flyway-','postgresql-','jackson-','slf4j-api-','commons-lang3-','commons-text-','gson-','antlr4-')):
            (lib/Path(path).name).write_bytes(jar.read(path))
os.chdir(here)
cp='.'+os.pathsep+'p31/lib/*'
subprocess.run(['javac','-cp',cp,'DirectProbe.java','Phase31.java','Phase32.java','Fixture32.java'],check=True)
if sys.argv[1:] == ['--build']: sys.exit(0)
if not sys.stdin.isatty(): raise ValueError('private terminal required')
env=dict(os.environ,BF_NEON_MIGRATOR_PASSWORD=getpass.getpass())
sys.exit(subprocess.call(['java','-cp',cp,'Phase31'],env=env))
