package app.mizan.platform.entity;

import static app.mizan.platform.TestSandbox.ACCOUNTANT;
import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Module flags (SPEC 2.8): {@code @RequiresMode} on a controller or a method answers 404 {@code not_found} when the
 * current entity runs in another mode, exactly like a route that does not exist.
 */
@PlatformServicesTest
class ModuleFlagsIT {

    @Autowired
    MockMvc mvc;

    TestSandbox sandbox;

    @BeforeEach
    void financeOpsSandbox() {
        sandbox = TestSandbox.create(mvc);
    }

    @Test
    void aFinanceOpsEntityDoesNotSeeBooksEndpoints() throws Exception {
        MvcResult booksController = call("/api/test/books-module/ping");
        MvcResult booksMethod = call("/api/test/mode/books");

        assertThat(booksController.getResponse().getStatus()).isEqualTo(404);
        assertThat((String) json(booksController, "$.code")).isEqualTo("not_found");
        assertThat(booksMethod.getResponse().getStatus()).isEqualTo(404);
        assertThat(call("/api/test/mode/finance-ops").getResponse().getStatus()).isEqualTo(200);
        assertThat(call("/api/test/mode/any").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aBooksEntitySeesBooksEndpointsAndNotFinanceOpsOnes() throws Exception {
        owner().sql("update legal_entity set mode = 'BOOKS' where id = :id").param("id", sandbox.entityId()).update();

        assertThat(call("/api/test/books-module/ping").getResponse().getStatus()).isEqualTo(200);
        assertThat((String) json(call("/api/test/mode/books"), "$.mode")).isEqualTo("BOOKS");
        assertThat(call("/api/test/mode/finance-ops").getResponse().getStatus()).isEqualTo(404);
        assertThat(call("/api/test/mode/any").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void anonymousCallersStillGet401() throws Exception {
        // an unauthenticated caller still gets 401 first: the flag hides routes from signed-in users of other modes
        MvcResult anonymous = mvc.perform(get("/api/test/books-module/ping")).andReturn();

        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
    }

    private MvcResult call(String path) throws Exception {
        return mvc.perform(get(path).with(sandbox.as(ACCOUNTANT))).andReturn();
    }
}
