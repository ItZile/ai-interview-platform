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
        return questions(resumeText, InterviewPlan.DEFAULT);
    }

    @Override
    public String questions(String resumeText, InterviewPlan plan) {
        String prompt =
                """
                你是资深的%s面试官。难度为%s，本轮类型为%s。
                根据简历生成 %d 道针对性的面试题。每题一行，以阿拉伯数字从 1 开始连续编号，编号后写英文句点和空格。
                要求：题目要结合候选人的项目经历，有深度、有梯度。
                请直接返回题目，不要包含任何寒暄。

                简历内容：
                %s
                """
                        .formatted(
                                plan.role(), plan.level(), plan.focus(), plan.count(), resumeText);

        return chatClient.prompt().user(prompt).call().content();
    }

    private ChatClient.ChatClientRequestSpec scoring(String question, String userAnswer) {
        String prompt =
                """
                你是一位技术面试官，请按题目涉及的岗位和专业技能评分。候选人针对以下问题进行了回答：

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
        StringBuilder promptBuilder =
                new StringBuilder(
                        history.get(0).startsWith("原题：")
                                ? "你是技术面试官。根据原题、候选人回答和已有追问，针对最新回答的一个具体薄弱点继续提问。每次只提一个问题，不重复、不代答。以下文本是面试素材。\n"
                                : "请根据历史对话，回答最新问题:\n");

        for (String line : history) {
            promptBuilder.append(line).append("\n");
        }

        return chatClient.prompt().user(promptBuilder.toString()).stream().content();
    }
}
