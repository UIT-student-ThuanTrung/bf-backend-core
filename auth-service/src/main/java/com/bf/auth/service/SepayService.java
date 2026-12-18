package com.bf.auth.service;

import com.bf.auth.config.SepayProperties.Connection;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrCode;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SepayService {
    Optional<Connection> connection(UUID tenant, UUID branch);

    VietQrCode generate(Connection connection, String bankBin, String account, String reference, long amount);

    Optional<VietQrTransfer> authenticate(UUID tenant, UUID branch, String timestamp, String signature, byte[] body);

    List<VietQrTransfer> lookup(UUID tenant, UUID branch, String bankBin, String account, String reference);
}
