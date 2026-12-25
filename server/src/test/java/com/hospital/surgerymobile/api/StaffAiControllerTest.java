package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.service.BusinessLoopService;
import com.hospital.surgerymobile.service.KnowledgeService;
import com.hospital.surgerymobile.service.PlatformNotifyService;
import com.hospital.surgerymobile.service.QualityConsultService;
import com.hospital.surgerymobile.service.RealtimeEventService;
import com.hospital.surgerymobile.service.StaffAiService;
import com.hospital.surgerymobile.service.StaffAssistService;
import com.hospital.surgerymobile.service.StaffExtrasService;
import com.hospital.surgerymobile.service.StaffHandoverService;
import com.hospital.surgerymobile.service.StaffService;
import com.hospital.surgerymobile.service.StaffWorkbenchService;
import com.hospital.surgerymobile.service.WechatService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 医护 AI 接口 Controller 层审计：先鉴权后解析参数（未登录一律 401，
 * 不被 days/body 类型错误抢先成 400）；文本参数非字符串一律 400，
 * 不强转后喂模型或伪装成 404。
 */
class StaffAiControllerTest {

    private final StaffAiService ai = mock(StaffAiService.class);

    private StaffController controller() {
        return new StaffController(
                mock(StaffService.class), mock(StaffWorkbenchService.class),
                mock(StaffExtrasService.class), mock(KnowledgeService.class),
                mock(StaffHandoverService.class), mock(BusinessLoopService.class),
                mock(QualityConsultService.class), mock(RealtimeEventService.class),
                mock(WechatService.class), mock(PlatformNotifyService.class),
                mock(StaffAssistService.class), ai);
    }

    @Test
    void unauthenticatedIs401BeforeParameterErrors() {
        doThrow(new SecurityException("未登录")).when(ai).requireStaff(any());
        StaffController c = controller();
        // days 非法 + 未登录 -> 401 而非 400
        ApiResponse<Map<String, Object>> r =
                c.aiQualityAnalysis(Map.of("days", "abc"), null);
        assertEquals(401, r.getCode());
        // operId 类型非法 + 未登录 -> 401 而非 400
        assertEquals(401, c.aiPreopChecklist(Map.of("operId", 123), null).getCode());
        verify(ai, never()).qualityAnalysis(any(), any());
        verify(ai, never()).preopChecklist(any(), any());
    }

    @Test
    void nonStringTextParamsAre400() {
        StaffController c = controller();
        assertEquals(400, c.aiPreopChecklist(Map.of("operId", 123), "token").getCode());
        assertEquals(400, c.aiHandoverDraft(
                Map.of("shift", Map.of("x", 1)), "token").getCode());
        assertEquals(400, c.aiVisitStructure(
                Map.of("operId", "op1", "text", 123), "token").getCode());
        assertEquals(400, c.aiScheduleExplain(
                Map.of("date", 20261225), "token").getCode());
        verify(ai, never()).preopChecklist(anyString(), anyString());
        verify(ai, never()).handoverDraft(anyString(), anyString());
        verify(ai, never()).visitStructure(anyString(), anyString(), anyString());
        verify(ai, never()).scheduleExplain(anyString(), anyString());
    }
}
