package com.bf.catalog.dto.response;

import java.util.List;
import java.util.UUID;

public record OptionGroupDefinition(UUID optionGroupId, String selectionType, int minSelect,
        int maxSelect, boolean required, List<OptionDefinition> options) {}
