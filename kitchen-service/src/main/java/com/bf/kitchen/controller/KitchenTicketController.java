package com.bf.kitchen.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.kitchen.dto.request.OutOfStockRequest;
import com.bf.kitchen.dto.response.KitchenTicketDetailResponse;
import com.bf.kitchen.dto.response.OutOfStockResponse;
import com.bf.kitchen.dto.response.PrintTicketResponse;
import com.bf.kitchen.service.KitchenTicketService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/kitchen/tickets")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "KDS Kitchen Tickets", description = "APIs for Kitchen and Bar KDS ticket display, one-touch progress, printing, and out-of-stock marking (US-10, US-11, US-12, US-31)")
public class KitchenTicketController {

    private final KitchenTicketService ticketService;

    @Operation(summary = "Get KDS tickets", description = "Retrieves active or filtered kitchen tickets for KDS screen display.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER', 'WAITER')")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<KitchenTicketDetailResponse>>> getTickets(
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @RequestParam(value = "prepAreaId", required = false) UUID prepAreaId,
            @RequestParam(value = "status", required = false) String status) {
        List<KitchenTicketDetailResponse> response = ticketService.getTickets(branchId, prepAreaId, status);
        return ResponseEntity.ok(ApiResponse.success(response, "KDS tickets retrieved successfully"));
    }

    @Operation(summary = "Get ticket details", description = "Retrieves details of a specific kitchen ticket.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER', 'WAITER')")
    @GetMapping(value = "/{ticketId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenTicketDetailResponse>> getTicketById(
            @PathVariable("ticketId") UUID ticketId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        KitchenTicketDetailResponse response = ticketService.getTicketById(ticketId, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Kitchen ticket retrieved successfully"));
    }

    @Operation(summary = "Advance item progress (1-touch)", description = "Transitions an item on the ticket from QUEUED -> IN_PROGRESS -> DONE (US-11).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    @PostMapping(value = "/{ticketId}/items/{itemId}/progress", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenTicketDetailResponse>> advanceItemProgress(
            @PathVariable("ticketId") UUID ticketId,
            @PathVariable("itemId") UUID itemId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        KitchenTicketDetailResponse response = ticketService.advanceItemProgress(ticketId, itemId, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Item progress advanced successfully"));
    }

    @Operation(summary = "Complete ticket", description = "Marks all remaining items and the ticket as DONE (US-11).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    @PostMapping(value = "/{ticketId}/complete", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<KitchenTicketDetailResponse>> completeTicket(
            @PathVariable("ticketId") UUID ticketId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        KitchenTicketDetailResponse response = ticketService.completeTicket(ticketId, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Ticket marked as completed"));
    }

    @Operation(summary = "Print kitchen ticket slip", description = "Generates ESC/POS print commands and formatted slip for kitchen printer (US-31).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER')")
    @GetMapping(value = "/{ticketId}/print", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<PrintTicketResponse>> printTicket(
            @PathVariable("ticketId") UUID ticketId,
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @RequestParam(value = "reprint", required = false, defaultValue = "false") boolean reprint) {
        PrintTicketResponse response = ticketService.printTicket(ticketId, branchId, reprint);
        return ResponseEntity.ok(ApiResponse.success(response, "Print ticket slip generated"));
    }

    @Operation(summary = "Report out-of-stock product from KDS", description = "Barista/Chef marks a product out-of-stock for this branch (US-12).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    @PostMapping(value = "/out-of-stock", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<OutOfStockResponse>> reportOutOfStock(
            @Valid @RequestBody OutOfStockRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID userId) {
        OutOfStockResponse response = ticketService.reportOutOfStock(request, branchId, userId);
        return ResponseEntity.ok(ApiResponse.success(response, "Product marked as out of stock"));
    }

    @Operation(summary = "List out-of-stock products", description = "Gets all products temporarily out-of-stock for the branch (US-12).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER', 'WAITER')")
    @GetMapping(value = "/out-of-stock", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<OutOfStockResponse>>> getOutOfStockProducts(
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<OutOfStockResponse> response = ticketService.getOutOfStockProducts(branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Out-of-stock products retrieved"));
    }

    @Operation(summary = "Restore out-of-stock product", description = "Restores product availability for the branch (US-12).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    @DeleteMapping(value = "/out-of-stock/{productId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> restoreOutOfStock(
            @PathVariable("productId") UUID productId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        ticketService.restoreOutOfStock(productId, branchId);
        return ResponseEntity.ok(ApiResponse.success(null, "Product availability restored"));
    }
}
