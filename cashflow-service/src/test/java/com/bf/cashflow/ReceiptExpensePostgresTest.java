package com.bf.cashflow;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="INVENTORY_TEST_JDBC_URL",matches=".*[/]inventory_us40_test([?].*)?")
class ReceiptExpensePostgresTest {
    static HikariDataSource admin,runtime;static JdbcTemplate jdbc,adminJdbc;static TransactionTemplate tx;static String schema,role;
    static ReceiptExpenseService service;
    @BeforeAll static void start(){
        var a=new HikariConfig();a.setJdbcUrl(System.getenv("INVENTORY_TEST_JDBC_URL"));a.setUsername(System.getenv("INVENTORY_TEST_DB_USER"));a.setPassword(System.getenv("INVENTORY_TEST_DB_PASSWORD"));admin=new HikariDataSource(a);adminJdbc=new JdbcTemplate(admin);
        String id=UUID.randomUUID().toString().replace("-","");schema="cash_test_"+id;role="cash_role_"+id;
        Flyway.configure().dataSource(admin).schemas(schema).defaultSchema(schema).locations("classpath:db/migration").load().migrate();
        adminJdbc.execute("CREATE ROLE "+role+" NOLOGIN NOSUPERUSER NOBYPASSRLS");adminJdbc.execute("GRANT "+role+" TO "+System.getenv("INVENTORY_TEST_DB_USER"));adminJdbc.execute("GRANT USAGE ON SCHEMA "+schema+" TO "+role);adminJdbc.execute("GRANT SELECT,INSERT ON ALL TABLES IN SCHEMA "+schema+" TO "+role);adminJdbc.execute("GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA "+schema+" TO "+role);
        var r=new HikariConfig();r.setJdbcUrl(System.getenv("INVENTORY_TEST_JDBC_URL"));r.setUsername(System.getenv("INVENTORY_TEST_DB_USER"));r.setPassword(System.getenv("INVENTORY_TEST_DB_PASSWORD"));r.setSchema(schema);r.setConnectionInitSql("SET ROLE "+role);runtime=new HikariDataSource(r);jdbc=new JdbcTemplate(runtime);tx=new TransactionTemplate(new DataSourceTransactionManager(runtime));service=new ReceiptExpenseService(jdbc);
    }
    @AfterAll static void stop(){if(runtime!=null)runtime.close();if(admin!=null){adminJdbc.execute("DROP SCHEMA IF EXISTS "+schema+" CASCADE");adminJdbc.execute("DROP ROLE IF EXISTS "+role);admin.close();}}
    @Test void atLeastOnceExpenseCreatesOnlyOneImmutableEntryAndConflictsAreRejected(){
        var event=new ReceiptExpenseService.Expense(1,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"CASH",new BigDecimal("100"));
        tx.execute(s->{service.receive(event);return null;});tx.execute(s->{service.receive(event);return null;});
        var redelivery=new ReceiptExpenseService.Expense(1,UUID.randomUUID(),event.tenantId(),event.branchId(),event.receiptId(),"CASH",new BigDecimal("100"));tx.execute(s->{service.receive(redelivery);return null;});
        tx.execute(s->{jdbc.queryForObject("select set_config('app.tenant_id',?,true)",String.class,event.tenantId().toString());jdbc.queryForObject("select set_config('app.branch_id',?,true)",String.class,event.branchId().toString());assertThat(jdbc.queryForObject("select count(*) from cashbook_entries where source_id=?",Long.class,event.receiptId())).isEqualTo(1);return null;});
        assertThat(jdbc.queryForObject("select count(*) from cashbook_entries",Long.class)).isZero();
        var conflict=new ReceiptExpenseService.Expense(1,UUID.randomUUID(),event.tenantId(),event.branchId(),event.receiptId(),"BANK",new BigDecimal("101"));assertThatThrownBy(()->tx.execute(s->{service.receive(conflict);return null;})).hasMessageContaining("conflicts");
    }
    @Test void rollbackDoesNotCommitReceiptExpense(){
        var event=new ReceiptExpenseService.Expense(1,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"BANK",new BigDecimal("50"));
        assertThatThrownBy(()->tx.execute(s->{service.receive(event);throw new IllegalStateException("failure before commit");})).isInstanceOf(IllegalStateException.class);
        tx.execute(s->{jdbc.queryForObject("select set_config('app.tenant_id',?,true)",String.class,event.tenantId().toString());jdbc.queryForObject("select set_config('app.branch_id',?,true)",String.class,event.branchId().toString());assertThat(jdbc.queryForObject("select count(*) from cashbook_entries",Long.class)).isZero();return null;});
    }
}
