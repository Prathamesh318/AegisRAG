package com.rebac.gateway.service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * Lightweight AWS S3v4 HTTP client for storing, fetching, and deleting
 * raw document blobs in MinIO without requiring extra SDK dependencies.
 */
@Service
@Slf4j
public class MinioStorageService {

    private static final DateTimeFormatter AMZ_DATE_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");
    private static final DateTimeFormatter DATESTAMP_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String REGION = "us-east-1";
    private static final String SERVICE = "s3";

    @Value("${app.minio.endpoint:http://milvus-minio:9000}")
    private String endpoint;

    @Value("${app.minio.access-key:minioadmin}")
    private String accessKey;

    @Value("${app.minio.secret-key:minioadmin}")
    private String secretKey;

    @Value("${app.minio.bucket:rag-documents}")
    private String bucket;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private volatile boolean bucketReady = false;

    @PostConstruct
    void init() {
        try {
            ensureBucket();
        } catch (Exception e) {
            log.warn("MinIO bucket initialization deferred: {}", e.getMessage());
        }
    }

    public String getBucket() {
        return bucket;
    }

    public boolean ensureBucket() {
        if (bucketReady) {
            return true;
        }
        try {
            HttpResponse<byte[]> res = sendSigned("PUT", "/" + encodeSegment(bucket), new byte[0], null);
            int code = res.statusCode();
            if (code == 200 || code == 204 || code == 409) {
                bucketReady = true;
                log.info("MinIO bucket ready: {}", bucket);
                return true;
            }
            log.warn("MinIO ensureBucket returned status {}", code);
            return false;
        } catch (Exception e) {
            log.warn("MinIO ensureBucket failed: {}", e.getMessage());
            return false;
        }
    }

    public boolean putObject(String objectKey, byte[] data, String contentType) {
        try {
            if (!ensureBucket()) {
                return false;
            }
            String path = "/" + encodeSegment(bucket) + "/" + encodeKey(objectKey);
            HttpResponse<byte[]> res = sendSigned("PUT", path, data,
                    contentType != null && !contentType.isBlank() ? contentType : "application/octet-stream");
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                log.debug("Stored object in MinIO: {}/{} ({} bytes)", bucket, objectKey, data.length);
                return true;
            }
            log.warn("MinIO putObject failed for {}: status={}", objectKey, res.statusCode());
            return false;
        } catch (Exception e) {
            log.warn("MinIO putObject error for {}: {}", objectKey, e.getMessage());
            return false;
        }
    }

    public Optional<MinioObject> getObject(String objectKey) {
        try {
            String path = "/" + encodeSegment(bucket) + "/" + encodeKey(objectKey);
            HttpResponse<byte[]> res = sendSigned("GET", path, new byte[0], null);
            if (res.statusCode() == 200) {
                String contentType = res.headers().firstValue("Content-Type")
                        .orElse("application/octet-stream");
                return Optional.of(new MinioObject(res.body(), contentType));
            }
            return Optional.empty();
        } catch (Exception e) {
            log.warn("MinIO getObject failed for {}: {}", objectKey, e.getMessage());
            return Optional.empty();
        }
    }

    public boolean deleteObject(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return false;
        }
        try {
            String path = "/" + encodeSegment(bucket) + "/" + encodeKey(objectKey);
            HttpResponse<byte[]> res = sendSigned("DELETE", path, new byte[0], null);
            return res.statusCode() == 200 || res.statusCode() == 204 || res.statusCode() == 404;
        } catch (Exception e) {
            log.warn("MinIO deleteObject failed for {}: {}", objectKey, e.getMessage());
            return false;
        }
    }

    private HttpResponse<byte[]> sendSigned(
            String method, String canonicalPath, byte[] payload, String contentType) throws Exception {

        String base = endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
        URI target = URI.create(base + canonicalPath);
        String host = target.getAuthority();

        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        String amzDate = AMZ_DATE_FMT.format(now);
        String dateStamp = DATESTAMP_FMT.format(now);
        String payloadHash = sha256Hex(payload);

        String canonicalHeaders = "host:" + host + "\n"
                + "x-amz-content-sha256:" + payloadHash + "\n"
                + "x-amz-date:" + amzDate + "\n";
        String signedHeaders = "host;x-amz-content-sha256;x-amz-date";

        String canonicalRequest = method + "\n"
                + canonicalPath + "\n"
                + "\n"
                + canonicalHeaders + "\n"
                + signedHeaders + "\n"
                + payloadHash;

        String credentialScope = dateStamp + "/" + REGION + "/" + SERVICE + "/aws4_request";
        String stringToSign = "AWS4-HMAC-SHA256\n"
                + amzDate + "\n"
                + credentialScope + "\n"
                + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));

        byte[] signingKey = getSignatureKey(secretKey, dateStamp, REGION, SERVICE);
        String signature = HexFormat.of().formatHex(hmacSha256(signingKey, stringToSign));

        String authorization = "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + credentialScope
                + ", SignedHeaders=" + signedHeaders
                + ", Signature=" + signature;

        HttpRequest.Builder req = HttpRequest.newBuilder(target)
                .timeout(Duration.ofSeconds(15))
                .header("x-amz-date", amzDate)
                .header("x-amz-content-sha256", payloadHash)
                .header("Authorization", authorization);

        if (contentType != null && !contentType.isBlank()) {
            req.header("Content-Type", contentType);
        }

        if ("PUT".equals(method)) {
            req.PUT(HttpRequest.BodyPublishers.ofByteArray(payload));
        } else if ("DELETE".equals(method)) {
            req.DELETE();
        } else {
            req.GET();
        }

        return httpClient.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String encodeKey(String key) {
        String[] parts = key.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(encodeSegment(parts[i]));
        }
        return sb.toString();
    }

    private static String encodeSegment(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(data));
    }

    private static byte[] hmacSha256(byte[] key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] getSignatureKey(String key, String dateStamp, String region, String service)
            throws Exception {
        byte[] kSecret = ("AWS4" + key).getBytes(StandardCharsets.UTF_8);
        byte[] kDate = hmacSha256(kSecret, dateStamp);
        byte[] kRegion = hmacSha256(kDate, region);
        byte[] kService = hmacSha256(kRegion, service);
        return hmacSha256(kService, "aws4_request");
    }

    public record MinioObject(byte[] data, String contentType) {}
}
