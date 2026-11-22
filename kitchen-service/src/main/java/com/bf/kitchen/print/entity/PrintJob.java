package com.bf.kitchen.print.entity;

import com.bf.common.multitenancy.BaseBranchEntity;
import com.bf.kitchen.print.enums.PrintDocumentType;
import com.bf.kitchen.print.enums.PrintJobStatus;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "print_jobs")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
@EqualsAndHashCode(callSuper = true)
public class PrintJob extends BaseBranchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "printer_id")
    private UUID printerId;

    @Column(name = "original_printer_id")
    private UUID originalPrinterId;

    @Enumerated(EnumType.STRING)
    @Column(name = "document_type", nullable = false, length = 30)
    private PrintDocumentType documentType;

    @Column(name = "reference_id")
    private UUID referenceId;

    @Column(name = "order_id")
    private UUID orderId;

    @Builder.Default
    @Column(name = "copy_number", nullable = false)
    private int copyNumber = 1;

    @Builder.Default
    @Column(name = "is_reprint", nullable = false)
    private boolean reprint = false;

    @Builder.Default
    @Column(name = "open_cash_drawer", nullable = false)
    private boolean openCashDrawer = false;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private PrintJobStatus status = PrintJobStatus.QUEUED;

    @Builder.Default
    @Column(name = "retry_count", nullable = false)
    private int retryCount = 0;

    @Column(name = "error_code", length = 60)
    private String errorCode;

    @Column(name = "error_message", length = 255)
    private String errorMessage;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "render_model_json", columnDefinition = "jsonb")
    private String renderModelJson;

    @Column(name = "plain_text_content", columnDefinition = "TEXT")
    private String plainTextContent;

    @Column(name = "html_content", columnDefinition = "TEXT")
    private String htmlContent;

    @Column(name = "raw_command_base64", columnDefinition = "TEXT")
    private String rawCommandBase64;

    @Column(name = "requested_by")
    private UUID requestedBy;

    @Column(name = "reprint_reason", length = 255)
    private String reprintReason;

    @Column(name = "claimed_by_device", length = 100)
    private String claimedByDevice;

    @Column(name = "dispatched_at")
    private Instant dispatchedAt;

    @Column(name = "printed_at")
    private Instant printedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
