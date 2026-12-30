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
package skills.auth.form

import groovy.util.logging.Slf4j
import jakarta.servlet.ServletException
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.*
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.AuthenticationProvider
import org.springframework.security.authentication.dao.DaoAuthenticationProvider
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.Authentication
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler
import org.springframework.security.web.context.DelegatingSecurityContextRepository
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.stereotype.Component
import skills.auth.PortalWebSecurityHelper
import skills.auth.SecurityConfiguration
import skills.auth.SecurityMode
import skills.auth.UserAuthService
import skills.auth.form.oauth2.OAuth2UserConverterService
import skills.auth.form.oauth2.OAuthUtils

@Conditional(SecurityMode.FormAuth)
@Component
@Configuration
@Slf4j
class FormSecurityConfiguration {

    @Autowired
    private PortalWebSecurityHelper portalWebSecurityHelper

    @Autowired
    private RestAccessDeniedHandler restAccessDeniedHandler

    @Autowired
    private SecurityConfiguration.RestAuthenticationEntryPoint restAuthenticationEntryPoint

    @Autowired
    private AuthenticationFailureHandler restAuthenticationFailureHandler

    @Autowired
    private RestAuthenticationSuccessHandler restAuthenticationSuccessHandler

    @Autowired
    private RestLogoutSuccessHandler restLogoutSuccessHandler

    @Autowired
    PasswordEncoder passwordEncoder

    @Autowired
    @Lazy
    SecurityContextRepository securityContextRepository

    @Autowired
    CorsConfigurationSource corsConfigurationSource

    @Value('${skills.authorization.oAuthOnly:false}')
    boolean oAuthOnly

    // FORM mode uses the first matching security filter chain, not every matching chain:
    // Order | Configuration            | Matches
    // 100   | AuthorizationServerConfig | OAuth authorization-server endpoints
    // 101   | ResourceServerConfig      | Requests containing bearer/access tokens
    // 102   | ApiSecurityConfiguration  | /api/** (including token-free preflight requests)
    // 103   | FormSecurityConfiguration | All remaining requests
    // Each applicable chain enables the shared CORS source independently. This fallback
    // chain handles the configured /app and /public CORS endpoints; API requests normally
    // select an earlier chain and never reach this one.
    @Bean('formSecurityFilterChain')
    @Order(103)
    SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        log.info("Configuring FORM authorization mode")

        if (oAuthOnly) {
            // Register before the shared portal rules, which permit the normal form login endpoint.
            http.authorizeHttpRequests((authorize) -> authorize.requestMatchers(HttpMethod.POST, '/performLogin').denyAll())
        } else {
            http.formLogin((formLogin) -> formLogin
                    .loginPage('/skills-login')
                    .loginProcessingUrl('/performLogin')
                    .successHandler(restAuthenticationSuccessHandler)
                    .failureHandler(restAuthenticationFailureHandler))
        }

        // Portal endpoints config
        portalWebSecurityHelper.configureHttpSecurity(http.cors((cors) -> cors.configurationSource(corsConfigurationSource)))
               .sessionManagement((sessionManagement) -> sessionManagement.sessionCreationPolicy(SessionCreationPolicy.ALWAYS))
               .securityContext((securityContext) -> securityContext.securityContextRepository(securityContextRepository))
               .exceptionHandling((exceptionHandling) -> exceptionHandling
                       .accessDeniedHandler(restAccessDeniedHandler)
                       .authenticationEntryPoint(restAuthenticationEntryPoint))
                 .logout((logout) -> logout.logoutSuccessHandler(restLogoutSuccessHandler))
                .oauth2Login((oauth2Login) -> oauth2Login
                        .loginPage("/skills-login")
                        .failureHandler(restAuthenticationFailureHandler))

        http.build()
    }

    @Bean(name = 'defaultAuthManager')
    @Primary
    @Lazy
    AuthenticationManager authenticationManagerBean(HttpSecurity http) throws Exception {
        // provides the default AuthenticationManager as a Bean
        return http.getSharedObject(AuthenticationManager.class);
    }

    @Bean(name = 'userDetailsService')
    @Conditional(SecurityMode.FormAuth)
    @Primary
    UserDetailsService localUserDetailsService() {
        return new LocalUserDetailsService()
    }

    @Bean
    @Conditional(SecurityMode.FormAuth)
    AuthenticationProvider daoAuthenticationProvider(PasswordEncoder passwordEncoder, UserDetailsService userDetailsService) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService)
        provider.setPasswordEncoder(passwordEncoder)
        return provider
    }

    @Bean
    SecurityContextRepository httpSessionSecurityContextRepository(OAuthUtils oAuthUtils, UserAuthService userAuthService) {
        new DelegatingSecurityContextRepository(
                new RequestAttributeSecurityContextRepository(),
                new SkillsHttpSessionSecurityContextRepository(oAuthUtils: oAuthUtils, userAuthService: userAuthService, oAuthOnly: oAuthOnly)
        )
    }

    @Bean(name = 'oauth2UserConverters')
    Map<String, OAuth2UserConverterService.OAuth2UserConverter> oAuth2UserConverterMap() {
        return [
                google: new OAuth2UserConverterService.GoogleUserConverter(),
                github: new OAuth2UserConverterService.GitHubUserConverter(),
                gitlab: new OAuth2UserConverterService.GitLabUserConverter(),
                auth0: new OAuth2UserConverterService.Auth0UserConverter(),
                hydra: new OAuth2UserConverterService.HydraUserConverter(),
                keycloak: new OAuth2UserConverterService.KeycloakUserConverter(),
                azure: new OAuth2UserConverterService.AzureConverter(),
        ]
    }

    @Bean
    AuthenticationFailureHandler authenticationFailureHandler() {
        return new SimpleUrlAuthenticationFailureHandler()
    }

    @Component
    static final class RestAuthenticationSuccessHandler extends SimpleUrlAuthenticationSuccessHandler {
        @Override
        void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException, ServletException {
            clearAuthenticationAttributes(request)
            writeNullJson(response)
        }
    }

    @Component
    static final class RestLogoutSuccessHandler extends HttpStatusReturningLogoutSuccessHandler {
        RestLogoutSuccessHandler() {
            super(HttpStatus.OK)
        }

        @Override
        void onLogoutSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
            writeNullJson(response)
            super.onLogoutSuccess(request, response, authentication)
        }
    }

    static final String NULL_JSON = 'null'
    static writeNullJson(HttpServletResponse response) {
        response.setContentType(MediaType.APPLICATION_JSON_VALUE)
        response.setContentLength(NULL_JSON.bytes.length)
        response.getWriter().write(NULL_JSON)
        response.getWriter().flush()
    }
}
