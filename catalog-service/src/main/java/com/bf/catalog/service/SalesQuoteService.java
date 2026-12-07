package com.bf.catalog.service;

import com.bf.catalog.dto.request.QuoteV2Request;
import com.bf.catalog.dto.request.SalesQuoteRequest;
import com.bf.catalog.dto.response.QuoteFacts;
import com.bf.catalog.dto.response.SalesQuoteResponse;

import java.util.UUID;

public interface SalesQuoteService {

    QuoteFacts quoteV2(QuoteV2Request request);

    SalesQuoteResponse quote(UUID tenantId, UUID branchId, SalesQuoteRequest request);
}
