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

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetupTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.util.LinkedMultiValueMap
import org.springframework.util.MultiValueMap
import org.springframework.web.client.NoOpResponseErrorHandler
import org.springframework.web.client.RestTemplate
import skills.SpringBootApp
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.intTests.utils.*
import skills.notify.EmailNotifier
import skills.services.PasswordManagementService
import skills.storage.model.UserAttrs
import skills.storage.model.UserTag
import skills.storage.model.auth.PendingFormSignup
import skills.storage.model.auth.UserToken
import skills.storage.repos.PasswordResetTokenRepo
import skills.storage.repos.PendingFormSignupRepo
import skills.storage.repos.UserRepo
import skills.utils.LoggerHelper
import skills.utils.WaitFor
import spock.lang.IgnoreIf

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.regex.Matcher

@SpringBootTest(properties = ['skills.authorization.verifyEmailAddresses=true'],
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = SpringBootApp)
class EmailVerificationIT extends DefaultIntSpec {

    @Autowired
    UserAuthService userAuthService

    @Autowired
    PasswordEncoder passwordEncoder

    @Autowired
    PasswordResetTokenRepo tokenRepo

    @Autowired
    UserRepo userRepo

    @Autowired
    PendingFormSignupRepo pendingSignupRepo

    @Override
    def doSetup() {
        dataResetHelper.resetData()
        pendingSignupRepo.deleteAll()
    }

