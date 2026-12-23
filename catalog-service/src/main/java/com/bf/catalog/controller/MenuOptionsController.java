package com.bf.catalog.controller;

import com.bf.catalog.service.MenuOptionsService;
import com.bf.catalog.service.MenuOptionsService.Assignment;
import com.bf.catalog.service.MenuOptionsService.Definition;
import com.bf.catalog.service.MenuOptionsService.Group;
import com.bf.common.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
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
@RequestMapping("/api/v1/products")
@PreAuthorize("hasAnyRole('OWNER','MANAGER')")
@RequiredArgsConstructor
public class MenuOptionsController {
    private final MenuOptionsService service;

    @GetMapping("/option-groups")
    public ApiResponse<List<Group>> groups() {
        return ApiResponse.success(service.list());
    }

    @PostMapping("/option-groups")
    public ApiResponse<UUID> create(@RequestBody Definition input) {
        return ApiResponse.success(service.save(null, input));
    }

    @PutMapping("/option-groups/{groupId}")
    public ApiResponse<UUID> edit(@PathVariable UUID groupId, @RequestBody Definition input) {
        return ApiResponse.success(service.save(groupId, input));
    }

    @DeleteMapping("/option-groups/{groupId}")
    public ApiResponse<Void> delete(@PathVariable UUID groupId) {
        service.deactivateGroup(groupId);
        return ApiResponse.success(null, "Đã ẩn nhóm tùy chọn.");
    }

    @PutMapping("/{productId}/option-groups")
    public ApiResponse<UUID> assign(@PathVariable UUID productId, @RequestBody Assignment input) {
        return ApiResponse.success(service.assign(productId, input));
    }
}
