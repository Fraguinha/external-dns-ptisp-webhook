package com.fraguinha.externaldns.ptisp.exception;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @RestController
    static class ExceptionTriggerController {
        @GetMapping("/trigger-error")
        public void trigger() {
            throw new RuntimeException("Test exception");
        }

        @GetMapping("/trigger-unsupported")
        public void triggerUnsupported() {
            throw new UnsupportedRecordTypeException("MX");
        }

        @GetMapping("/trigger-upstream")
        public void triggerUpstream() {
            throw new PtispApiException("PTISP down");
        }

        @PostMapping(value = "/trigger-body", consumes = MediaType.APPLICATION_JSON_VALUE)
        public void triggerBody(@RequestBody final Map<String, Object> body) {
        }
    }

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.standaloneSetup(new ExceptionTriggerController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void handleExceptionReturns500WithPayload() throws Exception {
        this.mockMvc.perform(MockMvcRequestBuilders.get("/trigger-error"))
                .andExpect(MockMvcResultMatchers.status().isInternalServerError())
                .andExpect(MockMvcResultMatchers.jsonPath("$.message").value("Test exception"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(500))
                .andExpect(MockMvcResultMatchers.jsonPath("$.timestamp").exists());
    }

    @Test
    void unsupportedRecordTypeReturns400() throws Exception {
        this.mockMvc.perform(MockMvcRequestBuilders.get("/trigger-unsupported"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andExpect(MockMvcResultMatchers.jsonPath("$.message").value("Unsupported record type: MX"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(400));
    }

    @Test
    void upstreamFailureReturns502() throws Exception {
        this.mockMvc.perform(MockMvcRequestBuilders.get("/trigger-upstream"))
                .andExpect(MockMvcResultMatchers.status().isBadGateway())
                .andExpect(MockMvcResultMatchers.jsonPath("$.message").value("PTISP down"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(502));
    }

    @Test
    void malformedBodyReturns400() throws Exception {
        this.mockMvc.perform(MockMvcRequestBuilders.post("/trigger-body")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{not json"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(400));
    }

    @Test
    void unsupportedMediaTypeReturns415() throws Exception {
        this.mockMvc.perform(MockMvcRequestBuilders.post("/trigger-body")
                .contentType(MediaType.TEXT_PLAIN)
                .content("{}"))
                .andExpect(MockMvcResultMatchers.status().isUnsupportedMediaType())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(415));
    }

    @Test
    void unsupportedMethodReturns405() throws Exception {
        this.mockMvc.perform(MockMvcRequestBuilders.delete("/trigger-upstream"))
                .andExpect(MockMvcResultMatchers.status().isMethodNotAllowed())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(405));
    }
}
