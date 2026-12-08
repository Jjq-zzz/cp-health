package com.cp.business.archive;

import com.cp.business.web.ApiException;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/archive/{sessionId}")
public final class ArchiveController {
    private final ArchiveService archives;

    public ArchiveController(ArchiveService archives) {
        this.archives = archives;
    }

    @GetMapping
    ResponseEntity<ArchiveService.Timeline> timeline(@PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(archives.timeline(validate(sessionId)));
    }

    @GetMapping("/export")
    ResponseEntity<String> export(@PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(new MediaType("text", "markdown", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("archive.md").build().toString())
                .body(archives.export(validate(sessionId)));
    }

    @DeleteMapping
    ResponseEntity<Map<String, Object>> delete(@PathVariable("sessionId") String sessionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("deleted", true, "removed", archives.delete(validate(sessionId))));
    }

    private static String validate(String value) {
        try {
            if (UUID.fromString(value).toString().equals(value)) return value;
        } catch (IllegalArgumentException ignored) {
            // 非规范会话编号不传给持久层。
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "会话编号格式无效。");
    }
}
