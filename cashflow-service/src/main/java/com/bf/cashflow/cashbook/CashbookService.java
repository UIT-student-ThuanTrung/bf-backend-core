package com.bf.cashflow.cashbook;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

@Service
public class CashbookService {
    private final CashbookStore store;

    public CashbookService(CashbookStore store) {
        this.store = store;
    }

    @Transactional
    public CashbookApi.Entry create(CashbookApi.Scope scope, CashbookApi.Manual request) {
        validateImage(request.attachment());
        store.prepare(scope);
        store.lockOperation(scope, request);
        String hash = hash(request);
        var prior = store.prior(scope, request, hash);
        if (prior.isPresent()) {
            if (!prior.get().matches()) {
                throw conflict("Operation identity/content conflicts");
            }
            return store.entry(scope, prior.get().id())
                    .orElseThrow(() -> conflict("Operation scope conflicts"));
        }
        var open = store.openShiftIds(scope);
        if (request.shiftId() != null && !open.contains(request.shiftId())) {
            throw conflict("Selected shift is not OPEN in this branch");
        }
        if ("CASH".equals(request.fund()) && !open.isEmpty() && request.shiftId() == null) {
            throw conflict("Select the open cash shift for this manual cash movement");
        }
        try {
            long id = store.insert(scope, request, hash);
            return store.entry(scope, id).orElseThrow();
        } catch (DataIntegrityViolationException duplicate) {
            // A reused cross-branch operation/event identity is not a successful replay.
            throw conflict("Operation identity conflicts");
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CashbookApi.Page page(CashbookApi.Scope scope, CashbookApi.Filter filter) {
        if (filter.page() < 0
                || filter.size() < 1
                || filter.size() > 200
                || filter.fund() != null && !List.of("CASH", "BANK").contains(filter.fund())
                || filter.category() != null
                        && (filter.category().isBlank() || filter.category().length() > 40)
                || filter.from() != null
                        && filter.until() != null
                        && !filter.from().isBefore(filter.until())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid cashbook filter");
        }
        store.prepare(scope);
        return store.page(scope, filter);
    }

    @Transactional(readOnly = true)
    public List<String> categories(CashbookApi.Scope scope) {
        store.prepare(scope);
        return store.categories(scope);
    }

    @Transactional(readOnly = true)
    public CashbookApi.Entry entry(CashbookApi.Scope scope, long id) {
        store.prepare(scope);
        return store.entry(scope, id)
                .orElseThrow(
                        () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Entry not found"));
    }

    @Transactional(readOnly = true)
    public CashbookApi.ReversalStatus reversalStatus(CashbookApi.Scope scope, long id) {
        store.prepare(scope);
        return store.reversalStatus(scope, id)
                .orElseThrow(
                        () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Entry not found"));
    }

    @Transactional
    public CashbookApi.Entry reverse(CashbookApi.Scope scope, long id, CashbookApi.Reversal input) {
        store.prepare(scope);
        store.lockReversal(scope, id);
        var state = reversalStatus(scope, id);
        if (state.reversalId() != null) {
            var prior = entry(scope, Long.parseLong(state.reversalId()));
            if (input.operationId().equals(prior.operationId())
                    && scope.actor().equals(prior.createdBy())
                    && input.reason().strip().equals(prior.note())
                    && Objects.equals(input.shiftId(), prior.shiftId())) {
                return prior;
            }
            throw conflict("Entry already reversed");
        }
        if (!state.eligible()) {
            throw conflict("Only manual entries from locked shifts can be reversed");
        }
        var original = entry(scope, id);
        if ("CASH".equals(original.fund())) {
            if (input.shiftId() == null || !store.openShiftIds(scope).contains(input.shiftId())) {
                throw conflict("Select an open cash drawer in this branch");
            }
        } else if (input.shiftId() != null) {
            throw conflict("Bank entries do not use a cash drawer");
        }
        try {
            return entry(scope, store.reverse(scope, id, input));
        } catch (DataIntegrityViolationException duplicate) {
            throw conflict("Reversal identity conflicts");
        }
    }

    @Transactional(readOnly = true)
    public CashbookApi.Image image(CashbookApi.Scope scope, long id) {
        store.prepare(scope);
        return store.image(scope, id)
                .orElseThrow(
                        () ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND, "Attachment not found"));
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static String hash(CashbookApi.Manual request) {
        List<String> fields =
                List.of(
                        request.fund(),
                        request.direction(),
                        request.amount().stripTrailingZeros().toPlainString(),
                        request.category().strip(),
                        request.note() == null ? "" : request.note().strip(),
                        String.valueOf(request.shiftId()),
                        request.attachment() == null ? "" : request.attachment().contentType(),
                        request.attachment() == null ? "" : digest(request.attachment().content()));
        StringBuilder content = new StringBuilder();
        fields.forEach(field -> content.append(field.length()).append(':').append(field));
        return digest(content.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static void validateImage(CashbookApi.Image image) {
        if (image == null) {
            return;
        }
        if (image.content() == null
                || image.content().length == 0
                || image.content().length > 4194304) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Evidence decoded limit is 4 MiB");
        }
        // Validate bounded raster dimensions before decoding; no active SVG/HTML or private disk
        // cache.
        try (var input =
                new MemoryCacheImageInputStream(new ByteArrayInputStream(image.content()))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IOException("Unsupported image");
            }
            var reader = readers.next();
            try {
                reader.setInput(input);
                String expected = "image/png".equals(image.contentType()) ? "png" : "JPEG";
                if (!expected.equalsIgnoreCase(reader.getFormatName())
                        || reader.getWidth(0) < 1
                        || reader.getHeight(0) < 1
                        || (long) reader.getWidth(0) * reader.getHeight(0) > 20000000) {
                    throw new IOException("Invalid image");
                }
                reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException invalid) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Valid PNG/JPEG evidence required (maximum 4 MiB/20 MP)");
        }
    }
}
