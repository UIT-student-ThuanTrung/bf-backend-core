package com.bf.catalog.evidence;

import com.bf.common.dto.ApiResponse;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Map;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(EvidenceSecurity.ROOT)

public class EvidenceController {
    private final EvidenceService service;
    public EvidenceController(EvidenceService service){this.service=service;}
    @io.swagger.v3.oas.annotations.Operation(operationId="catalogEvidenceCapture",requestBody=@io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
        content=@io.swagger.v3.oas.annotations.media.Content(mediaType="application/json",schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=EvidenceModels.CaptureRequest.class))))
    @io.swagger.v3.oas.annotations.Parameters({
        @io.swagger.v3.oas.annotations.Parameter(name="X-Internal-Secret",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",writeOnly=true)),
        @io.swagger.v3.oas.annotations.Parameter(name="X-Tenant-Id",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",format="uuid")),
        @io.swagger.v3.oas.annotations.Parameter(name="X-Branch-Id",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",format="uuid"))
    })
    @PostMapping public ResponseEntity<ApiResponse<Map<String,Object>>> capture(@AuthenticationPrincipal EvidenceSecurity.Principal who,HttpServletRequest request)throws IOException{
        return response(service.capture(who.scope(),EvidenceJson.parse(request.getInputStream().readNBytes(EvidenceJson.MAX_BYTES+1))),null);
    }
    @io.swagger.v3.oas.annotations.Parameters({
        @io.swagger.v3.oas.annotations.Parameter(name="X-Internal-Secret",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",writeOnly=true)),
        @io.swagger.v3.oas.annotations.Parameter(name="X-Tenant-Id",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",format="uuid")),
        @io.swagger.v3.oas.annotations.Parameter(name="X-Branch-Id",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",format="uuid"))
    })
    @io.swagger.v3.oas.annotations.Operation(operationId="catalogEvidenceGet")
    @GetMapping("/{evidenceId}") public ResponseEntity<ApiResponse<Map<String,Object>>> get(@AuthenticationPrincipal EvidenceSecurity.Principal who,@PathVariable String evidenceId,@RequestHeader(value="If-None-Match",required=false) String etag){
        return response(service.get(who.scope(),EvidenceJson.uuid(evidenceId)),etag);
    }
    @io.swagger.v3.oas.annotations.Operation(operationId="catalogEvidenceClaim",requestBody=@io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
        content=@io.swagger.v3.oas.annotations.media.Content(mediaType="application/json",schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=EvidenceModels.ClaimRequest.class))))
    @io.swagger.v3.oas.annotations.Parameters({
        @io.swagger.v3.oas.annotations.Parameter(name="X-Internal-Secret",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",writeOnly=true)),
        @io.swagger.v3.oas.annotations.Parameter(name="X-Tenant-Id",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",format="uuid")),
        @io.swagger.v3.oas.annotations.Parameter(name="X-Branch-Id",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",format="uuid"))
    })
    @PostMapping("/{evidenceId}/binding-claims") public ResponseEntity<ApiResponse<Map<String,Object>>> claim(@AuthenticationPrincipal EvidenceSecurity.Principal who,@PathVariable String evidenceId,@RequestHeader(value="If-Match",required=false) String etag,HttpServletRequest request)throws IOException{
        return response(service.claim(who.scope(),EvidenceJson.uuid(evidenceId),EvidenceJson.parse(request.getInputStream().readNBytes(EvidenceJson.MAX_BYTES+1)),etag),null);
    }
    @io.swagger.v3.oas.annotations.Parameters({
        @io.swagger.v3.oas.annotations.Parameter(name="X-Internal-Secret",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",writeOnly=true)),
        @io.swagger.v3.oas.annotations.Parameter(name="X-Tenant-Id",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",format="uuid")),
        @io.swagger.v3.oas.annotations.Parameter(name="X-Branch-Id",in=io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,required=true,schema=@io.swagger.v3.oas.annotations.media.Schema(type="string",format="uuid"))
    })
    @io.swagger.v3.oas.annotations.Operation(operationId="catalogEvidenceClaimReceipt")
    @GetMapping("/{evidenceId}/binding-claims/{claimRequestId}") public ResponseEntity<ApiResponse<Map<String,Object>>> claimReceipt(@AuthenticationPrincipal EvidenceSecurity.Principal who,@PathVariable String evidenceId,@PathVariable String claimRequestId,@RequestHeader(value="If-None-Match",required=false) String etag){
        return response(service.getClaim(who.scope(),EvidenceJson.uuid(evidenceId),EvidenceJson.uuid(claimRequestId)),etag);
    }
    private ResponseEntity<ApiResponse<Map<String,Object>>> response(EvidenceService.Receipt result,String etag){
        if(result.etag().equals(etag))return ResponseEntity.status(304).eTag(result.etag()).build();
        return ResponseEntity.status(result.created()?201:200).eTag(result.etag()).body(result.created()?ApiResponse.created(result.data(),"Evidence committed"):ApiResponse.success(result.data()));
    }
    @RestControllerAdvice(assignableTypes=EvidenceController.class) @Order(-100)
    static class Errors {
        @ExceptionHandler(EvidenceFailure.class) ResponseEntity<ApiResponse<Void>> failure(EvidenceFailure e){
            return ResponseEntity.status(e.status).body(ApiResponse.error(e.status,"Catalog evidence request rejected",Map.of("errorCode",e.code)));
        }
    }
}