    def setup() {
        greenMail = new GreenMail(ServerSetupTest.SMTP)
        greenMail.start()

        List<String> sqlStatements = [
                "INSERT INTO public.settings (setting, value, type, project_id, setting_group, user_ref_id) VALUES ('email.host', 'localhost', 'Global', null, 'GLOBAL.EMAIL', null);",
                "INSERT INTO public.settings (setting, value, type, project_id, setting_group, user_ref_id) VALUES ('email.port', '${ServerSetupTest.SMTP.port}', 'Global', null, 'GLOBAL.EMAIL', null);",
                "INSERT INTO public.settings (setting, value, type, project_id, setting_group, user_ref_id) VALUES ('email.protocol', 'smtp', 'Global', null, 'GLOBAL.EMAIL', null);",
                "INSERT INTO public.settings (setting, value, type, project_id, setting_group, user_ref_id) VALUES ('email.auth', 'false', 'Global', null, 'GLOBAL.EMAIL', null);",
                "INSERT INTO public.settings (setting, value, type, project_id, setting_group, user_ref_id) VALUES ('email.tls.enable', 'false', 'Global', null, 'GLOBAL.EMAIL', null);",
                "INSERT INTO public.settings (setting, value, type, project_id, setting_group, user_ref_id) VALUES ('email.fromEmail', 'resetspec@skilltreetests', 'Global', null, 'GLOBAL.EMAIL', null);",
                "INSERT INTO public.settings (setting, value, type, project_id, setting_group, user_ref_id) VALUES ('email.publicUrl', 'http://localhost:${localPort}/', 'Global', null, 'GLOBAL.EMAIL', null);",
        ]

        sqlStatements.each {
            jdbcTemplate.execute(it)
        }
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "verify email address is sent"() {
        LoggerHelper logs = new LoggerHelper(EmailNotifier)
        skillsServiceFactory.createService(
                "first@user.org",
                'aaaaaaaa',
                "Skills",
                "Test",
                "http://localhost:${localPort}".toString())

        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        when:
        def emailRes = EmailUtils.getEmail(greenMail)
        then:
        greenMail.getReceivedMessages().length == 1
        emailRes.recipients == ["first@user.org"]
        emailRes.subj == "Please verify your email address"
        emailRes.html.contains('Finish creating my account')
        emailRes.html.contains('The link will be valid for 2 hours.')
        emailRes.plainText.contains('confirm your email address and choose a password')
        !emailRes.html.contains('first@user.org')
        logs.logEvents*.formattedMessage.any { it.contains('Please verify your email address') }
        !logs.logEvents*.formattedMessage.any { it.contains(getSignupLink(emailRes)) }

        cleanup:
        logs.stop()
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "resend verification does not disclose whether the user exists"() {
        userAuthService.createUser(new UserInfo(username: 'existing@user.org', email: 'existing@user.org',
                password: passwordEncoder.encode('original-password'), emailVerified: true))
        RestTemplateWrapper client = new RestTemplateWrapper()

        when:
        ResponseEntity<String> existingResult = client.postForEntity("http://localhost:${localPort}/resendEmailVerification/existing@user.org", null, String)
        ResponseEntity<String> missingResult = client.postForEntity("http://localhost:${localPort}/resendEmailVerification/missing@user.org", null, String)

        then:
        existingResult.statusCode == HttpStatus.OK
        missingResult.statusCode == HttpStatus.OK
        missingResult.body == existingResult.body
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }
        EmailUtils.getEmail(greenMail).recipients == ['missing@user.org']
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def 'password reset requires a verified email when requesting and redeeming a reset token'() {
        String email = getRandomUsers(1).first()
        userAuthService.createUser(new UserInfo(username: email, email: email, emailVerified: false,
                password: passwordEncoder.encode('original-password')))
        RestTemplate client = new RestTemplate(errorHandler: new NoOpResponseErrorHandler())
        HttpHeaders formHeaders = csrfHeaders(client)
        formHeaders.contentType = MediaType.MULTIPART_FORM_DATA
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>()
        form.add('userId', email)
        HttpEntity<MultiValueMap<String, String>> resetRequest = new HttpEntity<>(form, formHeaders)
        String requestUrl = "http://localhost:${localPort}/resetPassword"
        String resetUrl = "http://localhost:${localPort}/performPasswordReset"
        String tokenType = PasswordManagementService.RESET_PW_TOKEN_TYPE

        when:
        ResponseEntity<String> unverified = client.postForEntity(requestUrl, resetRequest, String)

        then:
        unverified.statusCode == HttpStatus.OK
        tokenRepo.findByUserIdAndType(email, tokenType) == null

        when:
        UserAttrs attrs = userAttrsRepo.findByUserIdIgnoreCase(email)
        attrs.emailVerified = 'true'
        userAttrsRepo.save(attrs)
        ResponseEntity<String> verified = client.postForEntity(requestUrl, resetRequest, String)
        UserToken token = tokenRepo.findByUserIdAndType(email, tokenType)

        then:
        verified.statusCode == HttpStatus.OK
        verified.body == unverified.body
        token
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }

        when:
        attrs.emailVerified = 'false'
        userAttrsRepo.save(attrs)
        HttpEntity<Map> reset = new HttpEntity<>([userId: email, resetToken: token.token, password: 'updated-password'], csrfHeaders(client))

        then:
        client.postForEntity(resetUrl, reset, String).statusCode == HttpStatus.BAD_REQUEST

        when:
        attrs.emailVerified = 'true'
        userAttrsRepo.save(attrs)

        then:
        client.postForEntity(resetUrl, reset, String).statusCode == HttpStatus.OK
        login(email, 'updated-password').statusCode == HttpStatus.OK
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "account creation does not disclose whether an account exists"() {
        String existingEmail = 'existing@user.org'
        userAuthService.createUser(new UserInfo(username: existingEmail, email: existingEmail, firstName: 'Original', lastName: 'User',
                password: passwordEncoder.encode('original-password'), emailVerified: true))
        String originalPassword = userRepo.findByUserId(existingEmail).password
        def originalAttrs = userAttrsRepo.findByUserIdIgnoreCase(existingEmail)

        when:
        ResponseEntity<String> newResponse = createAccount('new@user.org', 'New', 'User', 'new-password')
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
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }
        EmailUtils.getEmail(greenMail).recipients == ['new@user.org']

        when:
        ResponseEntity<String> newUserLogin = login('new@user.org', 'new-password')
        ResponseEntity<String> existingUserLogin = login(existingEmail, 'changed-password')

        then:
        newUserLogin.statusCode == HttpStatus.UNAUTHORIZED
        existingUserLogin.statusCode == HttpStatus.UNAUTHORIZED
        login(existingEmail, 'original-password').statusCode == HttpStatus.OK
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def 'signup rejects a different login ID without revealing whether it exists'() {
        List<String> addresses = getRandomUsers(2, false)*.concat('@user.org')
        String email = addresses[0]
        String userId = addresses[1]
        String password = 'registration-password'

        when:
        ResponseEntity<String> missing = createAccount(email, 'New', 'User', password, userId)

        then:
        missing.statusCode == HttpStatus.BAD_REQUEST
        missing.body.contains('The user ID must match the signup email address')
        !userRepo.existsByUserIdIgnoreCase(userId)
        !userRepo.existsByUserIdIgnoreCase(email)
        !userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        UserInfo existing = userAuthService.createUser(new UserInfo(username: userId, email: userId,
                password: passwordEncoder.encode(password)))
        ResponseEntity<String> duplicate = createAccount(email, 'New', 'User', password, userId)

        then:
        duplicate.statusCode == missing.statusCode
        duplicate.body == missing.body
        userRepo.findByUserId(userId).password == existing.password
        notificationsRepo.count() == 0
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def 'signup rejects an invalid verification address'() {
        expect:
        createAccount(email, 'New', 'User', 'registration-password').statusCode == HttpStatus.BAD_REQUEST
        notificationsRepo.count() == 0

        where:
        email << [null, '', 'Name <user@example.org>', 'user@example.org, other@example.org']
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def 'only the password chosen at email confirmation can sign in'() {
        Locale originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag('tr-TR'))
        String email = getRandomUsers(1, false).first().concat('+istanbul@user.org')
        String signupAddress = email.toUpperCase(Locale.ROOT)
        String initialPassword = 'registration-password'
        String verifiedPassword = 'verified-password'

        when:
        ResponseEntity<String> signup = createAccount(signupAddress, 'New', 'User', initialPassword, email)

        then:
        signup.statusCode == HttpStatus.OK
        !userRepo.existsByUserIdIgnoreCase(email)
        !userAttrsRepo.findByUserIdIgnoreCase(email)
        login(email, initialPassword).statusCode == HttpStatus.UNAUTHORIZED
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }

        when:
        EmailUtils.EmailRes message = EmailUtils.getEmail(greenMail)
        String token = getTokenFromEmail(message)[1]
        PendingFormSignup pending = pendingSignupRepo.findById(email).orElseThrow()
        pending.lastSent = new Date(pending.lastSent.time - 120_000)
        pendingSignupRepo.save(pending)
        ResponseEntity<String> alternate = createAccount(email, null, null, null)

        then:
        message.recipients == [signupAddress]
        alternate.statusCode == HttpStatus.OK
        pendingSignupRepo.findById(email).orElseThrow().token == token
        pendingSignupRepo.findById(email).orElseThrow().recipient == signupAddress
        greenMail.receivedMessages.length == 1
        notificationsRepo.count() == 0

        when:
        RestTemplateWrapper anonymous = new RestTemplateWrapper()
        ResponseEntity<String> verified = anonymous.postForEntity("http://localhost:${localPort}/verifyEmail",
                [token: token, firstName: 'Verified', lastName: 'Learner', password: verifiedPassword], String)

        then:
        verified.statusCode == HttpStatus.OK
        login(email, initialPassword).statusCode == HttpStatus.UNAUTHORIZED
        !pendingSignupRepo.existsById(email)
        userAttrsRepo.findByUserIdIgnoreCase(email).email == signupAddress

        when:
        SkillsService learner = createService(email, verifiedPassword)

        then:
        learner.getCurrentUser().userId == email
        learner.getCurrentUser().first == 'Verified'
        login(signupAddress, verifiedPassword).statusCode == HttpStatus.OK

        when:
        Map project = SkillsFactory.createProject(1)
        Map skill = SkillsFactory.createSkill(1, 1, 1)
        skill.pointIncrement = 100
        learner.createProject(project)
        learner.createSubject(SkillsFactory.createSubject(1, 1))
        learner.createSkill(skill)
        Map event = learner.wsHelper.apiPut("/projects/${project.projectId}/skills/${skill.skillId}",
                [userId: signupAddress, timestamp: System.currentTimeMillis()])

        then:
        event.body.skillApplied
        learner.getSkillsSummaryForCurrentUser(project.projectId).points == 100

        cleanup:
        Locale.setDefault(originalLocale)
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def 'a progress lookup preserves learner tags and email verification'() {
        String email = getRandomUsers(1, false).first().concat('@user.org')
        String password = 'registration-password'
        userAuthService.createUser(new UserInfo(username: email, email: email, emailVerified: true,
                firstName: 'Verified', lastName: 'Learner', password: passwordEncoder.encode(password)))
        SkillsService learner = createService(email, password)
        Map project = SkillsFactory.createProject(1)
        learner.createProject(project)
        UserAttrs attrs = userAttrsRepo.findByUserIdIgnoreCase(email)
        attrs.userTagsLastUpdated = new Date() - 1
        userAttrsRepo.save(attrs)
        userTagRepo.save(new UserTag(userId: email, key: 'community', value: 'member'))

        when:
        Map summary = learner.getSkillsSummaryForCurrentUser(project.projectId)

        then:
        summary.projectId == project.projectId
        login(email, password).statusCode == HttpStatus.OK
        UserAttrs refreshed = userAttrsRepo.findByUserIdIgnoreCase(email)
        refreshed.userTagsLastUpdated == attrs.userTagsLastUpdated
        refreshed.emailVerified == 'true'
        userTagRepo.findAllByUserIdAndKey(email, 'community')*.value == ['member']
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'a legacy account with mismatched email cannot renew or redeem its verification token'() {
        List<String> addresses = getRandomUsers(2, false)*.concat('@user.org')
        String userId = addresses[0]
        String password = 'registration-password'
        userAuthService.createUser(new UserInfo(username: userId, email: addresses[1], password: passwordEncoder.encode(password)))
        UserToken pending = tokenRepo.save(new UserToken(user: userRepo.findByUserId(userId),
                token: UUID.randomUUID().toString(), type: 'verify-email',
                expires: new Date() + 1))
        RestTemplateWrapper anonymous = new RestTemplateWrapper()

        when:
        ResponseEntity<String> resent = anonymous.postForEntity(
                "http://localhost:${localPort}/resendEmailVerification/${userId}", null, String)
        ResponseEntity<String> verified = anonymous.postForEntity("http://localhost:${localPort}/verifyEmail",
                [email: userId, token: pending.token], String)

        then:
        resent.statusCode == HttpStatus.OK
        verified.statusCode == HttpStatus.BAD_REQUEST
        verified.body.contains('InvalidEmailVerificationToken')
        login(userId, password).statusCode == HttpStatus.UNAUTHORIZED
        userAttrsRepo.findByUserIdIgnoreCase(userId).emailVerified == 'false'
        tokenRepo.findByUserIdAndType(userId, pending.type).id == pending.id
        notificationsRepo.count() == 0
        !pendingSignupRepo.existsById(userId)
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'a matching legacy account completes signup with a fresh link and a new password'() {
        String email = getRandomUsers(1, false).first().concat('@user.org')
        String recipient = email.toUpperCase(Locale.ROOT)
        userAuthService.createUser(new UserInfo(username: email, email: recipient, password: passwordEncoder.encode('old-password')))
        UserAttrs attrs = userAttrsRepo.findByUserIdIgnoreCase(email)
        attrs.userTagsLastUpdated = new Date() - 30
        userAttrsRepo.save(attrs)
        userTagRepo.save(new UserTag(userId: email, key: 'legacyTag', value: 'keep'))
        UserToken oldLink = tokenRepo.save(new UserToken(user: userRepo.findByUserId(email),
                token: UUID.randomUUID().toString(), type: 'verify-email', expires: new Date() + 1))
        UserToken oldReset = tokenRepo.save(new UserToken(user: oldLink.user,
                token: UUID.randomUUID().toString(), type: PasswordManagementService.RESET_PW_TOKEN_TYPE, expires: new Date() + 1))
        RestTemplateWrapper client = new RestTemplateWrapper()
        Map<String, String> profile = [firstName: 'Verified', lastName: 'Learner', password: 'new-password']

        when:
        ResponseEntity<String> retired = client.postForEntity("http://localhost:${localPort}/verifyEmail", profile + [token: oldLink.token], String)
        ResponseEntity<String> resend = client.postForEntity("http://localhost:${localPort}/resendEmailVerification/${email}", null, String)

        then:
        retired.statusCode == HttpStatus.BAD_REQUEST
        resend.statusCode == HttpStatus.OK
        WaitFor.wait { greenMail.receivedMessages.length == 1 }
        EmailUtils.getEmail(greenMail).recipients == [recipient]

        when:
        String token = getTokenFromEmail(EmailUtils.getEmail(greenMail))[1]
        ResponseEntity<String> verified = client.postForEntity("http://localhost:${localPort}/verifyEmail", profile + [token: token], String)

        then:
        verified.statusCode == HttpStatus.OK
        login(email, 'old-password').statusCode == HttpStatus.UNAUTHORIZED
        login(email, 'new-password').statusCode == HttpStatus.OK
        userAttrsRepo.findByUserIdIgnoreCase(email).email == recipient
        userRepo.findByUserId(email).id == oldLink.user.id
        userTagRepo.findAllByUserId(email)*.value == ['keep']
        !tokenRepo.findByToken(oldReset.token)
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'a legacy signup link is invalid after the stored mailbox changes case'() {
        String email = getRandomUsers(1, false).first().concat('@user.org')
        userAuthService.createUser(new UserInfo(username: email, email: email, password: passwordEncoder.encode('old-password')))
        RestTemplateWrapper client = new RestTemplateWrapper()
        String resendUrl = "http://localhost:${localPort}/resendEmailVerification/${email}"
        assert client.postForEntity(resendUrl, null, String).statusCode == HttpStatus.OK
        WaitFor.wait { greenMail.receivedMessages.length == 1 }
        String originalToken = getTokenFromEmail(EmailUtils.getEmail(greenMail))[1]
        UserAttrs attrs = userAttrsRepo.findByUserIdIgnoreCase(email)
        attrs.email = email.toUpperCase(Locale.ROOT)
        userAttrsRepo.save(attrs)

        when:
        ResponseEntity<String> verification = client.postForEntity("http://localhost:${localPort}/verifyEmail",
                [firstName: 'Verified', lastName: 'Learner', password: 'new-password', token: originalToken], String)

        then:
        verification.statusCode == HttpStatus.BAD_REQUEST
        verification.body.contains('InvalidEmailVerificationToken')
        login(email, 'new-password').statusCode == HttpStatus.UNAUTHORIZED

        when:
        ResponseEntity<String> resend = client.postForEntity(resendUrl, null, String)

        then:
        resend.statusCode == HttpStatus.OK
        WaitFor.wait { greenMail.receivedMessages.length == 2 }
        pendingSignupRepo.findById(email).orElseThrow().recipient == attrs.email
        pendingSignupRepo.findById(email).orElseThrow().token != originalToken
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'a signup link for an address with URL delimiters survives resending and opens the activation page'() {
        String email = getRandomUsers(1, false).first().concat('#tag/path@user.org')
        assert createAccount(email, 'First', 'Learner', 'first-password').statusCode == HttpStatus.OK
        WaitFor.wait { greenMail.receivedMessages.length == 1 }
        EmailUtils.EmailRes initialMessage = EmailUtils.getEmail(greenMail)
        String token = getTokenFromEmail(initialMessage)[1]
        String signupLink = getSignupLink(initialMessage)

        when:
        ResponseEntity<String> duplicate = createAccount(email, 'Second', 'Learner', 'other-password')

        then:
        duplicate.statusCode == HttpStatus.OK
        pendingSignupRepo.findById(email).orElseThrow().token == token
        notificationsRepo.count() == 0
        initialMessage.recipients == [email]
        initialMessage.plainText.contains(signupLink)
        signupLink == "http://localhost:${localPort}/verify-email#${token}"

        when:
        PendingFormSignup pending = pendingSignupRepo.findById(email).orElseThrow()
        pending.lastSent = new Date(pending.lastSent.time - 120_000)
        pendingSignupRepo.save(pending)
        ResponseEntity<String> resend = createAccount(email, null, null, null)

        then:
        resend.statusCode == HttpStatus.OK
        WaitFor.wait { greenMail.receivedMessages.length == 2 }
        getSignupLink(EmailUtils.getEmail(greenMail, 1)) == signupLink
        !userRepo.existsByUserIdIgnoreCase(email)

        when:
        RestTemplateWrapper client = new RestTemplateWrapper()
        ResponseEntity<String> page = client.getForEntity(URI.create(signupLink), String)
        ResponseEntity<String> verified = client.postForEntity("http://localhost:${localPort}/verifyEmail",
                [token: token, firstName: 'Verified', lastName: 'Learner', password: 'verified-password'], String)

        then:
        page.statusCode == HttpStatus.OK
        verified.statusCode == HttpStatus.OK
        login(email, 'verified-password').statusCode == HttpStatus.OK
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "when configured headers and footer is included in the verify email"() {
        def createUser = { String userName ->
            return skillsServiceFactory.createService(
                    userName,
                    'aaaaaaaa',
                    "Skills",
                    "Test",
                    "http://localhost:${localPort}".toString())
        }
        SkillsService firstUser = createUser('first@user.org')
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def emailResOrig = EmailUtils.getEmail(greenMail)
        def (email, token) = getTokenFromEmail(emailResOrig)
        firstUser.verifyEmail(email, token, 'aaaaaaaa')

        firstUser = createUser('first@user.org')
        firstUser.grantRoot()
        firstUser.saveEmailHeaderAndFooterSettings(
                '<p>Header attention {{ community.descriptor }} Members</p>',
                '<p>Footer attention {{ community.descriptor }} Members</p>',
                'Plain Text Header Attention {{ community.descriptor }} Members',
                'Plain Text Footer Attention {{ community.descriptor }} Members')

        greenMail.purgeEmailFromAllMailboxes()

        SkillsService secondUser = createUser('second@user.org')
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        when:
        def emailRes = EmailUtils.getEmail(greenMail)
        then:
        greenMail.getReceivedMessages().length == 1
        emailRes.recipients == [secondUser.userName]
        emailRes.subj == "Please verify your email address"
        emailRes.html.contains('Finish creating my account')
        emailRes.plainText.contains('confirm your email address and choose a password')


        emailRes.plainText.startsWith("Plain Text Header Attention All Dragons Members")
        emailRes.plainText.endsWith("Plain Text Footer Attention All Dragons Members")

        emailRes.html.contains("<body>\r\n<p>Header attention All Dragons Members</p>\r\n<p>Hi,</p>")
        emailRes.html.contains("<p>Footer attention All Dragons Members</p>\r\n</body>")
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "verify user to get permission to call endpoints"() {
        def createSameUser = {
            return skillsServiceFactory.createService(
                    "first@user.org",
                    'aaaaaaaa',
                    "Skills",
                    "Test",
                    "http://localhost:${localPort}".toString())
        }
        SkillsService firstUser = createSameUser()
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def emailRes = EmailUtils.getEmail(greenMail)
        def (email, token) = getTokenFromEmail(emailRes)
        firstUser.verifyEmail(email, token, 'aaaaaaaa')

        SkillsService stillFirstUser = createSameUser()
        when:
        def projects = stillFirstUser.getProjects()
        def userInfo = stillFirstUser.getCurrentUser()
        then:
        projects == []
        userInfo.first == "Skills"
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "email verification token cannot be used twice"() {
        SkillsService user = skillsServiceFactory.createService(
                "first@user.org",
                'aaaaaaaa',
                "Skills",
                "Test",
                "http://localhost:${localPort}".toString())
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }
        def (email, token) = getTokenFromEmail(EmailUtils.getEmail(greenMail))

        when:
        user.verifyEmail(email, token, 'aaaaaaaa')
        def secondResult = user.wsHelper.rawPost('verifyEmail', [token: token, firstName: 'Skills', lastName: 'Test', password: 'another-password'],
                HttpStatus.BAD_REQUEST, false)

        then:
        secondResult.statusCode == HttpStatus.BAD_REQUEST
        secondResult.body.explanation == 'The supplied email verification token does not exist or is not for the specified user.'
        login(email, 'aaaaaaaa').statusCode == HttpStatus.OK
        login(email, 'another-password').statusCode == HttpStatus.UNAUTHORIZED
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'concurrent confirmation accepts only one password'() {
        String email = getRandomUsers(1, false).first().concat('@user.org')
        assert createAccount(email, 'New', 'Learner', 'ignored-password').statusCode == HttpStatus.OK
        WaitFor.wait { greenMail.receivedMessages.length == 1 }
        String token = getTokenFromEmail(EmailUtils.getEmail(greenMail))[1]
        CountDownLatch ready = new CountDownLatch(2)
        CountDownLatch start = new CountDownLatch(1)
        List<String> passwords = ['first-password', 'second-password']

        when:
        List<HttpStatus> results = Executors.newFixedThreadPool(2).withCloseable { executor ->
            List<Future<HttpStatus>> requests = passwords.collect { String password ->
                executor.submit({
                    RestTemplateWrapper client = new RestTemplateWrapper()
                    ready.countDown()
                    assert start.await(10, TimeUnit.SECONDS)
                    client.postForEntity("http://localhost:${localPort}/verifyEmail",
                            [token: token, firstName: 'Verified', lastName: 'Learner', password: password], String).statusCode
                } as Callable<HttpStatus>)
            }
            assert ready.await(10, TimeUnit.SECONDS)
            start.countDown()
            requests.collect { Future<HttpStatus> request -> request.get(20, TimeUnit.SECONDS) }
        }

        then:
        results.count(HttpStatus.OK) == 1
        results.count(HttpStatus.BAD_REQUEST) == 1
        login(email, passwords[results.indexOf(HttpStatus.OK)]).statusCode == HttpStatus.OK
        login(email, passwords[results.indexOf(HttpStatus.BAD_REQUEST)]).statusCode == HttpStatus.UNAUTHORIZED
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "expired email verification token can be replaced and the new token used"() {
        SkillsService user = skillsServiceFactory.createService(
                "first@user.org",
                'aaaaaaaa',
                "Skills",
                "Test",
                "http://localhost:${localPort}".toString())
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }
        def (email, expiredToken) = getTokenFromEmail(EmailUtils.getEmail(greenMail))
        PendingFormSignup storedToken = pendingSignupRepo.findById(email).orElseThrow()
        storedToken.expires = new Date() - 1
        pendingSignupRepo.save(storedToken)
        greenMail.purgeEmailFromAllMailboxes()

        when:
        def expiredResult = user.wsHelper.rawPost('verifyEmail', [email: email, token: expiredToken], HttpStatus.BAD_REQUEST, false)

        then:
        expiredResult.statusCode == HttpStatus.BAD_REQUEST
        expiredResult.body.errorCode == 'UserTokenExpired'
        expiredResult.body.explanation == 'Your email verification code has expired.'

        when:
        def resendResult = user.wsHelper.rawPost("resendEmailVerification/${email}", null)
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }
        def (resentEmail, replacementToken) = getTokenFromEmail(EmailUtils.getEmail(greenMail))
        def verifyResult = user.wsHelper.rawPost('verifyEmail', [email: resentEmail, token: replacementToken,
                firstName: 'Skills', lastName: 'Test', password: 'aaaaaaaa'])

        then:
        resendResult.success
        replacementToken != expiredToken
        verifyResult.success

        when:
        SkillsService verifiedUser = skillsServiceFactory.createService(
                "first@user.org",
                'aaaaaaaa',
                "Skills",
                "Test",
                "http://localhost:${localPort}".toString())

        then:
        verifiedUser.getProjects() == []
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "unverified user login does not disclose account state"() {
        userAuthService.createUser(new UserInfo(username: 'unverified@user.org', email: 'unverified@user.org',
                password: passwordEncoder.encode('aaaaaaaa')))

        when:
        ResponseEntity<String> unverifiedResponse = login('unverified@user.org', 'aaaaaaaa')
        ResponseEntity<String> invalidCredentialsResponse = login('unverified@user.org', 'wrong-password')
        ResponseEntity<String> missingUserResponse = login('missing@user.org', 'aaaaaaaa')

        then:
        unverifiedResponse.statusCode == HttpStatus.UNAUTHORIZED
        invalidCredentialsResponse.statusCode == HttpStatus.UNAUTHORIZED
        missingUserResponse.statusCode == HttpStatus.UNAUTHORIZED
        unverifiedResponse.body == invalidCredentialsResponse.body
        unverifiedResponse.body == missingUserResponse.body
        unverifiedResponse.headers.location == invalidCredentialsResponse.headers.location
        unverifiedResponse.headers.location == missingUserResponse.headers.location
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "now allowed to execute endpoints if user not verified"() {
        def createUser = { String userName ->
            return skillsServiceFactory.createService(
                    userName,
                    'aaaaaaaa',
                    "Skills",
                    "Test",
                    "http://localhost:${localPort}".toString())
        }
        SkillsService firstUser = createUser('user1@email.org')
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def emailRes = EmailUtils.getEmail(greenMail)
        def (email, token) = getTokenFromEmail(emailRes)
        firstUser.verifyEmail(email, token, 'aaaaaaaa')

        when:
        SkillsService authorizedUser = createUser('user1@email.org')
        SkillsService notAuthorizedUser = createUser('user2@email.org')

        def callAndValidateNotAuthorized = { Closure c ->
            try {
                c.call()
                return false
            } catch (SkillsClientException t) {
                return t.httpStatus == HttpStatus.UNAUTHORIZED
            }
        }

        then:
        authorizedUser.getProjects() == []
        callAndValidateNotAuthorized { notAuthorizedUser.getProjects() }

        authorizedUser.getQuizDefs() == []
        callAndValidateNotAuthorized { notAuthorizedUser.getQuizDefs() }
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "now allowed to verify with another users token"() {
        def createUser = { String userName ->
            return skillsServiceFactory.createService(
                    userName,
                    'aaaaaaaa',
                    "Skills",
                    "Test",
                    "http://localhost:${localPort}".toString())
        }
        SkillsService firstUser = createUser('user1@email.org')
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def emailRes1 = EmailUtils.getEmail(greenMail)
        def (email1, token1) = getTokenFromEmail(emailRes1)

        greenMail.purgeEmailFromAllMailboxes()
        SkillsService secondUser = createUser('user2@email.org')
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def emailRes2 = EmailUtils.getEmail(greenMail)
        def (email2, token2) = getTokenFromEmail(emailRes2)

        when:
        firstUser.verifyEmail(email2, token1, 'aaaaaaaa')

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("The supplied email verification token does not exist or is not for the specified user")
    }


    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "must provide a valid token"() {
        def createUser = { String userName ->
            return skillsServiceFactory.createService(
                    userName,
                    'aaaaaaaa',
                    "Skills",
                    "Test",
                    "http://localhost:${localPort}".toString())
        }
        SkillsService firstUser = createUser('user1@email.org')
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }
        def emailRes1 = EmailUtils.getEmail(greenMail)
        def (email1, token1) = getTokenFromEmail(emailRes1)

        when:
        firstUser.verifyEmail(email1, 'someFakeToken', 'aaaaaaaa')

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("The supplied email verification token does not exist or is not for the specified user")
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "validate token is supplied"() {
        def createUser = { String userName ->
            return skillsServiceFactory.createService(
                    userName,
                    'aaaaaaaa',
                    "Skills",
                    "Test",
                    "http://localhost:${localPort}".toString())
        }
        SkillsService firstUser = createUser('user1@email.org')
        when:
        firstUser.verifyEmail('email', null, 'aaaaaaaa')

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains('Email verification token was not provided')
    }


    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def 'opening the verification page or submitting without a password cannot activate the account'() {
        String email = getRandomUsers(1, false).first().concat('@user.org')
        String password = 'registration-password'
        assert createAccount(email, 'First', 'Learner', password).statusCode == HttpStatus.OK
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }
        String token = getTokenFromEmail(EmailUtils.getEmail(greenMail))[1]
        RestTemplateWrapper anonymous = new RestTemplateWrapper()

        when:
        ResponseEntity<String> page = anonymous.getForEntity(URI.create("http://localhost:${localPort}/verify-email#${token}"), String)
        ResponseEntity<String> incomplete = anonymous.postForEntity("http://localhost:${localPort}/verifyEmail",
                [token: token, firstName: 'First', lastName: 'Learner'], String)

        then:
        page.statusCode == HttpStatus.OK
        incomplete.statusCode == HttpStatus.BAD_REQUEST
        !userRepo.existsByUserIdIgnoreCase(email)
        pendingSignupRepo.existsById(email)
    }

    private static List<String> getTokenFromEmail(EmailUtils.EmailRes email) {
        return [email.recipients.first(), URI.create(getSignupLink(email)).fragment]
    }

    private static String getSignupLink(EmailUtils.EmailRes email) {
        Matcher href = email.html =~ /href="([^"]+\/verify-email#[^"\/]+)"/
        return href[0][1]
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

    private ResponseEntity<String> createAccount(String email, String firstName, String lastName, String password, String username = null) {
        RestTemplate restTemplate = new RestTemplate()
        restTemplate.errorHandler = new NoOpResponseErrorHandler()
        HttpHeaders headers = csrfHeaders(restTemplate)
        restTemplate.exchange(
                "http://localhost:${localPort}/createAccount".toString(),
                HttpMethod.PUT,
                 new HttpEntity<>([email: email, firstName: firstName, lastName: lastName, password: password, username: username], headers),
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
}
