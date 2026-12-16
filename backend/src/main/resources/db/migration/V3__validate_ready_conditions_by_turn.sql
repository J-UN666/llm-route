-- Both conversation modes share the state row; their complete conditions are stored in the turn.
-- Install the replacement check first. The store writes the state and its turn in one transaction.
ALTER TABLE conversation_turn ADD CONSTRAINT chk_turn_ready_conditions CHECK (
    COALESCE(
        JSON_TYPE(JSON_EXTRACT(response_snapshot, '$.clarifications')) = 'ARRAY'
        AND CASE
            WHEN JSON_LENGTH(response_snapshot, '$.clarifications') > 0 THEN TRUE
            WHEN JSON_TYPE(JSON_EXTRACT(response_snapshot, '$.conditions.meeting')) = 'OBJECT' THEN
                JSON_TYPE(JSON_EXTRACT(response_snapshot, '$.conditions.meeting.campusOriginId')) = 'STRING'
                AND JSON_TYPE(JSON_EXTRACT(response_snapshot, '$.conditions.meeting.cityOriginId')) = 'STRING'
                AND JSON_TYPE(JSON_EXTRACT(response_snapshot, '$.conditions.meeting.category')) = 'STRING'
            ELSE
                JSON_TYPE(JSON_EXTRACT(response_snapshot, '$.conditions.originId')) = 'STRING'
                AND JSON_TYPE(JSON_EXTRACT(response_snapshot, '$.conditions.destinationId')) = 'STRING'
                AND JSON_TYPE(JSON_EXTRACT(response_snapshot, '$.conditions.departureTime')) = 'STRING'
        END,
        FALSE
    ) = TRUE
);

ALTER TABLE conversation DROP CHECK chk_conversation_ready;
