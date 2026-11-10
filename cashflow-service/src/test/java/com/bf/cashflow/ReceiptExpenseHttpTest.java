package com.bf.cashflow;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ReceiptExpenseHttpTest {
    String input="{\"schemaVersion\":1,\"eventId\":\"11111111-1111-4111-8111-111111111111\",\"tenantId\":\"22222222-2222-4222-8222-222222222222\",\"branchId\":\"33333333-3333-4333-8333-333333333333\",\"receiptId\":\"44444444-4444-4444-8444-444444444444\",\"fund\":\"CASH\",\"amount\":100}";
    @Test void rejectsMissingIdentityAndZeroAmount()throws Exception{
        var service=mock(ReceiptExpenseService.class);var mvc=MockMvcBuilders.standaloneSetup(new ReceiptExpenseController(service,"test-only-cashflow")).build();
        mvc.perform(post("/internal/receipt-expenses").contentType("application/json").content(input)).andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/receipt-expenses").header("X-Inventory-Secret","test-only-cashflow").contentType("application/json").content(input.replace("\"amount\":100","\"amount\":0"))).andExpect(status().isBadRequest());verifyNoInteractions(service);
    }
    @Test void authenticatedValidExpenseIsAcknowledgedOnlyAfterServiceReturns()throws Exception{
        var service=mock(ReceiptExpenseService.class);var mvc=MockMvcBuilders.standaloneSetup(new ReceiptExpenseController(service,"test-only-cashflow")).build();
        mvc.perform(post("/internal/receipt-expenses").header("X-Inventory-Secret","test-only-cashflow").contentType("application/json").content(input)).andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));verify(service).receive(any());
    }
}
