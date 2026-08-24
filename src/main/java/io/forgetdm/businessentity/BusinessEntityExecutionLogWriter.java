package io.forgetdm.businessentity;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;

/** Commits operational execution events independently so a caller rollback cannot erase failure evidence. */
@Component
class BusinessEntityExecutionLogWriter {
    private final JdbcTemplate jdbc;

    BusinessEntityExecutionLogWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void append(BusinessEntityExecutionLogService.Event event) {
        jdbc.update("""
                INSERT INTO be_execution_log_events(
                    entity_id, execution_plan_id, execution_run_id, engine, engine_run_id,
                    scope_type, application_slice, table_name, event_type, level, status,
                    message, error_code, error_reference, context_json, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                event.entityId(), event.executionPlanId(), event.executionRunId(), event.engine(),
                event.engineRunId(), event.scope(), event.applicationSlice(), event.table(),
                event.eventType(), event.level(), event.status(), event.message(), event.errorCode(),
                event.errorReference(), event.contextJson(), Timestamp.from(event.occurredAt()));
    }
}
