import java.sql.*;
import java.util.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class Fixture32{
 public static void main(String[] args)throws Exception{
  UUID t=UUID.fromString(args[0]),b=UUID.fromString(args[1]),u=UUID.fromString(args[2]);
  String email="qa-"+u+"@example.invalid";
  String host=System.getenv("BF_NEON_DIRECT_HOST"); if(!DirectProbe.direct(host)||!host.equals(System.getenv("BF_CONFIRM_DIRECT_HOST"))||System.getenv("QA_USER_PASS")==null||System.getenv("QA_USER_PASS").length()<16)throw new IllegalArgumentException("Check host and QA_USER_PASS"); String url="jdbc:postgresql://"+host+"/auth_db?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&ApplicationName=p32-fixture";
  try(Connection c=DriverManager.getConnection(url,"auth_runtime",System.getenv("P32_auth"));Statement s=c.createStatement()){
   c.setAutoCommit(false);
   s.execute("SET LOCAL app.tenant_id='"+t+"'");
   try(ResultSet r=s.executeQuery("select exists(select from tenants where id='"+t+"')")){
    if(r.next()&&r.getBoolean(1)){
     try(Statement q=c.createStatement();ResultSet check=q.executeQuery("select count(*) from tenants t join users u on t.owner_id=u.id join branches b on b.tenant_id=t.id where t.id='"+t+"' and b.id='"+b+"' and u.id='"+u+"' and u.email='"+email+"'")){
      check.next(); if(check.getInt(1)!=1)throw new IllegalStateException("Unexpected fixture");
     }
     System.out.println("Existing synthetic owner verified");return;
    }
   }
   s.execute("insert into tenants(id,tenant_code,tenant_name,status,subscription_plan) values('"+t+"','P32-"+t.toString().substring(0,12)+"','Neon QA','ACTIVE','GROWTH')");
   s.execute("insert into branches(id,tenant_id,branch_code,name,is_default) values('"+b+"','"+t+"','P32','QA Branch',true)");
   try(PreparedStatement q=c.prepareStatement("insert into users(id,tenant_id,username,email,password_hash,full_name,role_code,status) values(?,?,?,?,?,'QA Owner','OWNER','ACTIVE')")){
    q.setObject(1,u); q.setObject(2,t);q.setString(3,email);q.setString(4,email);
    q.setString(5,new BCryptPasswordEncoder().encode(System.getenv("QA_USER_PASS")));q.executeUpdate();
   }
   if(s.executeUpdate("insert into user_roles(user_id,role_id,tenant_id) select '"+u+"',id,'"+t+"' from roles where role_code='OWNER'")!=1)throw new IllegalStateException();
   s.execute("update tenants set owner_id='"+u+"' where id='"+t+"'");
   c.commit();
   System.out.println("Synthetic owner created");
  }catch(SQLException e){System.out.println("SQLSTATE "+e.getSQLState()+" "+e.getMessage().split("\\R")[0]);System.exit(1);}
 }
}
