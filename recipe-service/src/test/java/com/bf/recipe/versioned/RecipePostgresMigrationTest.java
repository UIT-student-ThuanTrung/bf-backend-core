package com.bf.recipe.versioned;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "INVENTORY_TEST_JDBC_URL", matches = ".+")
class RecipePostgresMigrationTest {
    @Test void migratesWithoutGuessingLegacySizeAndEnforcesTenantVersionAndAtomicity() throws Exception {
        String schema = "recipe_migration_"+UUID.randomUUID().toString().replace("-", "");
        String url = System.getenv("INVENTORY_TEST_JDBC_URL");
        String user = System.getenv("INVENTORY_TEST_DB_USER"), password = System.getenv("INVENTORY_TEST_DB_PASSWORD");
        Flyway.configure().dataSource(url,user,password).schemas(schema).target("1").load().migrate();
        try (var connection = DriverManager.getConnection(url+"?currentSchema="+schema,user,password);
             var sql = connection.createStatement()) {
            UUID tenant = UUID.randomUUID(), product = UUID.randomUUID(), ingredient = UUID.randomUUID(), recipe = UUID.randomUUID();
            sql.execute("insert into product_recipes(tenant_id,selling_product_id,raw_material_id,quantity,unit) values ('"+
                    tenant+"','"+product+"','"+ingredient+"',30,'g')");
            Flyway.configure().dataSource(url,user,password).schemas(schema).load().migrate();
            try (var rows=sql.executeQuery("select count(*),sum(quantity) from product_recipes")) {
                rows.next(); assertThat(rows.getInt(1)).isEqualTo(1); assertThat(rows.getBigDecimal(2)).isEqualByComparingTo("30");
            }
            try (var rows=sql.executeQuery("select count(*) from recipes")) { rows.next(); assertThat(rows.getInt(1)).isZero(); }
            String insert = "insert into recipes(recipe_id,tenant_id,owner_type,owner_id,version,effective_from,status) values ('%s','%s','PRODUCT_VARIANT','%s',1,now(),'ACTIVE')";
            sql.execute(insert.formatted(recipe,tenant,product));
            sql.execute("insert into recipe_option_configurations values ('"+recipe+"','"+tenant+"','{\"groups\":[],\"policies\":[]}')");
            assertThatThrownBy(() -> sql.execute("insert into recipe_option_configurations values ('"+
                    UUID.randomUUID()+"','"+tenant+"','{}')")).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.execute(insert.formatted(UUID.randomUUID(),tenant,product)))
                    .isInstanceOf(SQLException.class); // Same owner/version cannot win twice.
            UUID otherTenant = UUID.randomUUID();
            sql.execute(insert.formatted(UUID.randomUUID(),otherTenant,product)); // Tenant scope is part of uniqueness.
            assertThatThrownBy(() -> sql.execute("insert into recipe_lines(recipe_line_id,tenant_id,recipe_id,ingredient_id,quantity,unit,waste_pct,stock_unit,conversion_factor) values ('"+UUID.randomUUID()+"','"+otherTenant+
                    "','"+recipe+"','"+ingredient+"',30,'g',0,'kg',1000)"))
                    .isInstanceOf(SQLException.class); // Cross-tenant reference is forbidden by the database.
            connection.setAutoCommit(false);
            sql.execute("insert into recipes(recipe_id,tenant_id,owner_type,owner_id,version,effective_from,status) values ('"+UUID.randomUUID()+"','"+tenant+"','PRODUCT_VARIANT','"+product+"',2,now(),'ACTIVE')");
            assertThatThrownBy(() -> sql.execute("insert into recipe_lines(recipe_line_id,tenant_id,recipe_id,ingredient_id,quantity,unit,waste_pct,stock_unit,conversion_factor) values ('"+UUID.randomUUID()+"','"+tenant+
                    "','"+recipe+"','"+ingredient+"',0,'g',0,'kg',1000)"))
                    .isInstanceOf(SQLException.class);
            connection.rollback(); connection.setAutoCommit(true);
            try(var rows=sql.executeQuery("select max(version) from recipes")) { rows.next(); assertThat(rows.getInt(1)).isEqualTo(1); }
        } finally {
            try(var connection=DriverManager.getConnection(url,user,password); var sql=connection.createStatement()) {
                sql.execute("drop schema \""+schema+"\" cascade"); // Only this generated test schema.
            }
        }
    }
}
