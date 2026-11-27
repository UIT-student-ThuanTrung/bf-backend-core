package com.bf.common.security;

import com.bf.common.exception.BadRequestException;
import com.bf.common.multitenancy.TenantContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

/**
 * Tiện ích bảo mật và phân giải Branch ID dùng chung cho các microservices cấp chi nhánh
 * (Branch-level services như table-service, kitchen-service, order-service, inventory-service).
 * <p>
 * Ngăn chặn tuyệt đối lỗ hổng truy cập chéo chi nhánh trái phép (Cross-Branch IDOR Vulnerability):
 * - Nếu người dùng mang vai trò quản trị chuỗi (ROLE_OWNER, ROLE_SUPER_ADMIN, ROLE_ADMIN, hoặc System Scope):
 *   Được phép truyền branchId tùy ý để quản lý dữ liệu chi nhánh đó.
 * - Nếu người dùng là nhân viên chi nhánh (CASHIER, STAFF, KITCHEN,...):
 *   Bắt buộc chỉ được thao tác trên branchId được định danh trong token/context.
 *   Nếu truyền branchId khác lên -> Ném AccessDeniedException (403 Forbidden).
 */
public final class BranchSecurityResolver {

    private static final Logger log = LoggerFactory.getLogger(BranchSecurityResolver.class);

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

        // 2. Kiểm tra vai trò quản trị chuỗi
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isTenantAdmin = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_OWNER")
                        || a.getAuthority().equals("ROLE_SUPER_ADMIN")
                        || a.getAuthority().equals("ROLE_ADMIN")
                        || a.getAuthority().equals("OWNER")
                        || a.getAuthority().equals("SUPER_ADMIN")
                        || a.getAuthority().equals("ADMIN"));

        // 3. Nếu là nhân viên chi nhánh (CASHIER, STAFF, KITCHEN,...):
        // Bắt buộc phải có branchId trong context và cấm tuyệt đối thao tác chéo chi nhánh
        if (auth != null && !isTenantAdmin) {
            if (contextBranchId == null) {
                log.warn("[SECURITY VIOLATION] Staff user without assigned branch attempted access!");
                throw new AccessDeniedException("Access denied: Staff user is not assigned to any branch");
            }
            if (paramBranchId != null && !paramBranchId.equals(contextBranchId)) {
                log.warn("[SECURITY VIOLATION] Unauthorized cross-branch access attempt! User branch: {}, Requested branch: {}",
                        contextBranchId, paramBranchId);
                throw new AccessDeniedException("Access denied: You do not have permission to access data from another branch");
            }
            return contextBranchId;
        }

        // 4. Đối với quản trị chuỗi hoặc contextBranchId chưa gán (ví dụ test / internal gọi có secret)
        if (paramBranchId != null) {
            return paramBranchId;
        }
        if (contextBranchId != null) {
            return contextBranchId;
        }
        throw new BadRequestException("Missing branch information (branchId or X-Branch-Id header)");
    }
}
