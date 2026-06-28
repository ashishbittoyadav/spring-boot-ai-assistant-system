package com.ashish.ai_assistant.service;

import com.ashish.ai_assistant.model.QueryHistory;
import com.ashish.ai_assistant.repository.QueryRepository;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class ChatMemoryAdapter implements ChatMemory {

    private final QueryRepository queryRepository;

    public ChatMemoryAdapter(QueryRepository queryRepository) {
        this.queryRepository = queryRepository;
    }

    @Override
    public void add(String conversationId, List<Message> messages) {
        // We persist Q&A pairs ourselves in AIService (one QueryHistory row per turn),
        // so this is intentionally a no-op — avoids double-writing the same data
        // in two different shapes.
    }

    @Override
    public List<Message> get(String conversationId) {
        List<QueryHistory> history = queryRepository.findBySessionIdOrderByCreatedAtAsc(conversationId);
        List<Message> messages = new ArrayList<>();
        for (QueryHistory h : history) {
            messages.add(new UserMessage(h.getQuestion()));
            messages.add(new AssistantMessage(h.getResponse()));
        }
        return messages;
    }

    @Override
    public void clear(String conversationId) {
        // Optional: implement if you ever want a "clear session" endpoint.
        // Not wired to QueryRepository yet since there's no delete-by-sessionId method.
    }
}
