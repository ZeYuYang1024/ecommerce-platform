package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.dto.response.ReconciliationVO;
import com.ecommerce.payment.service.ReconciliationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;

import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MerchantReconciliationControllerTest {

    private static final String LIST = "/api/v1/admin/merchant/reconciliation";
    private static final String DETAIL = LIST + "/73";
    private static final long HEADER_MERCHANT_ID = 4_294_967_301L;

    @Mock
    private ReconciliationService reconciliationService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MerchantReconciliationController(reconciliationService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void shouldListMerchantReconciliationBatches() throws Exception {
        ReconciliationVO row = new ReconciliationVO();
        row.setId(1L);
        row.setBatchNo("REC001");
        Page<ReconciliationVO> page = new Page<>(1, 10, 1);
        page.setRecords(Collections.singletonList(row));
        when(reconciliationService.listByMerchant(2001L, 1, 10)).thenReturn(page);

        mockMvc.perform(get("/api/v1/admin/merchant/reconciliation")
                        .header("X-Merchant-Id", 2001L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records[0].batchNo").value("REC001"));

        verify(reconciliationService).listByMerchant(2001L, 1, 10);
    }

    @Test
    void shouldGetMerchantReconciliationDetail() throws Exception {
        ReconciliationVO detail = new ReconciliationVO();
        detail.setId(1L);
        detail.setBatchNo("REC001");
        when(reconciliationService.getReconciliationDetailByMerchant(2001L, 1L)).thenReturn(detail);

        mockMvc.perform(get("/api/v1/admin/merchant/reconciliation/1")
                        .header("X-Merchant-Id", 2001L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.batchNo").value("REC001"));

        verify(reconciliationService).getReconciliationDetailByMerchant(2001L, 1L);
    }

    @Test
    void shouldReturnExplicitFailureWhenMerchantReconciliationDetailIsNotVisible() throws Exception {
        when(reconciliationService.getReconciliationDetailByMerchant(2001L, 99L)).thenReturn(null);

        mockMvc.perform(get("/api/v1/admin/merchant/reconciliation/99")
                        .header("X-Merchant-Id", 2001L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(50010006));

        verify(reconciliationService).getReconciliationDetailByMerchant(2001L, 99L);
    }

    @Test
    void shouldListForHeaderMerchantDespiteConflictingQueryMerchant() throws Exception {
        ReconciliationVO row = new ReconciliationVO();
        row.setId(73L);
        row.setBatchNo("REC073");
        Page<ReconciliationVO> page = new Page<>(3, 17, 35);
        page.setRecords(Collections.singletonList(row));
        when(reconciliationService.listByMerchant(HEADER_MERCHANT_ID, 3, 17)).thenReturn(page);

        mockMvc.perform(get(LIST)
                        .header("X-Merchant-Id", HEADER_MERCHANT_ID)
                        .param("merchantId", "2001")
                        .param("page", "3")
                        .param("size", "17"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.current").value(3))
                .andExpect(jsonPath("$.data.size").value(17))
                .andExpect(jsonPath("$.data.records[0].batchNo").value("REC073"));

        verify(reconciliationService, only()).listByMerchant(HEADER_MERCHANT_ID, 3, 17);
    }

    @Test
    void shouldGetDetailForHeaderMerchantDespiteConflictingQueryMerchant() throws Exception {
        ReconciliationVO detail = new ReconciliationVO();
        detail.setId(73L);
        detail.setBatchNo("REC073");
        when(reconciliationService.getReconciliationDetailByMerchant(HEADER_MERCHANT_ID, 73L))
                .thenReturn(detail);

        mockMvc.perform(get(DETAIL)
                        .header("X-Merchant-Id", HEADER_MERCHANT_ID)
                        .param("merchantId", "2001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(73))
                .andExpect(jsonPath("$.data.batchNo").value("REC073"));

        verify(reconciliationService, only()).getReconciliationDetailByMerchant(HEADER_MERCHANT_ID, 73L);
    }

    @ParameterizedTest
    @CsvSource({
            "invalid, 10",
            "2147483648, 10",
            "1, invalid",
            "1, 2147483648"
    })
    void shouldRejectInvalidPagination(String page, String size) throws Exception {
        mockMvc.perform(get(LIST)
                        .header("X-Merchant-Id", HEADER_MERCHANT_ID)
                        .param("page", page)
                        .param("size", size))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(reconciliationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid", "9223372036854775808"})
    void shouldRejectInvalidReconciliationId(String id) throws Exception {
        mockMvc.perform(get(LIST + "/{id}", id)
                        .header("X-Merchant-Id", HEADER_MERCHANT_ID))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(reconciliationService);
    }

    @Test
    void shouldPreserveReconciliationIdBeyondIntegerRange() throws Exception {
        long id = 4_294_967_302L;
        ReconciliationVO detail = new ReconciliationVO();
        detail.setId(id);
        when(reconciliationService.getReconciliationDetailByMerchant(HEADER_MERCHANT_ID, id))
                .thenReturn(detail);

        mockMvc.perform(get(LIST + "/{id}", id)
                        .header("X-Merchant-Id", HEADER_MERCHANT_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(id));

        verify(reconciliationService, only()).getReconciliationDetailByMerchant(HEADER_MERCHANT_ID, id);
    }

    @ParameterizedTest
    @ValueSource(strings = {LIST, DETAIL})
    void shouldRejectQueryMerchantWithoutMerchantHeader(String path) throws Exception {
        mockMvc.perform(get(path).param("merchantId", "2001"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(reconciliationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {LIST, DETAIL})
    void shouldReturnBadRequestForNonNumericMerchantHeader(String path) throws Exception {
        mockMvc.perform(get(path)
                        .header("X-Merchant-Id", "invalid")
                        .param("merchantId", "2001"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(reconciliationService);
    }
}
