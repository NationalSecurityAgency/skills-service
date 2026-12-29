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
package skills.intTests

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetupTest
import org.apache.commons.lang3.time.DurationFormatUtils
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.util.LinkedMultiValueMap
import org.springframework.util.MultiValueMap
import org.springframework.web.client.NoOpResponseErrorHandler
import org.springframework.web.client.RestTemplate
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.controller.exceptions.EmailAuthRequestExceptionResolver
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.EmailUtils
import skills.intTests.utils.RestTemplateWrapper
import skills.intTests.utils.SkillsService
import skills.services.PasswordManagementService
import skills.storage.model.UserAttrs
import skills.storage.model.UserTag
import skills.storage.model.auth.User
import skills.storage.model.auth.UserToken
import skills.storage.repos.PasswordResetTokenRepo
import skills.storage.repos.UserAttrsRepo
import skills.storage.repos.UserRepo
import skills.utils.LoggerHelper
import skills.utils.WaitFor
import spock.lang.IgnoreIf

import jakarta.mail.internet.MimeMessage
import java.time.Duration
import java.time.Instant


class PasswordResetSpec extends DefaultIntSpec {

    GreenMail greenMail = new GreenMail(ServerSetupTest.SMTP)
    SkillsService rootSkillsService
    RestTemplate template = new RestTemplate()

    @Autowired
    UserRepo userRepo

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    PasswordResetTokenRepo passwordResetTokenRepo

    @Autowired
    UserAuthService userAuthService

    def setup() {
        greenMail.start()

        rootSkillsService = createService("rootUser", 'aaaaaaaa')
        if (!rootSkillsService.isRoot()) {
            rootSkillsService.grantRoot()
        }

        rootSkillsService.getWsHelper().rootPost("/saveEmailSettings", [
                "host"       : "localhost",
                "port"       : ServerSetupTest.SMTP.port,
                "protocol"   : "smtp",
                "authEnabled": false,
                "tlsEnabled" : false,
                "publicUrl"  : "http://localhost:${localPort}/".toString(),
                "fromEmail"  : "resetspec@skilltreetests"
        ])
        boolean isPki = System.getenv("SPRING_PROFILES_ACTIVE") == 'pki'
        template.interceptors.add(new RestTemplateWrapper.StatefulRestTemplateInterceptor(template.requestFactory, isPki))
        template.getForEntity("http://localhost:${localPort}/app/users/validExistingDashboardUserId/randomuser@skills.org", String.class)
    }

