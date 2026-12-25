package com.hospital.surgerymobile.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CORS 默认关闭：未配置/空白/裸 * 均不产生跨域来源，
 * 仅显式列出的来源模式生效。
 */
class WebConfigTest {

    @Test
    void emptyConfigMeansNoCors() {
        assertTrue(WebConfig.parsePatterns(null).isEmpty());
        assertTrue(WebConfig.parsePatterns("").isEmpty());
        assertTrue(WebConfig.parsePatterns("  , ").isEmpty());
    }

    @Test
    void bareWildcardIsRejected() {
        assertTrue(WebConfig.parsePatterns("*").isEmpty());
        assertTrue(WebConfig.parsePatterns("*:*").isEmpty());
        assertEquals(List.of("http://localhost:4200"),
                WebConfig.parsePatterns("*, http://localhost:4200"));
    }

    @Test
    void explicitPatternsAreTrimmedAndDeduped() {
        assertEquals(
                List.of("http://localhost:4200", "http://localhost:4201"),
                WebConfig.parsePatterns(
                        " http://localhost:4200 ,http://localhost:4201,"
                                + "http://localhost:4200 "));
    }
}
