package com.bf.catalog.service;

import com.bf.catalog.service.MenuOptionsService.Definition;
import com.bf.catalog.service.MenuOptionsService.Item;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MenuOptionsServiceTest {
    private final Item milk = new Item(null, "Sữa", 5000L, true);

    @AfterEach
    void clearTenant() {
        TenantContextHolder.clear();
    }

    @Test
    void singleAndOptionalAllowed() {
        assertDoesNotThrow(() -> MenuOptionsService.validate(new Definition("Thêm", 1, 1, List.of(milk))));
        assertDoesNotThrow(() -> MenuOptionsService.validate(new Definition("Thêm", 0, 1, List.of(milk))));
    }

    @Test
    void rejectsNegativeOrImpossibleLimits() {
        invalid(new Definition("Thêm", -1, 1, List.of(milk)));
        invalid(new Definition("Thêm", 0, 2, List.of(milk)));
        invalid(new Definition("Thêm", 0, 0, List.of()));
        invalid(new Definition("Thêm", 0, 1, List.of(new Item(null, "Đá", -1L, false))));
    }

    @Test
    void rejectsDuplicateNames() {
        invalid(new Definition("Thêm", 0, 2, List.of(milk, new Item(null, " sữa ", 0L, true))));
    }

    @Test
    void softDeletesRemovedSavedItemsOnSave() {
        UUID tenantId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        UUID keptId = UUID.randomUUID();
        UUID removedId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.update(contains("UPDATE option_groups SET group_name"), any(Object[].class))).thenReturn(1);
        when(db.queryForList(contains("SELECT id FROM option_items"), eq(UUID.class), eq(tenantId), eq(groupId)))
                .thenReturn(List.of(keptId, removedId));
        when(db.update(contains("UPDATE option_items SET item_name"), any(Object[].class))).thenReturn(1);
        when(db.update(contains("UPDATE option_items SET is_active=false"), any(Object[].class))).thenReturn(1);

        MenuOptionsService service = new MenuOptionsService(db);
        Item kept = new Item(keptId, "Ít đá", 0L, false);
        service.save(groupId, new Definition("Lượng đá", 0, 1, List.of(kept)));

        verify(db).update(
                contains("UPDATE option_items SET is_active=false"),
                eq(tenantId),
                eq(groupId),
                eq(removedId));
    }

    @Test
    void deactivateGroupMarksGroupAndItemsInactive() {
        UUID tenantId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.update(contains("UPDATE option_groups SET is_active=false"), eq(tenantId), eq(groupId)))
                .thenReturn(1);

        MenuOptionsService service = new MenuOptionsService(db);
        service.deactivateGroup(groupId);

        verify(db).update(contains("UPDATE option_groups SET is_active=false"), eq(tenantId), eq(groupId));
        verify(db).update(contains("UPDATE option_items SET is_active=false"), eq(tenantId), eq(groupId));
    }

    @Test
    void deactivateMissingGroupThrowsNotFound() {
        UUID tenantId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.update(anyString(), eq(tenantId), eq(groupId))).thenReturn(0);

        MenuOptionsService service = new MenuOptionsService(db);
        assertThrows(ResourceNotFoundException.class, () -> service.deactivateGroup(groupId));
    }

    private void invalid(Definition group) {
        assertThrows(BadRequestException.class, () -> MenuOptionsService.validate(group));
    }
}
