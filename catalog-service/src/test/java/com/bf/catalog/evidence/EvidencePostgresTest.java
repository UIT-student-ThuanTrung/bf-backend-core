package com.bf.catalog.evidence;

import com.bf.catalog.CatalogServiceApplication;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.bf.catalog.evidence.EvidenceJson.object;
import static com.bf.catalog.evidence.EvidenceJson.stored;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real PostgreSQL + real TCP, never a business database. Non-owner login for every runtime assertion. */
@EnabledIfEnvironmentVariable(named="CATALOG_TEST_JDBC_URL",matches=".*[/]catalog_evidence_test([?].*)?")
class EvidencePostgresTest {
    static HikariDataSource admin;
    static ConfigurableApplicationContext app;
    static JdbcTemplate db,root;
    static TransactionTemplate tx;
    static String schema,role,secret,readSecret,disabledSecret,rotatedSecret,gatewaySecret;
    static int port;
    static final UUID TENANT=UUID.randomUUID(),BRANCH=UUID.randomUUID(),OTHER_BRANCH=UUID.randomUUID();
    static final UUID RECIPE_PRINCIPAL=UUID.randomUUID();
    static final EvidenceSettings.Scope SCOPE=new EvidenceSettings.Scope(TENANT,BRANCH);
    static HttpClient http;
    EvidenceService service;
    UUID variant,product,group,option;
    @BeforeAll static void start(){
        var c=new HikariConfig();c.setJdbcUrl(System.getenv("CATALOG_TEST_JDBC_URL"));c.setUsername(System.getenv("CATALOG_TEST_DB_USER"));c.setPassword(System.getenv("CATALOG_TEST_DB_PASSWORD"));
        admin=new HikariDataSource(c);root=new JdbcTemplate(admin);String suffix=UUID.randomUUID().toString().replace("-","");schema="cat_test_"+suffix;role="cat_role_"+suffix;
        // Explicit upgrade from V3, preserving a real legacy row before V4.
        Flyway.configure().dataSource(admin).schemas(schema).defaultSchema(schema).locations("classpath:db/migration").target("3").load().migrate();
        root.update("insert into "+schema+".categories(id,tenant_id,category_code,category_name) values(?,?,?,?)",UUID.randomUUID(),TENANT,"UPGRADE","Upgrade survivor");
        Flyway.configure().dataSource(admin).schemas(schema).defaultSchema(schema).locations("classpath:db/migration").load().migrate();
        String password=UUID.randomUUID().toString();secret=UUID.randomUUID().toString();readSecret=UUID.randomUUID().toString();disabledSecret=UUID.randomUUID().toString();rotatedSecret=UUID.randomUUID().toString();gatewaySecret=UUID.randomUUID().toString();
        root.execute("create role "+role+" login nosuperuser nobypassrls nocreatedb nocreaterole noinherit password '"+password+"'");
        root.execute("grant usage on schema "+schema+" to "+role);
        root.execute("grant select on all tables in schema "+schema+" to "+role);
        root.execute("grant insert on "+schema+".catalog_evidence_requests,"+schema+".catalog_owner_evidence,"+schema+".catalog_evidence_claims,"+schema+".catalog_evidence_audit to "+role);
        root.execute("grant update on "+schema+".catalog_evidence_requests to "+role);
        var args=new ArrayList<>(List.of("--server.port=0","--spring.datasource.url="+System.getenv("CATALOG_TEST_JDBC_URL")+"?currentSchema="+schema,
            "--spring.datasource.username="+role,"--spring.datasource.password="+password,"--spring.datasource.driver-class-name=org.postgresql.Driver","--spring.jpa.hibernate.ddl-auto=none",
            "--spring.jpa.show-sql=false","--spring.jpa.open-in-view=false","--spring.jpa.properties.hibernate.session_factory.statement_inspector=com.bf.catalog.evidence.EvidencePostgresTest$OwnerQuerySqlInspector","--spring.flyway.enabled=false","--security.internal.secret-key="+gatewaySecret,"--catalog.evidence.storage-attempts=4"));
        grant(args,0,secret,"RECIPE_CATALOG_CAPTURE,RECIPE_CATALOG_CLAIM,RECIPE_CATALOG_READ",true);
        grant(args,1,readSecret,"RECIPE_CATALOG_READ",true);grant(args,2,disabledSecret,"RECIPE_CATALOG_READ",false);
        grant(args,3,rotatedSecret,"RECIPE_CATALOG_CAPTURE,RECIPE_CATALOG_CLAIM,RECIPE_CATALOG_READ",true);
        args.addAll(List.of("--catalog.evidence.admissions[0].tenant-id="+TENANT,"--catalog.evidence.admissions[0].branch-id="+BRANCH,
            "--catalog.evidence.admissions[0].revision=1","--catalog.evidence.admissions[0].approval-reference=QA-only-explicit-fixture",
            "--catalog.evidence.admissions[0].effective-from=2020-01-01T00:00:00Z","--catalog.evidence.admissions[0].admission-window=PT30M","--catalog.evidence.admissions[0].approved=true"));
        app=new SpringApplicationBuilder(CatalogServiceApplication.class).run(args.toArray(String[]::new));
        port=((WebServerApplicationContext)app).getWebServer().getPort();db=app.getBean(JdbcTemplate.class);
        tx=new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(db.getDataSource())));http=HttpClient.newHttpClient();
    }
    static void grant(List<String> args,int i,String secret,String actions,boolean enabled){
        String p="--catalog.evidence.grants["+i+"].";
        args.addAll(List.of(p+"credential-id=qa-"+i,p+"principal-id="+(i==1?UUID.randomUUID():RECIPE_PRINCIPAL),p+"secret="+secret,p+"actions="+actions,p+"revision=1",p+"enabled="+enabled,
            p+"allowed-scopes[0].tenant-id="+TENANT,p+"allowed-scopes[0].branch-id="+BRANCH,p+"allowed-scopes[1].tenant-id="+TENANT,p+"allowed-scopes[1].branch-id="+OTHER_BRANCH));
    }
    @AfterAll static void stop(){
        if(http!=null)http.close();if(app!=null)app.close();
        if(root!=null){if(schema!=null)root.execute("drop schema if exists "+schema+" cascade");if(role!=null)root.execute("drop role if exists "+role);}if(admin!=null)admin.close();
    }
    EvidenceSettings settings(Duration window){return new EvidenceSettings(null,List.of(new EvidenceSettings.Admission(TENANT,BRANCH,"1","QA-explicit-only",Instant.EPOCH,window,true)),4);}
    @BeforeEach void fixture(){
        service=app.getBean(EvidenceService.class);product=UUID.randomUUID();variant=UUID.randomUUID();group=UUID.randomUUID();option=UUID.randomUUID();UUID category=UUID.randomUUID();
        root.update("insert into "+schema+".categories(id,tenant_id,category_code,category_name) values(?,?,?,?)",category,TENANT,category.toString().substring(0,20),"QA");
        root.update("insert into "+schema+".products(id,tenant_id,category_id,product_code,product_name,price,unit) values(?,?,?,?,?,10,'cup')",product,TENANT,category,product.toString(),"QA");
        root.update("insert into "+schema+".product_variants(id,tenant_id,product_id,size_code,size_name,base_price) values(?,?,?,'M','M',10)",variant,TENANT,product);
        root.update("insert into "+schema+".option_groups(id,tenant_id,group_code,group_name,selection_type) values(?,?,?,?,'SINGLE')",group,TENANT,group.toString().substring(0,20),"QA");
        root.update("insert into "+schema+".product_option_groups(id,tenant_id,product_id,option_group_id) values(?,?,?,?)",UUID.randomUUID(),TENANT,product,group);
        root.update("insert into "+schema+".option_items(id,tenant_id,option_group_id,item_code,item_name,is_topping) values(?,?,?,?,?,true)",option,TENANT,group,option.toString().substring(0,20),"QA");
    }
    ObjectNode capture(){var n=object().put("schemaVersion",1).put("requestId",UUID.randomUUID().toString()).put("bindingRequestId",UUID.randomUUID().toString()).put("orderId",UUID.randomUUID().toString()).put("sendPartId",UUID.randomUUID().toString()).put("variantId",variant.toString()).put("quantity",1);n.putArray("selectedOptionItemIds").add(option.toString());return n;}
    ObjectNode claim(ObjectNode request,EvidenceService.Receipt receipt){return object().put("schemaVersion",1).put("claimRequestId",UUID.randomUUID().toString()).put("bindingRequestId",request.path("bindingRequestId").asText()).put("orderId",request.path("orderId").asText()).put("sendPartId",request.path("sendPartId").asText()).put("evidenceDigest",receipt.data().get("digest").toString()).put("bindingContentDigest","a".repeat(64));}
    UUID evidence(EvidenceService.Receipt r){return UUID.fromString(r.data().get("evidenceId").toString());}
    void fails(String code,Runnable action){assertThatThrownBy(()->action.run()).isInstanceOfSatisfying(EvidenceFailure.class,e->assertThat(e.code).isEqualTo(code));}
    HttpResponse<String> call(String method,String path,String token,UUID branch,String body,String...headers)throws Exception{
        var b=HttpRequest.newBuilder(URI.create("http://localhost:"+port+path)).header("X-Tenant-Id",TENANT.toString()).header("X-Branch-Id",branch.toString());
        if(token!=null)b.header("X-Internal-Secret",token);if(headers.length>0)b.headers(headers);
        b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body));return http.send(b.build(),HttpResponse.BodyHandlers.ofString());
    }
    @Test void upgradeAndRuntimeRoleHaveNoSeedAndNoOwnerBypass(){
        assertThat(root.queryForObject("select count(*) from "+schema+".categories where category_code='UPGRADE'",Integer.class)).isEqualTo(1);
        assertThat(db.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class)).isFalse();
        assertThat(db.queryForObject("select current_user::text",String.class)).isEqualTo(role);
        assertThat(root.queryForObject("select count(*) from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname=? and c.relname like 'catalog_%' and c.relforcerowsecurity",Integer.class,schema)).isEqualTo(4);
    }
    @Test void lostCaptureResponseReplaysWithoutLiveGraphOrConfig(){
        var input=capture();var first=service.capture(SCOPE,input);root.update("update "+schema+".products set status='INACTIVE' where id=?",product);
        var replay=new EvidenceService(db,new EvidenceSettings(null,null,null)).capture(SCOPE,input);
        assertThat(replay.data()).isEqualTo(first.data());assertThat(replay.created()).isFalse();
        assertThat(service.get(SCOPE,evidence(first)).data()).isEqualTo(first.data());
        fails("OWNER_NOT_ELIGIBLE",()->service.capture(SCOPE,capture()));
    }
    @Test void rrSnapshotIsCoherentDuringCommittedGraphMutation(){
        var writerTx=new TransactionTemplate(new DataSourceTransactionManager(admin));
        var reader=new EvidenceGraphReader(db){@Override protected void afterVariantRead(){writerTx.execute(s->{root.update("update "+schema+".products set status='INACTIVE' where id=?",product);root.update("update "+schema+".option_items set is_active=false where id=?",option);return null;});}};
        var receipt=new EvidenceService(db,settings(Duration.ofMinutes(1)),reader).capture(SCOPE,capture());
        var payload=stored(receipt.data().get("canonicalJson").toString());assertThat(payload.at("/ownerGraph/productStatus").asText()).isEqualTo("ACTIVE");
        assertThat(payload.at("/ownerGraph/groups/0/options/0/active").asBoolean()).isTrue();
        fails("OWNER_NOT_ELIGIBLE",()->service.capture(SCOPE,capture()));
    }
    @Test void hiddenSelectedAndRequiredSelectionsRejectDurably(){
        root.update("update "+schema+".option_items set is_active=false where id=?",option);var input=capture();
        fails("OPTION_SELECTION_INVALID",()->service.capture(SCOPE,input));
        root.update("update "+schema+".option_items set is_active=true where id=?",option);
        fails("OPTION_SELECTION_INVALID",()->service.capture(SCOPE,input)); // sticky business outcome, no recapture
        assertThat(root.queryForObject("select state from "+schema+".catalog_evidence_requests where request_id=?",String.class,UUID.fromString(input.path("requestId").asText()))).isEqualTo("REJECTED");
        root.update("update "+schema+".option_groups set is_required=true where id=?",group);var empty=capture();empty.putArray("selectedOptionItemIds");
        fails("OPTION_SELECTION_INVALID",()->service.capture(SCOPE,empty));
    }
    @Test void stoppedProductOutOfStockIsNotEligible(){root.update("update "+schema+".products set status='OUT_OF_STOCK' where id=?",product);fails("OWNER_NOT_ELIGIBLE",()->service.capture(SCOPE,capture()));}
    @Test void hiddenUnselectedOptionIsPreservedButNeverSelected(){
        UUID hidden=UUID.randomUUID();root.update("insert into "+schema+".option_items(id,tenant_id,option_group_id,item_code,item_name,is_active) values(?,?,?,?,?,false)",hidden,TENANT,group,hidden.toString().substring(0,20),"hidden");
        var p=stored(service.capture(SCOPE,capture()).data().get("canonicalJson").toString());assertThat(p.at("/ownerGraph/groups/0/options").size()).isEqualTo(2);
    }
    @Test void captureConflictsChangedContentAndNormalizesSelectionOrder(){
        UUID second=UUID.randomUUID();root.update("update "+schema+".option_groups set selection_type='MULTI',max_select=2 where id=?",group);
        root.update("insert into "+schema+".option_items(id,tenant_id,option_group_id,item_code,item_name) values(?,?,?,?,?)",second,TENANT,group,second.toString().substring(0,20),"second");
        var a=capture();a.withArray("selectedOptionItemIds").add(second.toString());var first=service.capture(SCOPE,a);
        var b=a.deepCopy();b.putArray("selectedOptionItemIds").add(second.toString()).add(option.toString());assertThat(service.capture(SCOPE,b).data()).isEqualTo(first.data());
        b.put("quantity",2);fails("REQUEST_HASH_CONFLICT",()->service.capture(SCOPE,b));
    }
    @Test void missingAdmissionConfigFailsClosedAndCanRecoverSamePendingIdentity(){
        var input=capture();var disabled=new EvidenceService(db,new EvidenceSettings(null,null,null));fails("EVIDENCE_ADMISSION_UNCONFIGURED",()->disabled.capture(SCOPE,input));
        assertThat(service.capture(SCOPE,input).created()).isTrue();
    }
    @Test void expiredUnclaimedCannotBeClaimedButHistoryRemainsReadable(){
        var input=capture();var shortWindow=new EvidenceService(db,settings(Duration.ofNanos(1000)));var r=shortWindow.capture(SCOPE,input);
        fails("EVIDENCE_ADMISSION_EXPIRED",()->service.claim(SCOPE,evidence(r),claim(input,r),r.etag()));assertThat(service.get(SCOPE,evidence(r)).data()).isEqualTo(r.data());
    }
    @Test void lostClaimResponseRetriesAfterExpiryAndDoesNotRenewOrRelease(){
        var input=capture();var shortWindow=new EvidenceService(db,settings(Duration.ofSeconds(2)));var r=shortWindow.capture(SCOPE,input);var c=claim(input,r);
        var first=service.claim(SCOPE,evidence(r),c,r.etag());
        root.queryForObject("select pg_sleep(greatest(0,extract(epoch from (?::timestamptz-clock_timestamp())))+0.01)",Object.class,r.data().get("expiresAt"));
        var replay=service.claim(SCOPE,evidence(r),c,r.etag());assertThat(replay.created()).isFalse();assertThat(replay.data()).isEqualTo(first.data());
        assertThat(service.getClaim(SCOPE,evidence(r),UUID.fromString(c.path("claimRequestId").asText())).data()).isEqualTo(first.data());
        c.put("bindingContentDigest","b".repeat(64));fails("REQUEST_HASH_CONFLICT",()->service.claim(SCOPE,evidence(r),c,r.etag()));
    }
    @Test void claimRequiresPurposeAndEtagAndDoesNotRevalidateHiddenGraph(){
        var input=capture();var r=service.capture(SCOPE,input);var c=claim(input,r);
        fails("IF_MATCH_REQUIRED",()->service.claim(SCOPE,evidence(r),c,null));
        fails("EVIDENCE_ETAG_MISMATCH",()->service.claim(SCOPE,evidence(r),c,"\"ce1:"+"b".repeat(64)+"\""));
        var bad=c.deepCopy().put("orderId",UUID.randomUUID().toString());fails("BINDING_CONTENT_CONFLICT",()->service.claim(SCOPE,evidence(r),bad,r.etag()));
        root.update("update "+schema+".option_items set is_active=false where id=?",option);assertThat(service.claim(SCOPE,evidence(r),c,r.etag()).created()).isTrue();
    }
    @Test void competingClaimsForOnePartHaveOneWinner()throws Exception{
        var a=capture();var b=a.deepCopy().put("requestId",UUID.randomUUID().toString()).put("bindingRequestId",UUID.randomUUID().toString());
        var ra=service.capture(SCOPE,a);var rb=service.capture(SCOPE,b);var latch=new CyclicBarrier(2);
        try(var pool=Executors.newFixedThreadPool(2)){
            Callable<String> ca=()->{latch.await();try{service.claim(SCOPE,evidence(ra),claim(a,ra),ra.etag());return "OK";}catch(EvidenceFailure e){return e.code;}};
            Callable<String> cb=()->{latch.await();try{service.claim(SCOPE,evidence(rb),claim(b,rb),rb.etag());return "OK";}catch(EvidenceFailure e){return e.code;}};
            var result=pool.invokeAll(List.of(ca,cb));assertThat(List.of(result.get(0).get(),result.get(1).get())).containsExactlyInAnyOrder("OK","PURPOSE_ALREADY_CLAIMED");
        }
    }
    @Test void concurrentCaptureSameRequestPersistsOneEvidence()throws Exception{
        var input=capture();var barrier=new CyclicBarrier(2);
        try(var pool=Executors.newFixedThreadPool(2)){
            Callable<EvidenceService.Receipt> task=()->{barrier.await();return service.capture(SCOPE,input);};var results=pool.invokeAll(List.of(task,task));
            assertThat(results.get(0).get().data()).isEqualTo(results.get(1).get().data());
            assertThat(List.of(results.get(0).get().created(),results.get(1).get().created())).containsExactlyInAnyOrder(true,false);
        }
    }
    @Test void forgedTenantLinksRejectWholeGraph(){
        root.update("update "+schema+".option_items set tenant_id=? where id=?",UUID.randomUUID(),option);
        fails("OWNER_GRAPH_INCOMPLETE",()->service.capture(SCOPE,capture()));
    }
    @Test void directNonOwnerRlsAndImmutableHistoryAreEnforced(){
        var r=service.capture(SCOPE,capture());assertThat(db.queryForObject("select count(*) from catalog_owner_evidence",Integer.class)).isZero();
        assertThatThrownBy(()->db.update("insert into catalog_evidence_requests(tenant_id,branch_id,request_id,request_hash,canonical_request) values(?,?,?,?,'{}')",TENANT,BRANCH,UUID.randomUUID(),"a".repeat(64))).isInstanceOf(DataAccessException.class);
        tx.execute(s->{db.queryForObject("select set_config('bf.evidence_tenant',?,true)",String.class,TENANT.toString());db.queryForObject("select set_config('bf.evidence_branch',?,true)",String.class,OTHER_BRANCH.toString());assertThat(db.queryForObject("select count(*) from catalog_owner_evidence",Integer.class)).isZero();return null;});
        fails("EVIDENCE_NOT_FOUND",()->service.get(new EvidenceSettings.Scope(TENANT,OTHER_BRANCH),evidence(r)));
        assertThatThrownBy(()->root.update("update "+schema+".catalog_owner_evidence set canonical_json='{}' where evidence_id=?",evidence(r))).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->root.execute("truncate "+schema+".catalog_evidence_claims")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->root.update("delete from "+schema+".catalog_owner_evidence where evidence_id=?",evidence(r))).isInstanceOf(DataAccessException.class);
    }
    @Test void tcpCaptureReadClaimRecoveryAndConditionalGet()throws Exception{
        var input=capture();var response=call("POST",EvidenceSecurity.ROOT,secret,BRANCH,input.toString());assertThat(response.statusCode()).isEqualTo(201);
        var data=(ObjectNode)stored(response.body()).path("data");String id=data.path("evidenceId").asText(),etag=response.headers().firstValue("etag").orElseThrow();
        assertThat(call("GET",EvidenceSecurity.ROOT+"/"+id,secret,BRANCH,null,"If-None-Match",etag).statusCode()).isEqualTo(304);
        assertThat(call("GET",EvidenceSecurity.ROOT+"/"+id,secret,OTHER_BRANCH,null,"If-None-Match",etag).statusCode()).isEqualTo(404);
        var c=claim(input,service.get(SCOPE,UUID.fromString(id)));String path=EvidenceSecurity.ROOT+"/"+id+"/binding-claims";
        assertThat(call("POST",path,secret,BRANCH,c.toString()).statusCode()).isEqualTo(428);
        assertThat(call("POST",path,secret,BRANCH,c.toString(),"If-Match",etag).statusCode()).isEqualTo(201);
        assertThat(call("POST",path,secret,BRANCH,c.toString(),"If-Match",etag).statusCode()).isEqualTo(200);
        assertThat(call("GET",path+"/"+c.path("claimRequestId").asText(),readSecret,BRANCH,null).statusCode()).isEqualTo(200);
    }
    @Test void tcpRejectsSpoofedRolesWrongActionRevokedCredentialAndScope()throws Exception{
        String body=capture().toString();
        assertThat(call("POST",EvidenceSecurity.ROOT,null,BRANCH,body,"X-User-Role","OWNER").statusCode()).isEqualTo(401);
        assertThat(call("POST",EvidenceSecurity.ROOT,disabledSecret,BRANCH,body).statusCode()).isEqualTo(401);
        assertThat(call("POST",EvidenceSecurity.ROOT,readSecret,BRANCH,body).statusCode()).isEqualTo(403);
        assertThat(call("POST",EvidenceSecurity.ROOT,secret,UUID.randomUUID(),body).statusCode()).isEqualTo(403);
        assertThat(call("POST",EvidenceSecurity.ROOT,UUID.randomUUID().toString(),BRANCH,body,"X-User-Id",UUID.randomUUID().toString(),"X-User-Role","OWNER").statusCode()).isEqualTo(401);
        assertThat(call("POST",EvidenceSecurity.ROOT,gatewaySecret,BRANCH,body,"X-User-Id",UUID.randomUUID().toString(),"X-User-Role","OWNER").statusCode()).isEqualTo(401);
        var forged=HttpRequest.newBuilder(URI.create("http://localhost:"+port+EvidenceSecurity.ROOT)).header("X-Internal-Secret",secret).header("X-Tenant-Id",UUID.randomUUID().toString()).header("X-Branch-Id",BRANCH.toString()).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        assertThat(http.send(forged,HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
    }
    @Test void tcpStrictSchemaDuplicateKeysAndUnknownFieldsRejectBeforeLedger()throws Exception{
        var body=capture();body.put("approvedBy",UUID.randomUUID().toString());assertThat(call("POST",EvidenceSecurity.ROOT,secret,BRANCH,body.toString()).statusCode()).isEqualTo(400);
        assertThat(call("POST",EvidenceSecurity.ROOT,secret,BRANCH,"{\"schemaVersion\":1,\"schemaVersion\":1}").statusCode()).isEqualTo(400);
        var dup=capture();dup.withArray("selectedOptionItemIds").add(option.toString());assertThat(call("POST",EvidenceSecurity.ROOT,secret,BRANCH,dup.toString()).statusCode()).isEqualTo(400);
    }
    // A proxy forwards the real request to the real server, observes the committed
    // response, then closes its downstream socket without returning an HTTP ACK.
    void loseAck(String path,String body,String... headers)throws Exception{
        try(var listener=new ServerSocket(0,1,InetAddress.getLoopbackAddress());var pool=Executors.newSingleThreadExecutor()){
            var forwarded=pool.submit(()->{try(var downstream=listener.accept()){
                var stream=downstream.getInputStream();var received=new ByteArrayOutputStream();int ch;
                while((ch=stream.read())!=-1){received.write(ch);if(received.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n"))break;}
                String head=received.toString(StandardCharsets.US_ASCII);int length=Integer.parseInt(head.split("Content-Length: ")[1].split("\r\n")[0]);
                String actual=new String(stream.readNBytes(length),StandardCharsets.UTF_8);
                return call("POST",path,secret,BRANCH,actual,headers).statusCode();
            }});
            try(var client=new Socket(InetAddress.getLoopbackAddress(),listener.getLocalPort())){
                client.setSoTimeout(15000);byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
                client.getOutputStream().write(("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: "+bytes.length+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));client.getOutputStream().write(bytes);client.getOutputStream().flush();
                assertThat(client.getInputStream().read()).isEqualTo(-1);
            }
            assertThat(forwarded.get(15,TimeUnit.SECONDS)).isEqualTo(201);
        }
    }
    @Test void tcpDroppedCaptureAndClaimAckRecoverExactReceipts()throws Exception{
        var input=capture();loseAck(EvidenceSecurity.ROOT,input.toString());
        root.update("update "+schema+".products set status='INACTIVE' where id=?",product);
        var replay=call("POST",EvidenceSecurity.ROOT,secret,BRANCH,input.toString());assertThat(replay.statusCode()).isEqualTo(200);
        var r=service.capture(SCOPE,input);var c=claim(input,r);String path=EvidenceSecurity.ROOT+"/"+evidence(r)+"/binding-claims";
        loseAck(path,c.toString(),"If-Match",r.etag());var retried=call("POST",path,secret,BRANCH,c.toString(),"If-Match",r.etag());assertThat(retried.statusCode()).isEqualTo(200);
        assertThat(root.queryForObject("select count(*) from "+schema+".catalog_evidence_audit where request_id=? and principal_id is not null",Integer.class,UUID.fromString(input.path("requestId").asText()))).isEqualTo(2);
    }
    @Test void transientGraphFailureLeavesNoPartialEvidenceAndRecoversSameIdentity(){
        var input=capture();var broken=new EvidenceGraphReader(db){@Override protected void afterVariantRead(){throw new EvidenceFailure(503,"AUTHORITY_UNAVAILABLE");}};
        fails("AUTHORITY_UNAVAILABLE",()->new EvidenceService(db,settings(Duration.ofMinutes(1)),broken).capture(SCOPE,input));
        assertThat(root.queryForObject("select state from "+schema+".catalog_evidence_requests where request_id=?",String.class,UUID.fromString(input.path("requestId").asText()))).isEqualTo("RECEIVED");
        assertThat(root.queryForObject("select count(*) from "+schema+".catalog_owner_evidence where request_id=?",Integer.class,UUID.fromString(input.path("requestId").asText()))).isZero();
        assertThat(service.capture(SCOPE,input).created()).isTrue();
    }
    @Test void validScopeCannotInsertForeignBranchAndTerminalLedgerCannotChange(){
        var input=capture();service.capture(SCOPE,input);
        assertThatThrownBy(()->tx.execute(s->{db.queryForObject("select set_config('bf.evidence_tenant',?,true)",String.class,TENANT.toString());db.queryForObject("select set_config('bf.evidence_branch',?,true)",String.class,BRANCH.toString());
            return db.update("insert into catalog_evidence_requests(tenant_id,branch_id,request_id,request_hash,canonical_request) values(?,?,?,?,'{}')",TENANT,OTHER_BRANCH,UUID.randomUUID(),"a".repeat(64));})).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->root.update("update "+schema+".catalog_evidence_requests set state='RECEIVED',evidence_id=null where request_id=?",UUID.fromString(input.path("requestId").asText()))).isInstanceOf(DataAccessException.class);
        assertThat(db.queryForObject("select count(*) from catalog_evidence_requests",Integer.class)).isZero();
    }
    @Test void freshV4MigrationCreatesNoEvidence(){
        String fresh="cat_fresh_"+UUID.randomUUID().toString().replace("-","");
        try{
            var result=Flyway.configure().dataSource(admin).schemas(fresh).defaultSchema(fresh).locations("classpath:db/migration").target("4").load().migrate();assertThat(result.migrationsExecuted).isEqualTo(4);
            assertThat(root.queryForObject("select count(*) from "+fresh+".catalog_owner_evidence",Integer.class)).isZero();
        }finally{root.execute("drop schema if exists "+fresh+" cascade");}
    }
    @Test void freshLatestMigrationCreatesNoEvidence(){
        String fresh="cat_fresh_"+UUID.randomUUID().toString().replace("-","");
        try{
            var flyway=Flyway.configure().dataSource(admin).schemas(fresh).defaultSchema(fresh)
                    .locations("classpath:db/migration").load();
            var result=flyway.migrate();
            assertThat(result.success).isTrue();
            assertThat(result.migrationsExecuted).isGreaterThan(0);
            assertThat(flyway.info().pending()).isEmpty();
            assertThat(root.queryForObject("select count(*) from "+fresh+".catalog_owner_evidence",Integer.class)).isZero();
        }finally{root.execute("drop schema if exists "+fresh+" cascade");}
    }
    @Test void rotatedCredentialForSamePrincipalRecoversExistingReceipt()throws Exception{
        var input=capture();var first=call("POST",EvidenceSecurity.ROOT,secret,BRANCH,input.toString());
        var rotated=call("POST",EvidenceSecurity.ROOT,rotatedSecret,BRANCH,input.toString());
        assertThat(first.statusCode()).isEqualTo(201);assertThat(rotated.statusCode()).isEqualTo(200);
        assertThat(stored(first.body()).get("data")).isEqualTo(stored(rotated.body()).get("data"));
        assertThat(call("POST",EvidenceSecurity.ROOT,disabledSecret,BRANCH,input.toString()).statusCode()).isEqualTo(401);
    }

    /** Observes actual Hibernate statements, including the HTTP server thread. */
    public static class OwnerQuerySqlInspector implements StatementInspector {
        private static volatile boolean capturing;
        private static final List<Boolean> observations = new CopyOnWriteArrayList<>();

        @Override
        public String inspect(String sql) {
            if (capturing) {
                observations.add(
                        TransactionSynchronizationManager.isActualTransactionActive()
                                && TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            }
            return sql;
        }
    }

    private HttpResponse<String> ownerQuery(UUID tenant, String type, UUID id, String credential) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port
                + "/api/v1/products/recipe-owners/" + type + "/" + id))
                .header("X-Tenant-Id", tenant.toString())
                .header("X-User-Id", RECIPE_PRINCIPAL.toString());
        if (credential != null) request.header("X-Internal-Secret", credential);
        return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private Map<String, String> ownerQueryDatabaseSnapshot() {
        var result = new LinkedHashMap<String, String>();
        for (String table : List.of("categories", "products", "product_variants", "option_groups",
                "option_items", "product_option_groups", "catalog_evidence_requests",
                "catalog_owner_evidence", "catalog_evidence_claims", "catalog_evidence_audit")) {
            result.put(table, root.queryForObject("select coalesce(jsonb_agg(j order by j::text)::text,'[]') "
                    + "from (select to_jsonb(t) j from " + schema + "." + table + " t) snapshot", String.class));
        }
        return result;
    }

    @Test
    void ownerQueryMaterializesReadOnlyGraphWithoutOsivAndDoesNotWrite() throws Exception {
        var before = ownerQueryDatabaseSnapshot();
        OwnerQuerySqlInspector.observations.clear();
        OwnerQuerySqlInspector.capturing = true;
        HttpResponse<String> response;
        try {
            response = ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret);
        } finally {
            OwnerQuerySqlInspector.capturing = false;
        }
        assertThat(response.statusCode()).isEqualTo(200);
        var result = stored(response.body()).path("data");
        assertThat(result.path("ownerId").asText()).isEqualTo(variant.toString());
        assertThat(result.path("productId").asText()).isEqualTo(product.toString());
        assertThat(result.path("active").asBoolean()).isTrue();
        assertThat(result.path("allowedOptionItemIds").get(0).asText()).isEqualTo(option.toString());
        assertThat(result.at("/optionGroups/0/options/0/optionItemId").asText()).isEqualTo(option.toString());
        assertThat(OwnerQuerySqlInspector.observations).isNotEmpty().containsOnly(true);
        System.out.println("AR14 ownerQuery SQL statements=" + OwnerQuerySqlInspector.observations.size());
        assertThat(ownerQueryDatabaseSnapshot()).isEqualTo(before);
        assertThat(ownerQuery(TENANT, "OPTION_ITEM", option, gatewaySecret).statusCode()).isEqualTo(200);
        assertThat(ownerQueryDatabaseSnapshot()).isEqualTo(before);
    }

    @Test
    void ownerQueryRejectsCredentialsMissingAndForeignIdentitiesWithoutWrites() throws Exception {
        var before = ownerQueryDatabaseSnapshot();
        assertThat(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, null).statusCode()).isEqualTo(401);
        assertThat(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, "invalid-qa-only").statusCode()).isEqualTo(401);
        assertThat(ownerQuery(UUID.randomUUID(), "PRODUCT_VARIANT", variant, gatewaySecret).statusCode()).isEqualTo(404);
        assertThat(ownerQuery(UUID.randomUUID(), "OPTION_ITEM", option, gatewaySecret).statusCode()).isEqualTo(404);
        assertThat(ownerQuery(TENANT, "PRODUCT_VARIANT", UUID.randomUUID(), gatewaySecret).statusCode()).isEqualTo(404);
        assertThat(ownerQuery(TENANT, "UNKNOWN", variant, gatewaySecret).statusCode()).isEqualTo(400);
        assertThat(ownerQueryDatabaseSnapshot()).isEqualTo(before);
        // A rejected/foreign call must not contaminate the next authenticated request.
        assertThat(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).statusCode()).isEqualTo(200);
    }

    @Test
    void ownerQueryPreservesLinkedActiveSelectionMetadataAndToppingSemantics() throws Exception {
        UUID hidden = UUID.randomUUID(), plain = UUID.randomUUID();
        root.update("insert into " + schema + ".option_items(id,tenant_id,option_group_id,item_code,item_name,is_active) values(?,?,?,?,?,false)",
                hidden, TENANT, group, hidden.toString().substring(0, 20), "hidden");
        root.update("insert into " + schema + ".option_items(id,tenant_id,option_group_id,item_code,item_name) values(?,?,?,?,?)",
                plain, TENANT, group, plain.toString().substring(0, 20), "display");
        root.update("update " + schema + ".option_groups set selection_type='MULTI',min_select=1,max_select=3,is_required=true where id=?", group);
        var data = stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body()).path("data");
        assertThat(data.path("allowedOptionItemIds").size()).isEqualTo(1);
        assertThat(data.at("/optionGroups/0/options").size()).isEqualTo(2);
        assertThat(data.at("/optionGroups/0/selectionType").asText()).isEqualTo("MULTI");
        assertThat(data.at("/optionGroups/0/minSelect").asInt()).isEqualTo(1);
        assertThat(data.at("/optionGroups/0/maxSelect").asInt()).isEqualTo(3);
        assertThat(data.at("/optionGroups/0/required").asBoolean()).isTrue();
        assertThat(ownerQuery(TENANT, "OPTION_ITEM", plain, gatewaySecret).statusCode()).isEqualTo(404);
        var topping = stored(ownerQuery(TENANT, "OPTION_ITEM", option, gatewaySecret).body()).path("data");
        assertThat(topping.path("productId").isNull()).isTrue();
        assertThat(topping.path("optionGroups").isEmpty()).isTrue();
        root.update("update " + schema + ".option_groups set is_active=false where id=?", group);
        assertThat(stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body())
                .at("/data/optionGroups").isEmpty()).isTrue();
        assertThat(stored(ownerQuery(TENANT, "OPTION_ITEM", option, gatewaySecret).body())
                .at("/data/active").asBoolean()).isFalse();
    }

    @Test
    void ownerQueryPreservesExistingStatusPredicateWithoutApprovingQuotePolicy() throws Exception {
        // Characterize this endpoint only: OUT_OF_STOCK != INACTIVE is existing legacy behavior.
        root.update("update " + schema + ".products set status='OUT_OF_STOCK' where id=?", product);
        assertThat(stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body())
                .at("/data/active").asBoolean()).isTrue();
        root.update("update " + schema + ".products set status='INACTIVE' where id=?", product);
        assertThat(stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body())
                .at("/data/active").asBoolean()).isFalse();
        root.update("update " + schema + ".products set status='ACTIVE' where id=?", product);
        root.update("update " + schema + ".product_variants set is_active=false where id=?", variant);
        assertThat(stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body())
                .at("/data/active").asBoolean()).isFalse();
    }

    @Test
    void ownerQueryRejectsForeignRelatedProductAndGroup() throws Exception {
        root.update("update " + schema + ".products set tenant_id=? where id=?", UUID.randomUUID(), product);
        assertThat(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).statusCode()).isEqualTo(404);
        root.update("update " + schema + ".products set tenant_id=? where id=?", TENANT, product);
        root.update("update " + schema + ".option_groups set tenant_id=? where id=?", UUID.randomUUID(), group);
        assertThat(stored(ownerQuery(TENANT, "PRODUCT_VARIANT", variant, gatewaySecret).body())
                .at("/data/optionGroups").isEmpty()).isTrue();
        assertThat(ownerQuery(TENANT, "OPTION_ITEM", option, gatewaySecret).statusCode()).isEqualTo(404);
    }

}
