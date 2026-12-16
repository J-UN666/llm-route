package cn.swjtu.zhixing.assistant;

import static cn.swjtu.zhixing.assistant.AssistantConversation.*;

import cn.swjtu.zhixing.journey.JourneyResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.HttpStatus;

interface AssistantConversationStore {
    int TRANSACTION_SECONDS = 3;

    record Owner(UUID id, byte[] hash) {
        static Owner from(UUID id, String token, String requestId) {
            if (token == null || !token.matches("[a-zA-Z0-9_-]{43}")) {
                throw notFound(requestId);
            }
            return new Owner(id, digest(token));
        }

        String key() {
            return id.toString();
        }
    }

    record Start(State state, Reply replay, byte[] requestHash) {}

    Created create();
    Start start(Owner owner, Query query, String requestId);
    Reply accept(Owner owner, Query query, Start start, AssistantPlanner.Result result);
    Snapshot restore(Owner owner, String requestId);
    void close(Owner owner, String requestId);
    JourneyResponse journey(Owner owner, String journeyId, String requestId);
    boolean ready();

    static Created newConversation() {
        byte[] bits = new byte[32];
        Tokens.RANDOM.nextBytes(bits);
        return new Created(UUID.randomUUID(), Base64.getUrlEncoder().withoutPadding().encodeToString(bits), 0);
    }

    final class Tokens {
        private static final SecureRandom RANDOM = new SecureRandom();

        private Tokens() {}
    }

    static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("缺少 SHA-256", ex);
        }
    }

    static AssistantApiException notFound(String requestId) {
        return failure(HttpStatus.NOT_FOUND, "CONVERSATION_NOT_FOUND", "找不到此会话，请新建会话", requestId);
    }

    static AssistantApiException conflict(String requestId) {
        return failure(HttpStatus.CONFLICT, "STATE_VERSION_CONFLICT", "会话已更新，请先恢复最新消息", requestId);
    }

    static AssistantApiException failure(HttpStatus status, String code, String message, String requestId) {
        return new AssistantApiException(status, code, message, false, requestId);
    }
}
