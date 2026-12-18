package io.github.llm4j.multiagent.controller;

import io.github.llm4j.multiagent.model.CollaborationSession;
import io.github.llm4j.multiagent.service.MultiAgentOrchestrator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import io.github.llm4j.hexamind.config.SecurityConfig;
import io.github.llm4j.hexamind.model.User;
import io.github.llm4j.hexamind.service.CustomUserDetailsService;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import io.github.llm4j.hexamind.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import java.util.Optional;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// The app signs users in with a form login (SecurityConfig), so these tests run
// with that config and a signed-in test user.
@WebMvcTest(CollaborationController.class)
@Import(SecurityConfig.class)
@WithMockUser(username = "test@example.com")
class CollaborationControllerTest {

        @Autowired
        private MockMvc mockMvc;

        @MockBean
        private MultiAgentOrchestrator orchestrator;

        @MockBean
        private io.github.llm4j.multiagent.service.SharedKnowledgeService sharedKnowledgeService;

        @MockBean
        private UserService userService;

        @MockBean
        private CustomUserDetailsService customUserDetailsService;

        @MockBean
        private io.github.llm4j.hexamind.repository.SessionRepository sessionRepository;

        @BeforeEach
        void setUp() {
                User mockUser = User.builder().email("test@example.com").build();
                when(userService.findByEmail("test@example.com")).thenReturn(Optional.of(mockUser));
        }

        @Test
        void testSubmitProblem() throws Exception {
                when(orchestrator.startCollaboration(anyString(), any(User.class))).thenReturn("session-123");

                String json = "{\"problem\": \"Solve X\"}";

                mockMvc.perform(post("/api/problems")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.sessionId").value("session-123"))
                                .andExpect(jsonPath("$.message").value("Collaboration started"));

                verify(orchestrator).startCollaboration(eq("Solve X"), any(User.class));
        }

        @Test
        void testGetSessionFound() throws Exception {
                CollaborationSession session = new CollaborationSession();
                session.setContents("session-123", "Test Problem");
                session.setStatus(CollaborationSession.SessionStatus.CREATED);
                when(orchestrator.getSession("session-123")).thenReturn(session);

                mockMvc.perform(get("/api/sessions/session-123"))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.sessionId").value("session-123"))
                                .andExpect(jsonPath("$.status").value("CREATED"));
        }

        @Test
        void testGetSessionNotFound() throws Exception {
                when(orchestrator.getSession("unknown")).thenReturn(null);

                mockMvc.perform(get("/api/sessions/unknown"))
                                .andExpect(status().isNotFound());
        }

        @Test
        void testSubmitFeedback() throws Exception {
                String json = "{\"feedback\": \"Good job\"}";

                mockMvc.perform(post("/api/sessions/session-123/feedback")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json))
                                .andExpect(status().isAccepted());

                verify(orchestrator).processFeedback("session-123", "Good job");
        }

        // ===== NEW COMPREHENSIVE TESTS =====

        @Test
        void testSubmitProblemWithEmptyString() throws Exception {
                when(orchestrator.startCollaboration(anyString(), any(User.class))).thenReturn("session-empty");

                String json = "{\"problem\": \"\"}";

                mockMvc.perform(post("/api/problems")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.sessionId").value("session-empty"));

                verify(orchestrator).startCollaboration(eq(""), any(User.class));
        }

        @Test
        void testSubmitProblemWithNullValue() throws Exception {
                when(orchestrator.startCollaboration(eq(null), any(User.class))).thenReturn("session-null");

                String json = "{\"problem\": null}";

                mockMvc.perform(post("/api/problems")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json))
                                .andExpect(status().isOk());

                verify(orchestrator).startCollaboration(eq(null), any(User.class));
        }

        @Test
        void testSubmitProblemWithMalformedJson() throws Exception {
                String malformedJson = "{\"problem\": \"Test\" invalid}";

                mockMvc.perform(post("/api/problems")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(malformedJson))
                                .andExpect(status().isBadRequest());

                verify(orchestrator, never()).startCollaboration(anyString(), any(User.class));
        }

        @Test
        void testSubmitProblemWithVeryLongString() throws Exception {
                when(orchestrator.startCollaboration(anyString(), any(User.class))).thenReturn("session-long");

                String longProblem = "A".repeat(10000);
                String json = String.format("{\"problem\": \"%s\"}", longProblem);

                mockMvc.perform(post("/api/problems")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.sessionId").value("session-long"));

                verify(orchestrator).startCollaboration(eq(longProblem), any(User.class));
        }

        @Test
        void testSubmitProblemWithSpecialCharacters() throws Exception {
                when(orchestrator.startCollaboration(anyString(), any(User.class))).thenReturn("session-special");

                String json = "{\"problem\": \"Test with \\\"quotes\\\" and \\n newlines \\t tabs\"}";

                mockMvc.perform(post("/api/problems")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json))
                                .andExpect(status().isOk());

                verify(orchestrator).startCollaboration(anyString(), any(User.class));
        }

