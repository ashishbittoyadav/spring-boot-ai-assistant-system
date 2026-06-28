package com.ashish.ai_assistant.service;

import com.ashish.ai_assistant.model.QueryHistory;
import com.ashish.ai_assistant.repository.QueryRepository;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@Service
public class AIService {

    private final QueryRepository queryRepository;
    private final ChatClient chatClient;

    AIService(QueryRepository queryRepository, ChatClient chatClient) {
        this.queryRepository = queryRepository;
        this.chatClient = chatClient;
    }

    public String analyzeAlert(String alertJson) {
        String prompt = "Analyze this alert and give root cause + solution:\n" + alertJson;
        return chatClient.prompt()
                .user(prompt)
                .call()
                .content();
    }

    public Map<String, String> askAI(String sessionId, String question) {
        String response = chatClient.prompt()
                .user(question)
                .advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, sessionId))
                .call()
                .content();

        QueryHistory queryHistory = new QueryHistory();
        queryHistory.setQuestion(question);
        queryHistory.setResponse(response);
        queryHistory.setSessionId(sessionId);
        queryHistory.setCreatedAt(LocalDateTime.now());
        queryRepository.save(queryHistory);

        Map<String, String> result = new HashMap<>();
        result.put("response", response);
        return result;
    }
}