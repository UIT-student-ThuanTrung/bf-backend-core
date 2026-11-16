package com.bf.order.persistence;

import com.bf.order.OrderServiceApplication;
import com.bf.order.api.OrderApi.*;
import com.bf.order.context.*;
import com.bf.order.domain.*;
import com.bf.order.domain.Order;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.security.OrderScope;
import com.bf.order.service.*;
import com.zaxxer.hikari.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Production migration + full HTTP/security chain, using owner test doubles only (not owner E2E). */
@Tag("order-postgres")
class OrderBusinessPostgresTest {
    static HikariDataSource admin;
    static JdbcTemplate root, jdbc;
    static String schema, role;
    static ConfigurableApplicationContext app;
    static OrderService service;
    static OrderRepository repository;
    static OrderTransactionExecutor transactions;
    static OwnerTestDouble owners;
    static JsonMapper json;
    static MockMvc mvc;
    static final UUID tenant=UUID.randomUUID(), branch=UUID.randomUUID(), actor=UUID.randomUUID();
    static final UUID shift=UUID.randomUUID(), variant=UUID.randomUUID(), area=UUID.randomUUID();
    static final OrderScope scope=new OrderScope(tenant,branch,actor,OrderScope.Role.CASHIER);

    @TestConfiguration static class OwnerConfiguration {
        @Bean @Primary OwnerTestDouble testOwners(){return new OwnerTestDouble();}
    }
    static class OwnerTestDouble implements OrderDependencies {
        volatile boolean unavailable;
        volatile String revision="v1";
        volatile int recipeVersion=1;
        final UUID recipe1=UUID.randomUUID(), recipe2=UUID.randomUUID();
        void available(){if(unavailable)throw new OrderFailure(503,"DEPENDENCY_UNAVAILABLE");}
        public Order.OpenShift verifyShift(UUID id){available();var s=OrderScopeContext.require();return new Order.OpenShift(id,s.tenantId(),s.branchId(),"OPEN");}
        public void verifyTable(UUID id){available();}
        public Order.Quote quote(ItemInput input){available();return new Order.Quote(input.variantId(),new BigDecimal("108000"),
                new BigDecimal("8"),area,revision,Instant.parse("2026-11-16T00:00:00Z"),List.of());}
        public RecipeReferenceSet references(Order.Item item){available();return new RecipeReferenceSet(List.of(
                new RecipeReferenceSet.Reference(recipeVersion==1?recipe1:recipe2,RecipeReferenceSet.OwnerType.PRODUCT_VARIANT,item.quote().variantId(),recipeVersion)));}
        public void deliver(String target,String payload){available();}
    }
    @BeforeAll static void setup() {
        String url=System.getenv("ORDER_TEST_JDBC_URL"), user=System.getenv("ORDER_TEST_DB_USER"), password=System.getenv("ORDER_TEST_DB_PASSWORD");
        if(url==null||!url.matches("jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/order_us19_test")
                ||user==null||password==null)throw new IllegalStateException("Isolated Order QA configuration required");
        var config=new HikariConfig();config.setJdbcUrl(url);config.setUsername(user);config.setPassword(password);config.setMaximumPoolSize(2);
        admin=new HikariDataSource(config);root=new JdbcTemplate(admin);
        String suffix=UUID.randomUUID().toString().replace("-","");schema="order_business_"+suffix;role="order_business_"+suffix;
        String runtimePassword=UUID.randomUUID().toString().replace("-","");
        root.execute("CREATE SCHEMA "+schema);
        try(var connection=admin.getConnection();var statement=connection.createStatement()) {
            statement.execute("CREATE ROLE "+role+" LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOINHERIT PASSWORD '"+runtimePassword+"'");
        }catch(java.sql.SQLException ex){throw new IllegalStateException("Cannot create isolated QA role");}
        Flyway.configure().dataSource(admin).schemas(schema).defaultSchema(schema).locations("classpath:db/migration").load().migrate();
        root.execute("GRANT USAGE ON SCHEMA "+schema+" TO "+role);
        root.execute("GRANT SELECT,INSERT,UPDATE ON "+schema+".orders,"+schema+".order_table_epochs,"+schema+".order_outbox TO "+role);
        root.execute("GRANT SELECT,INSERT,UPDATE,DELETE ON "+schema+".order_items TO "+role);
        root.execute("GRANT SELECT,INSERT ON "+schema+".order_send_batches,"+schema+".order_send_parts,"+schema+".order_operations TO "+role);
        app=new SpringApplicationBuilder(OrderServiceApplication.class,OwnerConfiguration.class).run(
                "--server.port=0","--spring.datasource.url="+url+"?currentSchema="+schema,
                "--spring.datasource.username="+role,"--spring.datasource.password="+runtimePassword,
                "--spring.flyway.enabled=false","--order.gateway-secret=qa-business-gateway",
                "--order.outbox.authorities=","--logging.level.root=WARN");
        jdbc=app.getBean(JdbcTemplate.class);service=app.getBean(OrderService.class);repository=app.getBean(OrderRepository.class);
        transactions=app.getBean(OrderTransactionExecutor.class);owners=app.getBean(OwnerTestDouble.class);json=app.getBean(JsonMapper.class);
        mvc=MockMvcBuilders.webAppContextSetup((WebApplicationContext)app).apply(springSecurity()).build();
    }
    @BeforeEach void reset(){
        root.execute("TRUNCATE "+schema+".order_outbox,"+schema+".order_operations,"+schema+".order_send_parts,"
                +schema+".order_send_batches,"+schema+".order_items,"+schema+".orders,"+schema+".order_table_epochs");
        owners.unavailable=false;owners.revision="v1";owners.recipeVersion=1;OrderScopeContext.clear();
    }
    @AfterEach void clear(){OrderScopeContext.clear();}
    @AfterAll static void cleanup(){
        if(app!=null)app.close();
        if(root!=null&&schema!=null){root.execute("DROP SCHEMA IF EXISTS "+schema+" CASCADE");root.execute("DROP ROLE IF EXISTS "+role);}
        if(admin!=null)admin.close();
    }
    static <T>T as(OrderScope s,java.util.function.Supplier<T> work){return OrderScopeContext.call(s,work);}
    static Result create(UUID table){return as(scope,()->service.create(UUID.randomUUID().toString(),new Create(UUID.randomUUID(),shift,table,Order.Source.POS)));}
    static ItemInput item(){return new ItemInput(variant,2,List.of(),"ít đá");}
    static Result add(Result order){return as(scope,()->service.add(order.order().orderId(),order.order().version(),UUID.randomUUID().toString(),item()));}
    static Result send(Result order){return as(scope,()->service.send(order.order().orderId(),order.order().version(),UUID.randomUUID().toString(),
            new Send(order.order().items().stream().filter(i->i.status()==Order.Progress.DRAFT).map(Order.Item::orderItemId).toList())));}
    int count(String table){return root.queryForObject("SELECT count(*) FROM "+schema+"."+table,Integer.class);}

