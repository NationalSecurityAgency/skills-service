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

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.proc.SecurityContext
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.security.config.Customizer
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer
import org.springframework.security.core.Authentication
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.core.*
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientCredentialsAuthenticationToken
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.web.bind.annotation.ResponseStatus
import skills.auth.SecurityMode
import skills.storage.accessors.ProjDefAccessor
import skills.storage.model.ProjDef
import skills.storage.repos.ProjDefRepo

import java.security.KeyPair
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Duration

@Configuration
@Conditional(SecurityMode.FormOrSAML2Auth)
@Slf4j
class AuthorizationServerConfig {

    public static final String SKILLS_PROXY_USER = 'proxy_user'
    public static final String LEARNER_SESSION = 'learner_session'
    public static final String PROJECT_SECRET = 'project_secret'
    public static final String PROJECT_TOKEN_VERSION = 'project_token_version'

    // Internal exchanges use stored credentials; only OAuth client authentication proves the app holds the secret.
    static final class InternalClientAuthentication extends OAuth2ClientAuthenticationToken {
        final boolean learnerSession

        InternalClientAuthentication(RegisteredClient client, boolean learnerSession) {
            super(client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, client.clientSecret)
            this.learnerSession = learnerSession
        }
    }

    @Autowired
    KeyStoreKeyFactory keyStoreKeyFactory

    @Bean('authServerSecurityFilterChain')
    @Order(100)
    SecurityFilterChain authorizationServerSecurityFilterChain(HttpSecurity http)
            throws Exception {
        OAuth2AuthorizationServerConfigurer authorizationServerConfigurer = new OAuth2AuthorizationServerConfigurer()
        RequestMatcher endpointsMatcher = authorizationServerConfigurer.getEndpointsMatcher()

        http
                .securityMatcher(endpointsMatcher)
                .with(authorizationServerConfigurer, Customizer.withDefaults())
                .authorizeHttpRequests((authorize) -> authorize.anyRequest().authenticated())
                .csrf((csrf) -> csrf.ignoringRequestMatchers(endpointsMatcher))

        return http.build()
    }

    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> jwtTokenCustomizer() {
        def log = this.log
        OAuth2TokenCustomizer<JwtEncodingContext> jwtCustomizer = context -> {
            JwtClaimsSet.Builder claims = context.getClaims()
            // Customize claims
            JwtEncodingContext ctx = context;
            if (ctx.getAuthorizationGrantType() == AuthorizationGrantType.CLIENT_CREDENTIALS) {
                OAuth2ClientCredentialsAuthenticationToken authToken = ctx.getAuthorizationGrant()
                String proxyUser = authToken.getAdditionalParameters().get(SKILLS_PROXY_USER)
                if (proxyUser) {
                    claims.claim(SKILLS_PROXY_USER, proxyUser);
                    // Preview tokens also need a marker, even though they lack both quiz-access claims.
                    claims.claim(PROJECT_TOKEN_VERSION, 1)
                    Authentication client = context.getPrincipal()
                    if (client instanceof InternalClientAuthentication) {
                        if (((InternalClientAuthentication) client).learnerSession) {
                            claims.claim(LEARNER_SESSION, true)
                        }
                    } else if (client instanceof OAuth2ClientAuthenticationToken &&
                            ((OAuth2ClientAuthenticationToken) client).clientAuthenticationMethod == ClientAuthenticationMethod.CLIENT_SECRET_BASIC) {
                        claims.claim(PROJECT_SECRET, true)
                    }
                } else {
                    log.warn("No $SKILLS_PROXY_USER found on OAuth2 request.")
                    OAuth2Error error = new OAuth2Error(
                            OAuth2ErrorCodes.INVALID_REQUEST,
                            "client_credentials grant_type must specify $SKILLS_PROXY_USER field",
                            null)
                    throw new OAuth2AuthenticationException(error)
                }
            }

        }
        return jwtCustomizer
    }

    @Bean
    JWKSource<SecurityContext> jwkSource() {
        KeyPair keyPair = keyStoreKeyFactory.getJwtKeyPair()
        RSAPublicKey publicKey = (RSAPublicKey) keyPair.getPublic()
        RSAPrivateKey privateKey = (RSAPrivateKey) keyPair.getPrivate()
        RSAKey rsaKey = new RSAKey.Builder(publicKey)
                .privateKey(privateKey)
                .build()
        JWKSet jwkSet = new JWKSet(rsaKey)
        return new ImmutableJWKSet<>(jwkSet)
    }

    @Bean
    AuthorizationServerSettings authorizationServerSettings() {
        // customize endpoint for backwards compatibility (new default endpoint is /oauth2/token)
        return AuthorizationServerSettings.builder()
                .tokenEndpoint("/oauth/token").build()
    }

    @Bean
    RegisteredClientRepository registeredClientRepository() {
        return new SkillsRegisteredClientRepository()
    }

    static class SkillsRegisteredClientRepository implements RegisteredClientRepository {

        @Value('#{"${security.oauth2.resource.id:skills-service-oauth}"}')
        private String resourceId

        @Value('#{"${security.oauth2.jwt.accessTokenValiditySeconds:43200}"}') // default 12 hours.
        private int accessTokenValiditySeconds

        @Autowired
        private ProjDefAccessor projDefAccessor

        @Autowired
        private ProjDefRepo projDefRepo

        @Autowired
        PasswordEncoder passwordEncoder

        @Override
        RegisteredClient findById(String id) {
            return loadRegisteredClient(id)
        }

        @Override
        RegisteredClient findByClientId(String clientId) {
            return loadRegisteredClient(clientId)
        }

        private RegisteredClient loadRegisteredClient(String clientId) {
            ProjDef projDef = projDefRepo.findByProjectIdIgnoreCase(clientId)
            if (!projDef) {
                throw new UnknownClientIdException("Invalid clientId [${clientId}]")
            }

            RegisteredClient registeredClient = RegisteredClient.withId(clientId)
                    .clientId(clientId)
                    .clientSecret(passwordEncoder.encode(projDef.clientSecret))
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                    .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                    .scope("read")
                    .scope("write")
                    .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(Duration.ofSeconds(accessTokenValiditySeconds)).build())
                    .build()

            return registeredClient
        }

        @Override
        void save(RegisteredClient registeredClient) {
            throw new UnsupportedOperationException()
        }
    }

    @ResponseStatus(value = HttpStatus.UNAUTHORIZED)
    static class UnknownClientIdException extends RuntimeException {

        UnknownClientIdException(String message)  {
            super(message);
        }
    }
}
