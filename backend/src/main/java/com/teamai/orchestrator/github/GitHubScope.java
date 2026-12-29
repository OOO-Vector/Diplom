package com.teamai.orchestrator.github;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class GitHubScope {
    private final ProjectAccess access;

    GitHubScope(ProjectAccess access) { this.access=access; }
    UUID actor() { return access.actor(); }

    void check(UUID project,UUID actor,boolean write,boolean owner) {
        try {
            var scope=owner?access.owner(project,actor):access.member(project,actor,write);
            if (write && ProjectAccess.archived(scope.project())) throw CoreException.archived();
        } catch (CoreException e) {
            if (e.status()==404) throw missing();
            throw e;
        }
    }

    static CoreException missing() { return problem(404,"NOT_FOUND","GitHub resource not found"); }
    static CoreException conflict(String code) { return problem(409,code,"GitHub state conflict"); }
    static CoreException unavailable() { return problem(503,"GITHUB_VERIFICATION_UNAVAILABLE","GitHub verification unavailable"); }
    static CoreException invalidAuthorization() { return problem(400,"GITHUB_AUTHORIZATION_INVALID","Invalid GitHub authorization"); }
    static CoreException limited() { return problem(429,"RATE_LIMITED","GitHub operation budget exceeded"); }
    static CoreException problem(int status,String code,String title) { return new CoreException(status,code,title); }

    static int revision(String tag) {
        if (tag==null) throw problem(428,"REVISION_REQUIRED","Revision required");
        if (!tag.matches("\"[1-9][0-9]{0,9}\"")) throw CoreException.invalid();
        try {
            return Integer.parseInt(tag.substring(1,tag.length()-1));
        } catch (NumberFormatException e) {
            throw CoreException.invalid();
        }
    }

    static void expect(int current,int expected) {
        if (current!=expected) throw problem(412,"STALE_REVISION","Revision changed");
    }

    static void key(String value) {
        if (value==null || !value.matches("[A-Za-z0-9._~-]{16,128}")) throw CoreException.invalid();
    }
}
