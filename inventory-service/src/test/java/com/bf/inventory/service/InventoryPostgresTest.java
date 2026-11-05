package com.bf.inventory.service;

import com.bf.inventory.api.InventoryModels.*;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Callable;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

/** Only a disposable, explicitly named test database is accepted. No production defaults. */
@EnabledIfEnvironmentVariable(named="INVENTORY_TEST_JDBC_URL",matches=".*[/]inventory_us40_test([?].*)?")
class InventoryPostgresTest {
    static HikariDataSource admin, runtime;
    static JdbcTemplate jdbc, adminJdbc;
    static TransactionTemplate tx;
    static InventoryService service;
    static String schema,role;
    InventoryIdentity owner=new InventoryIdentity(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"OWNER");
    @BeforeAll static void start() {
        String url=System.getenv("INVENTORY_TEST_JDBC_URL");
        String user=System.getenv("INVENTORY_TEST_DB_USER"),password=System.getenv("INVENTORY_TEST_DB_PASSWORD");
        var config=new HikariConfig();config.setJdbcUrl(url);config.setUsername(user);config.setPassword(password);
        admin=new HikariDataSource(config);adminJdbc=new JdbcTemplate(admin);
        String suffix=UUID.randomUUID().toString().replace("-","");schema="inv_test_"+suffix;role="inv_role_"+suffix;
        Flyway.configure().dataSource(admin).schemas(schema).defaultSchema(schema).locations("classpath:db/migration").load().migrate();
        adminJdbc.execute("CREATE ROLE "+role+" NOLOGIN NOSUPERUSER NOBYPASSRLS");
        adminJdbc.execute("GRANT USAGE ON SCHEMA "+schema+" TO "+role);
        adminJdbc.execute("GRANT SELECT,INSERT,UPDATE ON ALL TABLES IN SCHEMA "+schema+" TO "+role);
        adminJdbc.execute("GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA "+schema+" TO "+role);
        // Use SET ROLE on every physical runtime connection, never a bypass-RLS role.
        adminJdbc.execute("GRANT "+role+" TO "+user);
        var r=new HikariConfig();r.setJdbcUrl(url);r.setUsername(user);r.setPassword(password);r.setMaximumPoolSize(4);
        r.setConnectionInitSql("SET ROLE "+role);r.setSchema(schema);
        runtime=new HikariDataSource(r);jdbc=new JdbcTemplate(runtime);tx=new TransactionTemplate(new DataSourceTransactionManager(runtime));
        service=new InventoryService(new InventoryRepository(jdbc));
        assertThat(jdbc.queryForObject("select rolbypassrls or rolsuper from pg_roles where rolname=current_user",Boolean.class)).isFalse();
    }
    @AfterAll static void stop() {
        if(runtime!=null)runtime.close();
        if(admin!=null) {
            if(schema!=null)adminJdbc.execute("DROP SCHEMA IF EXISTS "+schema+" CASCADE");
            if(role!=null)adminJdbc.execute("DROP ROLE IF EXISTS "+role);
            admin.close();
        }
    }
    Ingredient create() {
        return tx.execute(s->service.create(owner,new CreateIngredient("TEA_"+UUID.randomUUID().toString().replace("-",""),"Tea "+UUID.randomUUID(),"g",null,null,BigDecimal.ZERO,List.of(new Unit("kg",new BigDecimal("1000"))),false)));
    }
    @Test void tenantAndBranchRlsFailClosedAndConnectionDoesNotLeak() {
        var i=create();
        assertThat(jdbc.queryForObject("select count(*) from ingredients",Long.class)).isZero();
        var other=new InventoryIdentity(UUID.randomUUID(),owner.branchId(),owner.userId(),"OWNER");
        assertThatThrownBy(()->tx.execute(s->service.get(other,i.ingredientId()))).hasMessageContaining("not found");
        var request=new Opening(UUID.randomUUID(),new BigDecimal("3"),new BigDecimal("4"));
        tx.execute(s->service.opening(owner,i.ingredientId(),request));
        tx.execute(s->{ new InventoryRepository(jdbc).scope(new InventoryIdentity(owner.tenantId(),UUID.randomUUID(),owner.userId(),"OWNER"));assertThat(jdbc.queryForObject("select count(*) from stock_balances",Long.class)).isZero();return null; });
        assertThat(jdbc.queryForObject("select count(*) from stock_balances",Long.class)).isZero();
    }
    @Test void concurrentRetryCommitsExactlyOneReceiptAndMovement() throws Exception {
        var i=create();var request=new Opening(UUID.randomUUID(),new BigDecimal("2"),new BigDecimal("5"));
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<Receipt> call=()->tx.execute(s->service.opening(owner,i.ingredientId(),request));
            var a=pool.submit(call);var b=pool.submit(call);assertThat(a.get().receiptId()).isEqualTo(b.get().receiptId());
        }
        tx.execute(s->{new InventoryRepository(jdbc).scope(owner);assertThat(jdbc.queryForObject("select count(*) from stock_movements where ingredient_id=?",Long.class,i.ingredientId())).isEqualTo(1);assertThat(jdbc.queryForObject("select quantity from stock_balances where ingredient_id=?",BigDecimal.class,i.ingredientId())).isEqualByComparingTo("2");return null;});
    }
    @Test void exceptionRollsBackReceiptMovementAndBalanceTogether() {
        var i=create();var request=new Opening(UUID.randomUUID(),BigDecimal.ONE,BigDecimal.ONE);
        assertThatThrownBy(()->tx.execute(s->{service.opening(owner,i.ingredientId(),request);throw new IllegalStateException("Simulated failure before commit");})).isInstanceOf(IllegalStateException.class);
        tx.execute(s->{new InventoryRepository(jdbc).scope(owner);for(String table:List.of("stock_receipts","stock_movements","stock_balances"))assertThat(jdbc.queryForObject("select count(*) from "+table+" where ingredient_id=?",Long.class,i.ingredientId())).isZero();return null;});
        assertThat(tx.execute(s->service.get(owner,i.ingredientId())).avgCost()).isEqualByComparingTo("0");
    }
    @Test void changedPayloadAndSecondInitializationAreRejected() {
        var i=create();var key=UUID.randomUUID();
        tx.execute(s->service.opening(owner,i.ingredientId(),new Opening(key,BigDecimal.ONE,BigDecimal.ONE)));
        assertThatThrownBy(()->tx.execute(s->service.opening(owner,i.ingredientId(),new Opening(key,BigDecimal.TEN,BigDecimal.ONE)))).hasMessageContaining("different content");
        assertThatThrownBy(()->tx.execute(s->service.opening(owner,i.ingredientId(),new Opening(UUID.randomUUID(),BigDecimal.ONE,BigDecimal.ONE)))).hasMessageContaining("precede");
    }
    @Test void stockQueriesAreBranchScopedAndDoNotCreateBalanceRows() {
        var i=create();var query=new StockQueryService(new InventoryRepository(jdbc),new com.bf.inventory.repository.StockQueryRepository(jdbc),10000);
        var empty=tx.execute(s->query.balance(owner,i.ingredientId()));
        assertThat(empty.quantity()).isEqualByComparingTo("0");
        tx.execute(s->{new InventoryRepository(jdbc).scope(owner);assertThat(jdbc.queryForObject("select count(*) from stock_balances where ingredient_id=?",Long.class,i.ingredientId())).isZero();return null;});
        var receipt=tx.execute(s->service.opening(owner,i.ingredientId(),new Opening(UUID.randomUUID(),new BigDecimal("3"),new BigDecimal("12.50"))));
        var balance=tx.execute(s->query.balance(owner,i.ingredientId()));assertThat(balance.quantity()).isEqualByComparingTo("3");assertThat(balance.stockValue()).isEqualByComparingTo("38");
        var card=tx.execute(s->query.movements(owner,i.ingredientId(),"RECEIPT",null,null,0,20));
        assertThat(card.totalElements()).isEqualTo(1);assertThat(card.content().getFirst().refId()).isEqualTo(receipt.receiptId());assertThat(card.content().getFirst().balanceAfter()).isEqualByComparingTo("3");
        var otherBranch=new InventoryIdentity(owner.tenantId(),UUID.randomUUID(),owner.userId(),"OWNER");
        assertThat(tx.execute(s->query.balance(otherBranch,i.ingredientId())).quantity()).isEqualByComparingTo("0");
        assertThat(tx.execute(s->query.movements(otherBranch,i.ingredientId(),null,null,null,0,20)).totalElements()).isZero();
        var otherTenant=new InventoryIdentity(UUID.randomUUID(),owner.branchId(),owner.userId(),"OWNER");
        assertThatThrownBy(()->tx.execute(s->query.balance(otherTenant,i.ingredientId()))).hasMessageContaining("not found");
    }
    @Test void stockCardUsesHalfOpenTimeRangeAndPreservesBigint() {
        var i=create();var query=new StockQueryService(new InventoryRepository(jdbc),new com.bf.inventory.repository.StockQueryRepository(jdbc),10000);
        adminJdbc.execute("ALTER SEQUENCE "+schema+".stock_movements_movement_id_seq RESTART WITH 9007199254740993");
        tx.execute(s->service.opening(owner,i.ingredientId(),new Opening(UUID.randomUUID(),BigDecimal.ONE,BigDecimal.ONE)));
        var row=tx.execute(s->query.movements(owner,i.ingredientId(),null,null,null,0,20)).content().getFirst();
        assertThat(row.movementId()).isEqualTo("9007199254740993");
        assertThat(tx.execute(s->query.movements(owner,i.ingredientId(),null,row.createdAt(),row.createdAt().plusSeconds(1),0,20)).totalElements()).isEqualTo(1);
        assertThat(tx.execute(s->query.movements(owner,i.ingredientId(),null,row.createdAt().minusSeconds(1),row.createdAt(),0,20)).totalElements()).isZero();
    }
    @Test void stockListingSearchThresholdAndExportHaveNoSideEffects() {
        var i=create();var query=new StockQueryService(new InventoryRepository(jdbc),new com.bf.inventory.repository.StockQueryRepository(jdbc),10000);
        tx.execute(s->{service.patch(owner,i.ingredientId(),InventoryService.etag(service.get(owner,i.ingredientId())),new PatchIngredient(null,new BigDecimal("5"),null,false));return null;});
        var page=tx.execute(s->query.balances(owner,i.ingredientCode(),true,true,0,20));
        assertThat(page.totalElements()).isEqualTo(1);assertThat(page.content().getFirst().belowMin()).isTrue();
        var data=tx.execute(s->query.exportBalances(owner,i.ingredientCode(),true,true));assertThat(data.length).isGreaterThan(100);
        tx.execute(s->{new InventoryRepository(jdbc).scope(owner);assertThat(jdbc.queryForObject("select count(*) from stock_movements where ingredient_id=?",Long.class,i.ingredientId())).isZero();return null;});
    }
}
