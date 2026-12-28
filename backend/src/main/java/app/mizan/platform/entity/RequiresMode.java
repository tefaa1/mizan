package app.mizan.platform.entity;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Module flag on a controller class or handler method: the endpoint exists only for entities in the given
 * {@link EntityMode}. For a request whose current entity ({@link EntityContext}) is in another mode the API answers
 * 404, as if the route did not exist (SPEC 2.8, {@code ModuleFlagsIT}).
 *
 * <p>Enforced by the platform's interceptor (P2).
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequiresMode {

    /** The mode the current entity must be in. */
    EntityMode value();
}
