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

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.util.TestPropertyValues
import org.springframework.core.NestedExceptionUtils
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.ClassPathResource
import spock.lang.Specification

import javax.security.auth.x500.X500Principal

class AdminAttributionPropertiesSpec extends Specification {
    private static final String INDEXED_ALLOWLIST_ERROR = 'allowed-requesters must use YAML list items or indexed properties'

    def 'attribution is disabled by default with no allowed requesters'() {
        given:
        AdminAttributionProperties properties = new AdminAttributionProperties()

        when:
        properties.validate()

        then:
        !properties.enabled
        properties.headerName == 'X-SkillTree-Acting-User'
        properties.allowedRequesters.empty
    }

    def 'allowlist IDs use exact canonical matching without wildcard expansion'() {
        given:
        AdminAttributionProperties properties = new AdminAttributionProperties(
                enabled: true, allowedRequesters: [' Proxy@Example.org ', 'proxy@example.org', '*'] as Set)

        when:
        properties.validate()

        then:
        properties.allowedRequesters == ['proxy@example.org', '*'] as Set
        !properties.allowedRequesters.contains('other@example.org')
    }

    def 'PKI binds each indexed subject DN as one case-sensitive RFC 2253 allowlist entry'() {
        expect:
        pkiContext()
                .withPropertyValues(
                        'skills.authorization.admin-attribution.allowed-requesters[0]=CN=Proxy\\, Admin, OU=Operations, O=Example',
                        'skills.authorization.admin-attribution.allowed-requesters[1]=CN=Backup Proxy, OU=Operations, O=Example')
                .run { context ->
                    assert context.startupFailure == null
                    AdminAttributionProperties properties = context.getBean(AdminAttributionProperties)
                    assert properties.allowedRequesters == ['CN=Proxy\\, Admin,OU=Operations,O=Example',
                                                            'CN=Backup Proxy,OU=Operations,O=Example'] as Set
                    assert properties.allowsPkiRequester(new X500Principal('cn=Proxy\\, Admin,ou=Operations,o=Example'))
                    assert properties.allowsPkiRequester(new X500Principal('CN=Backup Proxy,OU=Operations,O=Example'))
                    assert !properties.allowsPkiRequester(new X500Principal('CN=proxy\\, Admin,OU=Operations,O=Example'))
                    assert !properties.allowsPkiRequester(new X500Principal('CN=Proxy\\, Admin, OU=Other, O=Example'))
                    assert !properties.allowsPkiRequester(new X500Principal('CN=Proxy\\, Admin'))
                    assert !properties.allowsPkiRequester(null)
                }
    }

    def 'PKI treats an escaped trailing space as significant in an indexed subject DN'() {
        given:
        String subjectDn = 'CN=Proxy, O=Example\\ '

        expect:
        pkiContext()
                .withInitializer { context ->
                    // The string-pair overload trims property values before binding.
                    TestPropertyValues.of(['skills.authorization.admin-attribution.allowed-requesters[0]': subjectDn])
                            .applyTo(context.environment)
                }
                .run { context ->
                    assert context.startupFailure == null
                    AdminAttributionProperties properties = context.getBean(AdminAttributionProperties)
                    assert properties.allowsPkiRequester(new X500Principal(subjectDn))
                    assert !properties.allowsPkiRequester(new X500Principal('CN=Proxy, O=Example'))
                }
    }

    def 'PKI preserves #distinction in subject DN values'() {
        expect:
        pkiContext()
                .withPropertyValues("skills.authorization.admin-attribution.allowed-requesters[0]=CN=${allowedName},O=Example")
                .run { context ->
                    assert context.startupFailure == null
                    AdminAttributionProperties properties = context.getBean(AdminAttributionProperties)
                    assert properties.allowsPkiRequester(new X500Principal("CN=${allowedName},O=Example"))
                    assert !properties.allowsPkiRequester(new X500Principal("CN=${otherName},O=Example"))
                }

        where:
        distinction             | allowedName   | otherName
        'repeated inner spaces' | 'Proxy  Team' | 'Proxy Team'
        'Unicode composition'   | 'Caf\u00e9'   | 'Cafe\u0301'
        'Unicode width'         | 'Proxy'       | '\uff30roxy'
    }

    def 'PKI matches equivalent escape spellings for a subject DN'() {
        expect:
        pkiContext()
                .withPropertyValues('skills.authorization.admin-attribution.allowed-requesters[0]=CN=Proxy\\2C Admin,O=Example')
                .run { context ->
                    assert context.startupFailure == null
                    AdminAttributionProperties properties = context.getBean(AdminAttributionProperties)
                    assert properties.allowsPkiRequester(new X500Principal('CN=Proxy\\, Admin,O=Example'))
                }
    }

    def 'rejects a higher-priority scalar allowlist in #mode mode at startup'() {
        expect:
        attributionContext(mode)
                .withPropertyValues("skills.authorization.admin-attribution.allowed-requesters=${requesters}")
                .withInitializer { context ->
                    context.environment.propertySources.addLast(new MapPropertySource('allowlist-defaults',
                            ['skills.authorization.admin-attribution.allowed-requesters[0]': fallbackRequester]))
                }
                .run { context ->
                    assert context.startupFailure != null
                    assert NestedExceptionUtils.getMostSpecificCause(context.startupFailure).message.contains(INDEXED_ALLOWLIST_ERROR)
                }

        where:
        mode    | requesters                                | fallbackRequester
        'PKI'   | 'CN=Proxy, OU=Operations, O=Example'       | 'CN=Fallback, O=Example'
        'FORM'  | 'proxy@example.org,backup@example.org'    | 'fallback@example.org'
        'SAML2' | 'proxy@example.org'                         | 'fallback@example.org'
    }

