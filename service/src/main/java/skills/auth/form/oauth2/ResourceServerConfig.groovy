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
package skills.auth.form.oauth2

import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.proc.SecurityContext
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.core.convert.converter.Converter
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jwt.*
import org.springframework.security.config.annotation.web.configuration.OAuth2AuthorizationServerConfiguration
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.filter.OncePerRequestFilter
import skills.auth.PortalWebSecurityHelper
import skills.auth.ProxyTokenAuthorizationService
import skills.auth.SecurityMode
import skills.auth.UserInfo

@Conditional(SecurityMode.FormAuth)
@Configuration
class ResourceServerConfig {

    PortalWebSecurityHelper portalWebSecurityHelper
    SecurityContextRepository securityContextRepository
    OAuthUtils oAuthUtils

    @Autowired
    ResourceServerConfig(PortalWebSecurityHelper portalWebSecurityHelper,
                         SecurityContextRepository securityContextRepository,
                         OAuthUtils oAuthUtils) {
        this.portalWebSecurityHelper = portalWebSecurityHelper
        this.securityContextRepository = securityContextRepository
        this.oAuthUtils = oAuthUtils
    }

    @Bean('resourceServerSecurityFilterChain')
    @Order(101)
    SecurityFilterChain filterChain(HttpSecurity http, SkillsJwtAuthenticationConverter skillsJwtAuthenticationConverter,
                                    CorsConfigurationSource corsConfigurationSource,
                                    ProxyTokenAuthorizationService proxyTokenAuthorizationService) throws Exception {
        portalWebSecurityHelper.configureHttpSecurity(
            http.cors((cors) -> cors.configurationSource(corsConfigurationSource))
                .securityContext((securityContext) ->
                securityContext.securityContextRepository(securityContextRepository)
            ).securityMatcher(oAuthUtils.oAuthRequestedMatcher)
                .oauth2ResourceServer(oauth2 -> oauth2
                    .jwt(jwt -> jwt
                            .jwtAuthenticationConverter(skillsJwtAuthenticationConverter)
                    )
                )
        )
        // Run after authentication: resource checks must see the proxied identity, not an HTTP session's user.
        http.addFilterBefore(new ProjectProxyAuthorizationFilter(proxyTokenAuthorizationService), AuthorizationFilter.class)
        return http.build()
    }

    @Bean
    JwtDecoder jwtDecoder(JWKSource<SecurityContext> jwkSource) {
        NimbusJwtDecoder jwtDecoder = OAuth2AuthorizationServerConfiguration.jwtDecoder(jwkSource)
        jwtDecoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>([JwtValidators.createDefault(), new JwtClaimValidator<>(AuthorizationServerConfig.SKILLS_PROXY_USER, Objects::nonNull)]))
        return jwtDecoder
    }

    @Bean
    SkillsJwtAuthenticationConverter skillsJwtAuthenticationConverter() {
        return new SkillsJwtAuthenticationConverter(oAuthUtils)
    }

    static class SkillsJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

        private OAuthUtils oAuthUtils

        private JwtAuthenticationConverter jwtAuthenticationConverter = new JwtAuthenticationConverter()

        SkillsJwtAuthenticationConverter(OAuthUtils oAuthUtils) {
            this.oAuthUtils = oAuthUtils
        }

        @Override
        AbstractAuthenticationToken convert(Jwt jwt) {
            AbstractAuthenticationToken auth = jwtAuthenticationConverter.convert(jwt)
            if (auth.isAuthenticated()) {
                auth = oAuthUtils.convertToSkillsAuth(auth)
            }
            return auth
        }
    }

    private static class ProjectProxyAuthorizationFilter extends OncePerRequestFilter {
        private final ProxyTokenAuthorizationService proxyTokenAuthorizationService

        ProjectProxyAuthorizationFilter(ProxyTokenAuthorizationService proxyTokenAuthorizationService) {
            this.proxyTokenAuthorizationService = proxyTokenAuthorizationService
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
                throws ServletException, IOException {
            Authentication authentication = SecurityContextHolder.context.authentication
            if (authentication?.principal instanceof UserInfo) {
                UserInfo user = (UserInfo) authentication.principal
                if (user.proxied && !proxyTokenAuthorizationService.isRequestAllowed(user, request)) {
                    throw new AccessDeniedException('Project proxy token is not authorized for this resource')
                }
            }
            filterChain.doFilter(request, response)
        }
    }
}
