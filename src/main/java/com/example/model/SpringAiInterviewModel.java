package com.example.model;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Flux;

import java.util.List;

@Component
@Profile("!mock")
public class SpringAiInterviewModel implements InterviewModel {
    private final ChatClient chatClient;

    public SpringAiInterviewModel(ChatClient.Builder builder) {
        this.chatClient = builder.build();
    }

    @Override
    public String questions(String resumeText) {
        String prompt =
                """
                你是一个资深的 Java 后端面试官。
                请根据以下简历内容，提取候选人的技术栈，并生成 3 道针对性的面试题。
                要求：题目要结合候选人的项目经历，有深度、有梯度。
                请直接返回题目，不要包含任何寒暄。

                简历内容：
                %s
                """
                        .formatted(resumeText);

        return chatClient.prompt().user(prompt).call().content();
    }

    private ChatClient.ChatClientRequestSpec scoring(String question, String userAnswer) {
        String prompt =
                """
                你是一个资深的 Java 后端面试官。候选人针对以下问题进行了回答：

                问题：%s

                候选人回答：%s

                请从以下三个维度进行打分（每项 1-10 分，必须为整数），并给出详细的改进建议。
                请严格按照以下 JSON 格式返回，不要包含任何 markdown 代码块标记：
                {"technicalScore": 8, "expressionScore": 7, "logicScore": 9, "suggestion": "改进建议..."}
                """
                        .formatted(question, userAnswer);

        return chatClient.prompt().user(prompt);
    }

    @Override
    public String evaluate(String question, String answer) {
        return scoring(question, answer).call().content();
    }

    @Override
    public Flux<String> streamEvaluation(String question, String answer) {
        return scoring(question, answer).stream().content();
    }

    @Override
    public Flux<String> chat(List<String> history) {
        int start = Math.max(0, history.size() - 10);
        StringBuilder promptBuilder = new StringBuilder("请根据历史对话，回答最新问题:\n");

        for (int i = start; i < history.size(); i++) {
            promptBuilder.append(history.get(i)).append("\n");
        }

        return chatClient.prompt().user(promptBuilder.toString()).stream().content();
    }
}
