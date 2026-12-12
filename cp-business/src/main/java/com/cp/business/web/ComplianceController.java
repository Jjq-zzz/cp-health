package com.cp.business.web;

import com.cp.agent.compliance.CompliancePhotoService;
import com.cp.common.envelope.AgentEnvelope;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;

/** 现场照片识别入口。图片只用于防护合规识别，不做医学读片。 */
@RestController
public final class ComplianceController {
    private static final Set<String> ALLOWED_TYPES = Set.of("image/jpeg", "image/jpg", "image/png", "image/webp");
    private static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final int MAX_NOTE = 200;

    private final CompliancePhotoService service;

    public ComplianceController(CompliancePhotoService service) {
        this.service = service;
    }

    @PostMapping(path = "/api/compliance/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public AgentEnvelope photo(@RequestPart("image") MultipartFile image,
                               @RequestParam(value = "note", required = false) String note) throws IOException {
        if (image == null || image.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "请选择一张现场照片。");
        }
        String mediaType = image.getContentType() == null ? ""
                : image.getContentType().split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (!ALLOWED_TYPES.contains(mediaType)) {
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                    "请上传 JPG、PNG 或 WEBP 格式的现场照片。");
        }
        if (image.getSize() > MAX_BYTES) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                    "照片不能超过 5MB，请压缩后再试。");
        }
        if (note != null && note.codePointCount(0, note.length()) > MAX_NOTE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "补充说明不能超过 200 个字。");
        }
        return service.analyze(image.getBytes(), mediaType, note);
    }
}
