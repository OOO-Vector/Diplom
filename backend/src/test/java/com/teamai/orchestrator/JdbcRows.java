package com.teamai.orchestrator;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import static org.mockito.Mockito.*;

/** Feeds fixture rows through the real mapper without opening a JDBC connection. */
public final class JdbcRows {
    private JdbcRows() {}

    public static void query(JdbcTemplate db, String fragment, ResultSet... rows) {
        doAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(1);
            List<Object> mapped = new ArrayList<>();
            for (int i = 0; i < rows.length; i++) mapped.add(mapper.mapRow(rows[i], i));
            return List.copyOf(mapped);
        }).when(db).query(contains(fragment), any(RowMapper.class), any(Object[].class));
    }
}
