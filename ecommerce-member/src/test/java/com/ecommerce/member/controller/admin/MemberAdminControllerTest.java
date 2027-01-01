package com.ecommerce.member.controller.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.member.dto.request.PointsGrantRequest;
import com.ecommerce.member.dto.response.MemberProfileVO;
import com.ecommerce.member.entity.PointsTransaction;
import com.ecommerce.member.mapper.PointsTransactionMapper;
import com.ecommerce.member.service.AdminMemberProfileQueryService;
import com.ecommerce.member.service.LevelService;
import com.ecommerce.member.service.PointsService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

@ExtendWith(MockitoExtension.class)
class MemberAdminControllerTest {

    @Mock
    private LevelService levelService;

    @Mock
    private PointsService pointsService;

    @Mock
    private AdminMemberProfileQueryService profileQueryService;

    @Mock
    private PointsTransactionMapper pointsTransactionMapper;

    @InjectMocks
    private MemberAdminController controller;

    @Test
    void grantsSameCampaignToDifferentRecipients() {
        when(pointsTransactionMapper.exists(any())).thenReturn(false);
        assertThat(controller.grantPoints(grant(2001L)).getCode()).isEqualTo(200);
        assertThat(controller.grantPoints(grant(2002L)).getCode()).isEqualTo(200);
        verify(pointsService).earn(2001L, 10, "CAMPAIGN", "november", "GRANT:2001:november", "后台发放积分");
        verify(pointsService).earn(2002L, 10, "CAMPAIGN", "november", "GRANT:2002:november", "后台发放积分");
    }

    @Test
    void skipsLegacyGrantOnlyForItsOriginalRecipient() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "points"), PointsTransaction.class);
        when(pointsTransactionMapper.exists(any())).thenAnswer(call -> {
            LambdaQueryWrapper<PointsTransaction> query = call.getArgument(0);
            assertThat(query.getSqlSegment()).contains("biz_key", "user_id");
            assertThat(query.getParamNameValuePairs()).containsValue("CAMPAIGN:november:EARN").containsValue(2001L);
            return true;
        });

        assertThat(controller.grantPoints(grant(2001L)).getCode()).isEqualTo(200);
        verifyNoInteractions(pointsService);
    }

    private PointsGrantRequest grant(long userId) {
        PointsGrantRequest request = new PointsGrantRequest();
        request.setUserId(userId);
        request.setAmount(10);
        request.setSourceId("november");
        return request;
    }

    @Test
    void bindsProfileFiltersAndPagination() throws Exception {
        var mvc = standaloneSetup(controller).build();
        when(profileQueryService.listProfiles(1, 20, null)).thenReturn(new Page<>(1, 20));
        Page<MemberProfileVO> page = new Page<>(3, 5, 12);
        page.setRecords(List.of(new MemberProfileVO()));
        when(profileQueryService.listProfiles(3, 5, "SILVER")).thenReturn(page);

        mvc.perform(get("/api/v1/admin/member/profiles"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.size").value(20));
        mvc.perform(get("/api/v1/admin/member/profiles").param("page", "3").param("size", "5")
                        .param("levelCode", "SILVER").param("keyword", "ignored"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.current").value(3))
                .andExpect(jsonPath("$.data.total").value(12))
                .andExpect(jsonPath("$.data.records.length()").value(1));
    }

    @Test
    void returnsProfileOrBusiness404() throws Exception {
        var mvc = standaloneSetup(controller).build();
        MemberProfileVO profile = new MemberProfileVO();
        profile.setUserId(2001L);
        when(profileQueryService.getProfile(2001L)).thenReturn(profile);

        mvc.perform(get("/api/v1/admin/member/profiles/2001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userId").value(2001));
        mvc.perform(get("/api/v1/admin/member/profiles/2002"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("会员档案不存在"));
    }
}
