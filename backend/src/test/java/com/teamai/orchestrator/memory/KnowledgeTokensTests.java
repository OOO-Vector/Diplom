package com.teamai.orchestrator.memory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeTokensTests {
    private final KnowledgeTokens tokenizer=new KnowledgeTokens();

    @Test void deterministicUnicodeWindowsRespectTokenAndExcerptLimits() {
        String text="日本語の東京 😀 русский café <|endoftext|> ".repeat(100);
        var chunks=tokenizer.chunks(text);
        assertEquals(chunks,tokenizer.chunks(text));
        assertTrue(chunks.size()>1);
        for (var chunk : chunks) {
            assertEquals(tokenizer.count(chunk.text()),chunk.tokens());
            assertTrue(chunk.tokens()<=500);
            assertTrue(chunk.text().codePointCount(0,chunk.text().length())<=4000);
            assertFalse(chunk.text().contains("\uFFFD"));
            assertTrue(text.contains(chunk.text()));
        }
    }

    @Test void supportsEmptyShortAndOverlappingOrdinaryText() {
        assertTrue(tokenizer.chunks("  \n\t").isEmpty());
        assertEquals("Tokyo",tokenizer.chunks("Tokyo").getFirst().text());
        var chunks=tokenizer.chunks(" word".repeat(900));
        assertEquals(2,chunks.size());
        assertEquals(500,chunks.getFirst().tokens());
        assertEquals(500,chunks.getLast().tokens());
        assertEquals(900,tokenizer.count(" word".repeat(900)));
        assertTrue(chunks.getFirst().text().endsWith(" word".repeat(100)));
        assertTrue(chunks.getLast().text().startsWith(" word".repeat(100)));
    }
}
