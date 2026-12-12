package com.cp.business.material;

import com.cp.business.web.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@Profile("distributed")
@RequestMapping("/api/material/{sessionId}")
public class MaterialJobController {
    private final MaterialJobs jobs;
    public MaterialJobController(MaterialJobs jobs) {
        this.jobs = jobs;
    }

    @GetMapping("/{requestId}")
    ResponseEntity<MaterialJobs.View> get(@PathVariable("sessionId") String sessionId, @PathVariable("requestId") String requestId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.get(validate(sessionId), validate(requestId)));
    }

    private static String validate(String value) {
        try {
            if (UUID.fromString(value).toString().equals(value)) return value;
        } catch (IllegalArgumentException | NullPointerException ignored) {
            // 按请求参数错误处理。
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "会话或请求编号格式无效。");
    }

}
