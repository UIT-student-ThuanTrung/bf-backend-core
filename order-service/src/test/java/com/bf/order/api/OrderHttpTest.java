package com.bf.order.api;

import com.bf.order.OrderServiceApplication;
import com.bf.order.api.OrderApi.Create;
import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.api.OrderApi.Result;
import com.bf.order.api.OrderApi.Send;
import com.bf.order.api.OrderApi.View;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.VatCalculator;
import com.bf.order.domain.Order;
import com.bf.order.persistence.OrderDatabaseRoleGuard;
import com.bf.order.persistence.OrderSchemaGuard;
import com.bf.order.service.OrderService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes=OrderServiceApplication.class, properties={
    "order.gateway-secret=qa-order-http", "spring.flyway.enabled=false",
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/order_us19_test",
    "spring.datasource.username=unused", "spring.datasource.password=unused"
})
class OrderHttpTest {
    @Autowired WebApplicationContext context;
    @Autowired JsonMapper json;
    @MockitoBean OrderService service;
    @MockitoBean com.bf.order.print.ReceiptPrintService printService;
    @MockitoBean OrderDatabaseRoleGuard guard;
    @MockitoBean OrderSchemaGuard schemaGuard;
    MockMvc mvc;
    final UUID id=UUID.randomUUID(), tenant=UUID.randomUUID(), branch=UUID.randomUUID(), user=UUID.randomUUID();
    @BeforeEach void setup() { mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build(); }
    MockHttpServletRequestBuilder trusted(MockHttpServletRequestBuilder request, String role) {
        return request.header("X-Internal-Secret","qa-order-http").header("X-Tenant-Id",tenant)
                .header("X-Branch-Id",branch).header("X-User-Id",user).header("X-User-Role",role);
    }
    View view() { return new View(id,tenant,branch,UUID.randomUUID(),UUID.randomUUID(),Order.Source.POS,Order.Status.DRAFT,
            true,2,user,Instant.parse("2026-11-16T00:00:00Z"),List.of(),List.of(),VatCalculator.calculate(List.of())); }
    @Test void createAndGetReturnVersionedScopeAndWaiterCanCreate() throws Exception {
        var input=new Create(id,UUID.randomUUID(),UUID.randomUUID(),Order.Source.WAITER_TABLET);
        when(service.create("create",input)).thenReturn(new Result(view(),null));
        mvc.perform(trusted(post("/api/v1/orders"),"WAITER").header("Idempotency-Key","create")
                .contentType("application/json").content(json.writeValueAsString(input)))
                .andExpect(status().isCreated()).andExpect(header().string("ETag","\"2\""))
                .andExpect(jsonPath("$.data.order.tenantId").value(tenant.toString()));
        when(service.get(id)).thenReturn(view());
        mvc.perform(trusted(get("/api/v1/orders/"+id),"CASHIER"))
                .andExpect(status().isOk()).andExpect(header().string("ETag","\"2\""));
    }
    @Test void sendReturnsPendingOperationRatherThanClaimingKitchenReceivedIt() throws Exception {
        UUID operation=UUID.randomUUID(); var input=new Send(List.of(UUID.randomUUID()));
        when(service.send(id,2,"send",input)).thenReturn(new Result(view(),operation));
        mvc.perform(trusted(post("/api/v1/orders/"+id+"/send-to-kitchen"),"WAITER")
                .header("If-Match","\"2\"").header("Idempotency-Key","send")
                .contentType("application/json").content(json.writeValueAsString(input)))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.operationId").value(operation.toString()));
    }
    @Test void missingOrWeakEtagAndUnknownFinancialFieldsAreRejected() throws Exception {
        String body=json.writeValueAsString(new ItemInput(UUID.randomUUID(),1,List.of(),null));
        mvc.perform(trusted(post("/api/v1/orders/"+id+"/items"),"CASHIER").header("Idempotency-Key","add")
                .contentType("application/json").content(body)).andExpect(status().is(428));
        mvc.perform(trusted(post("/api/v1/orders/"+id+"/items"),"CASHIER").header("Idempotency-Key","add")
                .header("If-Match","W/\"2\"").contentType("application/json").content(body)).andExpect(status().isBadRequest());
        mvc.perform(trusted(post("/api/v1/orders/"+id+"/items"),"CASHIER").header("Idempotency-Key","add")
                .header("If-Match","\"2\"").contentType("application/json").content(body.substring(0,body.length()-1)+",\"unitPrice\":1}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Test void rejectsInvalidQuantityAndOverlongNote() throws Exception {
        for (var input:List.of(new ItemInput(UUID.randomUUID(),0,List.of(),null),new ItemInput(UUID.randomUUID(),1,List.of(),"x".repeat(201))))
            mvc.perform(trusted(post("/api/v1/orders/"+id+"/items"),"CASHIER").header("Idempotency-Key","add")
                    .header("If-Match","\"2\"").contentType("application/json").content(json.writeValueAsString(input)))
                    .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Test void missingResourceDependencyAndConflictUseStableErrorCodes() throws Exception {
        for (var failure:List.of(new OrderFailure(404,"RESOURCE_NOT_FOUND"),new OrderFailure(503,"DEPENDENCY_NOT_CONFIGURED"),
                new OrderFailure(409,"PRICE_CONFIRMATION_REQUIRED"))) {
            doThrow(failure).when(service).get(id);
            mvc.perform(trusted(get("/api/v1/orders/"+id),"WAITER")).andExpect(status().is(failure.status()))
                    .andExpect(jsonPath("$.errors.errorCode").value(failure.code()));
        }
    }
    @Test void frameworkValidationFailuresKeepStableOrderErrorCode() throws Exception {
        var requests=List.of(
                post("/api/v1/orders").contentType("application/json").content("{}"),
                post("/api/v1/orders").header("Idempotency-Key","malformed").contentType("application/json").content("{"),
                get("/api/v1/orders/not-a-uuid"),
                post("/api/v1/orders/"+id+"/items").header("Idempotency-Key","invalid")
                        .header("If-Match","\"2\"").contentType("application/json")
                        .content(json.writeValueAsString(new ItemInput(UUID.randomUUID(),0,List.of(),null))));
        for (var request:requests) mvc.perform(trusted(request,"CASHIER"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errors.errorCode").value("INVALID_REQUEST"));
        verifyNoInteractions(service);
    }
    @Test void databaseFailuresKeep503WithoutExposingDriverDetails() throws Exception {
        for (var failure:List.of(new org.springframework.dao.DataIntegrityViolationException("private SQL detail"),
                new org.springframework.dao.DataAccessResourceFailureException("private connection detail"))) {
            doThrow(failure).when(service).get(id);
            mvc.perform(trusted(get("/api/v1/orders/"+id),"CASHIER"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.message").value("Order persistence unavailable"))
                    .andExpect(jsonPath("$.errors.errorCode").value("PERSISTENCE_UNAVAILABLE"));
        }
    }
    @Test void waiterCannotInvokePaymentOrInternalKitchenAndUnauthenticatedCannotRead() throws Exception {
        mvc.perform(get("/api/v1/orders/"+id)).andExpect(status().isUnauthorized());
        mvc.perform(trusted(post("/internal/orders/"+id+"/paid"),"WAITER")).andExpect(status().isForbidden());
        mvc.perform(trusted(post("/api/v1/orders/"+id+"/pay"),"WAITER")).andExpect(status().isForbidden());
        mvc.perform(trusted(get("/api/v1/orders/"+id),"KITCHEN")).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }
    @Test void existingControlledReleaseKeepsVersionReplayHeadersAndCurrentCallerPolicy() throws Exception {
        when(service.releaseTable(id, 2, "release")).thenReturn(new Result(view(), null));
        mvc.perform(trusted(post("/api/v1/orders/" + id + "/release-table"), "WAITER")
                        .header("If-Match", "\"2\"").header("Idempotency-Key", "release"))
                .andExpect(status().isOk()).andExpect(header().string("ETag", "\"2\""));
        verify(service).releaseTable(id, 2, "release");
        mvc.perform(post("/api/v1/orders/" + id + "/release-table")
                        .header("If-Match", "\"2\"").header("Idempotency-Key", "anonymous"))
                .andExpect(status().isUnauthorized());
        mvc.perform(trusted(post("/api/v1/orders/" + id + "/release-table"), "KITCHEN")
                        .header("If-Match", "\"2\"").header("Idempotency-Key", "denied"))
                .andExpect(status().isForbidden());
        verifyNoMoreInteractions(service);
    }
    @Test void exportsActualRuntimeOrderOpenApi() throws Exception {
        var response=mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse();
        var doc=json.readTree(response.getContentAsString());
        assertThat(doc.at("/paths/~1api~1v1~1orders/post").isMissingNode()).isFalse();
        assertThat(doc.at("/paths/~1api~1v1~1orders~1{orderId}~1send-to-kitchen/post").isMissingNode()).isFalse();
        assertThat(doc.at("/paths/~1api~1v1~1orders~1{orderId}~1contact/get/operationId").asText()).isEqualTo("getOrderContact");
        assertThat(doc.at("/paths/~1api~1v1~1orders~1{orderId}~1contact/put/responses/204").isMissingNode()).isFalse();
        assertThat(doc.at("/components/schemas/Create/oneOf").size()).isEqualTo(2);
        assertThat(doc.at("/components/schemas/View/properties/tableId/type").toString()).contains("null");
        assertThat(doc.at("/components/schemas/View/properties").properties()).noneMatch(e->e.getKey().equals("phone")||e.getKey().equals("name"));
        assertThat(doc.path("paths").properties()).noneMatch(e -> e.getKey().startsWith("/internal"));
        String output=System.getProperty("order.openapi.output");
        if(output!=null) Files.writeString(Path.of(output),response.getContentAsString());
    }
}
