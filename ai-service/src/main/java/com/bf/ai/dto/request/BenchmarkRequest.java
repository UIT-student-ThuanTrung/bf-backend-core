package com.bf.ai.dto.request;

import jakarta.validation.constraints.NotBlank;

public record BenchmarkRequest(
        @NotBlank String folderPath,
        String model,
        Boolean includeDetails,
        String reportOutputDir
) {}