    def cleanup(){
        greenMail.stop()
    }

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "password reset request sends email"() {
        SkillsService aUser = createService("randomuser@skills.org", "somepassword",)

        when:
        //post request with an unauthenticated client to ensure that the url is publicly available
        HttpHeaders headers = new HttpHeaders()
        headers.setContentType(MediaType.MULTIPART_FORM_DATA)
        MultiValueMap body = new LinkedMultiValueMap<>()
        body.add("userId", "randomuser@skills.org")
        HttpEntity entity = new HttpEntity(body, headers)

        String url = "http://localhost:${localPort}/resetPassword"

        template.postForEntity(url, entity, String.class)
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def emails = EmailUtils.getEmails(greenMail)

        then:
        emails.size() == 1
        def msg =emails[0]
        msg.recipients[0].toString() == "randomuser@skills.org"
        msg.subj == "SkillTree Password Reset"
        msg.html.contains('href="http://localhost:' + localPort + '/reset-password#')
        msg.plainText.contains("http://localhost:${localPort}/reset-password#")
        msg.fromEmail[0] == "resetspec@skilltreetests"
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'malformed email authentication submissions do not log or echo the request body with MVC tracing enabled'() {
        LoggerHelper logs = new LoggerHelper(EmailAuthRequestExceptionResolver)
        LoggerHelper mvcLogs = new LoggerHelper(ExceptionHandlerExceptionResolver)
        Logger mvcLogger = LoggerFactory.getLogger(ExceptionHandlerExceptionResolver) as Logger
        Level previousLevel = mvcLogger.level
        mvcLogger.level = Level.TRACE
        String fixture = 'privateEmailAuthFixture'
        HttpHeaders headers = new HttpHeaders()
        headers.contentType = MediaType.APPLICATION_JSON
        HttpEntity<String> request = new HttpEntity<>(fixture, headers)

        when:
        template.postForEntity("http://localhost:${localPort}/${endpoint}", request, String)

        then:
        HttpClientErrorException rejected = thrown()
        rejected.statusCode == HttpStatus.BAD_REQUEST
        rejected.responseBodyAsString.contains('Invalid request body')
        !rejected.responseBodyAsString.contains(fixture)
        logs.logEvents*.formattedMessage.any { it.contains('Invalid email authentication request body') }
        (logs.logEvents + mvcLogs.logEvents).every { !it.formattedMessage.contains(fixture) && !it.throwableProxy }

        cleanup:
        mvcLogger.level = previousLevel
        mvcLogs.stop()
        logs.stop()

        where:
        endpoint << ['performPasswordReset', 'verifyEmail']
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "password reset request does not disclose whether the user exists"() {
        createService("existing@skills.org", "somepassword")

        when:
        def missingResult = rootSkillsService.requestPasswordReset("missing@skills.org")
        def existingResult = rootSkillsService.requestPasswordReset("existing@skills.org")

        then:
        missingResult.success
        existingResult == missingResult
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        greenMail.getReceivedMessages().length == 1
        EmailUtils.getEmail(greenMail).recipients == ["existing@skills.org"]
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "password reset request for a passwordless legacy OAuth account returns generic success without issuing a token"() {
        User user = userRepo.save(new User(userId: getRandomUsers(1).first(), password: storedPassword))

        when:
        Map missingResult = rootSkillsService.requestPasswordReset("missing@skills.org")
        Map legacyResult = rootSkillsService.requestPasswordReset(user.userId)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        missingResult.success
        legacyResult == missingResult
        greenMail.getReceivedMessages().length == 0
        passwordResetTokenRepo.findByUserIdAndType(user.userId, PasswordManagementService.RESET_PW_TOKEN_TYPE) == null

        where:
        storedPassword << [null, '', '   ']
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "pre-upgrade reset token cannot set a password for a passwordless legacy OAuth account"() {
        User user = userRepo.save(new User(userId: getRandomUsers(1).first(), password: storedPassword))
        UserToken oldToken = passwordResetTokenRepo.save(new UserToken(
                user: user,
                token: UUID.randomUUID().toString(),
                type: PasswordManagementService.RESET_PW_TOKEN_TYPE,
                expires: Date.from(Instant.now().plus(Duration.ofHours(1))),
        ))
        HttpHeaders headers = new HttpHeaders()
        headers.contentType = MediaType.APPLICATION_JSON
        HttpEntity<Map> request = new HttpEntity<>([userId: user.userId, password: 'newpassword', resetToken: oldToken.token], headers)

        when:
        template.postForEntity("http://localhost:${localPort}/performPasswordReset", request, String.class)

        then:
        HttpClientErrorException e = thrown()
        e.statusCode == HttpStatus.BAD_REQUEST
        e.responseBodyAsString.contains('Supplied reset token is not for the specified user')
        userRepo.findByUserId(user.userId).password == storedPassword

        where:
        storedPassword << [null, '', '   ']
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def 'completing a password reset preserves the current sign-in'() {
        String email = getRandomUsers(1, false).first().concat('@skills.org')
        createService(email, 'original-password')
        UserToken resetToken = passwordResetTokenRepo.save(new UserToken(
                user: userRepo.findByUserId(email),
                token: UUID.randomUUID().toString(),
                type: PasswordManagementService.RESET_PW_TOKEN_TYPE,
                expires: Date.from(Instant.now().plus(Duration.ofHours(1))),
        ))
        skillsService.wsHelper.restTemplateWrapper.authenticationToken = null // Check the browser session without an auth header.
        String caller = skillsService.getCurrentUser().userId

        when:
        Map response = skillsService.wsHelper.rawPost('performPasswordReset',
                [userId: email, password: 'changed-password', resetToken: resetToken.token])

        then:
        response.success
        skillsService.getCurrentUser().userId == caller
        createService(email, 'changed-password').getCurrentUser().userId == email
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'password reset preserves user tags and a stale profile cannot restore the old password'() {
        String email = getRandomUsers(1, false).first().concat('@skills.org')
        SkillsService original = createService(email, 'original-password')
        UserAttrs attrs = userAttrsRepo.findByUserIdIgnoreCase(email)
        attrs.userTagsLastUpdated = new Date() - 30
        userAttrsRepo.save(attrs)
        userTagRepo.save(new UserTag(userId: email, key: 'existingTag', value: 'keep'))
        UserInfo profileBeforeReset = userAuthService.loadByUserId(email)
        UserToken token = passwordResetTokenRepo.save(new UserToken(user: userRepo.findByUserId(email),
                token: UUID.randomUUID().toString(), type: PasswordManagementService.RESET_PW_TOKEN_TYPE, expires: new Date() + 1))

        when:
        Map result = original.wsHelper.rawPost('performPasswordReset',
                [userId: email, password: 'changed-password', resetToken: token.token])

        then:
        result.success
        userTagRepo.findAllByUserId(email)*.value == ['keep']

        when:
        profileBeforeReset.firstName = 'Updated'
        userAuthService.createOrUpdateUser(profileBeforeReset, false)

        then:
        createService(email, 'changed-password').getCurrentUser().first == 'Updated'
        login(email, 'original-password').statusCode == HttpStatus.UNAUTHORIZED
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'signup and password reset treat letter I consistently in a Turkish JVM'() {
        Locale originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag('tr-TR'))
        String email = getRandomUsers(1, false).first().concat('+istanbul@skills.org')
        String signupAddress = email.toUpperCase(Locale.ROOT)

        when:
        ResponseEntity<String> signup = createAccount(signupAddress, 'Local', 'Learner', 'original-password')
        Map request = rootSkillsService.requestPasswordReset(signupAddress)

        then:
        signup.statusCode == HttpStatus.OK
        request.success
        WaitFor.wait { greenMail.receivedMessages.length == 1 }

        when:
        EmailUtils.EmailRes message = EmailUtils.getEmail(greenMail)
        UserToken token = passwordResetTokenRepo.findByUserIdAndType(email, PasswordManagementService.RESET_PW_TOKEN_TYPE)
        Map result = rootSkillsService.wsHelper.rawPost('performPasswordReset',
                [userId: signupAddress, password: 'changed-password', resetToken: token.token])

        then:
        message.recipients == [signupAddress]
        result.success
        login(signupAddress, 'changed-password').statusCode == HttpStatus.OK

        cleanup:
        Locale.setDefault(originalLocale)
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "account creation without email verification does not disclose whether an account exists"() {
        String existingEmail = 'existing@skills.org'
        createService(existingEmail, 'original-password', 'Original', 'User')
        String originalPassword = userRepo.findByUserId(existingEmail).password
        def originalAttrs = userAttrsRepo.findByUserIdIgnoreCase(existingEmail)

        when:
        ResponseEntity<String> newResponse = createAccount('new@skills.org', 'New', 'User', 'new-password')
        ResponseEntity<String> existingResponse = createAccount(existingEmail.toUpperCase(), 'Changed', 'Name', 'changed-password')

        then:
        newResponse.statusCode == HttpStatus.OK
        existingResponse.statusCode == HttpStatus.OK
        newResponse.body == existingResponse.body
        newResponse.headers.getFirst(HttpHeaders.LOCATION) == existingResponse.headers.getFirst(HttpHeaders.LOCATION)
        !newResponse.headers.getFirst(RestTemplateWrapper.AUTH_HEADER)
        !existingResponse.headers.getFirst(RestTemplateWrapper.AUTH_HEADER)
        userRepo.findByUserId(existingEmail).password == originalPassword
        userAttrsRepo.findByUserIdIgnoreCase(existingEmail).firstName == originalAttrs.firstName
        userAttrsRepo.findByUserIdIgnoreCase(existingEmail).lastName == originalAttrs.lastName

        and:
        login('new@skills.org', 'new-password').statusCode == HttpStatus.OK
        login(existingEmail, 'changed-password').statusCode == HttpStatus.UNAUTHORIZED
        login(existingEmail, 'original-password').statusCode == HttpStatus.OK
    }

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "when configured headers and footer is included in the password reset email"() {
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.saveEmailHeaderAndFooterSettings(
                '<p>Header attention {{ community.descriptor }} Members</p>',
                '<p>Footer attention {{ community.descriptor }} Members</p>',
                'Plain Text Header Attention {{ community.descriptor }} Members',
                'Plain Text Footer Attention {{ community.descriptor }} Members')

        SkillsService aUser = createService("randomuser@skills.org", "somepassword",)

        when:
        //post request with an unauthenticated client to ensure that the url is publicly available
        HttpHeaders headers = new HttpHeaders()
        headers.setContentType(MediaType.MULTIPART_FORM_DATA)
        MultiValueMap body = new LinkedMultiValueMap<>()
        body.add("userId", "randomuser@skills.org")
        HttpEntity entity = new HttpEntity(body, headers)

        String url = "http://localhost:${localPort}/resetPassword"

        template.postForEntity(url, entity, String.class)
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def emailRes = EmailUtils.getEmail(greenMail)

        then:
        emailRes.subj == "SkillTree Password Reset"
        emailRes.recipients == [aUser.userName]

        emailRes.plainText.startsWith("Plain Text Header Attention All Dragons Members")
        emailRes.plainText.endsWith("Plain Text Footer Attention All Dragons Members")

        emailRes.html.contains("<body>\r\n<p>Header attention All Dragons Members</p>\r\n<p>Hi Skills Test,</p>")
        emailRes.html.contains("<p>Footer attention All Dragons Members</p>\r\n</body>")
    }

    private ResponseEntity<String> createAccount(String email, String firstName, String lastName, String password) {
        RestTemplate restTemplate = new RestTemplate()
        restTemplate.errorHandler = new NoOpResponseErrorHandler()
        HttpHeaders headers = csrfHeaders(restTemplate)
        restTemplate.exchange(
                "http://localhost:${localPort}/createAccount".toString(),
                HttpMethod.PUT,
                new HttpEntity<>([email: email, firstName: firstName, lastName: lastName, password: password], headers),
                String)
    }

    private ResponseEntity<String> login(String username, String password) {
        RestTemplate restTemplate = new RestTemplate()
        restTemplate.errorHandler = new NoOpResponseErrorHandler()
        HttpHeaders headers = csrfHeaders(restTemplate)
        headers.contentType = MediaType.APPLICATION_FORM_URLENCODED
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>()
        form.add('username', username)
        form.add('password', password)
        restTemplate.postForEntity(
                "http://localhost:${localPort}/performLogin".toString(),
                new HttpEntity<>(form, headers),
                String)
    }

    private HttpHeaders csrfHeaders(RestTemplate restTemplate) {
        ResponseEntity<String> response = restTemplate.getForEntity("http://localhost:${localPort}/app/userInfo".toString(), String)
        String cookie = response.headers.get(HttpHeaders.SET_COOKIE)?.find { it.startsWith('XSRF-TOKEN=') }
        assert cookie
        String token = cookie.split(';')[0].substring('XSRF-TOKEN='.length())
        assert token
        HttpHeaders headers = new HttpHeaders()
        headers.set(HttpHeaders.COOKIE, "XSRF-TOKEN=${token}")
        headers.set('X-XSRF-TOKEN', token)
        return headers
    }


    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "reset password with token from email"() {
        SkillsService aUser = createService("randomuser@skills.org", "somepassword")
        //post request with an unauthenticated client to ensure that the url is publicly available
        HttpHeaders headers = new HttpHeaders()
        headers.setContentType(MediaType.MULTIPART_FORM_DATA)
        MultiValueMap body = new LinkedMultiValueMap<>()
        body.add("userId", "randomuser@skills.org")
        HttpEntity entity = new HttpEntity(body, headers)
        String url = "http://localhost:${localPort}/resetPassword"
        template.postForEntity(url, entity, String.class)

        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def email = EmailUtils.getEmail(greenMail, 0)
        def match = email.html =~ /href=".*\/reset-password#([^"]+)"/
        String token = match[0][1]

        when:

        url = "http://localhost:${localPort}/performPasswordReset"
        def reset = ["userId": "randomuser@skills.org", "password": "newpassword", "resetToken": token]
        headers = new HttpHeaders()
        headers.setContentType(MediaType.APPLICATION_JSON)
        entity = new HttpEntity(reset, headers)
        template.postForEntity(url, entity, String.class)
        //we expect this to fail as it is using the old password
        createService("randomuser@skills.org", "somepassword")

        then:
        AssertionError e = thrown(AssertionError)
        e.message.contains("401 UNAUTHORIZED")
        //we expect this to succeed as it uses the password specified in the reset
        createService("randomuser@skills.org", "newpassword")
    }

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "reset password with invalid token fails"() {
        SkillsService aUser = createService("randomuser@skills.org", "somepassword")
        //post request with an unauthenticated client to ensure that the url is publicly available
        HttpHeaders headers = new HttpHeaders()
        headers.setContentType(MediaType.MULTIPART_FORM_DATA)
        MultiValueMap body = new LinkedMultiValueMap<>()
        body.add("userId", "randomuser@skills.org")
        HttpEntity entity = new HttpEntity(body, headers)
        String url = "http://localhost:${localPort}/resetPassword"
        template.postForEntity(url, entity, String.class)

        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def email = EmailUtils.getEmail(greenMail, 0)
        String token = "fake"

        when:

        url = "http://localhost:${localPort}/performPasswordReset"
        def reset = ["userId": "randomuser@skills.org", "password": "newpassword", "resetToken": token]
        headers = new HttpHeaders()
        headers.setContentType(MediaType.APPLICATION_JSON)
        entity = new HttpEntity(reset, headers)
        template.postForEntity(url, entity, String.class)

        then:
        thrown(HttpClientErrorException)
    }

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "reset with expired token fails"(){
        rootSkillsService.addOrUpdateGlobalSetting("password_reset_token_expiration",
                ["setting": "password_reset_token_expiration", "value": "PT0.001S"])

        SkillsService aUser = createService("randomuser@skills.org", "somepassword")
        //post request with an unauthenticated client to ensure that the url is publicly available
        HttpHeaders headers = new HttpHeaders()
        headers.setContentType(MediaType.MULTIPART_FORM_DATA)
        MultiValueMap body = new LinkedMultiValueMap<>()
        body.add("userId", "randomuser@skills.org")
        HttpEntity entity = new HttpEntity(body, headers)
        String url = "http://localhost:${localPort}/resetPassword"
        template.postForEntity(url, entity, String.class)

        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def email = EmailUtils.getEmail(greenMail, 0)
        def match = email.html =~ /href=".*\/reset-password#([^"]+)"/
        String token = match[0][1]
        Thread.currentThread().sleep(500) //wait for token to become invalid

        when:
        url = "http://localhost:${localPort}/performPasswordReset"
        def reset = ["userId": "randomuser@skills.org", "password": "newpassword", "resetToken": token]
        headers = new HttpHeaders()
        headers.setContentType(MediaType.APPLICATION_JSON)
        entity = new HttpEntity(reset, headers)
        template.postForEntity(url, entity, String.class)

        then:
        thrown(HttpClientErrorException)
    }

}
