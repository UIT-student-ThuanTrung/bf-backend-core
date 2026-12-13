package com.bf.catalog.dto.response;

import java.util.UUID;

public record OptionDefinition(
        UUID optionItemId, boolean topping, String itemCode, String itemName) {
    public OptionDefinition(UUID optionItemId, boolean topping) {
        this(optionItemId, topping, null, null);
    }
}
