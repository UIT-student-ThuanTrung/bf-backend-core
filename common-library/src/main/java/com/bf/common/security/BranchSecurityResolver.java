package com.bf.common.security;

import com.bf.common.exception.BadRequestException;
import com.bf.common.multitenancy.TenantContextHolder;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

/**
 * Resolves the branch established by the caller's verified user/service boundary.
 * Request parameters and role strings cannot create or expand that authority.
 * Programmatic system scope remains explicit server-only scoped execution.
 */
public final class BranchSecurityResolver {

    private BranchSecurityResolver() {}

    /**
     * Phân giải Branch ID hợp lệ đồng thời thực thi kiểm tra bảo mật phân quyền chi nhánh.
     *
     * @param paramBranchId branchId truyền qua request param / body / path (có thể null)
     * @return branchId có hiệu lực và được phép truy cập
     * @throws AccessDeniedException nếu người dùng không có quyền truy cập chi nhánh được yêu cầu
     * @throws BadRequestException   nếu không tìm thấy thông tin chi nhánh ở cả param lẫn context
     */
    public static UUID resolveBranchId(UUID paramBranchId) {
        UUID contextBranchId = TenantContextHolder.getBranchId();

        // 1. Kiểm tra System Scope (xử lý nội bộ nền hoặc bypass)
        if (TenantContextHolder.isSystemScope()) {
            if (paramBranchId != null) {
                return paramBranchId;
            }
            if (contextBranchId != null) {
                return contextBranchId;
            }
            throw new BadRequestException("Missing branch information (branchId or X-Branch-Id header)");
        }

        if (TenantContextHolder.getTenantId() == null && (contextBranchId != null || paramBranchId != null)) {
            throw new AccessDeniedException("Access denied: Verified tenant authority is required");
        }
        // A role name is not target-branch entitlement. Only the server-established branch is usable.
        if (contextBranchId == null) {
            if (paramBranchId != null) {
                throw new AccessDeniedException("Access denied: Verified branch authority is required");
            }
        } else {
            if (paramBranchId != null && !paramBranchId.equals(contextBranchId)) {
                throw new AccessDeniedException("Access denied: You do not have permission to access data from another branch");
            }
            return contextBranchId;
        }
        throw new BadRequestException("Missing branch information (branchId or X-Branch-Id header)");
    }
}
