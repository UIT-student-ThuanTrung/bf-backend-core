package com.bf.catalog.dto.response;

import java.util.List;
import java.util.UUID;

public record OptionGroupDefinition(
        UUID optionGroupId,
        String selectionType,
        int minSelect,
        int maxSelect,
        boolean required,
        List<OptionDefinition> options,
        String groupCode,
        String groupName) {
    public OptionGroupDefinition(
            UUID optionGroupId,
            String selectionType,
            int minSelect,
            int maxSelect,
            boolean required,
            List<OptionDefinition> options) {
        this(optionGroupId, selectionType, minSelect, maxSelect, required, options, null, null);
    }
}
