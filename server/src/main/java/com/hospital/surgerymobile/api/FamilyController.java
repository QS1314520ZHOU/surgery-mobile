package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.service.PatientExtrasService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 家属分享只读入口：凭分享 token 访问脱敏进度，不需要患者 token。 */
@RestController
@RequestMapping("/api/family")
public class FamilyController {

    private final PatientExtrasService extras;

    public FamilyController(PatientExtrasService extras) {
        this.extras = extras;
    }

    @GetMapping("/{shareToken}")
    public ApiResponse<Map<String, Object>> familyView(
            @PathVariable("shareToken") String shareToken) {
        try {
            return ApiResponse.ok(extras.familyView(shareToken));
        } catch (PatientExtrasService.ShareAccessException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        }
    }
}
