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

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import skills.controller.result.model.UserInfoRes
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.RestTemplateWrapper
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.UserTag
import spock.lang.IgnoreIf

class UserTagSpecs extends DefaultIntSpec {

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "public signup ignores user tags with #valueType values"() {
        // Leave user attributes uninitialized so signup exercises the new-account path.
        String username = getRandomUsers(1, false).first()
        assert !userAttrsRepo.findByUserIdIgnoreCase(username)
        String password = 'registration-password'
        RestTemplateWrapper anonymousClient = new RestTemplateWrapper()

        when:
        ResponseEntity<String> response = anonymousClient.putForEntity("http://localhost:${localPort}/createAccount".toString(), [
                username          : username,
                usernameForDisplay: 'Signup Learner',
                email             : "${username}@skills.org".toString(),
                password          : password,
                firstName         : 'Signup',
                lastName          : 'Learner',
                nickname          : 'New Learner',
                userTags          : [signupTestTag: tagValue],
        ])
        List<UserTag> storedTags = userTagRepo.findAllByUserId(username)

        then:
        response.statusCode == HttpStatus.OK

        when:
        SkillsService learner = createService(username, password)
        Map currentUser = learner.getCurrentUser()

        then:
        currentUser.userId == username
        currentUser.userIdForDisplay == 'Signup Learner'
        currentUser.first == 'Signup'
        currentUser.last == 'Learner'
        currentUser.nickname == 'New Learner'
        storedTags.empty

        where:
        valueType | tagValue
        'scalar'  | 'sample'
        'list'    | ['sample', 'another sample']
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "first-root bootstrap ignores user tags with #valueType values"() {
        String username = getRandomUsers(1, false).first()
        assert !userAttrsRepo.findByUserIdIgnoreCase(username)
        assert skillsService.getPublicConfigs().needToBootstrap == true
        String baseUrl = "http://localhost:${localPort}".toString()
        RestTemplateWrapper bootstrapClient = new RestTemplateWrapper()

        when:
        ResponseEntity<String> response = bootstrapClient.putForEntity("${baseUrl}/createRootAccount".toString(), [
                username          : username,
                usernameForDisplay: 'Bootstrap Root',
                email             : "${username}@skills.org".toString(),
                password          : 'registration-password',
                firstName         : 'Bootstrap',
                lastName          : 'Root',
                nickname          : 'First Root',
                userTags          : [signupTestTag: tagValue],
        ])

        then:
        response.statusCode == HttpStatus.OK

        when: 'the bootstrap client uses its automatically authenticated session'
        ResponseEntity<UserInfoRes> userInfo = bootstrapClient.getForEntity("${baseUrl}/app/userInfo".toString(), UserInfoRes)
        ResponseEntity<Boolean> isRoot = bootstrapClient.getForEntity("${baseUrl}/root/isRoot".toString(), Boolean)

        then:
        userInfo.statusCode == HttpStatus.OK
        userInfo.body.userId == username
        userInfo.body.userIdForDisplay == 'Bootstrap Root'
        userInfo.body.first == 'Bootstrap'
        userInfo.body.last == 'Root'
        userInfo.body.nickname == 'First Root'
        isRoot.statusCode == HttpStatus.OK
        isRoot.body == true
        userTagRepo.findAllByUserId(username).empty

        where:
        valueType | tagValue
        'scalar'  | 'sample'
        'list'    | ['sample', 'another sample']
    }

    def "no user tags are disclosed when the display allowlist is empty for #participationType participation"() {
        String user = getRandomUsers(1, true).first()
        SkillsService learner = createService(user)

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1, 40)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        def tags = ['ABCDE']
        SkillsService rootUser = createRootSkillService()
        rootUser.saveUserTag(user, 'someTag', tags)
        if (participationType == 'visit') {
            learner.initializeProjectProgress(proj1.projectId)
        } else {
            skillsService.addSkill(proj1_skills[0], user)
        }

        when:
        List userTags = skillsService.getUserTags(proj1.projectId, user)

        then:
        userTags == []

        where:
        participationType << ['visit', 'skill event']
    }

}
