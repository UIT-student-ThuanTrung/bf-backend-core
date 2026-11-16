package com.bf.order.api;

import com.bf.common.dto.ApiResponse;
import com.bf.order.service.OrderContactService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/orders/{orderId}/contact")
public class OrderContactController {
    private final OrderContactService service;
    public OrderContactController(OrderContactService service){this.service=service;}
    @GetMapping
    @io.swagger.v3.oas.annotations.Operation(operationId="getOrderContact")
    public ResponseEntity<ApiResponse<OrderContactService.Contact>> get(@PathVariable UUID orderId){
        var read=service.get(orderId);return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .eTag(OrderController.etag(read.version())).body(ApiResponse.success(read.contact()));
    }
    @PutMapping @ResponseStatus(HttpStatus.NO_CONTENT)
    @io.swagger.v3.oas.annotations.Operation(operationId="putOrderContact")
    public ResponseEntity<Void> put(@PathVariable UUID orderId,@RequestHeader(value="If-Match",required=false) String version,
                                   @Valid @RequestBody OrderContactService.Input input){
        int next=service.put(orderId,OrderController.version(version),input);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).eTag(OrderController.etag(next)).build();
    }
    @DeleteMapping @ResponseStatus(HttpStatus.NO_CONTENT)
    @io.swagger.v3.oas.annotations.Operation(operationId="deleteOrderContact")
    public ResponseEntity<Void> remove(@PathVariable UUID orderId,@RequestHeader(value="If-Match",required=false) String version){
        int next=service.remove(orderId,OrderController.version(version));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).eTag(OrderController.etag(next)).build();
    }
}
