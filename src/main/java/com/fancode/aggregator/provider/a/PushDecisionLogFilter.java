package com.fancode.aggregator.provider.a;

import com.fancode.aggregator.ingestion.api.ProviderIds;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
public class PushDecisionLogFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(PushDecisionLogFilter.class);
    private final ObjectMapper mapper;
    private final String webhookPath;

    public PushDecisionLogFilter(ObjectMapper mapper, @Value("${provider-a.webhook-path}") String webhookPath) {
        this.mapper = mapper;
        this.webhookPath = webhookPath;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !webhookPath.equals(request.getServletPath());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var attempt = new WebhookAttempt(ProviderIds.PROVIDER_A);
        request.setAttribute(WebhookAttempt.ATTRIBUTE, attempt);
        response.setHeader("X-Attempt-Id", attempt.id());
        var failed = false;
        try {
            chain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException e) {
            failed = true;
            throw e;
        } finally {
            var status = failed ? 500 : response.getStatus();
            LOG.info("{}", mapper.writeValueAsString(attempt.logEvent(status)));
        }
    }
}
