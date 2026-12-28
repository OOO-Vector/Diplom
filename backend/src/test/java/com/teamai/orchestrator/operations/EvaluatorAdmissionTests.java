package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.core.application.CoreException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EvaluatorAdmissionTests {
    @Test void defaultModeDoesNotRestrictExistingOperations() {
        var policy = new EvaluatorAdmission(false, "", 12);
        assertDoesNotThrow(() -> policy.requireActor(UUID.randomUUID()));
        assertDoesNotThrow(() -> policy.requireCapacity(Long.MAX_VALUE));
    }

    @Test void explicitEnrollmentAndPersistentCountBoundAdmission() {
        UUID enrolled = UUID.randomUUID();
        var policy = new EvaluatorAdmission(true, enrolled.toString(), 2);
        assertDoesNotThrow(() -> policy.requireActor(enrolled));
        assertDoesNotThrow(() -> policy.requireCapacity(1));
        assertEquals(403, assertThrows(CoreException.class, () -> policy.requireActor(UUID.randomUUID())).status());
        assertEquals(429, assertThrows(CoreException.class, () -> policy.requireCapacity(2)).status());
    }

    @Test void configurationFailsClosed() {
        assertThrows(IllegalArgumentException.class, () -> new EvaluatorAdmission(true, "", 10));
        assertThrows(IllegalArgumentException.class, () -> new EvaluatorAdmission(true, "bad", 10));
        assertThrows(IllegalArgumentException.class, () -> new EvaluatorAdmission(true, UUID.randomUUID().toString(), 0));
    }
}
