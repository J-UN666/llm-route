package cn.swjtu.zhixing.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import cn.swjtu.zhixing.serviceconfig.PersonalServices;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class SpeechControllerTests {
    private final AssistantProperties properties = new AssistantProperties();
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockMultipartFile audio = new MockMultipartFile("file",
            ("RIFF1234WAVE" + "0".repeat(36)).getBytes(StandardCharsets.US_ASCII));
    private SpeechController controller;
    private MockRestServiceServer server;

    @BeforeEach
    void setup() {
        properties.setBaseUrl("https://api.deepseek.com/v1");
        properties.setApiKey("test-key");
        properties.setModel("test-model");
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        controller = new SpeechController(builder.build(), properties, new PersonalServices());
    }

    @Test
    void postsMultipartAndReturnsOnlyTrimmedText() throws Exception {
        server.expect(requestTo("https://api.deepseek.com/v1/tools/asr"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-key"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"file\"; filename=\"speech.wav\"")))
                .andRespond(withSuccess("{\"text\":\"  春熙路  \",\"duration_ms\":300}", MediaType.APPLICATION_JSON));
        var reply = controller.transcribe(audio, null, request);
        assertThat(reply.getBody().text()).isEqualTo("春熙路");
        assertThat(reply.getHeaders().getCacheControl()).isEqualTo("no-store");
        server.verify();
    }

    @Test
    void rejectsMissingAudioAndOtherProviderBeforeUpload() {
        assertThatThrownBy(() -> controller.transcribe(null, null, request))
                .isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_AUDIO"));
        properties.setBaseUrl("https://api.deepseek.com.example.org");
        assertThatThrownBy(() -> controller.transcribe(audio, null, request))
                .isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.code()).isEqualTo("ASR_NOT_CONFIGURED"));
    }

    @Test
    void silenceIsNotAQuery() {
        server.expect(anything()).andRespond(withSuccess("{\"text\":\" \"}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> controller.transcribe(audio, null, request))
                .isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.code()).isEqualTo("NO_SPEECH"));
    }

    @Test
    void upstreamErrorsDoNotRevealResponse() {
        server.expect(anything()).andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("secret"));
        assertThatThrownBy(() -> controller.transcribe(audio, null, request))
                .isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.code()).isEqualTo("ASR_DENIED"))
                .hasMessageNotContaining("secret");
    }
}
