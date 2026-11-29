package com.bf.ai.service.impl;

import com.bf.ai.dto.response.BillOcrResponse;
import com.bf.ai.mapper.BillOcrMapper;
import com.bf.ai.ocr.BillOcrPocService;
import com.bf.ai.ocr.OcrException;
import com.bf.ai.service.BillOcrService;
import com.bf.common.multitenancy.TenantContextHolder;
import java.io.IOException;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class BillOcrServiceImpl implements BillOcrService {

    private final BillOcrPocService pipeline;
    private final BillOcrMapper mapper;

    public BillOcrServiceImpl(BillOcrPocService pipeline, BillOcrMapper mapper) {
        this.pipeline = pipeline;
        this.mapper = mapper;
    }

    @Override
    public BillOcrResponse extract(Jwt jwt, MultipartFile file) {
        UUID tenantId = requireTenantId(jwt);
        return TenantContextHolder.executeForTenant(tenantId, () -> {
            try {
                return mapper.toResponse(pipeline.extractBill(file.getBytes(), null));
            } catch (IOException ex) {
                throw new OcrException(400, "Failed to read uploaded bill image", ex);
            }
        });
    }

    private static UUID requireTenantId(Jwt jwt) {
        Object claim = jwt.getClaims().get("tenant_id");
        if (claim instanceof String value) {
            try {
                UUID tenantId = UUID.fromString(value);
                if (tenantId.toString().equalsIgnoreCase(value)) {
                    return tenantId;
                }
            } catch (IllegalArgumentException ex) {
                throw new OcrException(403, "A valid tenant is required", ex);
            }
        }
        throw new OcrException(403, "A valid tenant is required");
    }
}
