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
package skills.logging

import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.client.RestTemplate
import skills.SpringBootApp
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsServiceFactory
import spock.lang.IgnoreIf
import spock.util.concurrent.PollingConditions

@Slf4j
@SpringBootTest(properties = ['server.tomcat.accesslog.enabled=true', 'server.tomcat.accesslog.stdout.enabled=true'],
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = SpringBootApp)
class AccessLogToStdoutIT extends DefaultIntSpec {

    @Autowired
    SkillsServiceFactory skillsServiceFactory


    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "logs are sent to stdout"() {
        def originalOut = System.out
        def outputBuffer = new ByteArrayOutputStream()
        System.setOut(new PrintStream(outputBuffer))
        when:
        skillsService.getAvailableMyProjects()

        then:
        new PollingConditions(timeout: 5).eventually {
            assert outputBuffer.toString() =~ /access\.skills-service \[skills@skills\.org\] .* "GET \/api\/availableForMyProjects HTTP\/1\.1" 200 .*/
        }

        cleanup: "restore original System.out"
        System.setOut(originalOut)
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'email authentication pages are not cached, sent as referrers, or logged'() {
        PrintStream originalOut = System.out
        ByteArrayOutputStream output = new ByteArrayOutputStream()
        System.setOut(new PrintStream(output))
        RestTemplate client = new RestTemplate()

        when:
        ResponseEntity<String> resetPage = client.getForEntity("http://localhost:${localPort}/reset-password/retired-reset-fixture", String)
        ResponseEntity<String> signupPage = client.getForEntity("http://localhost:${localPort}/verify-email/retired-signup-fixture", String)
        skillsService.getAvailableMyProjects()

        then:
        resetPage.statusCode == HttpStatus.OK
        signupPage.statusCode == HttpStatus.OK
        [resetPage, signupPage].each { ResponseEntity<String> page ->
            assert page.headers.cacheControl.contains('no-store')
            assert page.headers.getFirst('Referrer-Policy') == 'no-referrer'
        }
        new PollingConditions(timeout: 5).eventually {
            String logs = output.toString()
            assert logs.contains('GET /api/availableForMyProjects')
            assert !logs.contains('retired-reset-fixture')
            assert !logs.contains('retired-signup-fixture')
        }

        cleanup:
        System.setOut(originalOut)
    }
}
