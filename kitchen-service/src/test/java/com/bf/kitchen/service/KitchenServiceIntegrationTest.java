package com.bf.kitchen.service;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.dto.request.AssignMappingRequest;
import com.bf.kitchen.dto.request.AssignStaffRequest;
import com.bf.kitchen.dto.request.CreatePrepAreaRequest;
import com.bf.kitchen.dto.request.UpdatePrepAreaRequest;
import com.bf.kitchen.dto.response.PrepAreaMappingResponse;
import com.bf.kitchen.dto.response.PrepAreaResponse;
import com.bf.kitchen.dto.response.StaffAssignmentResponse;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.enums.PrepTargetType;
import com.bf.kitchen.internal.controller.InternalPrepRoutingController;
import com.bf.kitchen.internal.dto.RouteItemDto;
import com.bf.kitchen.internal.dto.RouteItemsRequest;
import com.bf.kitchen.internal.dto.RouteItemsResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class KitchenServiceIntegrationTest {

    @Autowired
    private PrepAreaService prepAreaService;

    @Autowired
    private PrepAreaMappingService prepAreaMappingService;

    @Autowired
    private StaffAssignmentService staffAssignmentService;

    @Autowired
    private InternalPrepRoutingController internalPrepRoutingController;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(tenantId);
        TenantContextHolder.setBranchId(branchId);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("TC-01: Tạo khu vực chế biến thành công và kiểm tra tính duy nhất của mã khu vực")
    void shouldCreatePrepAreaAndEnforceUniqueAreaCode() {
        // 1. Tạo khu vực Bếp Nóng
        PrepAreaResponse kitchen = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_NONG", "Bếp Nóng Tầng 1", "Epson T88", "192.168.1.200", 9100, null, false, 1),
                branchId
        );

        assertThat(kitchen).isNotNull();
        assertThat(kitchen.id()).isNotNull();
        assertThat(kitchen.tenantId()).isEqualTo(tenantId);
        assertThat(kitchen.branchId()).isEqualTo(branchId);
        assertThat(kitchen.areaCode()).isEqualTo("BEP_NONG");
        assertThat(kitchen.isDefault()).isTrue(); // Khu vực đầu tiên tự động thành default

        // 2. Thử tạo lại với cùng mã BEP_NONG -> ném DuplicateResourceException
        assertThatThrownBy(() -> prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_NONG", "Bếp Nóng Trùng Mã", null, null, null, null, false, 2),
                branchId
        )).isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("BEP_NONG");
    }

    @Test
    @DisplayName("TC-02: Đảm bảo mỗi chi nhánh luôn có duy nhất 1 khu vực mặc định (isDefault)")
    void shouldMaintainSingleDefaultPrepAreaPerBranch() {
        // 1. Tạo khu Bếp 1 -> tự thành default
        PrepAreaResponse area1 = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_01", "Bếp Số 1", null, null, null, null, false, 1),
                branchId
        );
        assertThat(area1.isDefault()).isTrue();

        // 2. Tạo khu Bar -> chỉ định isDefault = true
        PrepAreaResponse bar = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("QUAY_BAR", "Quầy Bar Nước", null, null, null, null, true, 2),
                branchId
        );
        assertThat(bar.isDefault()).isTrue();

        // Kiểm tra khu Bếp 1 đã bị thu hồi cờ default
        PrepAreaResponse updatedArea1 = prepAreaService.getPrepAreaById(area1.id(), branchId);
        assertThat(updatedArea1.isDefault()).isFalse();

        // Danh sách chỉ có đúng 1 khu vực có isDefault = true
        List<PrepAreaResponse> allAreas = prepAreaService.getPrepAreas(branchId);
        long defaultCount = allAreas.stream().filter(PrepAreaResponse::isDefault).count();
        assertThat(defaultCount).isEqualTo(1L);
    }

    @Test
    @DisplayName("TC-03: Gán món thành công và chuyển giao khu vực chế biến khi gán lại")
    void shouldAssignDishesAndReassignToNewArea() {
        PrepAreaResponse kitchen = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_CHINH", "Bếp Chính", null, null, null, null, true, 1),
                branchId
        );
        PrepAreaResponse bar = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BAR_CAFE", "Quầy Pha Chế", null, null, null, null, false, 2),
                branchId
        );

        UUID productId1 = UUID.randomUUID();
        UUID productId2 = UUID.randomUUID();

        // Gán 2 món vào Bếp Chính
        List<PrepAreaMappingResponse> mappings = prepAreaMappingService.assignMappings(
                kitchen.id(),
                new AssignMappingRequest(PrepTargetType.PRODUCT, List.of(productId1, productId2), 10),
                branchId
        );
        assertThat(mappings).hasSize(2);

        // Chuyển món productId1 sang Quầy Pha Chế
        List<PrepAreaMappingResponse> barMappings = prepAreaMappingService.assignMappings(
                bar.id(),
                new AssignMappingRequest(PrepTargetType.PRODUCT, List.of(productId1), 10),
                branchId
        );
        assertThat(barMappings).hasSize(1);
        assertThat(barMappings.get(0).prepAreaId()).isEqualTo(bar.id());

        // Kiểm tra Bếp Chính giờ chỉ còn 1 món productId2
        List<PrepAreaMappingResponse> kitchenRemaining = prepAreaMappingService.getMappings(kitchen.id(), branchId);
        assertThat(kitchenRemaining).hasSize(1);
        assertThat(kitchenRemaining.get(0).targetId()).isEqualTo(productId2);
    }

    @Test
    @DisplayName("TC-04: Kiểm tra thuật toán định tuyến phân giải 3 cấp độ (Product Override -> Category -> Default)")
    void shouldResolvePrepAreaWithThreeTierPriority() {
        PrepAreaResponse defaultKitchen = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_TONG", "Bếp Tổng Mặc Định", null, null, null, null, true, 1),
                branchId
        );
        PrepAreaResponse bar = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("QUAY_PHA_CHE", "Quầy Pha Chế Bar", null, null, null, null, false, 2),
                branchId
        );
        PrepAreaResponse bakery = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_BANH", "Bếp Bánh Tráng Miệng", null, null, null, null, false, 3),
                branchId
        );

        UUID beverageCatId = UUID.randomUUID();
        UUID specialCocktailId = UUID.randomUUID();
        UUID regularBeerId = UUID.randomUUID();
        UUID unassignedSoupId = UUID.randomUUID();

        // 1. Gán cả danh mục Đồ uống vào Quầy Bar
        prepAreaMappingService.assignMappings(
                bar.id(),
                new AssignMappingRequest(PrepTargetType.CATEGORY, List.of(beverageCatId), 5),
                branchId
        );

        // 2. Override món specialCocktailId vào Bếp Bánh
        prepAreaMappingService.assignMappings(
                bakery.id(),
                new AssignMappingRequest(PrepTargetType.PRODUCT, List.of(specialCocktailId), 10),
                branchId
        );

        // Kiểm tra 1: Món specialCocktail thuộc danh mục Đồ Uống nhưng có Product override -> về Bếp Bánh
        PrepArea resolved1 = prepAreaMappingService.resolvePrepArea(branchId, specialCocktailId, beverageCatId);
        assertThat(resolved1.getId()).isEqualTo(bakery.id());

        // Kiểm tra 2: Món regularBeer chỉ có Category mapping -> về Quầy Bar
        PrepArea resolved2 = prepAreaMappingService.resolvePrepArea(branchId, regularBeerId, beverageCatId);
        assertThat(resolved2.getId()).isEqualTo(bar.id());

        // Kiểm tra 3: Món unassignedSoupId chưa gán món lẫn nhóm -> rơi về Bếp Tổng Mặc Định
        PrepArea resolved3 = prepAreaMappingService.resolvePrepArea(branchId, unassignedSoupId, UUID.randomUUID());
        assertThat(resolved3.getId()).isEqualTo(defaultKitchen.id());
    }

    @Test
    @DisplayName("TC-05: Kiểm tra ngăn chặn xóa hoặc hủy kích hoạt khu vực mặc định")
    void shouldPreventDeletingOrDeactivatingDefaultArea() {
        PrepAreaResponse defaultArea = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_DEF", "Bếp Mặc Định", null, null, null, null, true, 1),
                branchId
        );

        // Không cho phép xóa
        assertThatThrownBy(() -> prepAreaService.deletePrepArea(defaultArea.id(), branchId))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Cannot delete default prep area");

        // Không cho phép tự bỏ cờ default khi chưa có khu khác thay thế
        assertThatThrownBy(() -> prepAreaService.updatePrepArea(
                defaultArea.id(),
                new UpdatePrepAreaRequest(null, null, null, null, null, null, false, null, null),
                branchId
        )).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Cannot unset default status");
    }

    @Test
    @DisplayName("TC-06: Kiểm tra phân quyền nhân viên KITCHEN và lựa chọn trạm KDS theo QĐ-11")
    void shouldFilterMyStationsForKitchenStaffUnderQD11() {
        PrepAreaResponse kitchenArea = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("KITCHEN_HOT", "Bếp Nóng", null, null, null, null, true, 1),
                branchId
        );
        PrepAreaResponse barArea = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BAR_STATION", "Quầy Bar", null, null, null, null, false, 2),
                branchId
        );

        UUID staffUserId = UUID.randomUUID();

        // Phân quyền nhân viên chỉ phụ trách Bếp Nóng
        List<StaffAssignmentResponse> assignments = staffAssignmentService.assignStaff(
                new AssignStaffRequest(staffUserId, List.of(kitchenArea.id())),
                branchId
        );
        assertThat(assignments).hasSize(1);
        assertThat(assignments.get(0).prepAreaId()).isEqualTo(kitchenArea.id());

        // Giả lập nhân viên KITCHEN đăng nhập
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(staffUserId.toString(), "N/A", List.of(new SimpleGrantedAuthority("ROLE_KITCHEN")))
        );

        // my-stations chỉ trả về duy nhất Bếp Nóng
        List<PrepAreaResponse> stations = staffAssignmentService.getMyStations(branchId);
        assertThat(stations).hasSize(1);
        assertThat(stations.get(0).id()).isEqualTo(kitchenArea.id());

        // Giả lập Quản lý (MANAGER) đăng nhập -> thấy toàn bộ các trạm
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(UUID.randomUUID().toString(), "N/A", List.of(new SimpleGrantedAuthority("ROLE_MANAGER")))
        );
        List<PrepAreaResponse> managerStations = staffAssignmentService.getMyStations(branchId);
        assertThat(managerStations.size()).isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("TC-07: Kiểm tra API nội bộ /route-items phân loại món chính xác và bảo vệ bởi X-Internal-Secret")
    void shouldRouteItemsInternallyWithSecretVerification() {
        PrepAreaResponse kitchen = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("ROUTE_KITCHEN", "Bếp Chế Biến Món", null, null, null, null, true, 1),
                branchId
        );
        PrepAreaResponse bar = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("ROUTE_BAR", "Quầy Bar Nước Ép", "BarPrinter", "192.168.1.150", 9100, null, false, 2),
                branchId
        );

        UUID beverageCategoryId = UUID.randomUUID();
        prepAreaMappingService.assignMappings(
                bar.id(),
                new AssignMappingRequest(PrepTargetType.CATEGORY, List.of(beverageCategoryId), 5),
                branchId
        );

        RouteItemDto phoBo = new RouteItemDto(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "Phở Bò", 2, "Ít bánh", null);
        RouteItemDto caPhe = new RouteItemDto(UUID.randomUUID(), UUID.randomUUID(), beverageCategoryId, "Cà Phê Sữa", 1, "Ít ngọt", null);

        RouteItemsRequest request = new RouteItemsRequest(List.of(phoBo, caPhe));

        // 1. Thử gọi với secret sai -> ném UnauthorizedException
        assertThatThrownBy(() -> internalPrepRoutingController.routeItems("wrong-secret", tenantId, branchId, request))
                .isInstanceOf(UnauthorizedException.class);

        // 2. Gọi với secret đúng -> phân tách thành 2 nhóm Bếp và Bar
        ResponseEntity<ApiResponse<RouteItemsResponse>> response = internalPrepRoutingController.routeItems(
                "test-internal-secret", tenantId, branchId, request
        );

        assertThat(response.getBody()).isNotNull();
        RouteItemsResponse routeData = response.getBody().data();
        assertThat(routeData.groups()).hasSize(2);

        // Nhóm Bar có 1 món Cà Phê Sữa và đúng thông tin máy in
        var barGroup = routeData.groups().stream()
                .filter(g -> g.prepAreaId().equals(bar.id()))
                .findFirst()
                .orElseThrow();
        assertThat(barGroup.printerIp()).isEqualTo("192.168.1.150");
        assertThat(barGroup.items()).hasSize(1);
        assertThat(barGroup.items().get(0).productName()).isEqualTo("Cà Phê Sữa");

        // Nhóm Bếp có 1 món Phở Bò
        var kitchenGroup = routeData.groups().stream()
                .filter(g -> g.prepAreaId().equals(kitchen.id()))
                .findFirst()
                .orElseThrow();
        assertThat(kitchenGroup.items()).hasSize(1);
        assertThat(kitchenGroup.items().get(0).productName()).isEqualTo("Phở Bò");
    }

    @Test
    @DisplayName("TC-08: Security: Chặn nhân viên KITCHEN truy cập chéo chi nhánh khác (Cross-branch violation)")
    void shouldRejectCrossBranchAccess_WhenKitchenStaffAttemptsDifferentBranch() {
        // Giả lập nhân viên KITCHEN gắn với branchId
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(UUID.randomUUID().toString(), null,
                        List.of(new SimpleGrantedAuthority("ROLE_KITCHEN")))
        );

        UUID unauthorizedBranchId = UUID.randomUUID();

        // Thao tác với unauthorizedBranchId phải bị chặn và ném AccessDeniedException
        assertThatThrownBy(() -> prepAreaService.getPrepAreas(unauthorizedBranchId))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("Access denied: You do not have permission to access data from another branch");

        assertThatThrownBy(() -> prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_CROSS", "Bếp Trái Phép", null, null, null, null, false, 1),
                unauthorizedBranchId
        )).isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("Access denied: You do not have permission to access data from another branch");
    }

    @Test
    @DisplayName("TC-09: OWNER requires server-established target branch authority")
    void shouldAllowCrossBranchAccess_WhenOwnerRequestsDifferentBranch() {
        // Giả lập OWNER (quản trị chuỗi)
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(UUID.randomUUID().toString(), null,
                        List.of(new SimpleGrantedAuthority("ROLE_OWNER")))
        );

        UUID anotherBranchId = UUID.randomUUID();
        assertThatThrownBy(() -> prepAreaService.getPrepAreas(anotherBranchId)).isInstanceOf(AccessDeniedException.class);
        // A newly server-established branch scope is usable; the role itself does not switch it.
        TenantContextHolder.setBranchId(anotherBranchId);
        PrepAreaResponse created = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_OWNER", "Scoped owner area", null, null, null, null, false, 1),
                anotherBranchId);
        assertThat(created.branchId()).isEqualTo(anotherBranchId);
    }
}
