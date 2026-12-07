package com.bf.gateway.dto.response;

import java.util.Map;

public record VietQrCallbackResponse(boolean error, Map<String, String> object) {}
