/**
 * Copyright 2026 SkillTree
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
package skills.auth.adminAttribution

import jakarta.annotation.PostConstruct
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.source.ConfigurationProperty
import org.springframework.boot.context.properties.source.ConfigurationPropertyName
import org.springframework.boot.context.properties.source.ConfigurationPropertySource
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import skills.auth.AuthMode

import javax.security.auth.x500.X500Principal

@Component
@ConfigurationProperties(prefix = 'skills.authorization.admin-attribution')
class AdminAttributionProperties {
    private static final ConfigurationPropertyName ALLOWED_REQUESTERS_PROPERTY =
            ConfigurationPropertyName.of('skills.authorization.admin-attribution.allowed-requesters')
    private static final ConfigurationPropertyName FIRST_ALLOWED_REQUESTER_PROPERTY = ALLOWED_REQUESTERS_PROPERTY.append('[0]')

    // Credentials, session/CSRF tokens, and authentication challenges are not attribution headers.
    private static final Set<String> RESERVED_HEADER_NAMES = [
            'authorization', 'proxy-authorization', 'cookie', 'set-cookie',
            'www-authenticate', 'proxy-authenticate', 'authentication-info', 'proxy-authentication-info',
            'x-api-key', 'api-key', 'x-goog-api-key', 'x-amz-security-token',
            'x-auth-token', 'x-access-token', 'x-session-id', 'x-session-token',
            'x-xsrf-token', 'x-csrf-token',
    ] as Set<String>

    boolean enabled = false
    String headerName = 'X-SkillTree-Acting-User'
    Set<String> allowedRequesters = [] as Set

    @Value('${skills.authorization.authMode:#{T(skills.auth.AuthMode).DEFAULT_AUTH_MODE}}')
    private AuthMode authMode = AuthMode.DEFAULT_AUTH_MODE

    boolean isPkiMode() {
        return authMode == AuthMode.PKI
    }

    boolean allowsPkiRequester(X500Principal subject) {
        return subject != null && allowedRequesters.contains(subject.getName(X500Principal.CANONICAL))
    }

    @Autowired
    private void validateAllowedRequestersSource(Environment environment) {
        // Like Boot's collection binder, check each source in priority order, looking for a direct value before indexed entries.
        for (ConfigurationPropertySource source : ConfigurationPropertySources.get(environment)) {
            ConfigurationProperty property = source.getConfigurationProperty(ALLOWED_REQUESTERS_PROPERTY)
            if (property != null) {
                // Boot flattens an empty YAML list to an empty string.
                if (!''.equals(property.value)) {
                    throw new IllegalArgumentException("${ALLOWED_REQUESTERS_PROPERTY} must use YAML list items or indexed properties (allowed-requesters[0], etc.)")
                }
                return
            }
            if (source.getConfigurationProperty(FIRST_ALLOWED_REQUESTER_PROPERTY) != null) {
                return
            }
        }
    }

    @PostConstruct
    void validate() {
        if (enabled && (!headerName || !(headerName ==~ /[!#$%&'*+.^_`|~0-9A-Za-z-]+/))) {
            throw new IllegalArgumentException('skills.authorization.adminAttribution.headerName must be a valid HTTP header name')
        }
        if (headerName && RESERVED_HEADER_NAMES.contains(headerName.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException('skills.authorization.adminAttribution.headerName must not be a sensitive or reserved header name')
        }
        allowedRequesters = (allowedRequesters ?: []).collect { String requester ->
            if (!requester?.trim()) {
                throw new IllegalArgumentException('skills.authorization.adminAttribution.allowedRequesters must not contain blank entries')
            }
            return pkiMode ? canonicalizeDn(requester) : requester.trim().toLowerCase(Locale.ROOT)
        } as Set<String>
    }

    private static String canonicalizeDn(String dn) {
        try {
            return new X500Principal(dn).getName(X500Principal.CANONICAL)
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException('skills.authorization.adminAttribution.allowedRequesters must contain valid X.500 subject DNs in PKI mode', e)
        }
    }
}
