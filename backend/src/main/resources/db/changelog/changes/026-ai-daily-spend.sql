--liquibase formatted sql
--changeset teamai:026-ai-daily-spend
CREATE TABLE ai_daily_spend (
    utc_day DATE PRIMARY KEY,
    reserved_microusd BIGINT NOT NULL CHECK (reserved_microusd > 0)
);

GRANT SELECT, INSERT ON ai_daily_spend TO app_write;
GRANT UPDATE (reserved_microusd) ON ai_daily_spend TO app_write;
