package com.bf.catalog.repository;

import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.enums.CategoryStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface CategoryRepository extends JpaRepository<Category, UUID> {

    Optional<Category> findByIdAndTenantId(UUID id, UUID tenantId);

    List<Category> findAllByTenantIdOrderByDisplayOrderAsc(UUID tenantId);

    List<Category> findAllByTenantIdAndStatusOrderByDisplayOrderAsc(UUID tenantId, CategoryStatus status);

    boolean existsByTenantIdAndCategoryCodeIgnoreCase(UUID tenantId, String categoryCode);

//    Kiểm tra xem có category_code nào trong cùng quán có mã bạn định đổi tổn tại mà khác với ID category bạn đang sửa
    boolean existsByTenantIdAndCategoryCodeIgnoreCaseAndIdNot(UUID tenantId, String categoryCode, UUID id);
}
