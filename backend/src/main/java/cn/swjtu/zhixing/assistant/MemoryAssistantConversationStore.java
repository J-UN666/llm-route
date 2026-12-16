package cn.swjtu.zhixing.assistant;

import static cn.swjtu.zhixing.assistant.AssistantConversation.*;
import static cn.swjtu.zhixing.assistant.AssistantConversationStore.*;

import cn.swjtu.zhixing.journey.JourneyResponse;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/** Process-local sessions. A turn is checked again after the model runs, outside this store. */
final class MemoryAssistantConversationStore implements AssistantConversationStore {
    private static final Duration LIFETIME = Duration.ofMinutes(30);
    private static final int MAX_SESSIONS = 128;
    private static final int MAX_TURNS = 40;
    private static final int MAX_MESSAGES = 40;

    private record SavedTurn(Query query, Reply reply) {}

    private static final class Session {
        private final byte[] ownerHash;
        private final Map<UUID, SavedTurn> turns = new HashMap<>();
        private final List<Message> messages = new ArrayList<>();
        private Instant updated = Instant.now();
        private State state = State.EMPTY;
        private Reply latest;

        private Session(byte[] ownerHash) {
            this.ownerHash = ownerHash;
        }
    }

    private final Map<UUID, Session> sessions = new HashMap<>();

    @Override
    public synchronized Created create() {
        Instant stale = Instant.now().minus(LIFETIME);
        sessions.values().removeIf(session -> session.updated.isBefore(stale));
        if (sessions.size() >= MAX_SESSIONS) {
            throw new AssistantApiException(HttpStatus.SERVICE_UNAVAILABLE, "CONVERSATION_STORE_BUSY",
                    "临时会话服务繁忙，请稍后重试", true, AssistantIds.requestId());
        }
        Created created = newConversation();
        sessions.put(created.conversationId(), new Session(digest(created.ownerToken())));
        return created;
    }

    @Override
    public synchronized Start start(Owner owner, Query query, String requestId) {
        Session session = session(owner, requestId);
        Reply replay = replay(session, query, requestId);
        if (replay == null) {
            validateNewTurn(session, query.stateVersion(), requestId);
        }
        return new Start(session.state, replay, null);
    }

    @Override
    public synchronized Reply accept(Owner owner, Query query, Start start, AssistantPlanner.Result result) {
        Reply reply = result.reply();
        Session session = session(owner, reply.requestId());
        Reply replay = replay(session, query, reply.requestId());
        if (replay != null) {
            return replay;
        }
        validateNewTurn(session, start.state().version(), reply.requestId());
        State previous = session.state;
        var time = OffsetDateTime.now(AssistantPlanner.BEIJING);
        session.messages.add(new Message(previous.nextSequence(), "USER", result.userText(), time, null, null));
        session.messages.add(new Message(previous.nextSequence() + 1, "ASSISTANT", reply.answer(), time,
                reply.journeyRequestId(), reply.status()));
        if (session.messages.size() > MAX_MESSAGES) {
            session.messages.subList(0, session.messages.size() - MAX_MESSAGES).clear();
        }
        session.turns.put(query.clientRequestId(), new SavedTurn(query, reply));
        session.latest = reply;
        session.state = new State(previous.version() + 1, previous.nextSequence() + 2,
                reply.clarifications().isEmpty() ? "READY" : "AWAITING_CONFIRMATION",
                reply.conditions(), reply.clarifications());
        session.updated = time.toInstant();
        return reply;
    }

    @Override
    public synchronized Snapshot restore(Owner owner, String requestId) {
        Session session = session(owner, requestId);
        State state = session.state;
        return new Snapshot(owner.id(), state.version(), state.state(), state.conditions(),
                state.clarifications(), List.copyOf(session.messages), session.latest);
    }

    @Override
    public synchronized void close(Owner owner, String requestId) {
        Session session = session(owner, requestId);
        State state = session.state;
        if (!state.closed()) {
            session.state = new State(state.version() + 1, state.nextSequence(), "CLOSED", state.conditions(), List.of());
            session.updated = Instant.now();
        }
    }

    @Override
    public synchronized JourneyResponse journey(Owner owner, String journeyId, String requestId) {
        return session(owner, requestId).turns.values().stream().map(SavedTurn::reply)
                .filter(reply -> journeyId.equals(reply.journeyRequestId()) && reply.journey() != null)
                .findFirst().map(Reply::journey)
                .orElseThrow(() -> failure(HttpStatus.NOT_FOUND, "JOURNEY_NOT_FOUND", "找不到此行程快照", requestId));
    }

    @Override
    public boolean ready() {
        return true;
    }

    private Session session(Owner owner, String requestId) {
        Session session = sessions.get(owner.id());
        if (session == null || !MessageDigest.isEqual(owner.hash(), session.ownerHash)
                || session.updated.isBefore(Instant.now().minus(LIFETIME))) {
            throw notFound(requestId);
        }
        return session;
    }

    private static Reply replay(Session session, Query query, String requestId) {
        SavedTurn saved = session.turns.get(query.clientRequestId());
        if (saved == null) {
            return null;
        }
        if (!saved.query().equals(query)) {
            throw failure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "重试标识已用于另一条请求", requestId);
        }
        return saved.reply();
    }

    private static void validateNewTurn(Session session, long version, String requestId) {
        if (session.state.closed()) {
            throw failure(HttpStatus.CONFLICT, "CONVERSATION_CLOSED", "会话已结束，请新建会话", requestId);
        }
        if (session.state.version() != version) {
            throw conflict(requestId);
        }
        if (session.turns.size() >= MAX_TURNS) {
            throw failure(HttpStatus.CONFLICT, "CONVERSATION_LIMIT", "临时会话已达上限，请新建会话", requestId);
        }
    }
}
