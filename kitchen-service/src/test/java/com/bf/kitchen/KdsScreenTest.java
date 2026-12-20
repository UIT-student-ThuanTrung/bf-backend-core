package com.bf.kitchen;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.bf.common.exception.BadRequestException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.dto.request.CreatePrepAreaRequest;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.impl.PrepAreaServiceImpl;
import com.bf.kitchen.controller.KdsScreenController;
import com.bf.kitchen.controller.KdsScreenController.RegisterScreen;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

class KdsScreenTest {
    @Test
    void refusesAnUnknownDirectoryIdBeforeCreatingTheStation() {
        var repo = mock(PrepAreaRepository.class);
        var service = new PrepAreaServiceImpl(repo, null, null);
        UUID tenant = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        UUID screen = UUID.fromString("aaaaaaaa-aaaa-8aaa-aaaa-aaaaaaaaaaaa");
        TenantContextHolder.setTenantId(tenant);
        TenantContextHolder.setBranchId(branch);
        try {
            var request = new CreatePrepAreaRequest("BAR", "Bar", null, null, null, screen, false, 1);
            assertThatThrownBy(() -> service.createPrepArea(request, branch))
                    .isInstanceOf(BadRequestException.class);
            verify(repo).hasLocalScreen(tenant, branch, screen);
        } finally {
            TenantContextHolder.clear();
        }
    }

    @Test
    void rejectsWrongBranchAndBlankNameBeforeWriting() {
        var jdbc = mock(JdbcTemplate.class);
        var screens = new KdsScreenController(jdbc);
        UUID branch = UUID.randomUUID();
        TenantContextHolder.setTenantId(UUID.randomUUID());
        TenantContextHolder.setBranchId(branch);
        try {
            assertThatThrownBy(() -> screens.registerKdsScreen(new RegisterScreen("Bar", UUID.randomUUID())))
                    .isInstanceOf(BadRequestException.class);
            assertThatThrownBy(() -> screens.registerKdsScreen(new RegisterScreen("  ", branch)))
                    .isInstanceOf(BadRequestException.class);
            verifyNoInteractions(jdbc);
        } finally {
            TenantContextHolder.clear();
        }
    }
}
