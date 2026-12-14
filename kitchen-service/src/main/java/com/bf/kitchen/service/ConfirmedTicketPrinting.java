package com.bf.kitchen.service;

import com.bf.kitchen.print.enums.PrinterRole;
import com.bf.kitchen.print.repository.BranchPrinterRepository;
import com.bf.kitchen.print.service.PrintJobService;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Set;
import java.util.UUID;

/** Only new inbox entries reach this callback. Manual reprints stay independent. */
@Component
@Slf4j
class ConfirmedTicketPrinting {
    private final BranchPrinterRepository printers;
    private final PrintJobService jobs;
    private final EntityManager entities;
    private final TransactionTemplate transaction;
    private final Set<String> enabled;

    ConfirmedTicketPrinting(
            BranchPrinterRepository printers,
            PrintJobService jobs,
            EntityManager entities,
            PlatformTransactionManager manager,
            @Value("${kitchen.auto-print.printers:}") Set<String> enabled) {
        this.printers = printers;
        this.jobs = jobs;
        this.entities = entities;
        this.enabled = enabled;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void enqueue(UUID tenant, UUID branch, UUID area, UUID ticket) {
        if (enabled.isEmpty()) {
            return;
        }
        try {
            transaction.executeWithoutResult(
                    ignored -> {
                        var candidates =
                                printers.findByBranchIdAndPrepAreaIdAndActiveTrueOrderByCreatedAtAsc(
                                        branch, area);
                        for (var printer : candidates) {
                            if (!enabled.contains(printer.getId().toString())
                                    || !tenant.equals(printer.getTenantId())) {
                                continue;
                            }
                            entities.refresh(printer, LockModeType.PESSIMISTIC_READ);
                            if (printer.isActive()
                                    && tenant.equals(printer.getTenantId())
                                    && branch.equals(printer.getBranchId())
                                    && area.equals(printer.getPrepAreaId())
                                    && (printer.getRole() == PrinterRole.KITCHEN
                                            || printer.getRole() == PrinterRole.BAR)) {
                                jobs.createKitchenTicketPrintJob(
                                        branch, ticket, printer.getId(), "AUTO_SEND", null, "System");
                                return;
                            }
                        }
                    });
        } catch (RuntimeException failure) {
            log.warn("Auto-print failed for committed ticket {} ({})",
                    ticket, failure.getClass().getSimpleName());
        }
    }
}
