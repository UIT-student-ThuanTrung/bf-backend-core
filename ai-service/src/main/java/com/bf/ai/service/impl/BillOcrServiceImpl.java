package com.bf.ai.service.impl;

import com.bf.ai.dto.request.BillOcrReviewRequest;
import com.bf.ai.dto.response.BillOcrResponse;
import com.bf.ai.exception.OcrRolloutException;
import com.bf.ai.mapper.BillOcrMapper;
import com.bf.ai.ocr.BillOcrPocService;
import com.bf.ai.ocr.OcrException;
import com.bf.ai.service.BillOcrService;
import com.bf.common.multitenancy.TenantContextHolder;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
@Slf4j
public class BillOcrServiceImpl implements BillOcrService {

    private final BillOcrPocService pipeline;
    private final BillOcrMapper mapper;
    private final OcrRolloutPolicy rollout;

    public BillOcrServiceImpl(BillOcrPocService pipeline, BillOcrMapper mapper, OcrRolloutPolicy rollout) {
        this.pipeline = pipeline;
        this.mapper = mapper;
        this.rollout = rollout;
    }

    @Override
    public BillOcrResponse extract(Jwt jwt, MultipartFile file) {
        UUID tenantId = requireTenantId(jwt);
        return TenantContextHolder.executeForTenant(tenantId, () -> {
            rollout.admit(tenantId);
            long start = System.nanoTime();
            int status = 500;
            try {
                var response = mapper.toResponse(pipeline.extractBill(file.getBytes(), null));
                status = 200;
                return response;
            } catch (IOException ex) {
                status = 400;
                throw new OcrException(400, "Failed to read uploaded bill image", ex);
            } catch (OcrException ex) {
                status = ex.status();
                throw ex;
            } finally {
                log.info("event=bill_ocr tenant={} status={} duration_ms={}", tenantId, status,
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            }
        });
    }

    @Override
    public void recordReview(Jwt jwt, BillOcrReviewRequest request) {
        UUID tenantId = requireTenantId(jwt);
        TenantContextHolder.executeForTenant(tenantId, () -> {
            rollout.requireEnabled(tenantId);
            if (request.correctedFields() > request.reviewedFields()) {
                throw new OcrRolloutException(400, "OCR_INVALID_REVIEW", "Corrected fields cannot exceed reviewed fields");
            }
            log.info("event=bill_ocr_draft tenant={} reviewed_fields={} corrected_fields={}",
                    tenantId, request.reviewedFields(), request.correctedFields());
            return null;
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
