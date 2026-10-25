package com.bf.recipe.entity;

import com.bf.recipe.multitenancy.TenantEntityListener;
import jakarta.persistence.Column;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.MappedSuperclass;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;

import java.util.UUID;

/**
 * Lớp cơ sở cho mọi Entity đa khách thuê (Multi-tenant) trong recipe-service.
 * Tự động gắn Hibernate Filter "tenantFilter" để chèn WHERE tenant_id = :tenantId vào các truy vấn ORM.
 */
@MappedSuperclass
@FilterDef(
        name = "tenantFilter",
        parameters = @ParamDef(name = "tenantId", type = UUID.class)
)
@Filter(
        name = "tenantFilter",
        condition = "tenant_id = :tenantId"
)
@EntityListeners(TenantEntityListener.class)
@Getter
@Setter
public abstract class BaseTenantEntity {

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;
}

