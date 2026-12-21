package com.bf.kitchen.dto.request;

import jakarta.validation.constraints.Size;

import java.util.UUID;

public record UpdatePrepAreaRequest(
        @Size(max = 30, message = "Area code must not exceed 30 characters")
        String areaCode,

        @Size(max = 100, message = "Area name must not exceed 100 characters")
        String areaName,

        @Size(max = 60, message = "Printer name must not exceed 60 characters")
        String printerName,

        @Size(max = 45, message = "Printer IP must not exceed 45 characters")
        String printerIp,

        Integer printerPort,

        UUID kdsDeviceId,

        Boolean isDefault,

        Boolean isActive,

        Integer sortOrder,

        UUID printerId,

        Boolean clearPrinter,

        String serviceMode
) {
    public UpdatePrepAreaRequest(String areaCode, String areaName, String printerName, String printerIp,
                                 Integer printerPort, UUID kdsDeviceId, Boolean isDefault, Boolean isActive,
                                 Integer sortOrder, UUID printerId, Boolean clearPrinter) {
        this(areaCode, areaName, printerName, printerIp, printerPort, kdsDeviceId, isDefault, isActive, sortOrder,
                printerId, clearPrinter, null);
    }

    public UpdatePrepAreaRequest(String areaCode, String areaName, String printerName, String printerIp,
                                 Integer printerPort, UUID kdsDeviceId, Boolean isDefault, Boolean isActive,
                                 Integer sortOrder) {
        this(areaCode, areaName, printerName, printerIp, printerPort, kdsDeviceId, isDefault, isActive,
                sortOrder, null, null);
    }
}
