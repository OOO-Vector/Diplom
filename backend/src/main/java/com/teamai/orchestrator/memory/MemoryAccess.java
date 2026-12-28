package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class MemoryAccess {
    private final ProjectAccess access;

    MemoryAccess(ProjectAccess access) { this.access=access; }

    UUID check(UUID project,boolean write) {
        UUID actor=access.actor();
        try {
            var scope=access.member(project,actor,write);
            if (write && ProjectAccess.archived(scope.project())) throw CoreException.archived();
            return actor;
        } catch (CoreException error) {
            if (error.status()==404) throw missing();
            throw error;
        }
    }

    static CoreException missing() { return new CoreException(404,"NOT_FOUND","Memory resource not found"); }
    static CoreException conflict(String code) { return new CoreException(409,code,"Memory state conflict"); }
}
