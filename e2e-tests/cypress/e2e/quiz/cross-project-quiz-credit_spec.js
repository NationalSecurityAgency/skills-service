/*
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

import { createCrossProjectContext } from '../../support/cross-project-fixtures';

describe('Cross-project quiz credit', () => {
    beforeEach(createCrossProjectContext);

    it('can earn points and retake a quiz for a cross-project skill with daily expiration', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1);
        cy.createQuizQuestionDef(1, 2);
        cy.createQuizQuestionDef(1, 3);

        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { selfReportingType: 'Quiz', quizId: 'quiz1',  pointIncrement: '150', numPerformToCompletion: 1 });
        cy.request('POST', '/admin/projects/proj2/skills/skill3/expiration', { expirationType: 'DAILY', every: 7 })

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1');
        cy.get('[data-cy="skillLink-proj2-skill3"]').click()
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.get('[data-cy="takeQuizBtn"]').contains('Take Quiz')
        cy.get('[data-cy="takeQuizBtn"]').click();

        cy.get('[data-cy="title"]').contains('Quiz')
        cy.get('[data-cy="quizSplashScreen"]').contains('You will earn 150 points for Very Great Skill 3 skill by passing this quiz')

        cy.get('[data-cy="quizSplashScreen"] [data-cy="quizInfoCard"] [data-cy="numQuestions"]').should('have.text', '3')
        cy.get('[data-cy="quizSplashScreen"] [data-cy="quizInfoCard"] [data-cy="numAttempts"]').should('have.text', '0 / Unlimited')

        cy.get('[data-cy="quizSplashScreen"] [data-cy="quizDescription"]').contains('What a cool quiz #1! Thank you for taking it!')

        cy.get('[data-cy="cancelQuizAttempt"]').should('be.enabled')
        cy.get('[data-cy="startQuizAttempt"]').should('be.enabled')

        cy.get('[data-cy="startQuizAttempt"]').click()

        cy.get('[data-cy="question_1"] [data-cy="answer_1"]').click()
        cy.get('[data-cy="question_2"] [data-cy="answer_2"]').click()
        cy.get('[data-cy="question_3"] [data-cy="answer_3"]').click()

        cy.get('[data-cy="completeQuizBtn"]').should('be.enabled')
        cy.get('[data-cy="completeQuizBtn"]').click()

        cy.get('[data-cy="quizCompletion"]').contains('Congrats!! You just earned 150 points for Very Great Skill 3 skill by passing the quiz.')

        cy.get('[data-cy="numAttemptsInfoCard"]').should('not.exist')

        cy.get('[data-cy="quizCompletion"] [data-cy="closeQuizBtn"]').click()
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')
        cy.get('[data-cy="overallPointsEarnedCard"] [data-cy="mediaInfoCardTitle"]').contains('150')
        cy.get('[data-cy="skillCompletedCheck-skill3"]')
        cy.get('[data-cy="achievementDate"]')

        // refresh and validate
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1/crossProject/proj2/skill3');
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.get('[data-cy="overallPointsEarnedCard"] [data-cy="mediaInfoCardTitle"]').contains('150')
        cy.get('[data-cy="skillCompletedCheck-skill3"]')
        cy.get('[data-cy="achievementDate"]')

        cy.get('[data-cy="quizAlert"]').contains('can be retained by completing the Quiz again')
        cy.get('[data-cy="takeQuizBtn"]').click()
        cy.get('[data-cy="startQuizAttempt"]').should('be.enabled').click()
        cy.get('[data-cy="quizRunQuestions"]').should('be.visible')
    })

    it('Quiz attempt history is displayed for cross-project skill from another project', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1);

        cy.runQuizForTheCurrentUser(1, [{selectedIndex: [1]}])

        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { selfReportingType: 'Quiz', quizId: 'quiz1',  pointIncrement: '150', numPerformToCompletion: 1 });

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1');
        cy.get('[data-cy="skillLink-proj2-skill3"]').click()
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.get('[data-cy="approvalHistoryTimeline"]').contains('Failed')
    })

    it('can view quiz results for cross-project skill from another project', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1);

        cy.runQuizForTheCurrentUser(1, [{selectedIndex: [0]}])

        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { selfReportingType: 'Quiz', quizId: 'quiz1',  pointIncrement: '150', numPerformToCompletion: 1 });

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1');;
        cy.get('[data-cy="skillLink-proj2-skill3"]').click()
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.get('[data-cy="quizCompletedMsg"]').contains('You have passed')
        cy.get('[data-cy="viewQuizAttemptInfo"]').click()
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answerDisplay-0"] [data-cy="selectCorrectAnswer"]')
    })

    it('skills-client: Ability to claim points by completing a quiz for cross-project skill from another project', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1);
        cy.createQuizQuestionDef(1, 2);
        cy.createQuizQuestionDef(1, 3);

        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { selfReportingType: 'Quiz', quizId: 'quiz1',  pointIncrement: '150', numPerformToCompletion: 1 });

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1');
        cy.wrapIframe().find('[data-cy="skillLink-proj2-skill3"]').click()
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.wrapIframe().find('[data-cy="takeQuizBtn"]').contains('Take Quiz')
        cy.wrapIframe().find('[data-cy="takeQuizBtn"]').click();

        cy.wrapIframe().find('[data-cy="title"]').contains('Quiz')
        cy.wrapIframe().find('[data-cy="quizSplashScreen"]').contains('You will earn 150 points for Very Great Skill 3 skill by passing this quiz')

        cy.wrapIframe().find('[data-cy="quizSplashScreen"] [data-cy="quizInfoCard"] [data-cy="numQuestions"]').should('have.text', '3')
        cy.wrapIframe().find('[data-cy="quizSplashScreen"] [data-cy="quizInfoCard"] [data-cy="numAttempts"]').should('have.text', '0 / Unlimited')

        cy.wrapIframe().find('[data-cy="quizSplashScreen"] [data-cy="quizDescription"]').contains('What a cool quiz #1! Thank you for taking it!')

        cy.wrapIframe().find('[data-cy="cancelQuizAttempt"]').should('be.enabled')
        cy.wrapIframe().find('[data-cy="startQuizAttempt"]').should('be.enabled')

        cy.wrapIframe().find('[data-cy="startQuizAttempt"]').click()

        cy.wrapIframe().find('[data-cy="question_1"] [data-cy="answer_1"]').click()
        cy.wrapIframe().find('[data-cy="question_2"] [data-cy="answer_2"]').click()
        cy.wrapIframe().find('[data-cy="question_3"] [data-cy="answer_3"]').click()

        cy.wrapIframe().find('[data-cy="completeQuizBtn"]').should('be.enabled')
        cy.wrapIframe().find('[data-cy="completeQuizBtn"]').click()

        cy.wrapIframe().find('[data-cy="quizCompletion"]').contains('Congrats!! You just earned 150 points for Very Great Skill 3 skill by passing the quiz.')

        cy.wrapIframe().find('[data-cy="numAttemptsInfoCard"]').should('not.exist')

        cy.wrapIframe().find('[data-cy="quizCompletion"] [data-cy="closeQuizBtn"]').click()
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')
        cy.wrapIframe().find('[data-cy="overallPointsEarnedCard"] [data-cy="mediaInfoCardTitle"]').contains('150')
        cy.wrapIframe().find('[data-cy="skillCompletedCheck-skill3"]')
        cy.wrapIframe().find('[data-cy="achievementDate"]')

        // refresh and validate
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1%2FcrossProject%2Fproj2%2Fskill3');
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.wrapIframe().find('[data-cy="overallPointsEarnedCard"] [data-cy="mediaInfoCardTitle"]').contains('150')
        cy.wrapIframe().find('[data-cy="skillCompletedCheck-skill3"]')
        cy.wrapIframe().find('[data-cy="achievementDate"]')
    })

    it('plays hosted quiz question video and captions in a bearer-token embed', () => {
        const captionText = 'Hosted quiz question caption'
        cy.createQuizDef(1)
        cy.createQuizQuestionDef(1, 1, null, {
            file: 'create-quiz.mp4',
            captions: `WEBVTT\n\n00:00:00.100 --> 00:00:02.000\n${captionText}`,
        })
        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { selfReportingType: 'Quiz', quizId: 'quiz1', numPerformToCompletion: 1 })
        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)
        cy.addToMyProjects(1)
        cy.addToMyProjects(2)

        // Keep the dashboard session for token issuance; media requests must authenticate with the token alone.
        cy.intercept('GET', '/api/download/*', (request) => {
            delete request.headers.cookie
        }).as('quizVideo')
        cy.intercept('GET', '/api/quiz-definitions/quiz1/questions/*/videoCaptions', (request) => {
            delete request.headers.cookie
        }).as('quizCaptions')

        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1')
        cy.wrapIframe().find('[data-cy="skillLink-proj2-skill3"]').click()
        cy.wrapIframe().find('[data-cy="takeQuizBtn"]').click()
        cy.wrapIframe().find('[data-cy="startQuizAttempt"]').click()

        cy.wait(['@quizVideo', '@quizCaptions']).should((mediaRequests) => {
            mediaRequests.forEach(({ request, response }) => {
                expect(request.headers.authorization).to.match(/^Bearer .+/)
                expect(request.headers).not.to.have.property('cookie')
                expect(response.statusCode).to.equal(200)
            })
        })

        const player = '[data-cy="question_1"] [data-cy="videoPlayer"]'
        cy.wrapIframe().find(`${player} .vjs-subs-caps-button > button`).should('be.visible').click()
        cy.wrapIframe().find(`${player} .vjs-subs-caps-button .vjs-menu-item`).contains('English').click()
        cy.wrapIframe().find(`${player} .video-js`).should(($player) => {
            const captions = Array.from($player[0].player.textTracks()).find((track) => track.kind === 'captions')
            expect(captions.mode).to.equal('showing')
            expect(Array.from(captions.cues ?? [], (cue) => cue.text)).to.include(captionText)
        })
        cy.wrapIframe().find(`${player} [title="Play Video"]`).click()
        cy.wrapIframe().find(`${player} video`).should(($video) => {
            expect($video[0].currentTime, 'video playback advances').to.be.greaterThan(0.25)
        })
    })

    it('skills-client: Quiz attempt history is displayed for cross-project skill from another project', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1);

        cy.runQuizForTheCurrentUser(1, [{selectedIndex: [1]}])

        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { selfReportingType: 'Quiz', quizId: 'quiz1',  pointIncrement: '150', numPerformToCompletion: 1 });

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1');
        cy.wrapIframe().find('[data-cy="skillLink-proj2-skill3"]').click()
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.wrapIframe().find('[data-cy="approvalHistoryTimeline"]').contains('Failed')
    })

    it('skills-client: can view quiz results for cross-project skill from another project', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1);

        cy.runQuizForTheCurrentUser(1, [{selectedIndex: [0]}])

        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { selfReportingType: 'Quiz', quizId: 'quiz1',  pointIncrement: '150', numPerformToCompletion: 1 });

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1');
        cy.wrapIframe().find('[data-cy="skillLink-proj2-skill3"]').click()
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.wrapIframe().find('[data-cy="quizCompletedMsg"]').contains('You have passed')
        cy.wrapIframe().find('[data-cy="viewQuizAttemptInfo"]').click()
        cy.wrapIframe().find('[data-cy="questionDisplayCard-1"] [data-cy="answerDisplay-0"] [data-cy="selectCorrectAnswer"]')
    })
});
