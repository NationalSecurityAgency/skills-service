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
import { authenticateIframeWithProjectSecret, useIframeParentFixture } from '../../support/iframe-tests';

describe('Cross-project self-reporting', () => {
    beforeEach(createCrossProjectContext);

    it('Ability to claim honor points for cross-project skill from another project', function () {
        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { numPerformToCompletion: 1, selfReportingType: 'HonorSystem'});

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1');
        cy.get('[data-cy="skillLink-proj2-skill3"]').click()
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')
        cy.get('[data-cy="crossProjAlert"]').should('not.exist')

        cy.get('[data-cy="claimPointsBtn"]').should('be.enabled')
        cy.get('[data-cy="claimPointsBtn"]').click()
        cy.get('[data-cy="selfReportAlert"]').contains('You just earned 100 points and completed the skill')
        cy.get('[data-cy="skillCompletedCheck-skill3"]')
        cy.get('[data-cy="achievementDate"]')

        // refresh and validate
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1/crossProject/proj2/skill3');
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')
        cy.get('[data-cy="claimPointsBtn"]').should('not.exist')
        cy.get('[data-cy="skillCompletedCheck-skill3"]')
        cy.get('[data-cy="achievementDate"]')
    })

    it('Requests approval for a linked skill without attachments in the dashboard', function () {
        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { numPerformToCompletion: 1, selfReportingType: 'Approval'});

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1');
        cy.get('[data-cy="skillLink-proj2-skill3"]').click()
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.get('[data-cy="requestApprovalBtn"]').should('be.enabled')
        cy.get('[data-cy="requestApprovalBtn"]').click()
        cy.get('[data-cy="selfReportSkillMsg"]')
            .should('contain.text', 'Attachment uploads are not available for cross-project approval requests.')
        cy.get('[data-cy="selfReportMsgInput"] button.attachment-button').should('not.exist')
        cy.get('[data-cy="selfReportSubmitBtn"]').click()
        cy.get('[data-cy="selfReportAlert"]').contains('This skill requires approval from a project administrator')
        cy.get('[data-cy="skillProgress-ptsOverProgressBard"] [data-cy="approvalPending"]')

        // refresh and validate
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1/crossProject/proj2/skill3');
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')
        cy.get('[data-cy="requestApprovalBtn"]').should('not.exist')
        cy.get('[data-cy="skillProgress-ptsOverProgressBard"] [data-cy="approvalPending"]')
    })

    it('Ability to claim points by watching a Video for cross-project skill from another project', function () {
        cy.createSubject(2, 1)

        cy.createSkill(2, 1, 3, {numPerformToCompletion : 1})
        const vidAttr = { file: 'create-subject.webm', transcript: 'another' }
        cy.saveVideoAttrs(2, 3, vidAttr)
        cy.createSkill(2, 1, 3, { numPerformToCompletion : 1, selfReportingType: 'Video' });

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1');
        cy.get('[data-cy="skillLink-proj2-skill3"]').click()
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.get('[data-cy="skillVideo-skill3"] [data-cy="videoPlayer"] [title="Play Video"]')
        cy.get('[data-cy="viewTranscriptBtn"]').should('be.enabled')
        cy.get('[data-cy="skillVideo-skill3"] [data-cy="watchVideoAlert"] [data-cy="watchVideoMsg"]').contains('Earn 100 points for the skill by watching this Video')
        cy.get('[data-cy="skillVideo-skill3"] [data-cy="viewTranscriptBtn"]')
        cy.get('[data-cy="skillVideo-skill3"] [data-cy="percentWatched"]').should('have.text', 0)

        cy.get('[data-cy="skillVideo-skill3"] [data-cy="videoPlayer"] [title="Play Video"]').click()
        cy.wait(8000)
        cy.get('[data-cy="watchVideoAlert"] [data-cy="watchVideoMsg"]').contains('You just earned 100 points')
        cy.get('[data-cy="viewTranscriptBtn"]')
        cy.get('[data-cy="skillProgress-ptsOverProgressBard"]').contains('100 / 100 Points')

        // refresh and validate
        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1/crossProject/proj2/skill3');
        cy.get('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.get('[data-cy="skillCompletedCheck-skill3"]')
        cy.get('[data-cy="achievementDate"]')
    })

    describe('project-secret embeds', () => {
        useIframeParentFixture();

        beforeEach(() => {
            cy.createSubject(2, 1);
        });

        const openSharedPrerequisite = () => {
            cy.wrapIframe().find('[data-cy="subjectTile-subj1"] [data-cy="subjectTileBtn"]').click();
            cy.wrapIframe().find('[data-cy="skillProgress_index-0"] [data-cy="skillProgressTitle"]').click();
            cy.wrapIframe().find('[data-cy="skillLink-proj2-skill3"]').click();
            cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').should('contain.text', 'Very Great Skill 3');
        };

        const visitEmbeddedPrerequisite = () => {
            cy.addCrossProjectLearningPathItem(2, 3, 1, 1);
            authenticateIframeWithProjectSecret('proj1', 'embedded-cross-project-learner');
            cy.visit('/__e2e/skills-display-parent?delegatedAuth=true');
            openSharedPrerequisite();
        };

        it('claims Honor System points for a shared prerequisite without a SkillTree session', () => {
            cy.createSkill(2, 1, 3, { numPerformToCompletion: 1, selfReportingType: 'HonorSystem' });
            visitEmbeddedPrerequisite();
            cy.wrapIframe().find('[data-cy="claimPointsBtn"]').should('be.enabled').click();
            cy.wrapIframe().find('[data-cy="selfReportAlert"]').should('contain.text', 'You just earned 100 points and completed the skill');

            cy.reload();
            openSharedPrerequisite();
            cy.wrapIframe().find('[data-cy="skillProgress-ptsOverProgressBard"]').should('contain.text', '100 / 100 Points');
            cy.wrapIframe().find('[data-cy="skillCompletedCheck-skill3"]').should('be.visible');
            cy.wrapIframe().find('[data-cy="claimPointsBtn"]').should('not.exist');
        });

        it('requests approval for a shared prerequisite without a SkillTree session', () => {
            cy.createSkill(2, 1, 3, { numPerformToCompletion: 1, selfReportingType: 'Approval' });
            visitEmbeddedPrerequisite();
            cy.wrapIframe().find('[data-cy="requestApprovalBtn"]').should('be.enabled').click();
            cy.wrapIframe().find('[data-cy="selfReportSubmitBtn"]').click();
            cy.wrapIframe().find('[data-cy="selfReportAlert"]').should('contain.text', 'This skill requires approval from a project administrator');
            cy.wrapIframe().find('[data-cy="skillProgress-ptsOverProgressBard"] [data-cy="approvalPending"]').should('be.visible');
        });

        it('earns video credit for a shared prerequisite without a SkillTree session', () => {
            cy.createSkill(2, 1, 3, { numPerformToCompletion: 1 });
            cy.saveVideoAttrs(2, 3, { file: 'create-subject.webm', transcript: 'Shared video transcript' });
            cy.createSkill(2, 1, 3, { numPerformToCompletion: 1, selfReportingType: 'Video' });
            visitEmbeddedPrerequisite();
            cy.wrapIframe().find('[data-cy="viewTranscriptBtn"]').click();
            cy.wrapIframe().find('[data-cy="videoTranscript"]').should('have.text', 'Shared video transcript');
            cy.wrapIframe().find('[data-cy="certifyTranscriptReadCheckbox"] input').click();
            cy.wrapIframe().find('[data-cy="claimPtsByReadingTranscriptBtn"]').should('be.enabled').click();
            cy.wrapIframe().find('[data-cy="watchVideoMsg"]').should('contain.text', 'You just earned 100 points');
            cy.wrapIframe().find('[data-cy="skillProgress-ptsOverProgressBard"]').should('contain.text', '100 / 100 Points');
        });
    });

    it('skills-client: Ability to claim honor points for cross-project skill from another project', function () {
        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { numPerformToCompletion: 1, selfReportingType: 'HonorSystem'});

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1');
        cy.wrapIframe().find('[data-cy="skillLink-proj2-skill3"]').click()
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')
        cy.wrapIframe().find('[data-cy="crossProjAlert"]').should('not.exist')

        cy.wrapIframe().find('[data-cy="claimPointsBtn"]').should('be.enabled')
        cy.wrapIframe().find('[data-cy="claimPointsBtn"]').click()
        cy.wrapIframe().find('[data-cy="selfReportAlert"]').contains('You just earned 100 points and completed the skill')
        cy.wrapIframe().find('[data-cy="skillCompletedCheck-skill3"]')
        cy.wrapIframe().find('[data-cy="achievementDate"]')

        // refresh and validate
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1%2FcrossProject%2Fproj2%2Fskill3');
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')
        cy.wrapIframe().find('[data-cy="claimPointsBtn"]').should('not.exist')
        cy.wrapIframe().find('[data-cy="skillCompletedCheck-skill3"]')
        cy.wrapIframe().find('[data-cy="achievementDate"]')
    })

    it('skills-client: Request approval for a cross-project skill with a text justification and no attachments', function () {
        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 3, { numPerformToCompletion: 1, selfReportingType: 'Approval', justificationRequired: true });

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1');
        cy.wrapIframe().find('[data-cy="skillLink-proj2-skill3"]').click()
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.wrapIframe().find('[data-cy="requestApprovalBtn"]').should('be.enabled')
        cy.wrapIframe().find('[data-cy="requestApprovalBtn"]').click()
        cy.wrapIframe().find('[data-cy="selfReportSkillMsg"]')
            .should('contain.text', 'Attachment uploads are not available for cross-project approval requests.')
        cy.wrapIframe().find('[data-cy="selfReportMsgInput"] button.attachment-button').should('not.exist')
        cy.wrapIframe().find('[data-cy="selfReportSubmitBtn"]').should('be.disabled')
        cy.wrapIframe().find('[data-cy="selfReportMsgInput"]').type('I completed the shared skill.')
        cy.wrapIframe().find('[data-cy="selfReportSubmitBtn"]').click()
        cy.wrapIframe().find('[data-cy="selfReportAlert"]').contains('This skill requires approval from a project administrator')
        cy.wrapIframe().find('[data-cy="skillProgress-ptsOverProgressBard"] [data-cy="approvalPending"]')

        // refresh and validate
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1%2FcrossProject%2Fproj2%2Fskill3');
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')
        cy.wrapIframe().find('[data-cy="requestApprovalBtn"]').should('not.exist')
        cy.wrapIframe().find('[data-cy="skillProgress-ptsOverProgressBard"] [data-cy="approvalPending"]')
    })

    it('skills-client: Ability to claim points by watching a Video for cross-project skill from another project', function () {
        cy.createSubject(2, 1)

        cy.createSkill(2, 1, 3, {numPerformToCompletion : 1})
        const vidAttr = { file: 'create-subject.webm', transcript: 'another' }
        cy.saveVideoAttrs(2, 3, vidAttr)
        cy.createSkill(2, 1, 3, { numPerformToCompletion : 1, selfReportingType: 'Video' });

        cy.addCrossProjectLearningPathItem(2, 3, 1, 1)

        cy.addToMyProjects(1);
        cy.addToMyProjects(2);

        // navigate to the skill
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1');
        cy.wrapIframe().find('[data-cy="skillLink-proj2-skill3"]').click()
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.wrapIframe().find('[data-cy="skillVideo-skill3"] [data-cy="videoPlayer"] [title="Play Video"]')
        cy.wrapIframe().find('[data-cy="viewTranscriptBtn"]').should('be.enabled')
        cy.wrapIframe().find('[data-cy="skillVideo-skill3"] [data-cy="watchVideoAlert"] [data-cy="watchVideoMsg"]').contains('Earn 100 points for the skill by watching this Video')
        cy.wrapIframe().find('[data-cy="skillVideo-skill3"] [data-cy="viewTranscriptBtn"]')
        cy.wrapIframe().find('[data-cy="skillVideo-skill3"] [data-cy="percentWatched"]').should('have.text', 0)

        cy.wrapIframe().find('[data-cy="skillVideo-skill3"] [data-cy="videoPlayer"] [title="Play Video"]').click()
        cy.wait(8000)
        cy.wrapIframe().find('[data-cy="watchVideoAlert"] [data-cy="watchVideoMsg"]').contains('You just earned 100 points')
        cy.wrapIframe().find('[data-cy="viewTranscriptBtn"]')
        cy.wrapIframe().find('[data-cy="skillProgress-ptsOverProgressBard"]').contains('100 / 100 Points')

        // refresh and validate
        cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1%2FcrossProject%2Fproj2%2Fskill3');
        cy.wrapIframe().find('[data-cy="skillProgressTitle-skill3"]').contains('Very Great Skill 3')

        cy.wrapIframe().find('[data-cy="skillCompletedCheck-skill3"]')
        cy.wrapIframe().find('[data-cy="achievementDate"]')
    })
});
