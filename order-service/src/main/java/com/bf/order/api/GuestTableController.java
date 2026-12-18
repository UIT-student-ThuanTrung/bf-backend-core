package com.bf.order.api;

import com.bf.common.dto.ApiResponse;
import com.bf.order.api.GuestTableApi.GuestInvitation;
import com.bf.order.api.GuestTableApi.GuestMenu;
import com.bf.order.api.GuestTableApi.GuestRequest;
import com.bf.order.api.GuestTableApi.GuestView;
import com.bf.order.service.GuestTableService;

import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
public class GuestTableController {
    private final GuestTableService service;

    public GuestTableController(GuestTableService service) {
        this.service = service;
    }

    @PostMapping("/api/v1/orders/guest-tables")
    public ResponseEntity<ApiResponse<GuestInvitation>> openGuestTable(@Valid @RequestBody GuestMenu menu) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(service.open(menu)));
    }

    @PostMapping("/api/v1/orders/guest-entry")
    public ResponseEntity<ApiResponse<GuestView>> guestEntry(@Valid @RequestBody GuestRequest input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(service.visit(input)));
    }

    @PostMapping("/api/v1/orders/guest-tables/{id}/accept")
    public ResponseEntity<ApiResponse<GuestView>> acceptGuestTable(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(service.accept(id)));
    }
}
