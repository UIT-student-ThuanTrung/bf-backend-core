package com.bf.order.persistence;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.security.OrderScope;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import static org.assertj.core.api.Assertions.*;

@Tag("order-postgres")
class OrderTenantPostgresTest {
    static HikariDataSource admin,runtime;
    static JdbcTemplate root,jdbc;
    static OrderTransactionExecutor transactions;
    static String schema,role,url,password;
    static final UUID tenantA=UUID.randomUUID(),tenantB=UUID.randomUUID(),branchA=UUID.randomUUID(),branchA2=UUID.randomUUID(),branchB=UUID.randomUUID();
    static final UUID idA=UUID.randomUUID(),idA2=UUID.randomUUID(),idB=UUID.randomUUID();
    static final OrderScope a=scope(tenantA,branchA),a2=scope(tenantA,branchA2),b=scope(tenantB,branchB);

    static OrderScope scope(UUID tenant,UUID branch){return new OrderScope(tenant,branch,UUID.randomUUID(),OrderScope.Role.CASHIER);}

    @BeforeAll static void setup(){
        url=System.getenv("ORDER_TEST_JDBC_URL");
        if(url==null || !url.matches("jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/order_us19_test"))
            throw new IllegalStateException("Mandatory Order QA database missing: loopback order_us19_test required");
        String adminUser=System.getenv("ORDER_TEST_DB_USER"), adminPassword=System.getenv("ORDER_TEST_DB_PASSWORD");
        if(adminUser==null||adminUser.isBlank()||adminPassword==null||adminPassword.isBlank())throw new IllegalStateException("Order QA admin credentials required");
        var config=new HikariConfig();config.setJdbcUrl(url);config.setUsername(adminUser);config.setPassword(adminPassword);config.setMaximumPoolSize(2);
        admin=new HikariDataSource(config);root=new JdbcTemplate(admin);
        String suffix=UUID.randomUUID().toString().replace("-","");schema="order_qa_"+suffix;role="order_runtime_"+suffix;password=UUID.randomUUID().toString().replace("-","");
        root.execute("create schema "+schema);
        // Raw JDBC prevents a JdbcTemplate DEBUG SQL event from recording this ephemeral credential.
        try(var connection=admin.getConnection();var statement=connection.createStatement()){
            statement.execute("create role "+role+" login nosuperuser nobypassrls nocreaterole nocreatedb noinherit password '"+password+"'");
        }catch(java.sql.SQLException ex){throw new IllegalStateException("Cannot provision isolated Order QA runtime login");}
        Flyway.configure().dataSource(admin).schemas(schema).defaultSchema(schema).locations("classpath:db/order-qa").load().migrate();
        root.execute("grant usage on schema "+schema+" to "+role);
        root.execute("grant select,insert,update,delete on "+schema+".qa_records,"+schema+".qa_children to "+role);
        runtime=runtimePool(2);jdbc=new JdbcTemplate(runtime);
        transactions=executor(runtime);
    }

    static HikariDataSource runtimePool(int size){
        var config=new HikariConfig();config.setJdbcUrl(url);config.setUsername(role);config.setPassword(password);
        config.setSchema(schema);config.setMaximumPoolSize(size);config.setConnectionTimeout(3000);return new HikariDataSource(config);
    }
    static OrderTransactionExecutor executor(HikariDataSource source){
        var template=new JdbcTemplate(source);return new OrderTransactionExecutor(template,new JdbcTransactionManager(source),new OrderDatabaseRoleGuard(template));
    }

    @BeforeEach void reset(){
        OrderScopeContext.clear();
        root.update("delete from "+schema+".qa_children");root.update("delete from "+schema+".qa_records");
        seed(idA,tenantA,branchA,10);seed(idA2,tenantA,branchA2,20);seed(idB,tenantB,branchB,30);
    }
    static void seed(UUID id,UUID tenant,UUID branch,int value){root.update("insert into "+schema+".qa_records values(?,?,?,?,?)",id,tenant,branch,UUID.randomUUID(),value);}
    @AfterEach void clear(){OrderScopeContext.clear();}
    @AfterAll static void cleanup(){
        if(runtime!=null)runtime.close();
        if(root!=null&&schema!=null){root.execute("drop schema if exists "+schema+" cascade");if(role!=null)root.execute("drop role if exists "+role);}
        if(admin!=null)admin.close();
    }

