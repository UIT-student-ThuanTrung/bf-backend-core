package com.bf.kitchen.print.entity;

import com.bf.common.multitenancy.BaseBranchEntity;
import com.bf.kitchen.print.enums.PaperWidth;
import com.bf.kitchen.print.enums.PrinterConnectionType;
import com.bf.kitchen.print.enums.PrinterHealthStatus;
import com.bf.kitchen.print.enums.PrinterProtocol;
import com.bf.kitchen.print.enums.PrinterRole;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "branch_printers",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_branch_printer_name", columnNames = {"tenant_id", "branch_id", "name"})
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@EqualsAndHashCode(callSuper = true)
public class BranchPrinter extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "name", nullable = false, length = 60)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 30)
    private PrinterRole role;

    @Column(name = "prep_area_id")
    private UUID prepAreaId;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "connection_type", nullable = false, length = 20)
    private PrinterConnectionType connectionType = PrinterConnectionType.LAN;

    @Column(name = "ip_address", length = 45)
    private String ipAddress;

    @Builder.Default
    @Column(name = "port")
    private Integer port = 9100;

    @Column(name = "device_identifier", length = 120)
    private String deviceIdentifier;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "paper_width", nullable = false, length = 20)
    private PaperWidth paperWidth = PaperWidth.MM_80;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "command_protocol", nullable = false, length = 20)
    private PrinterProtocol commandProtocol = PrinterProtocol.ESC_POS;

    @Builder.Default
    @Column(name = "cash_drawer_enabled", nullable = false)
    private boolean cashDrawerEnabled = false;

    @Builder.Default
    @Column(name = "default_copies", nullable = false)
    private int defaultCopies = 1;

    @Column(name = "fallback_printer_id")
    private UUID fallbackPrinterId;

    @Builder.Default
    @Column(name = "auto_failover", nullable = false)
    private boolean autoFailover = false;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "health_status", nullable = false, length = 20)
    private PrinterHealthStatus healthStatus = PrinterHealthStatus.ONLINE;

    @Column(name = "last_error_at")
    private Instant lastErrorAt;

    @Column(name = "last_error_message", length = 255)
    private String lastErrorMessage;

    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
