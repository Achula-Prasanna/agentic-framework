package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.service.tool.DefaultToolExecutor;
import dev.langchain4j.service.tool.ToolExecutor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * Tools from Spring beans with LangChain4j {@link Tool @Tool} methods: our mock tools in Phase 2, ABC's embedded
 * tools from Phase 3. Specifications and executors are LangChain4j's own ({@link ToolSpecifications},
 * {@link DefaultToolExecutor}), so the tool's {@code metadata} attribute arrives in
 * {@link ToolSpecification#metadata()} unchanged.
 *
 * <p>Only singleton beans are scanned, without eager initialization of lazy beans or factory beans. The scan runs
 * once, on first use, and the result is cached: Spring beans don't change at runtime. Because lazy and factory beans
 * are not initialized for the scan, a tool bean must be declared with its concrete type (e.g. a {@code @Bean} method
 * returning {@code ProjectTools}, not {@code Object}), or its tools are not found.
 */
public class BeanToolSource implements ToolSource {

    private final ListableBeanFactory beanFactory;
    private volatile Map<ToolSpecification, ToolExecutor> tools;

    public BeanToolSource(ListableBeanFactory beanFactory) {
        this.beanFactory = beanFactory;
    }

    @Override
    public String name() {
        return "spring-beans";
    }

    @Override
    public Map<ToolSpecification, ToolExecutor> tools() {
        Map<ToolSpecification, ToolExecutor> result = tools;
        if (result == null) {
            synchronized (this) {
                result = tools;
                if (result == null) {
                    result = scan();
                    tools = result;
                }
            }
        }
        return result;
    }

    private Map<ToolSpecification, ToolExecutor> scan() {
        Map<ToolSpecification, ToolExecutor> found = new LinkedHashMap<>();
        String[] names = beanFactory.getBeanNamesForType(Object.class, false, false);
        List<String> sorted = new ArrayList<>(List.of(names));
        Collections.sort(sorted);
        for (String beanName : sorted) {
            Class<?> type = beanFactory.getType(beanName, false);
            if (type == null) {
                continue;
            }
            List<Method> toolMethods = toolMethods(ClassUtils.getUserClass(type));
            if (toolMethods.isEmpty()) {
                continue;
            }
            Object bean = beanFactory.getBean(beanName);
            for (Method method : toolMethods) {
                ToolSpecification spec = ToolSpecifications.toolSpecificationFrom(method);
                // a proxied bean (e.g. transactional) is invoked through the proxy's own method
                Method invocable = AopUtils.selectInvocableMethod(method, bean.getClass());
                // configured as AiServices configures its own tool executors: argument errors and tool exceptions
                // are thrown, so the agent's ToolErrorHandlers decide what the model sees (the plain constructor
                // would send the raw exception message, internals included, to the model)
                found.put(spec, DefaultToolExecutor.builder()
                        .object(bean)
                        .originalMethod(method)
                        .methodToInvoke(invocable)
                        .wrapToolArgumentsExceptions(true)
                        .propagateToolExecutionExceptions(true)
                        .build());
            }
        }
        return Collections.unmodifiableMap(found);
    }

    private static List<Method> toolMethods(Class<?> type) {
        List<Method> methods = new ArrayList<>();
        ReflectionUtils.doWithMethods(type, methods::add, m -> m.isAnnotationPresent(Tool.class) && !m.isBridge());
        methods.sort(Comparator.comparing(Method::getName));
        return methods;
    }
}
