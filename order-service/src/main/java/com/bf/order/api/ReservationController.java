package com.bf.order.api;

import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import com.bf.order.service.TableReservations;
import com.bf.order.service.TableReservations.HeldTable;
import com.bf.order.service.TableReservations.ReservationDetail;
import com.bf.order.service.TableReservations.ReservationWindow;
import com.bf.order.service.TableReservations.ReserveTable;

import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders/reservations")
public record ReservationController(TableReservations service) {
    private static <T> ResponseEntity<ApiResponse<T>> response(T value) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(value));
    }

    @PutMapping("/window")
    public ResponseEntity<ApiResponse<ReservationWindow>> configureReservationWindow(
            @Valid @RequestBody ReservationWindow input) {
        return response(service.configure(input));
    }

    @GetMapping("/window")
    public ResponseEntity<ApiResponse<ReservationWindow>> reservationWindow() {
        return response(service.settings());
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<HeldTable>>> heldTables() {
        return response(service.list());
    }

    @PostMapping
    public ResponseEntity<ApiResponse<HeldTable>> reserveTable(
            @Valid @RequestBody ReserveTable input) {
        return response(service.reserve(input));
    }

    @GetMapping("/{reservationId}")
    public ResponseEntity<ApiResponse<ReservationDetail>> reservationDetail(
            @PathVariable UUID reservationId) {
        return response(service.detail(reservationId));
    }

    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Reservation cancelled"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Reservation not visible"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Reservation not active")
    })
    @DeleteMapping("/{reservationId}")
    public ResponseEntity<ApiResponse<Boolean>> cancelReservation(
            @PathVariable UUID reservationId) {
        service.cancel(reservationId);
        return response(true);
    }
}
