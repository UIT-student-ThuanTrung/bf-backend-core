import java.sql.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;

class Phase32 {
    static final String host=System.getenv("BF_NEON_DIRECT_HOST");
    static final String owner="bf_qa_migrator";
    static final String admin=System.getenv("BF_NEON_MIGRATOR_PASSWORD");
    static final List<String> services=List.of("order","inventory","kitchen","cashflow","table","recipe","auth","catalog");
    static String url(String db){
        return "jdbc:postgresql://"+host+"/"+db+"?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&ApplicationName=p32-check";
    }
    static void require(Statement s,String sql) throws SQLException {
        try(ResultSet r=s.executeQuery(sql)){if(!r.next()||!r.getBoolean(1))throw new IllegalStateException("guard "+sql.substring(0,Math.min(50,sql.length())));}
    }
    static void prepare(String n,boolean verify) throws Exception {
        String db=n+"_db", role=n+"_runtime",pw=System.getenv("P32_"+n);
        String source=List.of("auth","catalog").contains(n)?"p31/"+n:"../../"+n+"-service/src/main/resources/db/migration";
        if(!verify){
            if(admin==null||admin.isBlank()||pw==null||pw.isBlank())throw new IllegalArgumentException("Missing migration/runtime credential");
            try(Connection c=DriverManager.getConnection(url(db),owner,admin);Statement s=c.createStatement()){
                require(s,"select current_schema()='public' and current_database()='"+db+"' and pg_get_userbyid(datdba)=current_user from pg_database where datname=current_database()");
                require(s,"select to_regclass('public.flyway_schema_history') is not null or not exists(select from pg_class where relnamespace='public'::regnamespace and relkind in ('r','p','v','S'))");
            }
            if(n.equals("auth")||n.equals("catalog")){
                try(Connection c=DriverManager.getConnection(url(db),owner,admin);Statement s=c.createStatement()){
                    require(s,"select script='"+(n.equals("auth")?"B29":"B12")+"__neon_qa.sql' from flyway_schema_history order by installed_rank limit 1");
                }
            }
            var fw=Flyway.configure().dataSource(url(db),owner,admin).locations("filesystem:"+Path.of(source).toAbsolutePath().normalize().toString().replace('\\','/'))
                    .defaultSchema("public").cleanDisabled(true).baselineOnMigrate(false).load();
            int count=fw.migrate().migrationsExecuted;
            fw.validate();
            if(fw.info().pending().length!=0)throw new AssertionError();
            System.out.println("QA "+n+" migrated="+count+" validated");
            String grants=Files.readString(Path.of("runtime-grants.sql")).replace("\r","");
            grants=grants.split(java.util.regex.Pattern.quote("\\connect "+db+"\n"))[1].split(java.util.regex.Pattern.quote("\\connect "))[0];
            try(Connection c=DriverManager.getConnection(url(db),owner,admin);Statement s=c.createStatement()){
                c.setAutoCommit(false);
                try(ResultSet r=s.executeQuery("select to_regrole('"+role+"') is null")){
                    if(r.next()&&r.getBoolean(1)){
                        try(PreparedStatement bind=c.prepareStatement("select set_config('qa.role_pass',?,true)")){
                            bind.setString(1,pw);
                            bind.execute();
                        }
                        try(Statement create=c.createStatement()){
                            create.execute("DO $$ BEGIN EXECUTE format('CREATE ROLE "+role+" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS NOINHERIT PASSWORD %L',current_setting('qa.role_pass')); END $$");
                        }
                    }
                }
                c.commit();
                System.out.println("QA "+n+" role ready");
                require(s,"select rolcanlogin and not (rolsuper or rolbypassrls or rolcreaterole or rolcreatedb or rolinherit or rolreplication) and not exists(select from pg_auth_members where member=pg_roles.oid) from pg_roles where rolname='"+role+"'");
                s.execute("REVOKE CONNECT, TEMPORARY ON DATABASE "+db+" FROM PUBLIC; GRANT CONNECT ON DATABASE "+db+" TO "+role+"; GRANT USAGE ON SCHEMA public TO "+role);
                s.execute(grants);
                if(n.equals("catalog"))s.execute("GRANT EXECUTE ON FUNCTION catalog_owner_graph_valid(uuid), catalog_due_tenants(), catalog_quote_setting(uuid,uuid,uuid) TO catalog_runtime");
                require(s,"select bool_and(success) and count(*)>0 from flyway_schema_history");
                c.commit();
            }
        }
        try(Connection c=DriverManager.getConnection(url(db),role,pw);Statement s=c.createStatement()){
            require(s,"select current_user='"+role+"' and current_database()='"+db+"' and current_setting('row_security')='on' and not (rolbypassrls or rolsuper or rolcreaterole or rolcreatedb) from pg_roles where rolname=current_user");
            require(s,"select not has_schema_privilege('public','CREATE') and not has_table_privilege('flyway_schema_history','SELECT,UPDATE,INSERT,DELETE') and not exists(select from pg_tables where schemaname='public' and tableowner=current_user)");
            require(s,"select count(*)>0 and bool_and(has_table_privilege(oid,'SELECT')) from pg_class where relnamespace='public'::regnamespace and relkind='r' and relname<>'flyway_schema_history'");
            if(n.equals("auth"))require(s,"select row_security_active('users') and not has_table_privilege('auth_access_revocation_events','UPDATE,DELETE') and not has_table_privilege('auth_mfa_bootstrap_authorizations','INSERT,UPDATE,DELETE') and has_column_privilege('auth_mfa_bootstrap_authorizations','consumed_at','UPDATE')");
            if(n.equals("catalog"))require(s,"select row_security_active('products') and has_function_privilege('catalog_quote_setting(uuid,uuid,uuid)','EXECUTE')");
            if(verify) require(s,"select count(*)=1 from pg_database where datname in ('auth_db','order_db','inventory_db','catalog_db','recipe_db','table_db','kitchen_db','cashflow_db') and has_database_privilege(datname,'CONNECT')");
            System.out.println("QA "+n+" runtime OK");
        }
    }
    public static void main(String[] args) throws Exception {
        if(!DirectProbe.direct(host)||!host.equals(System.getenv("BF_CONFIRM_DIRECT_HOST")))throw new IllegalArgumentException();
        if(!Set.of("verify","migrate").contains(args.length==1?args[0]:""))throw new IllegalArgumentException("verify or migrate");
        var pool=Executors.newFixedThreadPool(2);
        List<Future<Boolean>> tasks=new ArrayList<>();
        for(String n:services)tasks.add(pool.submit(()->{
            try{prepare(n,args[0].equals("verify"));return true;}
            catch(Throwable e){
                while(e.getCause()!=null)e=e.getCause();
                System.out.println("QA "+n+" FAIL "+e.getClass().getSimpleName()+" "+(e instanceof SQLException x?x.getSQLState():"")+" "+String.valueOf(e.getMessage()).split("\\R")[0].replaceAll("(?i)(jdbc:|postgres:|password|ep-|SCRAM).*","[hidden]"));return false;
            }
        }));
        pool.shutdown();
        boolean ok=true;for(var t:tasks)ok&=t.get();if(!ok)System.exit(1);
    }
}
