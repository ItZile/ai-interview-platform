package com.example.config;

import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

import java.util.Map;

/** 把父线程的 MDC 上下文复制到子线程，解决跨线程 traceId 丢失问题 */
public class MdcTaskDecorator implements TaskDecorator {
    @Override
    public Runnable decorate(Runnable runnable) {
        // 在提交线程复制上下文，在工作线程运行后恢复原值。
        Map<String, String> submittedContext = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> previousContext = MDC.getCopyOfContextMap();
            try {
                if (submittedContext != null) {
                    MDC.setContextMap(submittedContext);
                }
                runnable.run();
            } finally {
                if (previousContext == null) {
                    MDC.clear();
                } else {
                    MDC.setContextMap(previousContext);
                }
            }
        };
    }
}