        @Test
        void testSubmitFeedbackWithEmptyString() throws Exception {
                String json = "{\"feedback\": \"\"}";

                mockMvc.perform(post("/api/sessions/session-123/feedback")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json))
                                .andExpect(status().isAccepted());

                verify(orchestrator).processFeedback("session-123", "");
        }

        @Test
        void testSubmitFeedbackWithNullValue() throws Exception {
                String json = "{\"feedback\": null}";

                mockMvc.perform(post("/api/sessions/session-123/feedback")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json))
                                .andExpect(status().isAccepted());

                verify(orchestrator).processFeedback("session-123", null);
        }

        @Test
        void testSubmitFeedbackWithMalformedJson() throws Exception {
                String malformedJson = "{\"feedback\": invalid}";

                mockMvc.perform(post("/api/sessions/session-123/feedback")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(malformedJson))
                                .andExpect(status().isBadRequest());

                verify(orchestrator, never()).processFeedback(anyString(), anyString());
        }

        @Test
        void testGetSessionWithSpecialCharactersInId() throws Exception {
                String specialId = "session-with-special-chars-!@#$%";
                when(orchestrator.getSession(specialId)).thenReturn(null);

                mockMvc.perform(get("/api/sessions/" + specialId)
                                .with(user("test@example.com")))
                                .andExpect(status().isNotFound());
        }

        @Test
        void testGetSessionWithCompletedStatus() throws Exception {
                CollaborationSession session = new CollaborationSession();
                session.setContents("session-completed", "Test problem");
                session.setStatus(CollaborationSession.SessionStatus.COMPLETED);
                when(orchestrator.getSession("session-completed")).thenReturn(session);

                mockMvc.perform(get("/api/sessions/session-completed")
                                .with(user("test@example.com")))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.sessionId").value("session-completed"))
                                .andExpect(jsonPath("$.status").value("COMPLETED"))
                                .andExpect(jsonPath("$.problem").value("Test problem"));
        }

        @Test
        void testGetSessionWithFailedStatus() throws Exception {
                CollaborationSession session = new CollaborationSession();
                session.setContents("session-failed", "Test Problem");
                session.setStatus(CollaborationSession.SessionStatus.FAILED);
                when(orchestrator.getSession("session-failed")).thenReturn(session);

                mockMvc.perform(get("/api/sessions/session-failed")
                                .with(user("test@example.com")))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.status").value("FAILED"));
        }

        @Test
        void testCorsHeaders() throws Exception {
                when(orchestrator.startCollaboration(anyString(), any(User.class))).thenReturn("session-cors");

                String json = "{\"problem\": \"Test CORS\"}";

                mockMvc.perform(post("/api/problems")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json)
                                .header("Origin", "http://localhost:3000"))
                                .andExpect(status().isOk());
        }

        @Test
        void testMissingContentType() throws Exception {
                String json = "{\"problem\": \"Test\"}";

                mockMvc.perform(post("/api/problems")
                                .content(json))
                                .andExpect(status().isUnsupportedMediaType());

                verify(orchestrator, never()).startCollaboration(anyString(), any(User.class));
        }

        @Test
        void testEmptyRequestBody() throws Exception {
                mockMvc.perform(post("/api/problems")
                                .with(user("test@example.com"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                                .andExpect(status().isOk());

                verify(orchestrator).startCollaboration(eq(null), any(User.class));
        }

        @Test
        void testGetSessionStats() throws Exception {
                String sessionId = "session-stats";
                CollaborationSession session = new CollaborationSession();
                // Simulate some LLM calls
                session.getStats().put("llm_calls", 42);

                when(orchestrator.getSession(sessionId)).thenReturn(session);

                io.github.llm4j.multiagent.service.SharedKnowledgeService.KnowledgeStats kStats = new io.github.llm4j.multiagent.service.SharedKnowledgeService.KnowledgeStats(
                                5, 10);

                when(sharedKnowledgeService.getKnowledgeStats(sessionId)).thenReturn(kStats);

                mockMvc.perform(get("/api/sessions/" + sessionId + "/stats")
                                .with(user("test@example.com")))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.knowledgeNodes").value(10))
                                .andExpect(jsonPath("$.memoryVectors").value(5))
                                .andExpect(jsonPath("$.cognitiveSteps").value(42));
        }

        @Test
        void testGlobalKnowledgeShowsPlaceholdersOnAFreshDatabase() throws Exception {
                when(sharedKnowledgeService.getGlobalConcepts()).thenReturn(java.util.List.of());

                mockMvc.perform(get("/api/knowledge/global"))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.nodes.length()").value(4))
                                .andExpect(jsonPath("$.nodes[0].label").value("Waiting for data..."));
        }

        @Test
        void testGlobalKnowledgeListsStoredConcepts() throws Exception {
                when(sharedKnowledgeService.getGlobalConcepts()).thenReturn(java.util.List.of("cache", "latency"));

                mockMvc.perform(get("/api/knowledge/global"))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.nodes.length()").value(2))
                                .andExpect(jsonPath("$.nodes[1].id").value("latency"));
        }
}
