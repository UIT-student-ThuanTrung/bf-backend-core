package com.bf.kitchen.print.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ConflictException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.print.dto.request.CreateBranchPrinterRequest;
import com.bf.kitchen.print.dto.request.UpdateBranchPrinterRequest;
import com.bf.kitchen.print.dto.response.BranchPrinterResponse;
import com.bf.kitchen.print.entity.BranchPrinter;
import com.bf.kitchen.print.enums.PaperWidth;
import com.bf.kitchen.print.enums.PrinterConnectionType;
import com.bf.kitchen.print.enums.PrinterHealthStatus;
import com.bf.kitchen.print.enums.PrinterProtocol;
import com.bf.kitchen.print.enums.PrinterRole;
import com.bf.kitchen.print.repository.BranchPrinterRepository;
import com.bf.kitchen.print.service.BranchPrinterService;
import com.bf.kitchen.repository.PrepAreaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class BranchPrinterServiceImpl implements BranchPrinterService {

    private final BranchPrinterRepository printerRepository;
    private final PrepAreaRepository prepAreaRepository;

    @Override
    @Transactional(readOnly = true)
    public List<BranchPrinterResponse> getPrinters(UUID branchId) {
        return printerRepository.findByBranchIdAndActiveTrueOrderByCreatedAtAsc(branchId)
                .stream()
                .map(BranchPrinterResponse::from)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public BranchPrinterResponse getPrinterById(UUID branchId, UUID printerId) {
        BranchPrinter printer = printerRepository.findByIdAndBranchId(printerId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch printer not found: " + printerId));
        return BranchPrinterResponse.from(printer);
    }

    @Override
    @Transactional
    public BranchPrinterResponse createPrinter(UUID branchId, CreateBranchPrinterRequest request) {
        if (printerRepository.existsByBranchIdAndNameIgnoreCaseAndActiveTrue(branchId, request.name().trim())) {
            throw new ConflictException("Tên máy in đã tồn tại trong chi nhánh: " + request.name());
        }

        validateConnectionConfig(request.connectionType(), request.ipAddress(), request.deviceIdentifier());
        validatePrepAreaIfPresent(branchId, request.prepAreaId());
        validateFallbackPrinter(branchId, null, request.fallbackPrinterId());

        PaperWidth paperWidth = request.paperWidth() != null
                ? request.paperWidth()
                : (request.role() == PrinterRole.CUP_LABEL ? PaperWidth.LABEL_40X30 : PaperWidth.MM_80);

        PrinterProtocol protocol = request.commandProtocol() != null
                ? request.commandProtocol()
                : (request.role() == PrinterRole.CUP_LABEL ? PrinterProtocol.TSPL : PrinterProtocol.ESC_POS);

        BranchPrinter printer = BranchPrinter.builder()
                .tenantId(TenantContextHolder.getTenantId())
                .branchId(branchId)
                .name(request.name().trim())
                .role(request.role())
                .prepAreaId(request.prepAreaId())
                .connectionType(request.connectionType())
                .ipAddress(request.ipAddress())
                .port(request.port() != null ? request.port() : 9100)
                .deviceIdentifier(request.deviceIdentifier())
                .paperWidth(paperWidth)
                .commandProtocol(protocol)
                .cashDrawerEnabled(Boolean.TRUE.equals(request.cashDrawerEnabled()))
                .defaultCopies(request.defaultCopies() != null ? request.defaultCopies() : 1)
                .fallbackPrinterId(request.fallbackPrinterId())
                .autoFailover(Boolean.TRUE.equals(request.autoFailover()))
                .healthStatus(PrinterHealthStatus.ONLINE)
                .active(true)
                .build();

        BranchPrinter saved = printerRepository.save(printer);
        log.info("[PRINTER CONFIG] Created printer '{}' ({}/{}/{}) for branch {}",
                saved.getName(), saved.getRole(), saved.getConnectionType(), saved.getPaperWidth(), branchId);
        return BranchPrinterResponse.from(saved);
    }

    @Override
    @Transactional
    public BranchPrinterResponse updatePrinter(UUID branchId, UUID printerId, UpdateBranchPrinterRequest request) {
        BranchPrinter printer = printerRepository.findByIdAndBranchId(printerId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch printer not found: " + printerId));

        if (request.name() != null && !request.name().isBlank()) {
            String trimmed = request.name().trim();
            if (printerRepository.existsByBranchIdAndNameIgnoreCaseAndActiveTrueAndIdNot(branchId, trimmed, printerId)) {
                throw new ConflictException("Tên máy in đã tồn tại trong chi nhánh: " + trimmed);
            }
            printer.setName(trimmed);
        }
        if (request.role() != null) {
            printer.setRole(request.role());
        }
        if (request.prepAreaId() != null) {
            validatePrepAreaIfPresent(branchId, request.prepAreaId());
            printer.setPrepAreaId(request.prepAreaId());
        }
        PrinterConnectionType nextConn = request.connectionType() != null ? request.connectionType() : printer.getConnectionType();
        String nextIp = request.ipAddress() != null ? request.ipAddress() : printer.getIpAddress();
        String nextDevId = request.deviceIdentifier() != null ? request.deviceIdentifier() : printer.getDeviceIdentifier();
        validateConnectionConfig(nextConn, nextIp, nextDevId);

        printer.setConnectionType(nextConn);
        printer.setIpAddress(nextIp);
        if (request.port() != null) {
            printer.setPort(request.port());
        }
        printer.setDeviceIdentifier(nextDevId);
        if (request.paperWidth() != null) {
            printer.setPaperWidth(request.paperWidth());
        }
        if (request.commandProtocol() != null) {
            printer.setCommandProtocol(request.commandProtocol());
        }
        if (request.cashDrawerEnabled() != null) {
            printer.setCashDrawerEnabled(request.cashDrawerEnabled());
        }
        if (request.defaultCopies() != null) {
            printer.setDefaultCopies(request.defaultCopies());
        }
        if (request.fallbackPrinterId() != null) {
            validateFallbackPrinter(branchId, printerId, request.fallbackPrinterId());
            printer.setFallbackPrinterId(request.fallbackPrinterId());
        }
        if (request.autoFailover() != null) {
            printer.setAutoFailover(request.autoFailover());
        }
        if (request.active() != null) {
            if (!request.active() && printerRepository.existsByBranchIdAndFallbackPrinterIdAndActiveTrue(branchId, printerId)) {
                throw new ConflictException("Không thể tắt máy in đang được chọn làm máy in dự phòng cho máy in khác");
            }
            printer.setActive(request.active());
        }

        BranchPrinter saved = printerRepository.save(printer);
        return BranchPrinterResponse.from(saved);
    }

    @Override
    @Transactional
    public void deletePrinter(UUID branchId, UUID printerId) {
        BranchPrinter printer = printerRepository.findByIdAndBranchId(printerId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch printer not found: " + printerId));
        if (printerRepository.existsByBranchIdAndFallbackPrinterIdAndActiveTrue(branchId, printerId)) {
            throw new ConflictException("Không thể xóa máy in đang được gán làm máy in dự phòng");
        }
        printer.setActive(false);
        printerRepository.save(printer);
        log.info("[PRINTER CONFIG] Deactivated printer {} in branch {}", printerId, branchId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BranchPrinter> resolveTargetPrinter(UUID branchId, UUID explicitPrinterId, PrinterRole role, UUID prepAreaId) {
        if (explicitPrinterId != null) {
            return printerRepository.findByIdAndBranchIdAndActiveTrue(explicitPrinterId, branchId);
        }
        if (prepAreaId != null) {
            List<BranchPrinter> byArea = printerRepository.findByBranchIdAndPrepAreaIdAndActiveTrueOrderByCreatedAtAsc(branchId, prepAreaId);
            if (role != null) {
                Optional<BranchPrinter> exact = byArea.stream().filter(p -> p.getRole() == role).findFirst();
                if (exact.isPresent()) {
                    return exact;
                }
            }
            if (!byArea.isEmpty()) {
                return Optional.of(byArea.getFirst());
            }
        }
        if (role != null) {
            List<BranchPrinter> byRole = printerRepository.findByBranchIdAndRoleAndActiveTrueOrderByCreatedAtAsc(branchId, role);
            if (!byRole.isEmpty()) {
                return Optional.of(byRole.getFirst());
            }
        }
        return Optional.empty();
    }

    private void validateConnectionConfig(PrinterConnectionType type, String ipAddress, String deviceIdentifier) {
        if (type == PrinterConnectionType.LAN && (ipAddress == null || ipAddress.isBlank())) {
            throw new BadRequestException("Máy in LAN bắt buộc phải cấu hình địa chỉ IP (ipAddress)");
        }
        if ((type == PrinterConnectionType.USB || type == PrinterConnectionType.BLUETOOTH)
                && (deviceIdentifier == null || deviceIdentifier.isBlank())) {
            throw new BadRequestException("Máy in " + type + " bắt buộc phải cấu hình định danh thiết bị (deviceIdentifier)");
        }
    }

    private void validatePrepAreaIfPresent(UUID branchId, UUID prepAreaId) {
        if (prepAreaId != null && prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId).isEmpty()) {
            throw new ResourceNotFoundException("Prep area not found in branch: " + prepAreaId);
        }
    }

    private void validateFallbackPrinter(UUID branchId, UUID selfPrinterId, UUID fallbackPrinterId) {
        if (fallbackPrinterId == null) return;
        if (selfPrinterId != null && selfPrinterId.equals(fallbackPrinterId)) {
            throw new BadRequestException("Máy in dự phòng không thể trùng với chính máy in hiện tại");
        }
        printerRepository.findByIdAndBranchIdAndActiveTrue(fallbackPrinterId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Fallback printer not found or inactive: " + fallbackPrinterId));
    }
}
