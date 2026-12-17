package cn.swjtu.zhixing.assistant;

import cn.swjtu.zhixing.serviceconfig.PersonalServices;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Profile("!demo")
class SpeechController {
    private final RestClient client;
    private final AssistantProperties properties;
    private final PersonalServices services;

    @Autowired
    SpeechController(RestClient.Builder builder, AssistantProperties properties, PersonalServices services) {
        this(OpenAiToolCallingClient.buildRestClient(builder, properties), properties, services);
    }

    SpeechController(RestClient client, AssistantProperties properties, PersonalServices services) {
        this.client = client;
        this.properties = properties;
        this.services = services;
    }

    record Transcript(String text) {}

    @PostMapping(value = "/api/assistant/transcribe", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<Transcript> transcribe(@RequestParam(value = "file", required = false) MultipartFile file,
            @RequestHeader(name = PersonalServices.OWNER_HEADER, required = false) String token,
            HttpServletRequest request) throws IOException {
        var personal = services.forRequest(token, request);
        String key = personal == null ? properties.getApiKey() : personal.modelKey();
        // Never forward a different provider's credentials to DeepSeek.
        if (key == null || key.isBlank() || (personal == null && (!properties.isConfigured()
                || !properties.chatCompletionsUrl().matches("https://api[.]deepseek[.]com(/v1)?/chat/completions")))) {
            throw failure(HttpStatus.SERVICE_UNAVAILABLE, "ASR_NOT_CONFIGURED", "请先配置 DeepSeek 模型服务", false);
        }
        byte[] audio = file == null ? new byte[0] : file.getBytes();
        if (audio.length <= 44 || audio.length > 1024 * 1024
                || !"RIFF".equals(new String(audio, 0, 4, StandardCharsets.US_ASCII))
                || !"WAVE".equals(new String(audio, 8, 4, StandardCharsets.US_ASCII))) {
            throw failure(HttpStatus.BAD_REQUEST, "INVALID_AUDIO", "录音无效，请重新录制", false);
        }
        var form = new LinkedMultiValueMap<String, Object>();
        form.add("file", new ByteArrayResource(audio) {
            @Override public String getFilename() { return "speech.wav"; }
        });
        JsonNode result;
        try {
            result = client.post().uri("https://api.deepseek.com/v1/tools/asr")
                    .headers(headers -> headers.setBearerAuth(key))
                    .contentType(MediaType.MULTIPART_FORM_DATA).body(form).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 400 || status == 413) {
                throw failure(HttpStatus.BAD_REQUEST, "INVALID_AUDIO", "录音格式不支持，请重新录制", false);
            }
            if (status == 401 || status == 402 || status == 403) {
                throw failure(HttpStatus.BAD_GATEWAY, "ASR_DENIED", "请检查 DeepSeek 密钥、权限和余额", false);
            }
            throw unavailable();
        } catch (RestClientException e) {
            throw unavailable();
        }
        if (result == null || !result.path("text").isTextual()) throw unavailable();
        String text = result.path("text").asText().strip();
        if (text.isEmpty()) {
            throw failure(HttpStatus.UNPROCESSABLE_ENTITY, "NO_SPEECH", "没听清，请靠近麦克风再试一次", true);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Transcript(text));
    }

    private AssistantApiException unavailable() {
        return failure(HttpStatus.BAD_GATEWAY, "ASR_UNAVAILABLE", "语音识别暂不可用，请稍后重试或输入文字", true);
    }

    private AssistantApiException failure(HttpStatus status, String code, String message, boolean retryable) {
        return new AssistantApiException(status, code, message, retryable, AssistantIds.requestId());
    }
}
