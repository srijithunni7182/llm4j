package io.github.llm4j.multiagent.controller;

// Kept under io.github.llm4j.multiagent, where the Spring Boot application class is, so @WebMvcTest finds it.

import io.github.llm4j.hexamind.controller.AuthController;

import io.github.llm4j.hexamind.config.SecurityConfig;
import io.github.llm4j.hexamind.model.User;
import io.github.llm4j.hexamind.service.CustomUserDetailsService;
import io.github.llm4j.hexamind.service.UserService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AuthController.class)
@Import(SecurityConfig.class)
class AuthControllerTest {

    private static final String BODY =
            "{\"username\":\"ada\",\"email\":\"ada@example.com\",\"name\":\"Ada Lovelace\",\"password\":\"secret1\"}";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private UserService userService;

    @MockBean
    private CustomUserDetailsService customUserDetailsService;

    @Test
    void registersANewUserWithAnEncodedPassword() throws Exception {
        mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk())
                .andExpect(content().string("User registered successfully"));

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userService).registerUser(saved.capture());
        assertThat(saved.getValue().getUsername()).isEqualTo("ada");
        assertThat(saved.getValue().getPassword()).isNotEqualTo("secret1").startsWith("$2");
        assertThat(saved.getValue().getAvatarUrl()).endsWith("name=Ada+Lovelace");
    }

    @Test
    void rejectsATakenUsername() throws Exception {
        when(userService.findByUsername("ada")).thenReturn(Optional.of(User.builder().username("ada").build()));

        mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("Username is already taken"));
        verify(userService, never()).registerUser(any());
    }

    @Test
    void rejectsATakenEmail() throws Exception {
        when(userService.findByEmail("ada@example.com"))
                .thenReturn(Optional.of(User.builder().email("ada@example.com").build()));

        mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("Email is already in use"));
        verify(userService, never()).registerUser(any());
    }
}
