package com.teamai.orchestrator.analytics;

import org.postgresql.PGConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import java.util.UUID;

@Component
class AnalyticsProcessor implements SmartLifecycle {
    private static final Logger log=LoggerFactory.getLogger(AnalyticsProcessor.class);
    private static final int BATCH=64;
    private final JdbcTemplate db;
    private final AnalyticsSubscriptions subscriptions;
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    private final boolean enabled;
    private final String url;
    private final Properties connection=new Properties();
    private volatile boolean running;
    private volatile Thread thread;

    AnalyticsProcessor(JdbcTemplate db,AnalyticsSubscriptions subscriptions,io.micrometer.core.instrument.MeterRegistry metrics,
                       @Value("${teamai.analytics.processor-enabled:true}") boolean enabled,
                       @Value("${spring.datasource.url}") String url,
                       @Value("${spring.datasource.username}") String user,
                       @Value("${spring.datasource.password}") String password) {
        this.db=db;
        this.subscriptions=subscriptions;
        this.metrics=metrics;
        this.enabled=enabled;
        this.url=url;
        connection.setProperty("user",user);
        connection.setProperty("password",password);
        connection.setProperty("connectTimeout","3");
        connection.setProperty("socketTimeout","5");
        connection.setProperty("ApplicationName","teamai-analytics-listener");
    }

    @Override public synchronized void start() {
        if (!enabled || running) return;
        running=true;
        thread=Thread.ofVirtual().name("analytics-listener").unstarted(this::listen);
        thread.start();
    }

    @Override public synchronized void stop() {
        running=false;
        if (thread!=null) thread.interrupt();
    }

    @Override public boolean isRunning() { return running; }

    private void listen() {
        while (current()) {
            try (var conn=DriverManager.getConnection(url,connection); var stmt=conn.createStatement()) {
                stmt.execute("LISTEN analytics_ingest");
                stmt.execute("LISTEN analytics_projection");
                var pg=conn.unwrap(PGConnection.class);
                boolean more=drain();
                while (current()) {
                    var notices=pg.getNotifications(more?1:1000);
                    if (notices!=null) {
                        for (var n:notices) {
                            if ("analytics_projection".equals(n.getName())) {
                                try { subscriptions.signal(UUID.fromString(n.getParameter())); }
                                catch (IllegalArgumentException ignored) { /* Channel payload is only a wake-up hint. */ }
                            }
                        }
                    }
                    // Startup, notification, timeout and reconnect all use durable pending state.
                    more=drain();
                }
            } catch (SQLException | DataAccessException e) {
                if (!current()) return;
                log.warn("Analytics notification connection interrupted; retrying (type={})",e.getClass().getSimpleName());
                try { drain(); } catch (DataAccessException unavailable) {
                    log.warn("Analytics recovery scan could not reach storage");
                }
                try { Thread.sleep(1000); } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private boolean current() { return running && Thread.currentThread()==thread; }

    // One claim, projection and checkpoint per database transaction. Never hold a batch of row locks.
    boolean drain() {
        for (int i=0;i<BATCH && current();i++) {
            var sample=io.micrometer.core.instrument.Timer.start(metrics);
            String result;
            try {
                result=db.queryForObject("SELECT analytics_project_one()",String.class);
            } catch (DataAccessException failure) {
                sample.stop(metrics.timer("teamai.analytics.projection", "outcome", "unavailable"));
                throw failure;
            }
            if (!"idle".equals(result)) sample.stop(metrics.timer("teamai.analytics.projection",
                    "outcome", "processed".equals(result)? "processed" : "deferred_or_failed"));
            if ("idle".equals(result)) return false;
            if (!"processed".equals(result)) log.warn("Analytics event processing disposition={}",result);
        }
        return current();
    }
}
