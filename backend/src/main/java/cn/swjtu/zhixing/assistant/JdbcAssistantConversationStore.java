package cn.swjtu.zhixing.assistant;

import static cn.swjtu.zhixing.assistant.AssistantConversation.*;
import static cn.swjtu.zhixing.assistant.AssistantConversationStore.*;

import cn.swjtu.zhixing.journey.JourneyResponse;
import cn.swjtu.zhixing.system.ConversationDataSourceConfiguration;
import cn.swjtu.zhixing.system.ConversationDataSourceConfiguration.ConfiguredDatabase;
import cn.swjtu.zhixing.transit.TransitPreference;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.DependsOn;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Conditional(ConfiguredDatabase.class)
@DependsOn("localConversationSchema")
class JdbcAssistantConversationStore implements AssistantConversationStore {
    private static final Logger log = LoggerFactory.getLogger(JdbcAssistantConversationStore.class);
    private static final int STARTUP_CHECK_ATTEMPTS = 3;
    private static final int RETENTION_DAYS = 30;
    private static final String ACTIVE = " AND updated_at_utc >= ?";
    private record Pending(List<Clarification> items) {}
    private record SavedTurn(byte[] requestHash, Reply reply) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final boolean embedded;

    JdbcAssistantConversationStore(JdbcTemplate jdbc, ObjectMapper mapper, DataSourceProperties properties) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.embedded = ConversationDataSourceConfiguration.usesEmbeddedDatabase(properties);
    }

    @Transactional(timeout = TRANSACTION_SECONDS)
    public Created create() {
        Created created = newConversation();
        LocalDateTime now = utcNow();
        jdbc.update("""
                INSERT INTO conversation (conversation_id, owner_token_hash, created_at_utc, updated_at_utc)
                VALUES (?, ?, ?, ?)
                """, created.conversationId().toString(), digest(created.ownerToken()), now, now);
        return created;
    }

    @Transactional(readOnly = true, timeout = TRANSACTION_SECONDS)
    public Start start(Owner owner, Query query, String requestId) {
        State state = load(owner, requestId);
        byte[] fingerprint = digest(json(query));
        Reply replay = replay(owner, query, fingerprint, requestId);
        if (replay == null) {
            if (state.closed()) {
                throw failure(HttpStatus.CONFLICT, "CONVERSATION_CLOSED", "会话已结束，请新建会话", requestId);
            }
            if (state.version() != query.stateVersion()) {
                throw conflict(requestId);
            }
        }
        return new Start(state, replay, fingerprint);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = TRANSACTION_SECONDS)
    public Reply accept(Owner owner, Query query, Start start, AssistantPlanner.Result result) {
        Reply reply = result.reply();
        State previous = start.state();
        Conditions conditions = reply.conditions();
        String state = reply.clarifications().isEmpty() ? "READY" : "AWAITING_CONFIRMATION";
        if (embedded && state.equals("READY") && !completedConditions(conditions)) {
            throw new DataIntegrityViolationException("已完成的会话轮次缺少行程条件");
        }
        String pending = reply.clarifications().isEmpty() ? null : json(new Pending(reply.clarifications()));
        LocalDateTime now = utcNow();
        int updated = jdbc.update("""
                UPDATE conversation SET origin_place_id=?, destination_place_id=?, departure_at_utc=?,
                    preference=?, state=?, pending_confirmation=?, state_version=state_version+1,
                    next_message_seq=next_message_seq+2, updated_at_utc=?
                WHERE conversation_id=? AND owner_token_hash=? AND state_version=? AND state <> 'CLOSED'
                """ + ACTIVE, conditions.originId(), conditions.destinationId(), utc(conditions.departureTime()),
                conditions.preference().name(), state, pending, now, owner.key(), owner.hash(), previous.version(),
                now.minusDays(RETENTION_DAYS));
        if (updated == 0) {
            load(owner, reply.requestId());
            Reply replay = replay(owner, query, start.requestHash(), reply.requestId());
            if (replay != null) {
                return replay;
            }
            throw conflict(reply.requestId());
        }

        append(owner, previous.nextSequence(), "USER", result.userText(), now);
        append(owner, previous.nextSequence() + 1, "ASSISTANT", reply.answer(), now);
        if (reply.journeyRequestId() != null) {
            saveJourney(owner, previous, result);
        }
        jdbc.update("""
                INSERT INTO conversation_turn (conversation_id, client_request_id, request_hash,
                    assistant_sequence, journey_request_id, response_snapshot)
                VALUES (?, ?, ?, ?, ?, ?)
                """, owner.key(), query.clientRequestId().toString(), start.requestHash(),
                previous.nextSequence() + 1, reply.journeyRequestId(), json(reply.withJourney(null)));
        return reply;
    }

    private static boolean completedConditions(Conditions conditions) {
        MeetingConditions meeting = conditions.meeting();
        if (meeting != null) {
            return meeting.campusOriginId() != null && meeting.cityOriginId() != null && meeting.category() != null;
        }
        return conditions.originId() != null && conditions.destinationId() != null && conditions.departureTime() != null;
    }

    @Transactional(readOnly = true, timeout = TRANSACTION_SECONDS)
    public Snapshot restore(Owner owner, String requestId) {
        State state = load(owner, requestId);
        List<Message> descending = jdbc.query("""
                SELECT m.sequence_no, m.role, m.content, m.created_at_utc, t.journey_request_id, t.response_snapshot
                FROM conversation_message m
                LEFT JOIN conversation_turn t ON t.conversation_id=m.conversation_id
                    AND t.assistant_sequence=m.sequence_no
                WHERE m.conversation_id=? AND m.role IN ('USER', 'ASSISTANT')
                ORDER BY m.sequence_no DESC LIMIT 40
                """, (rs, index) -> {
            String status = snapshotTree(rs.getString("response_snapshot")).path("status").asText(null);
            return new Message(rs.getLong("sequence_no"), rs.getString("role"), rs.getString("content"),
                    beijing(rs, "created_at_utc"), rs.getString("journey_request_id"),
                    status == null ? null : Status.valueOf(status));
        }, owner.key());
        Reply latest = jdbc.query("""
                SELECT t.request_hash, t.response_snapshot, j.result_snapshot
                FROM conversation_turn t
                LEFT JOIN journey_query j ON j.request_id=t.journey_request_id
                WHERE t.conversation_id=? ORDER BY t.assistant_sequence DESC LIMIT 1
                """, this::mapTurn, owner.key()).stream().findFirst().map(SavedTurn::reply).orElse(null);
        return new Snapshot(owner.id(), state.version(), state.state(), state.conditions(),
                state.clarifications(), descending.reversed(), latest);
    }

    @Transactional(timeout = TRANSACTION_SECONDS)
    public void close(Owner owner, String requestId) {
        load(owner, requestId);
        LocalDateTime now = utcNow();
        jdbc.update("""
                UPDATE conversation SET state='CLOSED', pending_confirmation=NULL,
                    state_version=state_version+1, updated_at_utc=?
                WHERE conversation_id=? AND owner_token_hash=? AND state <> 'CLOSED'
                """ + ACTIVE, now, owner.key(), owner.hash(), now.minusDays(RETENTION_DAYS));
    }

    @Transactional(readOnly = true, timeout = TRANSACTION_SECONDS)
    public JourneyResponse journey(Owner owner, String journeyId, String requestId) {
        load(owner, requestId);
        return jdbc.query("""
                SELECT j.result_snapshot
                FROM journey_query j JOIN conversation_turn t
                    ON t.journey_request_id=j.request_id AND t.conversation_id=j.conversation_id
                WHERE j.request_id=? AND j.conversation_id=? AND j.owner_token_hash=?
                  AND j.result_snapshot IS NOT NULL
                """, (rs, index) -> read(rs.getString("result_snapshot"), JourneyResponse.class),
                journeyId, owner.key(), owner.hash()).stream().findFirst()
                .orElseThrow(() -> failure(HttpStatus.NOT_FOUND, "JOURNEY_NOT_FOUND", "找不到此行程快照", requestId));
    }

    private State load(Owner owner, String requestId) {
        return jdbc.query("""
                SELECT state_version, next_message_seq, state, origin_place_id, destination_place_id,
                    departure_at_utc, preference, pending_confirmation,
                    (SELECT t.response_snapshot
                    FROM conversation_turn t WHERE t.conversation_id=c.conversation_id
                    ORDER BY t.assistant_sequence DESC LIMIT 1) AS latest_snapshot
                FROM conversation c WHERE conversation_id=? AND owner_token_hash=?
                """ + ACTIVE, this::mapState, owner.key(), owner.hash(), utcNow().minusDays(RETENTION_DAYS))
                .stream().findFirst()
                .orElseThrow(() -> notFound(requestId));
    }

    private State mapState(ResultSet rs, int index) throws SQLException {
        Pending pending = read(rs.getString("pending_confirmation"), Pending.class);
        JsonNode meeting = snapshotTree(rs.getString("latest_snapshot")).path("conditions").path("meeting");
        return new State(rs.getLong("state_version"), rs.getLong("next_message_seq"),
                rs.getString("state"),
                new Conditions(rs.getString("origin_place_id"), rs.getString("destination_place_id"),
                        beijing(rs, "departure_at_utc"), TransitPreference.valueOf(rs.getString("preference")),
                        meeting.isObject() ? read(meeting.toString(), MeetingConditions.class) : null),
                pending == null || pending.items() == null ? List.of() : pending.items());
    }

    private Reply replay(Owner owner, Query query, byte[] fingerprint, String requestId) {
        SavedTurn turn = jdbc.query("""
                SELECT t.request_hash, t.response_snapshot, j.result_snapshot
                FROM conversation_turn t
                LEFT JOIN journey_query j ON j.request_id=t.journey_request_id
                WHERE t.conversation_id=? AND t.client_request_id=?
                """, this::mapTurn, owner.key(), query.clientRequestId().toString()).stream().findFirst().orElse(null);
        if (turn == null) {
            return null;
        }
        if (!MessageDigest.isEqual(turn.requestHash(), fingerprint)) {
            throw failure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "重试标识已用于另一条请求", requestId);
        }
        return turn.reply();
    }

    private SavedTurn mapTurn(ResultSet rs, int index) throws SQLException {
        Reply reply = read(rs.getString("response_snapshot"), Reply.class);
        return new SavedTurn(rs.getBytes("request_hash"), reply.withJourney(
                read(rs.getString("result_snapshot"), JourneyResponse.class)));
    }

    private void append(Owner owner, long sequence, String role, String content, LocalDateTime createdAt) {
        jdbc.update("""
                INSERT INTO conversation_message (message_id, conversation_id, sequence_no, role, content, created_at_utc)
                VALUES (?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID().toString(), owner.key(), sequence, role, content, createdAt);
    }

    private void saveJourney(Owner owner, State previous, AssistantPlanner.Result result) {
        Reply reply = result.reply();
        Conditions conditions = reply.conditions();
        JourneyResponse route = reply.journey();
        AssistantError error = reply.error();
        String campusVersion = result.campusDataVersion() == null ? "unavailable" : result.campusDataVersion();
        jdbc.update("""
                INSERT INTO journey_query (request_id, conversation_id, owner_token_hash, conversation_version,
                    entry_point, origin_place_id, destination_place_id, departure_at_utc, preference,
                    campus_data_version, provider, request_snapshot, status, result_snapshot,
                    error_code, error_message, started_at_utc, completed_at_utc)
                VALUES (?, ?, ?, ?, 'ASSISTANT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, reply.journeyRequestId(), owner.key(), owner.hash(), previous.version(),
                conditions.originId(), conditions.destinationId(), utc(conditions.departureTime()),
                conditions.preference().name(), campusVersion,
                route == null || route.provider() == null ? "AMAP" : route.provider(),
                json(Map.of("conditions", conditions.journeyRequest())),
                route == null ? "FAILED" : route.status().name(), route == null ? null : json(route),
                error == null ? null : error.code(), error == null ? null : error.message(),
                utc(result.journeyStartedAt()), utcNow());
    }

    private static LocalDateTime utc(OffsetDateTime time) {
        return time == null ? null : time.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    private static LocalDateTime utcNow() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private static OffsetDateTime beijing(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(AssistantPlanner.BEIJING).toOffsetDateTime();
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法序列化会话数据", ex);
        }
    }

    private <T> T read(String json, Class<T> type) {
        if (json == null) {
            return null;
        }
        try {
            return mapper.readerFor(type).without(DeserializationFeature.ADJUST_DATES_TO_CONTEXT_TIME_ZONE)
                    .readValue(json);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法读取会话快照", ex);
        }
    }

    private JsonNode snapshotTree(String snapshot) {
        if (snapshot == null) {
            return mapper.missingNode();
        }
        try {
            return mapper.readTree(snapshot);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法读取会话快照", ex);
        }
    }

    boolean embedded() {
        return embedded;
    }

    @Override
    public boolean ready() {
        try {
            return hasReadySchema();
        } catch (DataAccessException ex) {
            return false;
        }
    }

    boolean readyAtStartup() {
        // The pool may still be establishing its first connection when the initial wait expires.
        for (int attempt = 1; attempt <= STARTUP_CHECK_ATTEMPTS; attempt++) {
            try {
                return hasReadySchema();
            } catch (DataAccessResourceFailureException | TransientDataAccessException ex) {
                log.info("会话数据库启动检查第 {}/{} 次遇到连接或临时查询故障（{}）",
                        attempt, STARTUP_CHECK_ATTEMPTS, ex.getClass().getSimpleName());
            } catch (DataAccessException ex) {
                log.warn("会话数据库结构检查失败（{}）", ex.getClass().getSimpleName());
                return false;
            }
        }
        return false;
    }

    private boolean hasReadySchema() {
        if (embedded) {
            return Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT COUNT(*) = 4 FROM INFORMATION_SCHEMA.TABLES
                    WHERE TABLE_SCHEMA = CURRENT_SCHEMA AND TABLE_NAME IN
                        ('CONVERSATION', 'CONVERSATION_MESSAGE', 'CONVERSATION_TURN', 'JOURNEY_QUERY')
                    """, Boolean.class));
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT
                    EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                        WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='conversation_turn'
                            AND CONSTRAINT_NAME='chk_turn_ready_conditions' AND ENFORCED='YES')
                    AND NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                        WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='conversation'
                            AND CONSTRAINT_NAME='chk_conversation_ready')
                """, Boolean.class));
    }
}
