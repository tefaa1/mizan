package app.mizan.intake.web;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.platform.security.Permission;
import io.swagger.v3.oas.annotations.Operation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMapping;

/** Every intake endpoint, its route and the permission it checks (SPEC 3.4, 5.4), read from the controllers. */
class IntakeWebContractTest {

    static final Map<String, String> ENDPOINTS = Map.ofEntries(
            Map.entry("POST /api/import-files", "intake:upload or cash:manage"),
            Map.entry("GET /api/import-files", "intake:read"),
            Map.entry("GET /api/import-files/{id}", "intake:read"),
            Map.entry("GET /api/import-files/{id}/grid", "intake:read"),
            Map.entry("POST /api/import-files/{id}/mapping", "templates:author"),
            Map.entry("POST /api/import-files/{id}/spot-check", "intake:upload"),
            Map.entry("POST /api/templates/{id}/activate", "templates:activate"),
            Map.entry("GET /api/templates", "intake:read"),
            Map.entry("GET /api/statements", "intake:read"),
            Map.entry("GET /api/statements/{id}", "intake:read"),
            Map.entry("GET /api/statements/{id}/diff", "intake:read"));

    @Test
    void theControllersServeTheElevenSpecEndpointsWithTheirPermissions() {
        Map<String, String> actual = new TreeMap<>();
        for (Class<?> controller : new Class<?>[] {ImportFileController.class, TemplateController.class,
                StatementController.class}) {
            String base = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class).path()[0];
            for (Method method : controller.getDeclaredMethods()) {
                RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
                if (mapping == null || !Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                String path = base + (mapping.path().length == 0 ? "" : mapping.path()[0]);
                String route = mapping.method()[0] + " " + path;
                PreAuthorize preAuthorize = method.getAnnotation(PreAuthorize.class);
                assertThat(preAuthorize).as(route + " @PreAuthorize").isNotNull();
                assertThat(preAuthorize.value()).as(route).matches("hasAuthority\\('[a-z-]+:[a-z-]+'\\)( or hasAuthority\\('[a-z-]+:[a-z-]+'\\))?");
                Operation operation = method.getAnnotation(Operation.class);
                assertThat(operation).as(route + " @Operation").isNotNull();
                assertThat(operation.summary()).as(route + " summary").isNotBlank();
                actual.put(route, preAuthorize.value().replaceAll("hasAuthority\\('([^']*)'\\)", "$1"));
            }
        }
        assertThat(actual).isEqualTo(new TreeMap<>(ENDPOINTS));
    }

    @Test
    void everyIntakePermissionIsAPlatformPermissionOfTheIntakeModule() {
        Map<String, Boolean> approval = Map.of(
                IntakePermissions.INTAKE_READ, false,
                IntakePermissions.INTAKE_UPLOAD, false,
                IntakePermissions.TEMPLATES_AUTHOR, false,
                IntakePermissions.TEMPLATES_ACTIVATE, false,
                IntakePermissions.INTAKE_SPOTCHECK, true,
                IntakePermissions.STATEMENTS_APPROVE_REVISION, true);
        approval.forEach((wire, isApproval) -> {
            Permission permission = Permission.fromWire(wire).orElseThrow();
            assertThat(permission.module()).as(wire).isEqualTo("intake");
            assertThat(permission.isApproval()).as(wire).isEqualTo(isApproval);
        });
        assertThat(Arrays.stream(Permission.values()).filter(p -> p.module().equals("intake")).map(Permission::wire))
                .containsExactlyInAnyOrderElementsOf(approval.keySet());
    }
}
