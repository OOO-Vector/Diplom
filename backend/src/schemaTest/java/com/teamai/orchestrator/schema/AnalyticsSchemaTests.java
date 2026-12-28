package com.teamai.orchestrator.schema;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.teamai.orchestrator.schema.RefreshSessionSchemaTests.*;
import static org.junit.jupiter.api.Assertions.*;

class AnalyticsSchemaTests {
    @Test void upgrades024BackfillsExactlyOnceAndQuarantinesUnsupportedSchema() throws Exception {
        try (var db=container()) {
            db.start();
            migrate(db,24);
            String project=UUID.randomUUID().toString(), operation=UUID.randomUUID().toString();
            String original;
            try (var c=admin(db)) {
                c.setAutoCommit(false);
                String owner=createUser(c);
                original=checksums(c);
                sql(c,"""
                    INSERT INTO projects(id,name,created_by,status,created_at,updated_at)
                    VALUES ('%1$s','Analytics fixture','%2$s','active',now(),now());
                    INSERT INTO project_members(project_id,user_id,role,joined_at) VALUES ('%1$s','%2$s','owner',now());
                    """.formatted(project,owner));
                sql(c,"""
                    INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,status,created_at,started_at,finished_at,input_tokens)
                    VALUES ('%s','%s','%s','context_chat','completed',TIMESTAMPTZ '2022-01-01 00:00:00+00',TIMESTAMPTZ '2022-01-01 00:00:00+00',
                      TIMESTAMPTZ '2022-01-02 00:00:00+00',21)
                    """.formatted(operation,project,owner));
                c.commit();
            }
            migrate(db,null);
            migrate(db,null);
            try (var c=admin(db)) {
                assertEquals(original,checksums(c));
                assertEquals("1",scalar(c,"SELECT count(*) FROM analytics_events"));
                assertEquals("false",scalar(c,"SELECT has_table_privilege('app_write','analytics_events','SELECT')::text"));
                assertEquals("false",scalar(c,"SELECT has_table_privilege('app_write','analytics_operation_facts','INSERT')::text"));
                assertEquals("true",scalar(c,"SELECT has_table_privilege('app_write','analytics_operation_facts','SELECT')::text"));
            }
            try (var workers=Executors.newVirtualThreadPerTaskExecutor()) {
                var a=workers.submit(()->{try(var c=admin(db)){return scalar(c,"SELECT analytics_project_one()");}});
                var b=workers.submit(()->{try(var c=admin(db)){return scalar(c,"SELECT analytics_project_one()");}});
                assertEquals(java.util.Set.of("processed","idle"),java.util.Set.of(a.get(5,TimeUnit.SECONDS),b.get(5,TimeUnit.SECONDS)));
            }
            try (var c=admin(db)) {
                assertEquals("1",scalar(c,"SELECT revision FROM analytics_revisions"));
                assertEquals("21",scalar(c,"SELECT input_tokens FROM analytics_operation_facts"));
                assertNull(scalar(c,"SELECT output_tokens FROM analytics_operation_facts"));
                assertEquals("true",scalar(c,"SELECT (finished_at=TIMESTAMPTZ '2022-01-02 00:00:00+00')::text FROM analytics_operation_facts"));
                sql(c,"UPDATE analytics_events SET processed_at=NULL");
                assertEquals("processed",scalar(c,"SELECT analytics_project_one()"));
                assertEquals("1",scalar(c,"SELECT revision FROM analytics_revisions"));
                sql(c,"""
                    INSERT INTO analytics_events(project_id,stream,aggregate_id,aggregate_revision,event_type,occurred_at,
                        operation_type,schema_version)
                    VALUES ('%s','operation',gen_random_uuid(),1,'operation_completed',now(),'context_chat',2)
                    """.formatted(project));
                assertEquals("unsupported",scalar(c,"SELECT analytics_project_one()"));
                assertEquals("UNSUPPORTED_SCHEMA",scalar(c,"SELECT failure_code FROM analytics_events WHERE schema_version=2"));
                assertEquals("idle",scalar(c,"SELECT analytics_project_one()"));

                String backlog=UUID.randomUUID().toString();
                sql(c,"""
                    INSERT INTO analytics_events(project_id,stream,aggregate_id,aggregate_revision,event_type,
                        occurred_at,review_outcome,available_at)
                    VALUES ('%1$s','review','%2$s',2,'review_invalidated',now(),'invalidated',now()-interval '2 sec'),
                        ('%1$s','review','%2$s',1,'review_recorded',now()-interval '1 day','accepted',now()-interval '1 sec')
                    """.formatted(project,backlog));
                assertEquals("processed",scalar(c,"SELECT analytics_project_one()"));
                assertEquals("processed",scalar(c,"SELECT analytics_project_one()"));
                assertEquals("invalidated",scalar(c,"SELECT outcome FROM analytics_review_facts"));
                assertEquals("2",scalar(c,"SELECT revision FROM analytics_revisions"));
            }
        }
    }

    private static String checksums(java.sql.Connection c) throws Exception {
        return scalar(c,"SELECT string_agg(id||':'||md5sum,',' ORDER BY orderexecuted) "
                +"FROM databasechangelog WHERE orderexecuted<=24");
    }
}