    def 'a higher-priority #overrideType allowlist replaces a lower-priority scalar'() {
        expect:
        pkiContext()
                .withPropertyValues("skills.authorization.admin-attribution.allowed-requesters${override}")
                .withInitializer { context ->
                    context.environment.propertySources.addLast(new MapPropertySource('allowlist-defaults',
                            ['skills.authorization.admin-attribution.allowed-requesters': 'CN=Fallback, O=Example']))
                }
                .run { context ->
                    assert context.startupFailure == null
                    assert context.getBean(AdminAttributionProperties).allowedRequesters == expectedRequesters as Set
                }

        where:
        overrideType | override                   | expectedRequesters
        'indexed'    | '[0]=CN=Proxy, O=Example'   | ['CN=Proxy,O=Example']
        'empty'      | '='                        | []
    }

    def 'PKI rejects a scalar subject DN from the environment at startup'() {
        expect:
        pkiContext()
                .withInitializer { context ->
                    context.environment.propertySources.addFirst(new SystemEnvironmentPropertySource('test-systemEnvironment',
                            ['SKILLS_AUTHORIZATION_ADMINATTRIBUTION_ALLOWEDREQUESTERS': 'CN=Proxy, OU=Operations, O=Example']))
                }
                .run { context ->
                    assert context.startupFailure != null
                    assert NestedExceptionUtils.getMostSpecificCause(context.startupFailure).message.contains(INDEXED_ALLOWLIST_ERROR)
                }
    }

    def 'PKI binds an indexed subject DN from the environment with commas intact'() {
        expect:
        pkiContext()
                .withInitializer { context ->
                    context.environment.propertySources.addFirst(new SystemEnvironmentPropertySource('test-systemEnvironment',
                            ['SKILLS_AUTHORIZATION_ADMINATTRIBUTION_ALLOWEDREQUESTERS_0': 'CN=Proxy, OU=Operations, O=Example']))
                }
                .run { context ->
                    assert context.startupFailure == null
                    AdminAttributionProperties properties = context.getBean(AdminAttributionProperties)
                    assert properties.allowedRequesters == ['CN=Proxy,OU=Operations,O=Example'] as Set
                }
    }

    def 'the bundled empty YAML allowlist is accepted'() {
        expect:
        pkiContext()
                .withInitializer { context ->
                    new YamlPropertySourceLoader().load('application', new ClassPathResource('application.yml')).each {
                        context.environment.propertySources.addLast(it)
                    }
                }
                .run { context ->
                    assert context.startupFailure == null
                    assert context.getBean(AdminAttributionProperties).allowedRequesters.empty
                }
    }

    def 'PKI rejects an application user ID in the allowlist at startup'() {
        expect:
        pkiContext()
                .withPropertyValues('skills.authorization.admin-attribution.allowed-requesters[0]=proxy@example.org')
                .run { context ->
                    assert context.startupFailure?.cause?.message?.contains('allowedRequesters must contain valid X.500 subject DNs in PKI mode')
                }
    }

    def 'enabled attribution rejects invalid configured header name #header'() {
        given:
        AdminAttributionProperties properties = new AdminAttributionProperties(enabled: true, headerName: header)

        when:
        properties.validate()

        then:
        IllegalArgumentException exception = thrown()
        exception.message.contains('headerName must be a valid HTTP header name')

        where:
        header << [null, '', 'Contains Space', 'Contains:Colon', "Contains\nNewline"]
    }

    def 'blank allowlist entries fail configuration validation'() {
        given:
        AdminAttributionProperties properties = new AdminAttributionProperties(enabled: true, allowedRequesters: [' '] as Set)

        when:
        properties.validate()

        then:
        IllegalArgumentException exception = thrown()
        exception.message.contains('allowedRequesters must not contain blank entries')
    }

    def 'sensitive header name #header is rejected case-insensitively even when disabled'() {
        given:
        AdminAttributionProperties properties = new AdminAttributionProperties(enabled: enabled, headerName: header)

        when:
        properties.validate()

        then:
        IllegalArgumentException exception = thrown()
        exception.message.contains('must not be a sensitive or reserved header name')

        where:
        [header, enabled] << [
                ['Authorization', 'aUtHoRiZaTiOn', 'Proxy-Authorization', 'Cookie', 'cOoKiE', 'Set-Cookie',
                 'WWW-Authenticate', 'Proxy-Authenticate', 'Authentication-Info', 'Proxy-Authentication-Info',
                 'X-API-Key', 'Api-Key', 'X-Goog-Api-Key', 'X-Amz-Security-Token',
                 'X-Auth-Token', 'X-Access-Token', 'X-Session-Id', 'X-Session-Token', 'X-XSRF-Token', 'X-CSRF-Token'],
                [false, true]
        ].combinations()
    }

    def 'custom attribution header names remain configurable'() {
        given:
        AdminAttributionProperties properties = new AdminAttributionProperties(enabled: true, headerName: 'X-Proxy-Acting-User')

        when:
        properties.validate()

        then:
        properties.headerName == 'X-Proxy-Acting-User'
    }

    private static ApplicationContextRunner pkiContext() {
        return attributionContext('PKI')
    }

    private static ApplicationContextRunner attributionContext(String mode) {
        return new ApplicationContextRunner().withUserConfiguration(AttributionConfiguration)
                .withPropertyValues("skills.authorization.authMode=${mode}", 'skills.authorization.admin-attribution.enabled=true')
    }

    @TestConfiguration
    @EnableConfigurationProperties(AdminAttributionProperties)
    static class AttributionConfiguration { }
}
