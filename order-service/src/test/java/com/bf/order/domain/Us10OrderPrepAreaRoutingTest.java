package com.bf.order.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class Us10OrderPrepAreaRoutingTest {

    @Test
    @DisplayName("US-10: Order.send áp dụng kết quả định tuyến US-39 theo chi nhánh để tách Phở bò về Bếp và Trà sữa về Bar")
    void sendSplitsItemsIntoDistinctTicketsUsingResolvedBranchPrepAreas() {
        UUID tenantId = UUID.randomUUID();
        UUID branchId = UUID.randomUUID();
        UUID shiftId = UUID.randomUUID();
        UUID tableId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        Instant now = Instant.now();

        UUID defaultCatalogPrepArea = UUID.randomUUID();
        UUID kitchenPrepArea = UUID.randomUUID();
        UUID barPrepArea = UUID.randomUUID();

        Order order =
                new Order(
                        UUID.randomUUID(),
                        tenantId,
                        branchId,
                        new Order.OpenShift(shiftId, tenantId, branchId, "OPEN"),
                        tableId,
                        actorId,
                        now,
                        Order.Source.POS,
                        Order.Type.DINE_IN);

        UUID phoVariantId = UUID.randomUUID();
        UUID phoItemId = UUID.randomUUID();
        Order.Quote phoQuote =
                new Order.Quote(
                        phoVariantId,
                        new BigDecimal("55000"),
                        new BigDecimal("8"),
                        defaultCatalogPrepArea,
                        "v1",
                        now,
                        List.of(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "Phở bò",
                        "Tô lớn");

        UUID teaVariantId = UUID.randomUUID();
        UUID toppingId = UUID.randomUUID();
        UUID teaItemId = UUID.randomUUID();
        Order.Quote teaQuote =
                new Order.Quote(
                        teaVariantId,
                        new BigDecimal("35000"),
                        new BigDecimal("8"),
                        defaultCatalogPrepArea,
                        "v1",
                        now,
                        List.of(new Order.Option(toppingId, new BigDecimal("5000"), "Trân châu trắng", "Topping")),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "Trà sữa Tắc",
                        "Size L");

        order.add(new Order.Item(phoItemId, phoQuote, 1, "Không hành", Order.Progress.DRAFT, actorId, now));
        order.add(new Order.Item(teaItemId, teaQuote, 2, "50% đường, ít đá", Order.Progress.DRAFT, actorId, now));

        var refs =
                Map.of(
                        phoItemId,
                        new RecipeReferenceSet(
                                List.of(new RecipeReferenceSet.Reference(
                                        UUID.randomUUID(),
                                        RecipeReferenceSet.OwnerType.PRODUCT_VARIANT,
                                        phoVariantId,
                                        1))),
                        teaItemId,
                        new RecipeReferenceSet(
                                List.of(
                                        new RecipeReferenceSet.Reference(
                                                UUID.randomUUID(),
                                                RecipeReferenceSet.OwnerType.PRODUCT_VARIANT,
                                                teaVariantId,
                                                1),
                                        new RecipeReferenceSet.Reference(
                                                UUID.randomUUID(),
                                                RecipeReferenceSet.OwnerType.OPTION_ITEM,
                                                toppingId,
                                                1))));

        // Branch US-39 routing overrides catalog default prepAreaId: Pho -> Kitchen, Tea -> Bar
        Order.Batch batch =
                order.send(
                        UUID.randomUUID(),
                        Set.of(phoItemId, teaItemId),
                        Map.of(phoItemId, phoQuote, teaItemId, teaQuote),
                        refs,
                        Map.of(phoItemId, kitchenPrepArea, teaItemId, barPrepArea),
                        now);

        assertThat(batch.parts()).hasSize(2);
        var phoPart = batch.parts().stream().filter(p -> p.orderItemId().equals(phoItemId)).findFirst().orElseThrow();
        var teaPart = batch.parts().stream().filter(p -> p.orderItemId().equals(teaItemId)).findFirst().orElseThrow();

        assertThat(phoPart.prepAreaId()).isEqualTo(kitchenPrepArea);
        assertThat(teaPart.prepAreaId()).isEqualTo(barPrepArea);
        assertThat(phoPart.ticketId()).isNotEqualTo(teaPart.ticketId());
    }
}
