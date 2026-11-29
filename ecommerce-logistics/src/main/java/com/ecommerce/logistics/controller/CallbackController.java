package com.ecommerce.logistics.controller;

import com.ecommerce.common.result.Result;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.logistics.common.LogisticsErrorCode;
import com.ecommerce.logistics.service.ShippingService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.BufferedReader;

@Slf4j
@RestController
@RequestMapping("/api/v1/callback/logistics")
@RequiredArgsConstructor
public class CallbackController {

    private final ShippingService shippingService;

    @PostMapping("/{aggregationProviderCode}")
    public ResponseEntity<Result<String>> callback(@PathVariable String aggregationProviderCode, HttpServletRequest request) {
        try {
            StringBuilder body = new StringBuilder();
            BufferedReader reader = request.getReader();
            String line;
            while ((line = reader.readLine()) != null) body.append(line);
            String rawBody = body.toString();
            String signature = request.getHeader("X-Signature");
            shippingService.processCallback(aggregationProviderCode, rawBody, signature);
            return ResponseEntity.ok(Result.ok("success"));
        } catch (BusinessException e) {
            if (e.getErrorCode() == LogisticsErrorCode.CALLBACK_SIGNATURE_INVALID) {
                log.warn("Rejected logistics callback with invalid signature: aggregationProvider={}", aggregationProviderCode);
                return ResponseEntity.badRequest().body(Result.fail(e.getErrorCode()));
            }
            log.error("Callback processing error: aggregationProvider={}", aggregationProviderCode, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Result.fail(500, "Callback processing failed"));
        } catch (Exception e) {
            log.error("Callback processing error: aggregationProvider={}", aggregationProviderCode, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Result.fail(500, "Callback processing failed"));
        }
    }
}
