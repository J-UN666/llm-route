package cn.swjtu.zhixing.system;

import cn.swjtu.zhixing.transit.AmapProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 网页端地图底图配置与高德 JS API 2.0 安全密钥代理。
 * 安全密钥只留在服务端，不向前端或代码库暴露。
 */
@RestController
public class MapConfigController {
    private static final String PROXY_PREFIX = "/_AMapService";
    private static final String STYLE_PATH = "/v4/map/styles";
    private static final Pattern PROXY_PATH = Pattern.compile("/v[345](?:/[a-zA-Z0-9_-]+)+/?");
    private final AmapProperties amapProperties;
    private final HttpClient httpClient;

    public MapConfigController(AmapProperties amapProperties) {
        this.amapProperties = amapProperties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @GetMapping("/api/map/config")
    public ResponseEntity<Map<String, Object>> mapConfig() {
        boolean amapReady = !amapProperties.getJsKey().isBlank() && !amapProperties.getJsSecurityCode().isBlank();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("provider", amapReady ? "AMAP" : "MAPLIBRE");
        body.put("amapJsKey", amapReady ? amapProperties.getJsKey() : null);
        body.put("serviceHost", amapReady ? PROXY_PREFIX : null);
        body.put("serverConfigured", amapReady);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    @GetMapping("/_AMapService/**")
    public ResponseEntity<byte[]> proxyAmapService(HttpServletRequest request) {
        String jsKey = amapProperties.getJsKey();
        String securityCode = amapProperties.getJsSecurityCode();
        if (jsKey.isBlank() || securityCode.isBlank()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"status\":\"0\",\"info\":\"AMAP_JS_SECURITY_CODE_NOT_CONFIGURED\"}"
                            .getBytes(StandardCharsets.UTF_8));
        }

        String uri = request.getRequestURI();
        String subPath = uri.startsWith(PROXY_PREFIX) ? uri.substring(PROXY_PREFIX.length()) : "";
        if (!PROXY_PATH.matcher(subPath).matches()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"status\":\"0\",\"info\":\"INVALID_AMAP_PROXY_PATH\"}"
                            .getBytes(StandardCharsets.UTF_8));
        }

        String targetHost = subPath.equals(STYLE_PATH) || subPath.startsWith(STYLE_PATH + "/")
                ? "https://webapi.amap.com"
                : "https://restapi.amap.com";

        try {
            String rawQuery = sanitizeQuery(request.getQueryString());
            String credentials = "key=" + URLEncoder.encode(jsKey, StandardCharsets.UTF_8)
                    + "&jscode=" + URLEncoder.encode(securityCode, StandardCharsets.UTF_8);
            String query = rawQuery.isEmpty() ? credentials : rawQuery + "&" + credentials;
            URI targetUri = URI.create(targetHost + subPath + "?" + query);
            HttpRequest upstream = HttpRequest.newBuilder(targetUri)
                    .GET()
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "*/*")
                    .build();
            HttpResponse<byte[]> response = httpClient.send(upstream, HttpResponse.BodyHandlers.ofByteArray());
            HttpHeaders headers = new HttpHeaders();
            response.headers().firstValue("content-type").ifPresent(ct -> headers.set(HttpHeaders.CONTENT_TYPE, ct));
            headers.setCacheControl(CacheControl.noStore());
            headers.set("X-Content-Type-Options", "nosniff");
            return ResponseEntity.status(response.statusCode())
                    .headers(headers)
                    .body(response.body());
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).build();
        } catch (IOException ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"status\":\"0\",\"info\":\"AMAP_UPSTREAM_UNAVAILABLE\"}"
                            .getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String sanitizeQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return "";
        }
        StringBuilder cleaned = new StringBuilder();
        for (String part : rawQuery.split("&")) {
            if (part.isBlank()) {
                continue;
            }
            int eq = part.indexOf('=');
            String name = URLDecoder.decode(eq >= 0 ? part.substring(0, eq) : part, StandardCharsets.UTF_8);
            if ("key".equalsIgnoreCase(name) || "jscode".equalsIgnoreCase(name)) {
                continue;
            }
            if (!cleaned.isEmpty()) {
                cleaned.append('&');
            }
            cleaned.append(part);
        }
        return cleaned.toString();
    }
}
