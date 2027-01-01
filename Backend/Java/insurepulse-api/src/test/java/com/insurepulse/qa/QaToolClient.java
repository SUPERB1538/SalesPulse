package com.insurepulse.qa;

import java.time.Instant;
import java.util.UUID;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Exercises Spring Security and the internal wire format, with a synthetic identity provider. */
public class QaToolClient {
    public static final String SECRET = "synthetic-qa-tool-key-for-tests-only";
    public final MockMvc mvc;
    public final String path;
    private final ObjectMapper mapper;
    private final String subject;
    private String grant;

    public QaToolClient(WebApplicationContext context, String issuer, String subject, UUID thread, int version) {
        mapper = context.getBean(ObjectMapper.class);
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean(FilterChainProxy.class)).build();
        path = "/internal/v1/qa/threads/" + thread + "/versions/" + version;
        this.subject = subject;
        when(context.getBean(JwtDecoder.class).decode(subject)).thenReturn(Jwt.withTokenValue("test")
                .header("alg", "test").issuer(issuer).subject(subject).expiresAt(Instant.now().plusSeconds(120)).build());
    }

    public String issue(int expected) throws Exception {
        var response = mvc.perform(post(path + "/grant").header("Authorization", "Bearer " + subject)
                .header("X-QA-Key", SECRET)).andExpect(status().is(expected)).andReturn().getResponse();
        if (expected == 200) grant = mapper.readTree(response.getContentAsByteArray()).get("token").asString();
        return grant;
    }

    public JsonNode read(String suffix, int expected) throws Exception {
        var response = mvc.perform(get(path + suffix).header("X-QA-Key", SECRET).header("X-QA-Grant", grant))
                .andExpect(status().is(expected)).andReturn().getResponse();
        return expected == 200 ? mapper.readTree(response.getContentAsByteArray()) : null;
    }
}