    @Test void realMigrationAndNonOwnerGuardsProtectEveryBusinessTable(){
        assertThat(jdbc.queryForObject("SELECT current_user",String.class)).isEqualTo(role);
        app.getBean(OrderDatabaseRoleGuard.class).verify();app.getBean(OrderSchemaGuard.class).verify();
        assertThat(root.queryForObject("SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=? AND c.relrowsecurity AND c.relforcerowsecurity",Integer.class,schema)).isEqualTo(7);
    }
    @Test void createDraftAtomicallyClaimsTableAndEnqueuesProjection(){
        var result=create(UUID.randomUUID());
        assertThat(result.order().holdsTable()).isTrue();assertThat(result.order().status()).isEqualTo(Order.Status.DRAFT);
        assertThat(count("order_outbox")).isEqualTo(1);assertThat(count("order_send_parts")).isZero();
        as(scope,()->{assertThat(service.get(result.order().orderId())).isEqualTo(result.order());return null;});
    }
    @Test void concurrentCreatesHaveExactlyOneTableOwner()throws Exception{
        UUID table=UUID.randomUUID();var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var tasks=new ArrayList<Future<Boolean>>();
            for(int i=0;i<2;i++)tasks.add(pool.submit(()->{gate.await();try{create(table);return true;}catch(OrderFailure ex){assertThat(ex.code()).isEqualTo("ORDER_OR_TABLE_ALREADY_CLAIMED");return false;}}));
            gate.countDown();int successes=(tasks.get(0).get(20,TimeUnit.SECONDS)?1:0)+(tasks.get(1).get(20,TimeUnit.SECONDS)?1:0);
            assertThat(successes).isEqualTo(1);
        }
        assertThat(count("orders")).isEqualTo(1);assertThat(count("order_operations")).isEqualTo(1);assertThat(count("order_outbox")).isEqualTo(1);
    }
    @Test void discardReleasesClaimAndEpochFencesPreviousOccupant(){
        UUID table=UUID.randomUUID();var a=create(table);long first=as(scope,()->repository.get(a.order().orderId()).claimEpoch());
        as(scope,()->service.discard(a.order().orderId(),0,"discard"));var b=create(table);
        long next=as(scope,()->repository.get(b.order().orderId()).claimEpoch());assertThat(next).isGreaterThan(first);
        assertThat(root.queryForObject("SELECT count(*) FROM "+schema+".orders WHERE holds_table",Integer.class)).isEqualTo(1);
    }
    @Test void replayPrecedesStaleVersionAndDoesNotCallUnavailableOwner(){
        var a=create(UUID.randomUUID());var added=as(scope,()->service.add(a.order().orderId(),0,"add",item()));
        owners.unavailable=true;
        assertThat(as(scope,()->service.add(a.order().orderId(),0,"add",item()))).isEqualTo(added);
        assertThat(count("order_items")).isEqualTo(1);assertThat(count("order_outbox")).isEqualTo(2);
        assertThatThrownBy(()->as(scope,()->service.add(a.order().orderId(),0,"add",new ItemInput(variant,3,List.of(),null))))
                .hasMessage("IDEMPOTENCY_PAYLOAD_MISMATCH");
    }
    @Test void staleMutationAndDependencyFailureRollBackAllWrites(){
        var a=create(UUID.randomUUID());var b=add(a);
        assertThatThrownBy(()->as(scope,()->service.add(a.order().orderId(),0,"stale",item()))).hasMessage("STALE_ORDER_VERSION");
        owners.unavailable=true;
        assertThatThrownBy(()->as(scope,()->service.send(a.order().orderId(),1,"send",new Send(List.of(b.order().items().getFirst().orderItemId())))))
                .hasMessage("DEPENDENCY_UNAVAILABLE");
        assertThat(count("order_send_parts")).isZero();assertThat(count("order_operations")).isEqualTo(2);
        assertThat(as(scope,()->service.get(a.order().orderId()).version())).isEqualTo(1);
    }
    @Test void multipleBatchesPersistOldRecipeSnapshotAndImmutableSourceParts(){
        var a=send(add(create(UUID.randomUUID())));owners.recipeVersion=2;
        var b=send(add(a));var loaded=as(scope,()->service.get(b.order().orderId()));
        assertThat(loaded.batches()).hasSize(2);
        assertThat(loaded.batches().getFirst().parts().getFirst().references().recipes().getFirst().recipeId()).isEqualTo(owners.recipe1);
        assertThat(loaded.batches().getLast().parts().getFirst().references().recipes().getFirst().recipeId()).isEqualTo(owners.recipe2);
        assertThat(count("order_send_parts")).isEqualTo(2);
        assertThatThrownBy(()->root.update("UPDATE "+schema+".order_send_parts SET recipe_reference_set='{}'::jsonb"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    @Test void duplicateSendKeyNeverCreatesNewPartsOrKitchenEvents(){
        var a=add(create(UUID.randomUUID()));var input=new Send(List.of(a.order().items().getFirst().orderItemId()));
        var sent=as(scope,()->service.send(a.order().orderId(),1,"send",input));owners.unavailable=true;
        assertThat(as(scope,()->service.send(a.order().orderId(),1,"send",input))).isEqualTo(sent);
        assertThat(count("order_send_parts")).isEqualTo(1);
        assertThat(root.queryForObject("SELECT count(*) FROM "+schema+".order_outbox WHERE target='KITCHEN'",Integer.class)).isEqualTo(1);
    }
    @Test void simultaneousRetriesReturnTheSameCommittedOperation()throws Exception{
        var a=add(create(UUID.randomUUID()));var input=new Send(List.of(a.order().items().getFirst().orderItemId()));
        var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            Callable<Result> task=()->{gate.await();return as(scope,()->service.send(a.order().orderId(),1,"same-send",input));};
            var first=pool.submit(task);var second=pool.submit(task);gate.countDown();
            assertThat(first.get(20,TimeUnit.SECONDS)).isEqualTo(second.get(20,TimeUnit.SECONDS));
        }
        assertThat(count("order_send_parts")).isEqualTo(1);assertThat(count("order_send_batches")).isEqualTo(1);
    }
    @Test void nativeRlsAndScopedForeignKeysRejectCrossBranchAndTenant(){
        var a=add(create(UUID.randomUUID()));
        for(var other:List.of(new OrderScope(tenant,UUID.randomUUID(),actor,OrderScope.Role.CASHIER),
                new OrderScope(UUID.randomUUID(),UUID.randomUUID(),actor,OrderScope.Role.CASHIER))){
            assertThatThrownBy(()->as(other,()->service.get(a.order().orderId()))).hasMessage("RESOURCE_NOT_FOUND");
            as(other,()->transactions.read(sql->{assertThat(sql.queryForObject("SELECT count(*) FROM orders",Integer.class)).isZero();return null;}));
            assertThatThrownBy(()->as(other,()->transactions.write(sql->sql.update("INSERT INTO order_send_batches VALUES(?,?,?,?,CURRENT_TIMESTAMP,'{}'::jsonb)",
                    UUID.randomUUID(),other.tenantId(),other.branchId(),a.order().orderId())))).isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders",Integer.class)).isZero();
    }
    @Test void paidItemLocksFinancialFieldsButKitchenProgressPersists(){
        var a=add(create(UUID.randomUUID()));
        as(scope,()->{var stored=repository.get(a.order().orderId());stored.order().markPaid(stored.order().totals().gross());return repository.save(stored,1);});
        var paid=as(scope,()->service.get(a.order().orderId()));
        assertThatThrownBy(()->as(scope,()->service.add(paid.orderId(),2,"forbidden",item()))).hasMessage("FINANCIAL_DATA_LOCKED");
        var sent=as(scope,()->service.send(paid.orderId(),2,"paid-send",new Send(List.of(paid.items().getFirst().orderItemId()))));
        as(scope,()->{var stored=repository.get(paid.orderId());stored.order().progress(paid.items().getFirst().orderItemId(),Order.Progress.IN_PROGRESS);return repository.save(stored,sent.order().version());});
        assertThat(as(scope,()->service.get(paid.orderId()).totals())).isEqualTo(paid.totals());
        assertThat(as(scope,()->service.get(paid.orderId()).holdsTable())).isTrue();
        assertThatThrownBy(()->root.update("UPDATE "+schema+".order_items SET quantity=999")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->root.update("UPDATE "+schema+".orders SET paid_snapshot='{}'::jsonb"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    @Test void durableAckAndLeaseTokenAreRequiredAndRetriesKeepPayload(){
        create(UUID.randomUUID());
        var worker=new OrderOutbox(transactions,new OrderJobExecutor(tenant+":"+branch),owners,"",2);
        var first=as(scope,worker::claim);assertThat(first).isNotNull();assertThat(as(scope,worker::claim)).isNull();
        var forged=new OrderOutbox.Leased(first.eventId(),first.target(),first.payload(),UUID.randomUUID(),first.attempts(),first.actorId(),first.actorRole());
        assertThat(as(scope,()->worker.complete(forged,null))).isFalse();
        assertThat(as(scope,()->worker.complete(first,"DEPENDENCY_UNAVAILABLE"))).isTrue();
        root.update("UPDATE "+schema+".order_outbox SET next_attempt_at=CURRENT_TIMESTAMP");
        var second=as(scope,worker::claim);assertThat(second.eventId()).isEqualTo(first.eventId());assertThat(second.payload()).isEqualTo(first.payload());
        assertThat(as(scope,()->worker.complete(first,null))).isFalse();assertThat(as(scope,()->worker.complete(second,null))).isTrue();
        assertThat(as(scope,worker::claim)).isNull();
    }
    @Test void exhaustedDeliveryIsVisibleAndDoesNotAcknowledgeTheOperation(){
        var sent=send(add(create(UUID.randomUUID())));
        var worker=new OrderOutbox(transactions,new OrderJobExecutor(tenant+":"+branch),owners,"",1);
        as(scope,()->{
            OrderOutbox.Leased leased;
            while((leased=worker.claim())!=null)worker.complete(leased,"DEPENDENCY_UNAVAILABLE");
            var operation=service.operation(sent.order().orderId(),sent.operationId());
            assertThat(operation.status()).isEqualTo("ATTENTION_REQUIRED");
            assertThat(operation.deliveries()).allMatch(d->d.quarantined()&&!d.acknowledged());return null;
        });
    }
    @Test void httpThroughRealSecurityChainCannotReadOrMutateOtherScope()throws Exception{
        var a=send(add(create(UUID.randomUUID())));String path="/api/v1/orders/"+a.order().orderId();
        String itemPath=path+"/items/"+a.order().items().getFirst().orderItemId();
        for(var other:List.of(new OrderScope(tenant,UUID.randomUUID(),actor,OrderScope.Role.CASHIER),
                new OrderScope(UUID.randomUUID(),UUID.randomUUID(),actor,OrderScope.Role.WAITER))){
            var requests=List.of(get(path),get(path+"/operations/"+a.operationId()),
                    post(path+"/items").content(json.writeValueAsString(item())),
                    put(itemPath).content(json.writeValueAsString(item())),delete(itemPath),post(path+"/discard"),
                    post(path+"/send-to-kitchen").content(json.writeValueAsString(new Send(List.of(a.order().items().getFirst().orderItemId())))));
            for(var request:requests)mvc.perform(request.header("X-Internal-Secret","qa-business-gateway")
                    .header("X-Tenant-Id",other.tenantId()).header("X-Branch-Id",other.branchId()).header("X-User-Id",actor)
                    .header("X-User-Role",other.role().name()).header("Idempotency-Key","cross").header("If-Match","\"2\"")
                    .contentType("application/json")).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errors.errorCode").value("RESOURCE_NOT_FOUND"));
        }
        assertThat(count("order_items")).isEqualTo(1);assertThat(count("order_operations")).isEqualTo(3);
    }
}
