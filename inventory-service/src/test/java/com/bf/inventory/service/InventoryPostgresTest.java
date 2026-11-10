package com.bf.inventory.service;

import com.bf.inventory.api.InventoryModels.*;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.production.ProductionService;
import com.bf.inventory.production.ProductionModels;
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
        adminJdbc.execute("GRANT DELETE ON "+schema+".purchase_receipt_lines,"+schema+".inventory_last_purchase_prices TO "+role);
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
    ProductionService production(){return new ProductionService(new InventoryRepository(jdbc));}
    Ingredient semi(){return tx.execute(s->service.create(owner,new CreateIngredient("SEMI_"+UUID.randomUUID().toString().replace("-",""),"Prepared "+UUID.randomUUID(),"ml",null,null,BigDecimal.ZERO,List.of(),false,"SEMI_FINISHED",120)));}
    ProductionModels.Batch draft(Ingredient raw,Ingredient output){
        UUID recipe=UUID.randomUUID();var snapshot=new ProductionModels.RecipeSnapshot(recipe,output.ingredientId(),1,new BigDecimal("1000"),"ml",List.of(new ProductionModels.Component(raw.ingredientId(),new BigDecimal("100"),raw.baseUnit())));
        return tx.execute(s->production().create(owner,new ProductionModels.DraftInput(UUID.randomUUID(),recipe,new BigDecimal("1000")),snapshot));
    }
    ProductionModels.ConfirmInput productionInput(Ingredient input,String output,java.time.Instant at,int expiryMinutes,String loss){
        return new ProductionModels.ConfirmInput(UUID.randomUUID(),new BigDecimal(output),at,at.plusSeconds(expiryMinutes*60L),List.of(new ProductionModels.ActualInput(input.ingredientId(),new BigDecimal("100"),input.baseUnit())),new BigDecimal(loss),"Actual batch completion");
    }
    ProductionModels.Document post(ProductionModels.Batch b,ProductionModels.ConfirmInput input){return tx.execute(s->production().confirm(owner,b.batchId(),ProductionService.etag(b),input));}
    ProductionModels.Document sale(Ingredient output,String quantity,java.time.Instant at){
        var who=new InventoryIdentity(owner.tenantId(),owner.branchId(),owner.userId(),"ORDER");
        var request=new ProductionModels.Consumption(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.ONE,at,List.of(),ProductionModels.Trigger.DONE);
        return tx.execute(s->production().consume(who,request,new ProductionModels.ConsumptionSnapshot("{\"recipeSnapshot\":true}",List.of(new ProductionModels.Component(output.ingredientId(),new BigDecimal(quantity),output.baseUnit())))));
    }
    BigDecimal balance(Ingredient i){return tx.execute(s->{new InventoryRepository(jdbc).scope(owner);return jdbc.queryForObject("select coalesce((select quantity from stock_balances where tenant_id=? and branch_id=? and ingredient_id=?),0)",BigDecimal.class,owner.tenantId(),owner.branchId(),i.ingredientId());});}
    void opening(Ingredient raw){tx.execute(s->service.opening(owner,raw.ingredientId(),new Opening(UUID.randomUUID(),new BigDecimal("1000"),new BigDecimal("2"))));}

    @Test void productionThenSaleConsumesSemiFinishedOnlyAndPreservesCostAndSnapshot(){
        var raw=create();var out=semi();opening(raw);var batch=draft(raw,out);
        var posted=post(batch,productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0"));
        assertThat(posted.lines()).hasSize(2);assertThat(balance(raw)).isEqualByComparingTo("900");assertThat(balance(out)).isEqualByComparingTo("1000");
        assertThat(tx.execute(s->service.get(owner,out.ingredientId())).avgCost()).isEqualByComparingTo("0.20");
        var consumed=sale(out,"150",java.time.Instant.now());assertThat(consumed.warnings()).isEmpty();
        assertThat(balance(out)).isEqualByComparingTo("850");assertThat(balance(raw)).isEqualByComparingTo("900");
        assertThat(tx.execute(s->production().lots(owner,out.ingredientId())).getFirst().remainingQuantity()).isEqualByComparingTo("850");
        assertThat(tx.execute(s->production().batch(owner,batch.batchId())).recipe().recipeId()).isEqualTo(batch.recipe().recipeId());
    }
    @Test void fefoSplitsAcrossLotsAndNeverAllocatesExpiredStock(){
        var raw=create();var out=semi();opening(raw);var at=java.time.Instant.now().minusSeconds(60);
        var early=draft(raw,out);post(early,productionInput(raw,"1000",at,10,"0"));
        var late=draft(raw,out);post(late,productionInput(raw,"1000",at,20,"0"));
        sale(out,"1500",java.time.Instant.now());
        var lots=tx.execute(s->production().lots(owner,out.ingredientId()));assertThat(lots.get(0).remainingQuantity()).isEqualByComparingTo("0");assertThat(lots.get(1).remainingQuantity()).isEqualByComparingTo("500");
        var expiredOut=semi();post(draft(raw,expiredOut),productionInput(raw,"1000",java.time.Instant.now().minusSeconds(7200),60,"0"));
        var consumed=sale(expiredOut,"100",java.time.Instant.now());assertThat(consumed.warnings()).anyMatch(v->v.startsWith("PENDING_LOT"));
        assertThat(tx.execute(s->production().lots(owner,expiredOut.ingredientId())).getFirst().remainingQuantity()).isEqualByComparingTo("1000");
    }
    @Test void negativeStockAndLateBatchReconcileWithoutASecondSaleMovement(){
        var raw=create();var out=semi();opening(raw);var saleAt=java.time.Instant.now().minusSeconds(30);
        var consumed=sale(out,"100",saleAt);assertThat(balance(out)).isEqualByComparingTo("-100");assertThat(consumed.warnings()).anyMatch(v->v.startsWith("NEGATIVE_STOCK"));
        assertThat(consumed.lines().getFirst().unitCost()).isNull();
        post(draft(raw,out),productionInput(raw,"1000",saleAt.minusSeconds(60),60,"0"));
        assertThat(balance(out)).isEqualByComparingTo("900");
        assertThat(tx.<List<ProductionModels.Deficit>>execute(s->production().deficits(owner))).isEmpty();
        var before=tx.execute(s->{new InventoryRepository(jdbc).scope(owner);return jdbc.queryForObject("select count(*) from stock_movements where tenant_id=? and ingredient_id=?",Long.class,owner.tenantId(),out.ingredientId());});
        assertThat(tx.<Integer>execute(s->production().resolveCosts(owner))).isEqualTo(1);
        var resolved=tx.execute(s->production().document(owner,consumed.documentId()));assertThat(resolved.lines().getFirst().unitCost()).isEqualByComparingTo("0.20");
        var after=tx.execute(s->{new InventoryRepository(jdbc).scope(owner);return jdbc.queryForObject("select count(*) from stock_movements where tenant_id=? and ingredient_id=?",Long.class,owner.tenantId(),out.ingredientId());});assertThat(before).isEqualTo(after);
    }
    @Test void newProductionAfterConsumptionCannotFabricateHistoricalLotTrace(){
        var raw=create();var out=semi();opening(raw);var at=java.time.Instant.now().minusSeconds(60);sale(out,"100",at);
        post(draft(raw,out),productionInput(raw,"1000",java.time.Instant.now().minusSeconds(1),60,"0"));
        assertThat(tx.<List<ProductionModels.Deficit>>execute(s->production().deficits(owner))).hasSize(1);
        assertThat(tx.execute(s->production().lots(owner,out.ingredientId())).getFirst().remainingQuantity()).isEqualByComparingTo("1000");
    }
    @Test void pendingCostsResolveAfterActualAcquisitionAndRemainBlankInStockExport(){
        var raw=create();var out=semi();var posted=post(draft(raw,out),productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0"));
        assertThat(posted.lines()).allMatch(l->l.unitCost()==null);
        var query=new StockQueryService(new InventoryRepository(jdbc),new com.bf.inventory.repository.StockQueryRepository(jdbc),10000);
        assertThat(tx.execute(s->query.balance(owner,out.ingredientId())).stockValue()).isNull();
        assertThat(tx.<byte[]>execute(s->query.exportBalances(owner,out.ingredientCode(),true,null))).isNotEmpty();
        var purchases=purchases();var receipt=tx.execute(s->purchases.create(owner,UUID.randomUUID(),input(raw.ingredientId(),"1000","2","PAID",null)));confirm(purchases,receipt,true);
        assertThat(tx.<Integer>execute(s->production().resolveCosts(owner))).isEqualTo(2);
        var resolved=tx.execute(s->production().document(owner,posted.documentId()));assertThat(resolved.lines()).allMatch(l->l.unitCost()!=null);
        assertThat(tx.execute(s->service.get(owner,out.ingredientId())).avgCost()).isEqualByComparingTo("0.20");
        assertThat(tx.<Integer>execute(s->production().resolveCosts(owner))).isZero();
    }
    @Test void yieldLossAndFailedBatchAreNotDoubleWrittenAsWaste(){
        var raw=create();var out=semi();opening(raw);
        post(draft(raw,out),productionInput(raw,"900",java.time.Instant.now().minusSeconds(60),60,"20"));
        assertThat(tx.execute(s->service.get(owner,out.ingredientId())).avgCost()).isEqualByComparingTo("0.20");
        var failed=post(draft(raw,out),productionInput(raw,"0",java.time.Instant.now().minusSeconds(60),60,"0"));
        assertThat(failed.lines()).hasSize(1);assertThat(failed.abnormalLoss()).isEqualByComparingTo("200");
        assertThat(balance(raw)).isEqualByComparingTo("800");assertThat(balance(out)).isEqualByComparingTo("900");
    }
    @Test void productionConfirmIsIdempotentUnderConcurrentRetry()throws Exception{
        var raw=create();var out=semi();opening(raw);var batch=draft(raw,out);var request=productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0");
        try(var pool=Executors.newFixedThreadPool(2)){
            Callable<ProductionModels.Document> call=()->post(batch,request);var a=pool.submit(call);var b=pool.submit(call);assertThat(a.get().documentId()).isEqualTo(b.get().documentId());
        }
        assertThat(balance(raw)).isEqualByComparingTo("900");assertThat(balance(out)).isEqualByComparingTo("1000");
        var changed=new ProductionModels.ConfirmInput(request.confirmKey(),new BigDecimal("900"),request.producedAt(),request.expiresAt(),request.inputs(),BigDecimal.ZERO,"Changed");
        assertThatThrownBy(()->post(batch,changed)).hasMessageContaining("different content");
    }
    @Test void productionTransactionRollsBackAllStockAndLotWrites(){
        var raw=create();var out=semi();opening(raw);var b=draft(raw,out);var request=productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0");
        assertThatThrownBy(()->tx.execute(s->{production().confirm(owner,b.batchId(),ProductionService.etag(b),request);throw new IllegalStateException("Simulated post failure");})).isInstanceOf(IllegalStateException.class);
        assertThat(balance(raw)).isEqualByComparingTo("1000");assertThat(balance(out)).isZero();assertThat(tx.<List<ProductionModels.Lot>>execute(s->production().lots(owner,out.ingredientId()))).isEmpty();
        assertThat(tx.execute(s->production().batch(owner,b.batchId())).status()).isEqualTo("DRAFT");
    }
    @Test void unusedBatchCanBeReversedButConsumedBatchCannot(){
        var raw=create();var out=semi();opening(raw);var b=draft(raw,out);post(b,productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0"));
        tx.execute(s->production().reverse(owner,b.batchId(),new ProductionModels.Reversal(UUID.randomUUID(),"Wrong document, no physical preparation")));
        assertThat(balance(raw)).isEqualByComparingTo("1000");assertThat(balance(out)).isZero();
        var next=draft(raw,out);post(next,productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0"));sale(out,"100",java.time.Instant.now());
        assertThatThrownBy(()->tx.execute(s->production().reverse(owner,next.batchId(),new ProductionModels.Reversal(UUID.randomUUID(),"Cannot restore consumed product")))).hasMessageContaining("Subsequent");
    }
    @Test void expiredLotWasteHasOneStockEffectAndDoesNotReturnRawInputs(){
        var raw=create();var out=semi();opening(raw);post(draft(raw,out),productionInput(raw,"1000",java.time.Instant.now().minusSeconds(7200),60,"0"));
        var lot=tx.execute(s->production().lots(owner,out.ingredientId())).getFirst();var request=new ProductionModels.Waste(UUID.randomUUID(),new BigDecimal("1000"),"EXPIRED");
        var first=tx.execute(s->production().waste(owner,lot.lotId(),request));var retry=tx.execute(s->production().waste(owner,lot.lotId(),request));
        assertThat(first.documentId()).isEqualTo(retry.documentId());assertThat(balance(out)).isZero();assertThat(balance(raw)).isEqualByComparingTo("900");
    }
    @Test void productionIsBranchAndTenantScopedAndPostedHistoryIsImmutable(){
        var raw=create();var out=semi();opening(raw);var b=draft(raw,out);post(b,productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0"));
        var other=new InventoryIdentity(owner.tenantId(),UUID.randomUUID(),owner.userId(),"OWNER");assertThatThrownBy(()->tx.execute(s->production().batch(other,b.batchId()))).hasMessageContaining("not found");
        var foreign=new InventoryIdentity(UUID.randomUUID(),owner.branchId(),owner.userId(),"OWNER");assertThatThrownBy(()->tx.execute(s->production().batch(foreign,b.batchId()))).hasMessageContaining("not found");
        assertThatThrownBy(()->tx.execute(s->{new InventoryRepository(jdbc).scope(owner);jdbc.update("update production_batches set status='DRAFT' where batch_id=?",b.batchId());return null;})).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    @Test void semiFinishedOpeningIsForbiddenAndDraftCancelNeverChangesStock(){
        var raw=create();var out=semi();assertThatThrownBy(()->tx.execute(s->service.opening(owner,out.ingredientId(),new Opening(UUID.randomUUID(),BigDecimal.ONE,BigDecimal.ONE)))).hasMessageContaining("production batches");
        var b=draft(raw,out);tx.execute(s->{production().cancel(owner,b.batchId(),ProductionService.etag(b));return null;});
        assertThat(balance(raw)).isZero();assertThat(balance(out)).isZero();
        assertThatThrownBy(()->post(b,productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0"))).hasMessageContaining("Batch changed");
    }
    @Test void multilevelProductionConsumesStockedIntermediateInsteadOfExplodingItsRawRecipe(){
        var raw=create();var intermediate=semi();var out=semi();opening(raw);
        var at=java.time.Instant.now().minusSeconds(60);post(draft(raw,intermediate),productionInput(raw,"1000",at,60,"0"));
        post(draft(intermediate,out),productionInput(intermediate,"200",at.plusSeconds(1),60,"0"));
        assertThat(balance(raw)).isEqualByComparingTo("900");assertThat(balance(intermediate)).isEqualByComparingTo("900");assertThat(balance(out)).isEqualByComparingTo("200");
        assertThat(tx.execute(s->service.get(owner,out.ingredientId())).avgCost()).isEqualByComparingTo("0.10");
    }
    @Test void normalYieldLossIsAbsorbedIntoActualGoodOutputCost(){
        var raw=create();var out=semi();opening(raw);post(draft(raw,out),productionInput(raw,"900",java.time.Instant.now().minusSeconds(60),60,"0"));
        assertThat(balance(raw)).isEqualByComparingTo("900");assertThat(balance(out)).isEqualByComparingTo("900");
        assertThat(tx.execute(s->service.get(owner,out.ingredientId())).avgCost()).isEqualByComparingTo("0.22");
    }
    @Test void consumptionSourcePartIsExactlyOnceAndCannotChangeTriggerOrQuantity(){
        var raw=create();var out=semi();opening(raw);post(draft(raw,out),productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0"));
        var who=new InventoryIdentity(owner.tenantId(),owner.branchId(),owner.userId(),"ORDER");
        var request=new ProductionModels.Consumption(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.ONE,java.time.Instant.now(),List.of(),ProductionModels.Trigger.DONE);
        var snapshot=new ProductionModels.ConsumptionSnapshot("{\"version\":1}",List.of(new ProductionModels.Component(out.ingredientId(),new BigDecimal("100"),"ml")));
        var first=tx.execute(s->production().consume(who,request,snapshot));var replay=tx.execute(s->production().consume(who,request,snapshot));
        assertThat(first.documentId()).isEqualTo(replay.documentId());assertThat(balance(out)).isEqualByComparingTo("900");
        var changed=new ProductionModels.Consumption(request.sourcePartId(),request.variantId(),BigDecimal.TEN,request.occurredAt(),List.of(),ProductionModels.Trigger.SENT_WITHOUT_KDS);
        assertThatThrownBy(()->tx.execute(s->production().consume(who,changed,snapshot))).hasMessageContaining("different content");
    }
    @Test void shelfLifePolicyCanChangeWithoutExtendingExistingLotExpiry(){
        var raw=create();var out=semi();opening(raw);post(draft(raw,out),productionInput(raw,"1000",java.time.Instant.now().minusSeconds(60),60,"0"));
        var oldLot=tx.execute(s->production().lots(owner,out.ingredientId())).getFirst();
        var patch=new PatchIngredient();patch.setShelfLifeMinutes(240);
        tx.execute(s->service.patch(owner,out.ingredientId(),InventoryService.etag(service.get(owner,out.ingredientId())),patch));
        assertThat(tx.execute(s->service.get(owner,out.ingredientId())).shelfLifeMinutes()).isEqualTo(240);
        assertThat(tx.execute(s->production().lots(owner,out.ingredientId())).getFirst().expiresAt()).isEqualTo(oldLot.expiresAt());
        assertThatThrownBy(()->tx.execute(s->{new InventoryRepository(jdbc).scope(owner);jdbc.update("update production_lots set expires_at=expires_at+interval '1 hour' where lot_id=?",oldLot.lotId());return null;})).isInstanceOf(org.springframework.dao.DataAccessException.class);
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
    PurchaseService purchases(){return new PurchaseService(new InventoryRepository(jdbc),new com.bf.inventory.repository.PurchaseRepository(jdbc));}
    com.bf.inventory.api.PurchaseModels.DraftInput input(UUID ingredient,String quantity,String price,String mode,UUID supplier){
        return new com.bf.inventory.api.PurchaseModels.DraftInput(supplier,mode,mode.equals("PAID")?"CASH":null,List.of(new com.bf.inventory.api.PurchaseModels.LineInput(ingredient,"Tea","g",new BigDecimal(quantity),new BigDecimal(price),new BigDecimal(price).signum()==0?"Gift":null)));
    }
    com.bf.inventory.api.PurchaseModels.Receipt confirm(PurchaseService p,com.bf.inventory.api.PurchaseModels.Receipt draft,boolean approved){
        var quote=tx.execute(s->p.quote(owner,draft.receiptId()));
        return tx.execute(s->p.confirm(owner,draft.receiptId(),PurchaseService.etag(draft),new com.bf.inventory.api.PurchaseModels.Confirm(UUID.randomUUID(),true,null),quote.fingerprint(),approved));
    }
    @Test void manualReceiptDraftDoesNotMutateStockAndConfirmationIsIdempotent(){
        var i=create();var p=purchases();UUID key=UUID.randomUUID();var data=input(i.ingredientId(),"10","10","PAID",null);
        var draft=tx.execute(s->p.create(owner,key,data));
        assertThat(tx.execute(s->p.create(owner,key,data)).receiptId()).isEqualTo(draft.receiptId());
        assertThat(tx.execute(s->service.get(owner,i.ingredientId())).avgCost()).isEqualByComparingTo("0");
        var done=confirm(p,draft,false);assertThat(done.totalAmount()).isEqualByComparingTo("100");assertThat(done.financialStatus()).isEqualTo("PENDING");
        var again=tx.execute(s->p.confirm(owner,done.receiptId(),PurchaseService.etag(draft),new com.bf.inventory.api.PurchaseModels.Confirm(done.confirmKey(),true,null),null,false));assertThat(again.receiptId()).isEqualTo(done.receiptId());
        tx.execute(s->{new InventoryRepository(jdbc).scope(owner);assertThat(jdbc.queryForObject("select count(*) from inventory_receipt_outbox where receipt_id=?",Long.class,done.receiptId())).isEqualTo(1);assertThat(jdbc.queryForObject("select quantity from stock_balances where ingredient_id=?",BigDecimal.class,i.ingredientId())).isEqualByComparingTo("10");return null;});
    }
    @Test void confirmedReceiptRejectsDirectLineInsertionAndReparenting(){
        var i=create();var p=purchases();
        var done=confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"1","10","PAID",null))),false);
        var draft=tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"1","10","PAID",null)));
        assertThatThrownBy(()->tx.execute(s->{
            new InventoryRepository(jdbc).scope(owner);
            jdbc.update("insert into purchase_receipt_lines(line_id,tenant_id,branch_id,receipt_id,position,ingredient_id,raw_name,purchase_unit,quantity,unit_price) values (?,?,?,?,1,?,'Tea','g',1,10)",UUID.randomUUID(),owner.tenantId(),owner.branchId(),done.receiptId(),i.ingredientId());return null;
        })).hasMessageContaining("Confirmed receipt line is immutable");
        assertThatThrownBy(()->tx.execute(s->{
            new InventoryRepository(jdbc).scope(owner);
            jdbc.update("update purchase_receipt_lines set receipt_id=?,position=1 where line_id=?",done.receiptId(),draft.lines().getFirst().lineId());return null;
        })).hasMessageContaining("Confirmed receipt line is immutable");
        assertThat(tx.execute(s->p.get(owner,done.receiptId())).lines()).hasSize(1);
    }
    @Test void freeReceiptAddsQuantityAndLowersWeightedAverageWithoutExpense(){
        var i=create();var p=purchases();confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"10","10","PAID",null))),false);
        var gift=confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"10","0","PAID",null))),false);
        assertThat(gift.financialStatus()).isEqualTo("NOT_REQUIRED");assertThat(tx.execute(s->service.get(owner,i.ingredientId())).avgCost()).isEqualByComparingTo("5");
        tx.execute(s->{new InventoryRepository(jdbc).scope(owner);assertThat(jdbc.queryForObject("select count(*) from inventory_receipt_outbox where receipt_id=?",Long.class,gift.receiptId())).isZero();return null;});
        var next=tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"10","10","PAID",null)));
        assertThat(tx.execute(s->p.quote(owner,next.receiptId())).warnings()).isEmpty();
    }
    @Test void receiptWarningsRequireAcknowledgementAndScopedApprovalAboveFiftyPercent(){
        var i=create();var p=purchases();confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"10","10","PAID",null))),false);
        var draft=tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"1","13","PAID",null)));
        var quote=tx.execute(s->p.quote(owner,draft.receiptId()));assertThat(quote.warnings()).hasSize(1);assertThat(quote.warnings().getFirst().approvalRequired()).isFalse();
        assertThatThrownBy(()->tx.execute(s->p.confirm(owner,draft.receiptId(),PurchaseService.etag(draft),new com.bf.inventory.api.PurchaseModels.Confirm(UUID.randomUUID(),false,null),quote.fingerprint(),false))).hasMessageContaining("acknowledgement");
        var high=tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"1","16","PAID",null)));var highQuote=tx.execute(s->p.quote(owner,high.receiptId()));assertThat(highQuote.warnings().getFirst().approvalRequired()).isTrue();
        assertThatThrownBy(()->tx.execute(s->p.confirm(owner,high.receiptId(),PurchaseService.etag(high),new com.bf.inventory.api.PurchaseModels.Confirm(UUID.randomUUID(),true,null),highQuote.fingerprint(),false))).hasMessageContaining("PIN approval");
        assertThatThrownBy(()->tx.execute(s->p.confirm(owner,high.receiptId(),PurchaseService.etag(high),new com.bf.inventory.api.PurchaseModels.Confirm(UUID.randomUUID(),true,null),highQuote.fingerprint(),true,java.time.Instant.now().minusSeconds(1)))).hasMessageContaining("expired");
    }
    @Test void staleQuoteAndCrossBranchReceiptCannotBeConfirmed(){
        var i=create();var p=purchases();var draft=tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"1","10","PAID",null)));var quote=tx.execute(s->p.quote(owner,draft.receiptId()));
        confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"1","11","PAID",null))),false);
        assertThatThrownBy(()->tx.execute(s->p.confirm(owner,draft.receiptId(),PurchaseService.etag(draft),new com.bf.inventory.api.PurchaseModels.Confirm(UUID.randomUUID(),true,null),quote.fingerprint(),true))).hasMessageContaining("baseline");
        var other=new InventoryIdentity(owner.tenantId(),UUID.randomUUID(),owner.userId(),"OWNER");assertThatThrownBy(()->tx.execute(s->p.get(other,draft.receiptId()))).hasMessageContaining("not found");
    }
    @Test void debtReceiptAndAdjustmentPreserveOriginalAndRevalueLaterReceipts(){
        var i=create();var p=purchases();var supplier=tx.execute(s->p.supplier(owner,new com.bf.inventory.api.PurchaseModels.SupplierInput("Supplier",null,null)));
        var original=confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"10","10","DEBT",supplier.supplierId()))),false);
        var later=confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"10","20","DEBT",supplier.supplierId()))),true);
        var replacement=tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"10","15","DEBT",supplier.supplierId())));
        var adjustment=new ReceiptAdjustmentService(new InventoryRepository(jdbc),new com.bf.inventory.repository.PurchaseRepository(jdbc),p);
        var request=new ReceiptAdjustmentService.Input(replacement.receiptId(),UUID.randomUUID(),"Correct original price",UUID.randomUUID(),null,true);
        String fingerprint=tx.execute(s->adjustment.fingerprint(owner,original.receiptId(),replacement.receiptId(),request.reason()));var quote=tx.execute(s->p.quote(owner,replacement.receiptId()));
        var done=tx.execute(s->adjustment.adjust(owner,original.receiptId(),request,fingerprint,quote.fingerprint(),true));assertThat(done.originalReceiptId()).isEqualTo(original.receiptId());
        assertThat(tx.execute(s->service.get(owner,i.ingredientId())).avgCost()).isEqualByComparingTo("17.50");
        assertThat(tx.execute(s->p.get(owner,original.receiptId())).lines().getFirst().unitPrice()).isEqualByComparingTo("10");
        tx.execute(s->{new InventoryRepository(jdbc).scope(owner);assertThat(jdbc.queryForObject("select quantity from stock_balances where ingredient_id=?",BigDecimal.class,i.ingredientId())).isEqualByComparingTo("20");assertThat(jdbc.queryForObject("select count(*) from inventory_valuation_adjustments where adjustment_id=?",Long.class,done.adjustmentId())).isGreaterThan(0);return null;});
        assertThat(tx.execute(s->adjustment.existing(owner,original.receiptId(),request)).adjustmentId()).isEqualTo(done.adjustmentId());
    }
    @Test void paidReceiptAdjustmentFailsBeforeChangingAnyStock(){
        var i=create();var p=purchases();var original=confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"10","10","PAID",null))),false);
        var replacement=tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"10","11","PAID",null)));
        var adjustment=new ReceiptAdjustmentService(new InventoryRepository(jdbc),new com.bf.inventory.repository.PurchaseRepository(jdbc),p);
        var request=new ReceiptAdjustmentService.Input(replacement.receiptId(),UUID.randomUUID(),"Correction",UUID.randomUUID(),null,true);
        var fp=tx.execute(s->adjustment.fingerprint(owner,original.receiptId(),replacement.receiptId(),request.reason()));var quote=tx.execute(s->p.quote(owner,replacement.receiptId()));
        assertThatThrownBy(()->tx.execute(s->adjustment.adjust(owner,original.receiptId(),request,fp,quote.fingerprint(),true))).hasMessageContaining("financial reconciliation");
        assertThat(tx.execute(s->p.get(owner,replacement.receiptId())).status()).isEqualTo("DRAFT");
    }
    @Test void receiptImageAndBarcodeAreScopedAndRollbackDoesNotLeaveFiles(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory){
        var i=create();var lookup=new IngredientLookupService(new InventoryRepository(jdbc));
        tx.execute(s->{lookup.barcode(owner,i.ingredientId(),"0123456789");return null;});var matches=tx.execute(s->lookup.lookup(owner,"0123456789"));assertThat(matches).hasSize(1);
        var files=new ReceiptAttachmentService(new InventoryRepository(jdbc),directory.toString());
        byte[] png=java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aF1sAAAAASUVORK5CYII=");
        var upload=new org.springframework.mock.web.MockMultipartFile("file","invoice.png","image/png",png);
        var attachment=tx.execute(s->files.upload(owner,upload));assertThat(tx.execute(s->files.download(owner,attachment.attachmentId())).content()).isEqualTo(png);
        var other=new InventoryIdentity(owner.tenantId(),UUID.randomUUID(),owner.userId(),"OWNER");assertThatThrownBy(()->tx.execute(s->files.download(other,attachment.attachmentId()))).hasMessageContaining("not found");
        var p=purchases();var draft=tx.execute(s->p.create(owner,UUID.randomUUID(),new com.bf.inventory.api.PurchaseModels.DraftInput(null,"PAID","CASH",input(i.ingredientId(),"1","1","PAID",null).lines(),attachment.invoiceImageUrl())));assertThat(draft.invoiceImageUrl()).isEqualTo(attachment.invoiceImageUrl());
        var copied=tx.execute(s->p.copy(owner,draft.receiptId(),UUID.randomUUID()));assertThat(copied.invoiceImageUrl()).isNull();
        assertThatThrownBy(()->tx.execute(s->{files.upload(owner,upload);throw new IllegalStateException("rollback");})).isInstanceOf(IllegalStateException.class);
        try(var paths=java.nio.file.Files.list(directory.resolve(owner.tenantId().toString()))){assertThat(paths.count()).isEqualTo(1);}catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    @Test void draftVersionCopyAndUnknownUnitsProtectStock(){
        var i=create();var p=purchases();var draft=tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"1","1","PAID",null)));
        var edited=tx.execute(s->p.replace(owner,draft.receiptId(),PurchaseService.etag(draft),input(i.ingredientId(),"2","2","PAID",null)));
        assertThatThrownBy(()->tx.execute(s->p.replace(owner,draft.receiptId(),PurchaseService.etag(draft),input(i.ingredientId(),"3","3","PAID",null)))).hasMessageContaining("changed");
        var copy=tx.execute(s->p.copy(owner,edited.receiptId(),UUID.randomUUID()));assertThat(copy.receiptId()).isNotEqualTo(draft.receiptId());assertThat(copy.status()).isEqualTo("DRAFT");assertThat(copy.lines().getFirst().lineId()).isNotEqualTo(edited.lines().getFirst().lineId());
        var invalid=new com.bf.inventory.api.PurchaseModels.DraftInput(null,"PAID","CASH",List.of(new com.bf.inventory.api.PurchaseModels.LineInput(i.ingredientId(),"Tea","unknown",BigDecimal.ONE,BigDecimal.ONE,null)));
        var bad=tx.execute(s->p.create(owner,UUID.randomUUID(),invalid));assertThatThrownBy(()->tx.execute(s->p.quote(owner,bad.receiptId()))).hasMessageContaining("Unknown purchase unit");
    }
    @Test void confirmedOutboxIsRetriedWithoutChangingEventIdentity()throws Exception{
        var i=create();var p=purchases();var done=confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"1","10","PAID",null))),false);
        var target=new ReceiptOutbox(new InventoryRepository(jdbc));var proxy=new org.springframework.aop.framework.ProxyFactory(target);proxy.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(new DataSourceTransactionManager(runtime),new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
        var outbox=(ReceiptOutbox)proxy.getProxy();var requests=new java.util.ArrayList<String>();var accept=new java.util.concurrent.atomic.AtomicBoolean(false);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/internal/receipt-expenses",exchange->{requests.add(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));byte[] body="{\"success\":true,\"code\":200}".getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(accept.get()?200:500,body.length);exchange.getResponseBody().write(body);exchange.close();});server.start();
        try{
            var dispatcher=new ReceiptOutboxDispatcher(outbox,"http://127.0.0.1:"+server.getAddress().getPort(),"test-only-cashflow");assertThat(dispatcher.dispatch(owner)).isZero();
            tx.execute(s->{new InventoryRepository(jdbc).scope(owner);jdbc.update("update inventory_receipt_outbox set next_attempt_at=CURRENT_TIMESTAMP where receipt_id=?",done.receiptId());return null;});
            accept.set(true);assertThat(dispatcher.dispatch(owner)).isEqualTo(1);assertThat(requests).hasSize(2);assertThat(requests.get(0)).isEqualTo(requests.get(1));assertThat(tx.execute(s->p.get(owner,done.receiptId())).financialStatus()).isEqualTo("DELIVERED");
        }finally{server.stop(0);}
    }
    @Test void migrationUpgradePreservesExistingV1OpeningHistory(){
        String legacy="inv_upgrade_"+UUID.randomUUID().toString().replace("-","");
        try{
            Flyway.configure().dataSource(admin).schemas(legacy).defaultSchema(legacy).locations("classpath:db/migration").target("1").load().migrate();
            UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID(),ingredient=UUID.randomUUID(),receipt=UUID.randomUUID(),user=UUID.randomUUID();
            adminJdbc.update("insert into "+legacy+".ingredients(ingredient_id,tenant_id,ingredient_code,name,base_unit,min_stock,avg_cost,cost_quantity) values (?,?,?,'Legacy Tea','g',0,5,10)",ingredient,tenant,"LEGACY");
            adminJdbc.update("insert into "+legacy+".stock_receipts(receipt_id,tenant_id,branch_id,ingredient_id,source,quantity,unit_cost,confirm_key,confirmed_by) values (?,?,?,?,'OPENING',10,5,?,?)",receipt,tenant,branch,ingredient,UUID.randomUUID(),user);
            adminJdbc.update("insert into "+legacy+".stock_balances(tenant_id,branch_id,ingredient_id,quantity) values (?,?,?,10)",tenant,branch,ingredient);
            adminJdbc.update("insert into "+legacy+".stock_movements(tenant_id,branch_id,ingredient_id,qty_change,balance_after,reason,ref_id,cost_at_moment,created_by) values (?,?,?,10,10,'RECEIPT',?,5,?)",tenant,branch,ingredient,receipt,user);
            Flyway.configure().dataSource(admin).schemas(legacy).defaultSchema(legacy).locations("classpath:db/migration").load().migrate();
            assertThat(adminJdbc.queryForObject("select ref_type from "+legacy+".stock_movements where ref_id=?",String.class,receipt)).isEqualTo("STOCK_RECEIPT");
            assertThat(adminJdbc.queryForObject("select cost_at_moment from "+legacy+".stock_movements where ref_id=?",BigDecimal.class,receipt)).isEqualByComparingTo("5");
            assertThat(adminJdbc.queryForObject("select quantity from "+legacy+".stock_balances where ingredient_id=?",BigDecimal.class,ingredient)).isEqualByComparingTo("10");
        }finally{adminJdbc.execute("DROP SCHEMA IF EXISTS "+legacy+" CASCADE");}
    }
    @Test void outboxQuarantineReplayKeepsIdentityAndRecordsAudit(){
        var i=create();var p=purchases();var done=confirm(p,tx.execute(s->p.create(owner,UUID.randomUUID(),input(i.ingredientId(),"1","1","PAID",null))),false);var outbox=new ReceiptOutbox(new InventoryRepository(jdbc));
        var pending=tx.execute(s->outbox.events(owner,"PENDING"));UUID event=pending.stream().filter(e->e.receiptId().equals(done.receiptId())).findFirst().orElseThrow().eventId();
        for(int n=0;n<8;n++)tx.execute(s->{outbox.result(owner,event,false);return null;});
        assertThat(tx.execute(s->outbox.events(owner,"DEAD")).stream().anyMatch(e->e.eventId().equals(event))).isTrue();
        tx.execute(s->{outbox.replay(owner,event);return null;});assertThat(tx.execute(s->outbox.events(owner,"PENDING")).stream().anyMatch(e->e.eventId().equals(event)&&e.attempts()==0)).isTrue();
        tx.execute(s->{new InventoryRepository(jdbc).scope(owner);assertThat(jdbc.queryForObject("select count(*) from inventory_outbox_audit where event_id=?",Long.class,event)).isEqualTo(9);return null;});
    }
}
