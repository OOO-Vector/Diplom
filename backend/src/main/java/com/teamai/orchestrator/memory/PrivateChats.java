package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.Chat;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
class PrivateChats {
    private final MemoryAccess access;
    private final ChatRecords chats;
    private final Operations operations;
    private final MemoryCommands commands;

    PrivateChats(MemoryAccess access,ChatRecords chats,Operations operations,MemoryCommands commands) {
        this.access=access;
        this.chats=chats;
        this.operations=operations;
        this.commands=commands;
    }

    record Question(String text,List<UUID> sources) {}

    @Transactional
    public ChatRecords.Session create(UUID project,String title) {
        return chats.create(project,access.check(project,true),title);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public PageResponse<ChatRecords.Session> list(UUID project,int page,int size) {
        return chats.sessions(project,access.check(project,false),page,size);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ChatRecords.Session get(UUID project,UUID session) {
        return chats.session(project,access.check(project,false),session);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public PageResponse<ChatRecords.Message> messages(UUID project,UUID session,int page,int size) {
        chats.session(project,access.check(project,false),session);
        return chats.messages(project,session,page,size);
    }

    @Transactional
    public OperationView ask(UUID project,UUID session,String key,Question question) {
        chats.session(project,access.check(project,false),session);
        UUID actor=access.check(project,true);
        byte[] digest=commands.digest(question);
        var replay=operations.chatReplay(project,session,key,digest);
        if (replay.isPresent()) return replay.get();
        if (chats.activeAnswer(project,session)) throw MemoryAccess.conflict("CHAT_ANSWER_PENDING");
        if (!chats.currentScope(project,Set.copyOf(question.sources)))
            throw new CoreException(422,"SOURCE_SCOPE_INVALID","Source selection is unavailable");
        UUID message=chats.addQuestion(project,actor,session,question.text,question.sources);
        return operations.submit(project,new Chat(message),session,key,digest);
    }
}
