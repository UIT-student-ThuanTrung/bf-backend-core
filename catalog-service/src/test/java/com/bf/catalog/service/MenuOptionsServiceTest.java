package com.bf.catalog.service;

import com.bf.catalog.service.MenuOptionsService.Definition;
import com.bf.catalog.service.MenuOptionsService.Item;
import com.bf.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MenuOptionsServiceTest {
    private final Item milk = new Item(null, "Sữa", 5000L, true);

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

    private void invalid(Definition group) {
        assertThrows(BadRequestException.class, () -> MenuOptionsService.validate(group));
    }
}
