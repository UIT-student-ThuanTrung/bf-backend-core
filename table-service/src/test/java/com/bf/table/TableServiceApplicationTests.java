package com.bf.table;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.common.multitenancy.PostgresTenantTransaction;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class TableServiceApplicationTests {

    @Test
    void registersTenantScopeOnce(@Autowired ConfigurableTransactionManager manager) {
        assertThat(manager.getTransactionExecutionListeners())
                .filteredOn(PostgresTenantTransaction.class::isInstance)
                .hasSize(1);
    }
}
