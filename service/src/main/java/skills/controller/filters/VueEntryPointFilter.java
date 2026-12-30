/**
 * Copyright 2020 SkillTree
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package skills.controller.filters;

import groovy.util.logging.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;

@Component
@Order(SecurityFilterProperties.DEFAULT_FILTER_ORDER-1)
@Slf4j
public class VueEntryPointFilter implements Filter {

    public static final String SKIP_EMAIL_AUTH_ACCESS_LOG = "skilltreeSensitiveEmailAuth";
    public static final String EMAIL_AUTH_SUBMISSION = "skilltreeEmailAuthSubmission";
    private static final Pattern EMAIL_LINK_PAGE = Pattern.compile("^/(?:verify-email|reset-password)(?:/|$)", Pattern.CASE_INSENSITIVE);

    @Autowired
    private VueEntryPointFilterUtils vueEntryPointFilterUtils;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain filterChain) throws IOException, ServletException {
        HttpServletRequest httpServletRequest = (HttpServletRequest) request;
        String requestUri = httpServletRequest.getRequestURI();
        String path = requestUri.substring(httpServletRequest.getContextPath().length());
        boolean emailAuthSubmission = path.equals("/verifyEmail") || path.equals("/performPasswordReset");
        if (emailAuthSubmission || EMAIL_LINK_PAGE.matcher(path).find()) {
            HttpServletResponse httpResponse = (HttpServletResponse) response;
            httpResponse.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            httpResponse.setHeader("Referrer-Policy", "no-referrer");
            // Old URLs may still arrive from email or browser history.
            request.setAttribute(SKIP_EMAIL_AUTH_ACCESS_LOG, Boolean.TRUE);
            if (emailAuthSubmission) {
                request.setAttribute(EMAIL_AUTH_SUBMISSION, Boolean.TRUE);
            }
        }
        if (vueEntryPointFilterUtils.isFrontendResource(requestUri)) {
            // frontend resource, forward to the UI for vue-js to handle
            httpServletRequest.getRequestDispatcher("/").forward(request, response);
        } else {
            // backend resource, continue with the filter chain
            filterChain.doFilter(request, response);
        }
    }

    @Override
    public void init(FilterConfig filterConfig) throws ServletException { }

    @Override
    public void destroy() { }

}
