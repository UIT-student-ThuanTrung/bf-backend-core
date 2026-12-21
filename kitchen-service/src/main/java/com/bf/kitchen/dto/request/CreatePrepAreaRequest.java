package com.bf.kitchen.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreatePrepAreaRequest(
        @Size(max = 30, message = "Area code must not exceed 30 characters")
        String areaCode,

        @NotBlank(message = "Area name must not be blank")
        @Size(max = 100, message = "Area name must not exceed 100 characters")
        String areaName,

        @Size(max = 60, message = "Printer name must not exceed 60 characters")
        String printerName,

        @Size(max = 45, message = "Printer IP must not exceed 45 characters")
        String printerIp,

        Integer printerPort,

        UUID kdsDeviceId,

        Boolean isDefault,

        Integer sortOrder,

        UUID printerId,

        String serviceMode
) {
    public CreatePrepAreaRequest(String areaCode, String areaName, String printerName, String printerIp,
                                 Integer printerPort, UUID kdsDeviceId, Boolean isDefault, Integer sortOrder, UUID printerId) {
        this(areaCode, areaName, printerName, printerIp, printerPort, kdsDeviceId, isDefault, sortOrder,
                printerId, null);
    }

    public CreatePrepAreaRequest(String areaCode, String areaName, String printerName, String printerIp,
                                 Integer printerPort, UUID kdsDeviceId, Boolean isDefault, Integer sortOrder) {
        this(areaCode, areaName, printerName, printerIp, printerPort, kdsDeviceId, isDefault, sortOrder, null);
    }
}
