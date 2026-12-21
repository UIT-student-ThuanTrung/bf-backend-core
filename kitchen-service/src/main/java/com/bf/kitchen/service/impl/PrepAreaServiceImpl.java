package com.bf.kitchen.service.impl;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.Environment;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.dto.request.CreatePrepAreaRequest;
import com.bf.kitchen.dto.request.UpdatePrepAreaRequest;
import com.bf.kitchen.dto.response.PrepAreaResponse;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.mapper.PrepAreaMapper;
import com.bf.kitchen.print.enums.PrinterRole;
import com.bf.kitchen.print.repository.BranchPrinterRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.PrepAreaService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class PrepAreaServiceImpl implements PrepAreaService {

    private final PrepAreaRepository prepAreaRepository;
    private final PrepAreaMapper prepAreaMapper;

    private final BranchPrinterRepository printerRepository;

    @Autowired(required = false)
    private KitchenCodeGenerator codeGenerator;

    @Autowired
    private Environment environment;

    private void configureMode(PrepArea area, String requested) {
        if (requested != null) {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            boolean owner = auth != null && auth.isAuthenticated()
                    && auth.getAuthorities().stream().anyMatch(a -> "ROLE_OWNER".equals(a.getAuthority()));
            if (!owner) {
                throw new AccessDeniedException("Chỉ chủ quán được chọn chế độ");
            }
            if (!List.of("KDS", "MANUAL", "PRINTER").contains(requested)
                    || (!"KDS".equals(requested) && !environment.acceptsProfiles(
                            Profiles.of("local", "demo", "test")))) {
                throw new BadRequestException("Chế độ phục vụ chưa được bật");
            }
            area.setServiceMode(requested);
        }
        if ("PRINTER".equals(area.getServiceMode())) {
            if (area.getPrinterId() == null) {
                throw new BadRequestException("Cần gán máy in cho trạm");
            }
            assignPrinter(area, area.getPrinterId(), area.getBranchId());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<PrepAreaResponse> getPrepAreas(UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        List<PrepArea> areas = prepAreaRepository.findByBranchIdAndIsActiveTrueOrderBySortOrderAsc(effectiveBranchId);
        return prepAreaMapper.toResponseList(areas);
    }

    @Override
    @Transactional(readOnly = true)
    public PrepAreaResponse getPrepAreaById(UUID id, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        PrepArea area = prepAreaRepository.findByIdAndBranchId(id, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found with ID: " + id));
        return prepAreaMapper.toResponse(area);
    }

    @Override
    @Transactional
    public PrepAreaResponse createPrepArea(CreatePrepAreaRequest request, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        checkScreen(request.kdsDeviceId(), effectiveBranchId);
        String normalizedCode;
        if (request.areaCode() == null || request.areaCode().isBlank()) {
            normalizedCode = codeGenerator != null
                    ? codeGenerator.nextUniqueCode(effectiveBranchId, "PREP_AREA", "TRAM", 2,
                            code -> prepAreaRepository.existsByBranchIdAndAreaCode(effectiveBranchId, code))
                    : "TRAM-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        } else {
            normalizedCode = request.areaCode().trim().toUpperCase();
            if (prepAreaRepository.existsByBranchIdAndAreaCode(effectiveBranchId, normalizedCode)) {
                throw new DuplicateResourceException("Prep area code '" + normalizedCode + "' already exists in this branch");
            }
        }

        List<PrepArea> existingActiveAreas = prepAreaRepository.findByBranchIdAndIsActiveTrue(effectiveBranchId);
        boolean shouldBeDefault = existingActiveAreas.isEmpty() || Boolean.TRUE.equals(request.isDefault());

        if (shouldBeDefault && !existingActiveAreas.isEmpty()) {
            clearExistingDefaultAreas(effectiveBranchId);
        }

        PrepArea prepArea = PrepArea.builder()
                .branchId(effectiveBranchId)
                .areaCode(normalizedCode)
                .areaName(request.areaName().trim())
                .printerName(request.printerName() != null ? request.printerName().trim() : null)
                .printerIp(request.printerIp() != null ? request.printerIp().trim() : null)
                .printerPort(request.printerPort() != null ? request.printerPort() : 9100)
                .kdsDeviceId(request.kdsDeviceId())
                .isDefault(shouldBeDefault)
                .isActive(true)
                .sortOrder(request.sortOrder() != null ? request.sortOrder() : 0)
                .build();
        if (request.printerId() != null) {
            assignPrinter(prepArea, request.printerId(), effectiveBranchId);
        }

        configureMode(prepArea, request.serviceMode());
        PrepArea saved = prepAreaRepository.save(prepArea);
        log.info("Created prep area '{}' ({}) in branch {}, isDefault: {}",
                saved.getAreaName(), saved.getAreaCode(), effectiveBranchId, saved.isDefault());

        return prepAreaMapper.toResponse(saved);
    }

    @Override
    @Transactional
    public PrepAreaResponse updatePrepArea(UUID id, UpdatePrepAreaRequest request, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        PrepArea area = prepAreaRepository.findByIdAndBranchId(id, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found with ID: " + id));

        if (request.areaCode() != null && !request.areaCode().isBlank()) {
            String newCode = request.areaCode().trim().toUpperCase();
            if (prepAreaRepository.existsByBranchIdAndAreaCodeAndIdNot(effectiveBranchId, newCode, id)) {
                throw new DuplicateResourceException("Prep area code '" + newCode + "' already exists in this branch");
            }
            area.setAreaCode(newCode);
        }

        if (request.areaName() != null && !request.areaName().isBlank()) {
            area.setAreaName(request.areaName().trim());
        }
        if (Boolean.TRUE.equals(request.clearPrinter())) {
            if (request.printerId() != null) {
                throw new BadRequestException("Choose a printer or clear the assignment");
            }
            area.setPrinterId(null);
            area.setPrinterName(null);
            area.setPrinterIp(null);
            area.setPrinterPort(null);
        } else if (request.printerId() != null) {
            assignPrinter(area, request.printerId(), effectiveBranchId);
        } else if (area.getPrinterId() == null) {
            if (request.printerName() != null) {
                area.setPrinterName(request.printerName().trim());
            }
            if (request.printerIp() != null) {
                area.setPrinterIp(request.printerIp().trim());
            }
            if (request.printerPort() != null) {
                area.setPrinterPort(request.printerPort());
            }
        }
        if (request.kdsDeviceId() != null) {
            checkScreen(request.kdsDeviceId(), effectiveBranchId);
            area.setKdsDeviceId(request.kdsDeviceId());
        }
        if (request.sortOrder() != null) {
            area.setSortOrder(request.sortOrder());
        }
        if (request.isActive() != null) {
            if (!request.isActive() && area.isDefault()) {
                throw new BadRequestException("Cannot deactivate default prep area. Set another prep area as default first");
            }
            area.setActive(request.isActive());
        }

        if (request.isDefault() != null) {
            if (Boolean.TRUE.equals(request.isDefault())) {
                clearExistingDefaultAreas(effectiveBranchId);
                area.setDefault(true);
            } else if (area.isDefault()) {
                throw new BadRequestException("Cannot unset default status. Another prep area must be set as default first");
            }
        }

        configureMode(area, request.serviceMode());
        PrepArea updated = prepAreaRepository.save(area);
        log.info("Updated prep area '{}' ({}) in branch {}", updated.getAreaName(), updated.getAreaCode(), effectiveBranchId);

        return prepAreaMapper.toResponse(updated);
    }

    private void checkScreen(UUID id, UUID branch) {
        if (id != null && id.version() == 8 && !prepAreaRepository.hasLocalScreen(TenantContextHolder.requireTenantId(), branch, id)) {
            throw new BadRequestException("Unknown screen in this branch");
        }
    }

    private void assignPrinter(PrepArea area, UUID printerId, UUID branchId) {
        var printer = printerRepository.findByIdAndTenantIdAndBranchIdAndActiveTrue(
                        printerId, TenantContextHolder.requireTenantId(), branchId)
                .orElseThrow(() -> new BadRequestException("Máy in chưa hoạt động trong chi nhánh này"));
        if (printer.getRole() != PrinterRole.KITCHEN && printer.getRole() != PrinterRole.BAR) {
            throw new BadRequestException("Chỉ có thể gán máy in Bếp hoặc Bar cho trạm chế biến");
        }
        area.setPrinterId(printer.getId());
        area.setPrinterName(printer.getName());
        area.setPrinterIp(printer.getIpAddress());
        area.setPrinterPort(printer.getPort());
    }

    @Override
    @Transactional
    public void deletePrepArea(UUID id, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        PrepArea area = prepAreaRepository.findByIdAndBranchId(id, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found with ID: " + id));

        if (area.isDefault()) {
            throw new BadRequestException("Cannot delete default prep area. Set another prep area as default first");
        }

        area.setActive(false);
        prepAreaRepository.save(area);
        log.info("Deactivated prep area '{}' ({}) in branch {}", area.getAreaName(), area.getAreaCode(), effectiveBranchId);
    }

    private void clearExistingDefaultAreas(UUID branchId) {
        List<PrepArea> defaultAreas = prepAreaRepository.findByBranchIdAndIsDefaultTrue(branchId);
        for (PrepArea defaultArea : defaultAreas) {
            defaultArea.setDefault(false);
        }
        if (!defaultAreas.isEmpty()) {
            prepAreaRepository.saveAll(defaultAreas);
            log.debug("Cleared default flag on {} prep area(s) in branch {}", defaultAreas.size(), branchId);
        }
    }
}
