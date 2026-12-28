package app.mizan.ai;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;

/** On every AI bean: it exists only when {@code app.ai.mode} is not {@code off}. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@ConditionalOnExpression("!'off'.equalsIgnoreCase('${app.ai.mode:off}')")
public @interface ConditionalOnAiEnabled {
}