    @Test void runtimeIsAnActualNonOwnerLoginAndStartupGuardsPass(){
        assertThat(jdbc.queryForObject("select current_user=session_user",Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("select current_user",String.class)).isEqualTo(role);
        new OrderDatabaseRoleGuard(jdbc).verify();new OrderSchemaGuard(jdbc).verify();
        assertThatThrownBy(()->new OrderDatabaseRoleGuard(root).verify()).isInstanceOf(IllegalStateException.class);
    }

    @Test void unsafeRoleMembershipAndDdlGrantsAreRejected(){
        root.execute("grant create on schema "+schema+" to "+role);
        try{assertThatThrownBy(()->new OrderDatabaseRoleGuard(jdbc).verify()).isInstanceOf(IllegalStateException.class);}
        finally{root.execute("revoke create on schema "+schema+" from "+role);}
        root.execute("grant pg_read_all_data to "+role);
        try{assertThatThrownBy(()->new OrderDatabaseRoleGuard(jdbc).verify()).isInstanceOf(IllegalStateException.class);}
        finally{root.execute("revoke pg_read_all_data from "+role);}
    }

    @Test void bypassRlsAndTableOwnerAreRejected(){
        root.execute("alter role "+role+" bypassrls");
        try{assertThatThrownBy(()->new OrderDatabaseRoleGuard(jdbc).verify()).isInstanceOf(IllegalStateException.class);}
        finally{root.execute("alter role "+role+" nobypassrls");}
        root.execute("create table "+schema+".qa_owned(id int)");
        try{
            root.execute("alter table "+schema+".qa_owned owner to "+role);
            assertThatThrownBy(()->new OrderDatabaseRoleGuard(jdbc).verify()).isInstanceOf(IllegalStateException.class);
        }finally{root.execute("drop table "+schema+".qa_owned");}
    }

    @Test void nativeSelectWithoutPredicateIsRestrictedToTenantAndBranch(){
        OrderScopeContext.call(a,()->transactions.read(sql->{
            assertThat(sql.queryForList("select id from qa_records",UUID.class)).containsExactly(idA);
            assertThat(sql.queryForObject("select sum(value) from qa_records",Integer.class)).isEqualTo(10);return null;
        }));
        OrderScopeContext.call(a2,()->transactions.read(sql->{assertThat(sql.queryForList("select id from qa_records",UUID.class)).containsExactly(idA2);return null;}));
        OrderScopeContext.call(b,()->transactions.read(sql->{assertThat(sql.queryForList("select id from qa_records",UUID.class)).containsExactly(idB);return null;}));
    }

    @Test void nativeUpdateAndDeleteCannotTouchOtherScope(){
        OrderScopeContext.call(a,()->transactions.write(sql->{
            assertThat(sql.update("update qa_records set value=99 where id=?",idB)).isZero();
            assertThat(sql.update("delete from qa_records where id=?",idA2)).isZero();
            assertThat(sql.update("update qa_records set value=value+1")).isEqualTo(1);return null;
        }));
        assertThat(root.queryForObject("select value from "+schema+".qa_records where id=?",Integer.class,idB)).isEqualTo(30);
    }

    @Test void withCheckRejectsCrossTenantInsertAndScopeUpdate(){
        assertThatThrownBy(()->OrderScopeContext.call(a,()->transactions.write(sql->sql.update("insert into qa_records values(?,?,?,?,?)",UUID.randomUUID(),tenantB,branchB,UUID.randomUUID(),1))))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->OrderScopeContext.call(a,()->transactions.write(sql->sql.update("update qa_records set branch_id=? where id=?",branchA2,idA))))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test void compositeForeignKeyRejectsCrossScopeParent(){
        assertThatThrownBy(()->OrderScopeContext.call(a,()->transactions.write(sql->sql.update("insert into qa_children values(?,?,?,?)",UUID.randomUUID(),tenantA,branchA,idB))))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        OrderScopeContext.call(a,()->transactions.write(sql->sql.update("insert into qa_children values(?,?,?,?)",UUID.randomUUID(),tenantA,branchA,idA)));
    }

    @Test void idempotencyKeyCanRepeatAcrossScopeButNotWithinScope(){
        UUID key=UUID.randomUUID();
        for(var s:new OrderScope[]{a,a2,b})OrderScopeContext.call(s,()->transactions.write(sql->sql.update("insert into qa_records values(?,?,?,?,?)",UUID.randomUUID(),s.tenantId(),s.branchId(),key,1)));
        assertThatThrownBy(()->OrderScopeContext.call(a,()->transactions.write(sql->sql.update("insert into qa_records values(?,?,?,?,?)",UUID.randomUUID(),tenantA,branchA,key,2))))
            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    @Test void missingScopeCannotExecuteOrReadRawTenantRows(){
        assertThatThrownBy(()->transactions.read(sql->"wrong")).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select count(*) from qa_records",Integer.class)).isZero();
        assertThatThrownBy(()->jdbc.update("insert into qa_records values(?,?,?,?,?)",UUID.randomUUID(),tenantA,branchA,UUID.randomUUID(),1))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test void readOnlyTransactionCannotWrite(){
        assertThatThrownBy(()->OrderScopeContext.call(a,()->transactions.read(sql->sql.update("delete from qa_records"))))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test void rollbackAndPoolSizeOneDoNotLeakScope(){
        try(var pool=runtimePool(1)){
            var one=executor(pool);var raw=new JdbcTemplate(pool);
            assertThatThrownBy(()->OrderScopeContext.call(a,()->one.write(sql->{sql.update("update qa_records set value=100");throw new IllegalStateException("rollback");})))
                .isInstanceOf(IllegalStateException.class);
            OrderScopeContext.call(b,()->one.read(sql->{assertThat(sql.queryForList("select id from qa_records",UUID.class)).containsExactly(idB);return null;}));
            OrderScopeContext.call(a,()->one.read(sql->{assertThat(sql.queryForObject("select value from qa_records",Integer.class)).isEqualTo(10);return null;}));
            assertThat(raw.queryForObject("select count(*) from qa_records",Integer.class)).isZero();
        }
    }

    @Test void requiredAndRequiresNewRebindScopeWithoutOverwritingOuterScope(){
        OrderScopeContext.call(a,()->transactions.write(sql->{
            assertThat(transactions.<Integer>read(inner->inner.queryForObject("select count(*) from qa_records",Integer.class))).isEqualTo(1);
            assertThat(transactions.<Integer>requiresNew(inner->inner.queryForObject("select count(*) from qa_records",Integer.class))).isEqualTo(1);
            assertThatThrownBy(()->OrderScopeContext.call(b,()->transactions.write(inner->0))).isInstanceOf(IllegalStateException.class);
            assertThat(sql.queryForList("select id from qa_records",UUID.class)).containsExactly(idA);return null;
        }));
    }

    @Test void exceptionSettingScopeRollsBackAndReleasesConnection(){
        try(var pool=runtimePool(1)){
            var one=executor(pool);var raw=new JdbcTemplate(pool);
            root.execute("grant truncate on "+schema+".qa_records to "+role);
            try{assertThatThrownBy(()->OrderScopeContext.call(a,()->one.read(sql->1))).isInstanceOf(IllegalStateException.class);}
            finally{root.execute("revoke truncate on "+schema+".qa_records from "+role);}
            OrderScopeContext.call(b,()->one.read(sql->{assertThat(sql.queryForObject("select count(*) from qa_records",Integer.class)).isEqualTo(1);return null;}));
            assertThat(raw.queryForObject("select count(*) from qa_records",Integer.class)).isZero();
        }
    }

    @Test void schemaGuardDetectsMissingPolicyAndTenantIndex(){
        root.execute("create table "+schema+".qa_unsafe(tenant_id uuid not null,branch_id uuid not null)");
        try{
            assertThatThrownBy(()->new OrderSchemaGuard(jdbc).verify()).isInstanceOf(IllegalStateException.class);
            root.execute("alter table "+schema+".qa_unsafe enable row level security");
            root.execute("alter table "+schema+".qa_unsafe force row level security");
            root.execute("create policy qa_unsafe_scope on "+schema+".qa_unsafe using(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid and branch_id=nullif(current_setting('app.branch_id',true),'')::uuid) with check(tenant_id=nullif(current_setting('app.tenant_id',true),'')::uuid and branch_id=nullif(current_setting('app.branch_id',true),'')::uuid)");
            assertThatThrownBy(()->new OrderSchemaGuard(jdbc).verify()).isInstanceOf(IllegalStateException.class);
            root.execute("create index qa_unsafe_tenant on "+schema+".qa_unsafe(tenant_id,branch_id)");
            new OrderSchemaGuard(jdbc).verify();
            root.execute("alter table "+schema+".qa_unsafe alter column tenant_id drop not null");
            assertThatThrownBy(()->new OrderSchemaGuard(jdbc).verify()).isInstanceOf(IllegalStateException.class);
        }
        finally{root.execute("drop table "+schema+".qa_unsafe");}
        new OrderSchemaGuard(jdbc).verify();
    }

    @Test void runtimeCannotAlterOrTruncateTables(){
        assertThatThrownBy(()->jdbc.execute("truncate qa_records cascade")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.execute("alter table qa_records disable row level security")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.execute("create table qa_unapproved(id int)")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        String adminRole=root.queryForObject("select current_user",String.class);
        assertThatThrownBy(()->jdbc.execute("set role \""+adminRole.replace("\"","\"\"")+"\""))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test void realApplicationBootsWithRuntimeLoginAndHttpUsesRls()throws Exception{
        var environment=new org.springframework.core.env.StandardEnvironment();
        environment.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("order-qa",java.util.Map.of(
            "spring.datasource.url",url+"?currentSchema="+schema,"spring.datasource.username",role,
            "spring.datasource.password",password,"order.gateway-secret","qa-http-only","spring.flyway.enabled","false",
            "server.port","0")));
        try(var app=new org.springframework.boot.builder.SpringApplicationBuilder(com.bf.order.OrderServiceApplication.class,DatabaseProbe.class)
                .environment(environment).run()){
            int port=((org.springframework.boot.web.server.context.WebServerApplicationContext)app).getWebServer().getPort();
            var client=java.net.http.HttpClient.newHttpClient();
            for(var s:new OrderScope[]{a,a2,b}){
                var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+"/api/v1/orders/_db_foundation_test/"+idA))
                    .header("X-Internal-Secret","qa-http-only").header("X-Tenant-Id",s.tenantId().toString())
                    .header("X-Branch-Id",s.branchId().toString()).header("X-User-Id",s.userId().toString()).header("X-User-Role",s.role().name()).build();
                var response=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(s==a?200:404);
                if(s!=a)assertThat(response.body()).doesNotContain(tenantA.toString(),idA.toString());
            }
        }
    }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    @org.springframework.web.bind.annotation.RestController
    static class DatabaseProbe {
        private final OrderTransactionExecutor transactions;
        DatabaseProbe(OrderTransactionExecutor transactions){this.transactions=transactions;}
        @org.springframework.web.bind.annotation.GetMapping("/api/v1/orders/_db_foundation_test/{id}")
        java.util.Map<String,Integer> get(@org.springframework.web.bind.annotation.PathVariable UUID id){
            var s=OrderScopeContext.require();
            return transactions.read(sql->{
                var rows=sql.queryForList("select value from qa_records where tenant_id=? and branch_id=? and id=?",Integer.class,s.tenantId(),s.branchId(),id);
                if(rows.isEmpty())throw com.bf.order.api.OrderResourceAccess.missing(id);
                return java.util.Map.of("value",rows.getFirst());
            });
        }
    }
}
