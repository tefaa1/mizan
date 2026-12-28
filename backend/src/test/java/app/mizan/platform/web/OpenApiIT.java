package app.mizan.platform.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.tenancy.PlatformDataTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/** The OpenAPI document is public at {@code /api/openapi} and describes the platform endpoints. */
@PlatformDataTest
class OpenApiIT {

    @Autowired
    MockMvc mvc;

    @Test
    void theApiIsDescribed() throws Exception {
        mvc.perform(get("/api/openapi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").exists())
                .andExpect(jsonPath("$.paths['/api/audit-events'].get").exists())
                .andExpect(jsonPath("$.paths['/api/audit'].get").exists())
                .andExpect(jsonPath("$.paths['/api/events'].get").exists())
                .andExpect(jsonPath("$.paths['/api/demo/clock'].get").exists())
                .andExpect(jsonPath("$.paths['/api/demo/clock/advance'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/jobs'].get").exists());
    }
}
