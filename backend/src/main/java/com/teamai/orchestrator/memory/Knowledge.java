package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class Knowledge {
    static final Set<String> TYPES=Set.of("specification","task","decision","manual");
    private final KnowledgeStore store;
    private final MemoryAccess access;
    private final MemoryCommands commands;
    private final Operations operations;
    private final IndexKnowledge handler;

    Knowledge(KnowledgeStore store,MemoryAccess access,MemoryCommands commands,Operations operations,IndexKnowledge handler) {
        this.store=store; this.access=access; this.commands=commands; this.operations=operations; this.handler=handler;
    }

    public record Document(String title,String text) {
        public Document {
            MemoryRequests.validateText(title,250);
            MemoryRequests.validateText(text,200000);
        }
    }

    record Detail(KnowledgeStore.Version version,String text,
                  @JsonInclude(JsonInclude.Include.NON_NULL) KnowledgeStore.Fragment chunk) {}

    @Transactional(isolation=Isolation.REPEATABLE_READ,readOnly=true)
    public PageResponse<KnowledgeStore.Source> list(UUID project,String type,int page,int size) {
        access.check(project,false);
        if (type!=null && !TYPES.contains(type)) throw CoreException.invalid();
        return store.sources(project,type,page,size);
    }

    @Transactional(readOnly=true)
    public KnowledgeStore.Source get(UUID project,UUID source) {
        access.check(project,false);
        return store.source(project,source);
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,readOnly=true)
    public PageResponse<KnowledgeStore.Version> versions(UUID project,UUID source,int page,int size) {
        access.check(project,false);
        return store.versions(project,source,page,size);
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,readOnly=true)
    public Detail detail(UUID project,UUID source,UUID version,UUID chunk) {
        access.check(project,false);
        var stored=store.stored(project,source,version);
        return new Detail(stored.version(),stored.text(),chunk==null?null:store.fragment(project,source,version,chunk));
    }

    @Transactional
    public MemoryCommands.Response create(UUID project,String key,Document document) {
        UUID actor=access.check(project,true);
        var command=commands.key(project,actor,"create_knowledge_source",project,key,document);
        var replay=commands.replay(command);
        if (replay.isPresent()) return replay.get();
        UUID source=UUID.randomUUID();
        store.createManual(project,source,document.title);
        append(project,actor,source,document);
        return commands.remember(command,store.source(project,source),"/api/v1/projects/"+project+"/knowledge-sources/"+source,source);
    }

    /** Internal entry point until a manual version submission REST contract is approved. */
    @Transactional
    public UUID appendManual(UUID project,UUID source,UUID expectedVersion,Document document) {
        UUID actor=access.check(project,true);
        var latest=store.source(project,source);
        if (!latest.sourceType().equals("manual")) throw MemoryAccess.conflict("INVALID_STATE");
        if (!latest.latestVersion().id().equals(expectedVersion))
            throw new CoreException(412,"STALE_REVISION","Source version changed");
        return append(project,actor,source,document);
    }

    private UUID append(UUID project,UUID actor,UUID source,Document document) {
        UUID version=store.manual(project,actor,source,document.title,document.text);
        if (handler.available()) submit(project,source,version,"auto-"+version);
        return version;
    }

    @Transactional
    public OperationView index(UUID project,UUID source,UUID version,String key) {
        access.check(project,true);
        store.stored(project,source,version);
        return submit(project,source,version,key);
    }

    private OperationView submit(UUID project,UUID source,UUID version,String key) {
        return operations.submit(project,new OperationHandler.Indexing(source,version),version,key,
                commands.digest(List.of(source,version)));
    }
}
