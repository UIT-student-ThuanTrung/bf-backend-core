package com.bf.auth.service;

import com.bf.auth.dto.request.SupportAccessRequest;
import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.SupportAccessResponse;
import com.bf.auth.dto.response.TenantSupportAccessLogResponse;
import org.springframework.data.domain.Pageable;

import java.util.UUID;

public interface PlatformSupportAccessService {

    /**
     * Khởi tạo phiên truy cập hỗ trợ kỹ thuật tạm thời vào dữ liệu gian hàng (Delegated Support Access).
     * Bắt buộc có lý do, mã ticket, thời hạn (15-120 phút) và căn cứ Điều khoản Dịch vụ (ToS).
     */
    SupportAccessResponse grantSupportAccess(UUID tenantId, SupportAccessRequest request, UUID adminId, String ipAddress, String userAgent);

    /**
     * Thu hồi sớm phiên truy cập hỗ trợ kỹ thuật đang hoạt động.
     */
    void revokeSupportAccess(UUID sessionId, UUID adminId, String ipAddress, String userAgent);

    /**
     * Tra cứu lịch sử các phiên truy cập hỗ trợ của một gian hàng.
     */
    PageResponse<TenantSupportAccessLogResponse> getSupportSessions(UUID tenantId, Pageable pageable);
}
