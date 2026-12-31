import java.nio.file.*;
import java.sql.*;
import org.flywaydb.core.Flyway;

class Phase31 {
    static void check(String service) throws Exception {
        String host=System.getenv("BF_NEON_DIRECT_HOST");
        if(!DirectProbe.direct(host)||!host.equals(System.getenv("BF_CONFIRM_DIRECT_HOST")))throw new IllegalStateException("Wrong endpoint");
        String url="jdbc:postgresql://"+host+"/"+service+"_db?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory";
        String user="bf_qa_migrator", pass=System.getenv("BF_NEON_MIGRATOR_PASSWORD");
        String baseline=service.equals("auth")?"B29__neon_qa.sql":"B12__neon_qa.sql";
        try(Connection c=DriverManager.getConnection(url,user,pass);Statement s=c.createStatement()){
            try(ResultSet rs=s.executeQuery("select current_schema(),to_regclass('public.flyway_schema_history') is not null,exists(select from pg_class where relnamespace='public'::regnamespace and relkind in ('r','p','v','m','S'))")){
                rs.next();
                if(!"public".equals(rs.getString(1))||(!rs.getBoolean(2)&&rs.getBoolean(3)))throw new IllegalStateException("Unexpected schema");
                if(rs.getBoolean(2))try(Statement t=c.createStatement(); ResultSet history=t.executeQuery("select script from public.flyway_schema_history where success order by installed_rank limit 1")){
                    if(!history.next()||!baseline.equals(history.getString(1)))throw new IllegalStateException("Unexpected baseline");
                }
            }
        }
        var fw=Flyway.configure().dataSource(url,user,pass).locations("filesystem:p31/"+service)
            .defaultSchema("public").cleanDisabled(true).baselineOnMigrate(false).load();
        int count=fw.migrate().migrationsExecuted;
        fw.validate();
        int repeat=fw.migrate().migrationsExecuted;
        if(repeat!=0||fw.info().pending().length!=0)throw new AssertionError();
        System.out.println("QA "+service+" migrated="+count+" repeat="+repeat+" validated");
        try(Connection c=DriverManager.getConnection(url,user,pass);Statement s=c.createStatement()){
            c.setAutoCommit(false);
            try {
                try(ResultSet rs=s.executeQuery("select string_agg(version,',' order by installed_rank),bool_and(success and checksum is not null) from public.flyway_schema_history")){
                    rs.next();
                    String versions=service.equals("auth")?"29,31,32":"12";
                    if(!versions.equals(rs.getString(1))||!rs.getBoolean(2))throw new AssertionError("history");
                    System.out.println("QA "+service+" history="+versions+" checksums OK");
                }
                s.execute(Files.readString(Path.of(service+"-check.sql")));
                c.rollback();
                try(ResultSet rs=s.executeQuery("select coalesce(current_setting('app.tenant_id',true),'')='',coalesce(current_setting('bf.auth_subject',true),'')='',coalesce(current_setting('bf.revision_tenant',true),'')='',to_regrole('bf_p31_test') is null")){
                    rs.next();
                    for(int i=1;i<=4;i++)if(!rs.getBoolean(i))throw new AssertionError();
                }
                System.out.println("QA "+service+" scope rollback reuse OK");
            } finally {c.rollback();}
        }
    }
    public static void main(String[] args) {
        int failures=0;
        for(String service:new String[]{"auth","catalog"})try{check(service);}
        catch(Throwable err){
            failures++;
            while(err.getCause()!=null)err=err.getCause();
            String msg=String.valueOf(err.getMessage()).split("\\R")[0].replaceAll("(?i)(jdbc:|postgres:|password|ep-).*","[hidden]");
            System.out.println("QA "+service+" fail "+err.getClass().getSimpleName()+" "+(err instanceof SQLException e?e.getSQLState():"")+" "+msg);
        }
        if(failures>0)System.exit(1);
    }
}
