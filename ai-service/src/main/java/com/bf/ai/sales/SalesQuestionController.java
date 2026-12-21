package com.bf.ai.sales;

import com.bf.ai.sales.SalesQuestions.Answer;
import com.bf.ai.sales.SalesQuestions.Question;
import com.bf.common.dto.ApiResponse;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ai/sales/questions")
public class SalesQuestionController {
    private final SalesAssistant assistant;

    public SalesQuestionController(SalesAssistant assistant) {
        this.assistant = assistant;
    }

    @GetMapping
    public ApiResponse<List<Answer>> salesHistory(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.success(assistant.history(jwt));
    }

    @PostMapping
    public ApiResponse<Answer> askSales(@AuthenticationPrincipal Jwt jwt, @RequestBody Question question) {
        return ApiResponse.success(assistant.ask(jwt, question.question()));
    }
}
