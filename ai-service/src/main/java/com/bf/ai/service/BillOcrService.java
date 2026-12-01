package com.bf.ai.service;

import com.bf.ai.dto.request.BillOcrReviewRequest;
import com.bf.ai.dto.response.BillOcrResponse;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.multipart.MultipartFile;

public interface BillOcrService {

    BillOcrResponse extract(Jwt jwt, MultipartFile file);

    void recordReview(Jwt jwt, BillOcrReviewRequest request);
}
