package com.bf.order.context;

import com.bf.order.security.OrderScope;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** No scheduler or outbox is invented here. Future workers must supply a scope from trusted authority. */
@Component
public class OrderJobExecutor {
    private record Branch(UUID tenantId, UUID branchId) {}
    private final Set<Branch> roster;

    public OrderJobExecutor(@Value("${order.job-scopes:}") String scopes) {
        roster = Arrays.stream(scopes.split(",")).map(String::trim).filter(s -> !s.isEmpty())
            .map(s -> {
                String[] parts = s.split(":", -1);
                if (parts.length != 2) throw new IllegalArgumentException("Order job roster must contain tenantUUID:branchUUID pairs");
                return new Branch(OrderScope.uuid(parts[0]), OrderScope.uuid(parts[1]));
            }).collect(Collectors.toUnmodifiableSet());
    }

    public <T> T execute(OrderScope scope, Supplier<T> work) {
        if (scope == null || !roster.contains(new Branch(scope.tenantId(), scope.branchId()))) {
            throw new SecurityException("Order job scope is not provisioned");
        }
        return OrderScopeContext.call(scope, work);
    }
}
