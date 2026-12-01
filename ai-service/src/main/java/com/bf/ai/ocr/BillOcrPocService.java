package com.bf.ai.ocr;

import com.bf.ai.ocr.OcrModels.GeminiHealth;
import com.bf.ai.ocr.OcrModels.OcrPocResult;
import com.bf.ai.ocr.OcrModels.ProcessedImage;
import com.bf.ai.ocr.OcrModels.ProviderRawResult;
import com.bf.ai.ocr.OcrModels.ValidationSummary;
import org.springframework.stereotype.Service;

@Service
public class BillOcrPocService {
    private final ImagePreprocessor preprocessor;
    private final GeminiVisionBillOcrProvider geminiProvider;
    private final BillMathValidator validator;

    public BillOcrPocService(
            ImagePreprocessor preprocessor,
            GeminiVisionBillOcrProvider geminiProvider,
            BillMathValidator validator
    ) {
        this.preprocessor = preprocessor;
        this.geminiProvider = geminiProvider;
        this.validator = validator;
    }

    public GeminiHealth checkGeminiHealth() {
        return geminiProvider.checkGeminiHealth();
    }

    public OcrPocResult extractBill(byte[] imageBytes, String modelOverride) {
        ProcessedImage processed = preprocessor.preprocess(imageBytes);
        ProviderRawResult rawResult = geminiProvider.extract(processed, modelOverride);
        ValidationSummary validation = validator.validate(rawResult.extraction(), processed.originalBytes());

        return new OcrPocResult(
                rawResult.model(),
                rawResult.pipelineMode(),
                processed.sha256(),
                processed.originalBytes(),
                processed.processedBytes(),
                processed.originalWidth(),
                processed.originalHeight(),
                processed.processedWidth(),
                processed.processedHeight(),
                processed.resized(),
                rawResult.latencyMs(),
                rawResult.latencyMs(),
                rawResult.extraction(),
                validation,
                rawResult.rawModelContent()
        );
    }
}
