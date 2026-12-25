package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.service.PatientExtrasService;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 全局异常兜底：所有错误统一信封 {code,message,data}，
 * 业务错误 HTTP 200 + code，未预期异常 HTTP 500 且不泄露内部细节。
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void apiExceptionCodePassesThrough() {
        ResponseEntity<ApiResponse<Object>> r =
                handler.handleApi(new ApiException(403, "无权确认"));
        assertEquals(HttpStatus.OK, r.getStatusCode());
        assertEquals(403, r.getBody().getCode());
        assertEquals("无权确认", r.getBody().getMessage());
        assertNull(r.getBody().getData());

        assertEquals(501, handler.handleApi(
                new ApiException(501, "未配置")).getBody().getCode());
        assertEquals(502, handler.handleApi(
                new ApiException(502, "上游失败")).getBody().getCode());
    }

    @Test
    void shareAccessKeeps404And410() {
        assertEquals(404, handler.handleShare(
                new PatientExtrasService.ShareAccessException(404, "授权不存在"))
                .getBody().getCode());
        assertEquals(410, handler.handleShare(
                new PatientExtrasService.ShareAccessException(410, "授权已撤销"))
                .getBody().getCode());
    }

    @Test
    void securityIs401AndIllegalArgumentIs400() {
        assertEquals(401, handler.handleSecurity(
                new SecurityException("未登录")).getBody().getCode());
        assertEquals(400, handler.handleIllegalArgument(
                new IllegalArgumentException("days 仅支持 7/14/30"))
                .getBody().getCode());
        // NumberFormatException 是 IllegalArgumentException 子类，同样 400
        assertEquals(400, handler.handleIllegalArgument(
                new NumberFormatException("For input string: \"x\""))
                .getBody().getCode());
    }

    @Test
    void frameworkErrorsBecomeEnvelope400() throws Exception {
        ResponseEntity<ApiResponse<Object>> missing = handler.handleMissingParam(
                new MissingServletRequestParameterException("operId", "String"));
        assertEquals(400, missing.getBody().getCode());
        assertTrue(missing.getBody().getMessage().contains("operId"));

        MethodParameter param = new MethodParameter(
                getClass().getDeclaredMethod("dummy", Integer.class), 0);
        ResponseEntity<ApiResponse<Object>> mismatch = handler.handleTypeMismatch(
                new MethodArgumentTypeMismatchException(
                        "abc", Integer.class, "days", param, null));
        assertEquals(400, mismatch.getBody().getCode());
        assertTrue(mismatch.getBody().getMessage().contains("days"));

        ResponseEntity<ApiResponse<Object>> unreadable = handler.handleNotReadable(
                new HttpMessageNotReadableException("bad json",
                        new org.springframework.http.HttpInputMessage() {
                            public java.io.InputStream getBody() {
                                return new java.io.ByteArrayInputStream(new byte[0]);
                            }
                            public org.springframework.http.HttpHeaders getHeaders() {
                                return new org.springframework.http.HttpHeaders();
                            }
                        }));
        assertEquals(400, unreadable.getBody().getCode());
        assertFalse(unreadable.getBody().getMessage().contains("bad json"));
    }

    @SuppressWarnings("unused")
    private void dummy(Integer days) {
    }

    @Test
    void dateParseErrorIs400WithoutEnglishDetail() {
        DateTimeParseException e = assertThrows(DateTimeParseException.class,
                () -> LocalDate.parse("2026/01/01"));
        ResponseEntity<ApiResponse<Object>> r = handler.handleDateParse(e);
        assertEquals(400, r.getBody().getCode());
        assertTrue(r.getBody().getMessage().contains("yyyy-MM-dd"));
    }

    @Test
    void noHandlerIsRealHttp404WithEnvelope() {
        ResponseEntity<ApiResponse<Object>> r = handler.handleNoHandler(
                new NoHandlerFoundException("GET", "/api/nope", null));
        assertEquals(HttpStatus.NOT_FOUND, r.getStatusCode());
        assertEquals(404, r.getBody().getCode());
    }

    @Test
    void unexpectedIs500AndDoesNotLeakDetail() {
        ResponseEntity<ApiResponse<Object>> r = handler.handleUnexpected(
                new RuntimeException("mongodb://user:secret@10.0.0.1 连接失败"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, r.getStatusCode());
        assertEquals(500, r.getBody().getCode());
        assertFalse(r.getBody().getMessage().contains("secret"));
        assertFalse(r.getBody().getMessage().contains("mongodb"));
    }

    @Test
    void nullMessageNeverSurfacesAsLiteralNull() {
        assertEquals("请求失败", ApiResponse.error(400, null).getMessage());
        assertEquals("请求失败", handler.handleIllegalArgument(
                new IllegalArgumentException()).getBody().getMessage());
    }
}
