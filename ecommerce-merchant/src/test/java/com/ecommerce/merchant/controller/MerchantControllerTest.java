package com.ecommerce.merchant.controller;

import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.merchant.dto.request.MerchantRegisterRequest;
import com.ecommerce.merchant.service.MerchantService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MerchantControllerTest {

    private final MerchantService merchantService = mock(MerchantService.class);
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new MerchantController(merchantService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void rejectsRegistrationThatExceedsMerchantColumnLimitsBeforeWriting() throws Exception {
        mockMvc.perform(post("/api/v1/merchants/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s","contactName":"%s","contactPhone":"%s","businessLicense":"%s","logo":"%s"}
                                """.formatted("a".repeat(129), "b".repeat(65), "1".repeat(21),
                                "c".repeat(513), "d".repeat(513))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("name: 店铺名称不能超过 128 个字符")))
                .andExpect(jsonPath("$.message").value(containsString("contactName: 联系人不能超过 64 个字符")))
                .andExpect(jsonPath("$.message").value(containsString("contactPhone: 联系电话不能超过 20 个字符")))
                .andExpect(jsonPath("$.message").value(containsString("businessLicense: 营业执照 URL 不能超过 512 个字符")))
                .andExpect(jsonPath("$.message").value(containsString("logo: 店铺 Logo URL 不能超过 512 个字符")));

        verifyNoInteractions(merchantService);
    }

    @Test
    void acceptsContactNameAtLimitWithSupplementaryCharacters() throws Exception {
        mockMvc.perform(post("/api/v1/merchants/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Test shop","contactName":"%s","contactPhone":"13800000000",
                                 "businessLicense":"https://example.com/license.png"}
                                """.formatted("𠮷".repeat(64))))
                .andExpect(status().isOk());

        verify(merchantService).register(any(MerchantRegisterRequest.class));
    }
}
