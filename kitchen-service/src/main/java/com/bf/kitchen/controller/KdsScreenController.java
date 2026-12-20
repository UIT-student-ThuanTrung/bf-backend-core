package com.bf.kitchen.controller;

import com.bf.kitchen.dto.request.RegisterScreen;
import com.bf.kitchen.dto.response.KdsScreen;
import com.bf.kitchen.service.KdsScreenService;
import com.bf.common.dto.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/kitchen/kds-screens")
@PreAuthorize("hasAnyRole('OWNER','MANAGER')")
public class KdsScreenController {
    private final KdsScreenService screens;

    public KdsScreenController(KdsScreenService screens) {
        this.screens = screens;
    }

    @GetMapping
    public ApiResponse<List<KdsScreen>> listKdsScreens() {
        return ApiResponse.success(screens.listKdsScreens(), "KDS screens");
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<ApiResponse<KdsScreen>> registerKdsScreen(@RequestBody RegisterScreen input) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(screens.registerKdsScreen(input), "Screen registered"));
    }
}
