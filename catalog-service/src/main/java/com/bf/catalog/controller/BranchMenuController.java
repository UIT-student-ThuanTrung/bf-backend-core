package com.bf.catalog.controller;

import com.bf.catalog.service.BranchMenuService;
import com.bf.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/products")
@PreAuthorize("hasRole('OWNER')")
public class BranchMenuController {
    private final BranchMenuService branchMenu;

    @GetMapping("/branch-menu")
    public ApiResponse<BranchMenuService.Menu> getBranchMenu() {
        return ApiResponse.success(branchMenu.menu());
    }

    @PutMapping("/{productId}/branch-menu")
    public ApiResponse<BranchMenuService.Item> setBranchMenu(@PathVariable UUID productId,
                                                           @Valid @RequestBody BranchMenuService.Update request) {
        return ApiResponse.success(branchMenu.set(productId, request));
    }

    @DeleteMapping("/{productId}/branch-menu")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetBranchMenu(@PathVariable UUID productId) {
        branchMenu.set(productId, new BranchMenuService.Update(null, null));
    }
}
