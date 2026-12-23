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

import { createSharedSkills, visitLearningPath as visit } from '../../support/cross-project-fixtures';

describe('Cross-project skill sharing', () => {
    const sharedWithOtherTableSelector = '[data-cy="sharedSkillsTable"]';
    const sharedWithMeTableSelector = '[data-cy="skillsSharedWithMeCard"] [data-cy="sharedSkillsTable"]';

    beforeEach(() => {
        cy.request('POST', '/app/projects/proj1', {
            projectId: 'proj1',
            name: 'Project 1'
        });
        cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
            projectId: 'proj1',
            subjectId: 'subj1',
            name: 'Interesting Subject 1',
        });

        cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill1`, {
            projectId: 'proj1',
            subjectId: 'subj1',
            skillId: `skill1`,
            name: `Very Great Skill # 1`,
            pointIncrement: '1500',
            numPerformToCompletion: '10',
        });

        cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill2`, {
            projectId: 'proj1',
            subjectId: 'subj1',
            skillId: `skill2`,
            name: `Very Great Skill # 2`,
            pointIncrement: '1500',
            numPerformToCompletion: '10',
        });

        cy.request('POST', '/app/projects/proj2', {
            projectId: 'proj2',
            name: 'Project 2'
        });
        cy.request('POST', '/admin/projects/proj2/subjects/subj1', {
            projectId: 'proj2',
            subjectId: 'subj2',
            name: 'Interesting Subject 2',
        });
        cy.request('POST', `/admin/projects/proj2/subjects/subj2/skills/skill3`, {
            projectId: 'proj2',
            subjectId: 'subj2',
            skillId: `skill3`,
            name: `Very Great Skill # 3`,
            pointIncrement: '1500',
            numPerformToCompletion: '10',
        });

        cy.request('POST', '/app/projects/proj3', {
            projectId: 'proj3',
            name: 'Project 3'
        });
        cy.request('POST', '/admin/projects/proj3/subjects/subj3', {
            projectId: 'proj3',
            subjectId: 'subj3',
            name: 'Interesting Subject 3',
        });
        cy.request('POST', `/admin/projects/proj3/subjects/subj3/skills/skill4`, {
            projectId: 'proj3',
            subjectId: 'subj3',
            skillId: `skill4`,
            name: `Very Great Skill # 4`,
            pointIncrement: '1500',
            numPerformToCompletion: '10',
        });

        Cypress.Commands.add('shareSkill', (skillText, projText) => {
            cy.get('[data-cy="shareSkillsWithOtherProjectsCard"] [data-cy="shareButton"]')
                .should('be.disabled');
            cy.get('[data-cy="shareSkillsWithOtherProjectsCard"] [data-cy="skillsSelector"]')
                .click()
            cy.get('[data-cy="shareSkillsWithOtherProjectsCard"] [data-cy="skillsSelector"] input')
                .type(`{selectall}${skillText}`)
            cy.get('[data-pc-section="overlay"] [data-cy="skillsSelector-skillName"]').contains(skillText).first()
                .click()
            cy.get('[data-cy="shareSkillsWithOtherProjectsCard"]  [data-cy="shareButton"]')
                .should('be.disabled');

            cy.get('[data-cy="shareSkillsWithOtherProjectsCard"] [data-cy="projectSelector"]')
                .click()
            if (projText) {
                cy.get('[data-pc-section="overlay"] [data-pc-name="pcfilter"]')
                  .type(`${projText}`)
                cy.get('[data-pc-section="overlay"] [data-cy="projectSelector-projectName"]').contains(projText).first()
                  .click()
            } else {
                cy.get('[data-pc-section="overlay"] [data-cy="projectSelector-projectName"]').first().click()
            }
            cy.get('[data-cy="shareSkillsWithOtherProjectsCard"] [data-cy="shareButton"]')
                .should('be.enabled');

            cy.get('[data-cy="shareSkillsWithOtherProjectsCard"] [data-cy="shareButton"]')
                .click();
        });
    });

    it('share skill with another project', () => {
        cy.viewport(1400, 1800)
        cy.intercept('/admin/projects/proj1/skillsAndBadges**').as('skillsAndBadges');
        cy.intercept('GET', '/admin/projects/**/sharedWithMe**').as('loadSharedSkills');
        cy.visit('/administrator/projects/proj1/learning-path');
        cy.wait('@skillsAndBadges');
        cy.get('[data-cy="shareSkillsWithOtherProjectsCard"]')
            .contains('Share skills from this project with other projects');
        cy.get('[data-cy="skillsSharedWithMeCard"]')
            .contains('No Skills Available Yet...');

        cy.shareSkill('1', '2');

        cy.validateTable(sharedWithOtherTableSelector, [
            [{
                colIndex: 0,
                value: 'Very Great Skill # 1'
            }, {
                colIndex: 1,
                value: 'Project 2'
            }],
        ], 5, true, null, false);

        cy.get('[data-cy="skillsSharedWithMeCard"]')
            .contains('No Skills Available Yet...');

        // -------------------------
        // Project 2 should see the skill
        cy.visit('/administrator/projects/proj2/learning-path');
        cy.get('[data-cy="shareSkillsWithOtherProjectsCard"]')
            .contains('Share skills from this project with other projects');

        cy.validateTable(sharedWithMeTableSelector, [
            [{
                colIndex: 0,
                value: 'Very Great Skill # 1'
            }, {
                colIndex: 1,
                value: 'Project 1'
            }],
        ], 5, true, null, false);

        const sharedSkillSelector = '[data-cy="skillsSelectionItem-proj1-skill1"]'
        cy.get('[data-cy="includeShared"]').click();
        cy.wait('@loadSharedSkills')
        cy.get('[data-cy="learningPathFromSkillSelector"]').click()
        cy.get(`${sharedSkillSelector} [data-cy="skillsSelector-type"]`).contains('Shared Skill');
        cy.get(`${sharedSkillSelector} [data-cy="skillsSelector-projectName"]`).contains('Project 1')
        cy.get(sharedSkillSelector).contains('Very Great Skill # 1')

        // -------------------------
        // Project 3 should not see the shared skill
        cy.visit('/administrator/projects/proj3/learning-path');
        cy.get('[data-cy="shareSkillsWithOtherProjectsCard"]')
            .contains('Share skills from this project with other projects');
        cy.get('[data-cy="skillsSharedWithMeCard"]')
            .contains('No Skills Available Yet...');

        cy.get('[data-cy="learningPathFromSkillSelector"]').click()
        cy.get(sharedSkillSelector).should('not.exist')
    });

    it('share with all projects', () => {
        cy.visit('/administrator/projects/proj1/learning-path');
        cy.intercept('GET', '/admin/projects/**/sharedWithMe**').as('loadSharedSkills');

        cy.get('[data-cy="shareSkillsWithOtherProjectsCard"]')
            .contains('Share skills from this project with other projects');
        cy.get('[data-cy="skillsSharedWithMeCard"]')
            .contains('No Skills Available Yet...');

        cy.get('[data-cy="shareButton"]')
            .should('be.disabled');
        cy.get('[data-cy="skillSelector"]')
            .click()
            .type('1{enter}');
        cy.get(`[data-cy="skillsSelectionItem-proj1-skill1"]`).click()
        cy.get('[data-cy="shareButton"]')
            .should('be.disabled');

        cy.get('[data-cy="shareWithAllProjectsCheckbox"]').click()

        cy.get('[data-cy="shareButton"]')
            .click();

        cy.validateTable(sharedWithOtherTableSelector, [
            [{
                colIndex: 0,
                value: 'Very Great Skill # 1'
            }, {
                colIndex: 1,
                value: 'All Projects'
            }],
        ], 5, true, null, false);

        cy.get('[data-cy="skillsSharedWithMeCard"]')
            .contains('No Skills Available Yet...');

        // -------------------------
        // Project 2 should see the skill
        cy.visit('/administrator/projects/proj2/learning-path');
        cy.get('[data-cy="shareSkillsWithOtherProjectsCard"]')
            .contains('Share skills from this project with other projects');

        cy.validateTable(sharedWithMeTableSelector, [
            [{
                colIndex: 0,
                value: 'Very Great Skill # 1'
            }, {
                colIndex: 1,
                value: 'Project 1'
            }],
        ], 5, true, null, false);

        cy.contains('No Learning Path Yet');
        const sharedSkillSelector = '[data-cy="skillsSelectionItem-proj1-skill1"]'
        cy.get('[data-cy="learningPathFromSkillSelector"]').click()
        cy.get('[data-cy="includeShared"]').click();
        cy.wait('@loadSharedSkills')
        cy.get(`${sharedSkillSelector} [data-cy="skillsSelector-projectName"]`).contains('Project 1')
        cy.get(sharedSkillSelector).contains('Very Great Skill # 1')

        // -------------------------
        // Project 3 should see the shared skill
        cy.visit('/administrator/projects/proj3');
        cy.clickNav('Learning Path');
        cy.get('[data-cy="shareSkillsWithOtherProjectsCard"]')
            .contains('Share skills from this project with other projects');

        cy.validateTable(sharedWithMeTableSelector, [
            [{
                colIndex: 0,
                value: 'Very Great Skill # 1'
            }, {
                colIndex: 1,
                value: 'Project 1'
            }],
        ], 5, true, null, false);

        cy.contains('No Learning Path Yet');
        cy.get('[data-cy="includeShared"]').click();
        cy.wait('@loadSharedSkills')
        cy.get('[data-cy="learningPathFromSkillSelector"]').click()
        cy.get(`${sharedSkillSelector} [data-cy="skillsSelector-projectName"]`).contains('Project 1')
        cy.get(sharedSkillSelector).contains('Very Great Skill # 1')
    });

    it('remove share', () => {
        cy.intercept('GET', '/admin/projects/**/sharedWithMe**').as('loadSharedSkills');
        cy.visit('/administrator/projects/proj1/learning-path');

        cy.get('[data-cy="shareSkillsWithOtherProjectsCard"]')
            .contains('Share skills from this project with other projects');
        cy.get('[data-cy="skillsSharedWithMeCard"]')
            .contains('No Skills Available Yet...');

        cy.shareSkill('1', '2');
        cy.validateTable(sharedWithOtherTableSelector, [
            [{
                colIndex: 0,
                value: 'Very Great Skill # 1'
            }, {
                colIndex: 1,
                value: 'Project 2'
            }],
        ], 5, true, null, false);

        cy.shareSkill('2', null);
        cy.validateTable(sharedWithOtherTableSelector, [
            [{
                colIndex: 0,
                value: 'Very Great Skill # 1'
            }, {
                colIndex: 1,
                value: 'Project 2'
            }],
            [{
                colIndex: 0,
                value: 'Very Great Skill # 2'
            }, {
                colIndex: 1,
                value: 'Project 2'
            }],
        ], 5, true, null, false, 'Shared Skill');

        cy.get(`${sharedWithOtherTableSelector} [data-cy="sharedSkillsTable-removeBtn"]`)
            .first()
            .click();
        cy.validateTable(sharedWithOtherTableSelector, [
            [{
                colIndex: 0,
                value: 'Very Great Skill # 2'
            }, {
                colIndex: 1,
                value: 'Project 2'
            }],
        ], 5, true, null, false);

        // -------------------------
        // Project 2 should see the skill2 but not skill1
        cy.visit('/administrator/projects/proj2/learning-path');
        cy.get('[data-cy="shareSkillsWithOtherProjectsCard"]')
            .contains('Share skills from this project with other projects');

        cy.validateTable(sharedWithMeTableSelector, [
            [{
                colIndex: 0,
                value: 'Very Great Skill # 2'
            }, {
                colIndex: 1,
                value: 'Project 1'
            }],
        ], 5, true, null, false);

        cy.get('[data-cy="includeShared"]').click();
        cy.wait('@loadSharedSkills')

        cy.get('[data-cy="learningPathFromSkillSelector"]').click()
        cy.get('[data-cy="skillsSelectionItem-proj1-skill2"]')
        cy.get('[data-cy="skillsSelectionItem-proj1-skill1"]').should('not.exist')
    });
});

describe('Cross-project duplicate-share validation', () => {
    const outgoingCard = '[data-cy="shareSkillsWithOtherProjectsCard"]';
    const table = '[data-cy="sharedSkillsTable"]';
    const rows = '[data-pc-section="bodyrow"]';
    const option = (project, skill) => `[data-cy="skillsSelectionItem-proj${project}-skill${skill}"]`;

    const expectFirstSkill = (card, name, rowCount = 5) => {
        cy.get(`${card} ${table} ${rows}`).should('have.length', rowCount)
            .first().should('contain', name);
    };

    const selectShare = (skill = 1, project = 3) => {
        cy.get(`${outgoingCard} [data-cy="skillsSelector"] input`).type(`{selectall}Shared Skill ${skill}`);
        // Wait for the debounced search instead of selecting from the initial suggestions.
        cy.get('[data-cy^="skillsSelectionItem-proj1-"]').should('have.length', 1);
        cy.get(option(1, skill)).click();
        cy.get(`${outgoingCard} [data-cy="projectSelector"]`).click();
        cy.get('[data-cy="projectSelector-projectName"]').contains(`Project ${project}`).click();
    };

    const holdNextShareLookup = (fail = false) => {
        const held = { release: null };
        cy.intercept('GET', '/admin/projects/proj1/isSkillShared?*', (request) => {
            if (!held.release && request.query.skillId === 'skill1' && request.query.destinationProjectId === 'proj3') {
                request.alias = 'heldShareLookup';
                return new Cypress.Promise((resolve) => {
                    held.release = () => {
                        if (fail) {
                            request.reply({ statusCode: 500, body: { explanation: 'Share lookup failed' } });
                        } else {
                            request.continue();
                        }
                        resolve();
                    };
                });
            }
        });
        return held;
    };

    beforeEach(() => {
        createSharedSkills();
        cy.createProject(3, { name: 'Project 3' });
    });

    it('blocks a duplicate share that is not on the visible page', () => {
        visit();
        expectFirstSkill(outgoingCard, 'Shared Skill 6');
        cy.get(`${outgoingCard} ${table}`).should('not.contain', 'Shared Skill 1');
        selectShare(1, 2);
        cy.get(outgoingCard).should('contain', 'This skill is already shared with project Project 2.');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.disabled');
        cy.get(`${outgoingCard} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
    });

    it('blocks a targeted share when an off-page share is already global', () => {
        cy.request('DELETE', '/admin/projects/proj1/skills/skill1/shared/projects/proj2');
        cy.request('PUT', '/admin/projects/proj1/skills/skill1/shared/projects/ALL_SKILLS_PROJECTS');
        visit();
        expectFirstSkill(outgoingCard, 'Shared Skill 6');
        cy.get(`${outgoingCard} ${table}`).should('not.contain', 'Shared Skill 1');
        selectShare();
        cy.get(outgoingCard).should('contain', 'This skill is already shared with All Projects.');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.disabled');
    });

    it('blocks sharing with all projects when a specific share is off-page', () => {
        visit();
        expectFirstSkill(outgoingCard, 'Shared Skill 6');
        cy.get(`${outgoingCard} ${table}`).should('not.contain', 'Shared Skill 1');
        cy.get(`${outgoingCard} [data-cy="skillsSelector"] input`).type('Shared Skill 1');
        cy.get(option(1, 1)).click();
        cy.get(`${outgoingCard} [data-cy="shareWithAllProjectsCheckbox"]`).click();
        cy.get(outgoingCard).should('contain', 'This skill is already shared with project Project 2.');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.disabled');
    });

    it('disables sharing until the current duplicate-share lookup completes', () => {
        const held = holdNextShareLookup();
        visit();
        selectShare();
        cy.wrap(held).its('release').should('be.a', 'function');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.disabled');
        cy.then(() => held.release());
        cy.wait('@heldShareLookup');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.enabled');
        cy.get(outgoingCard).should('not.contain', 'already shared');
    });

    it('shows a current lookup failure inline and recovers on a new selection', () => {
        const held = holdNextShareLookup(true);
        visit();
        selectShare();
        cy.wrap(held).its('release').should('be.a', 'function');
        cy.then(() => held.release());
        cy.wait('@heldShareLookup');
        cy.get(outgoingCard).should('contain', 'Could not check whether this skill is already shared.');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.disabled');
        cy.location('pathname').should('eq', '/administrator/projects/proj1/learning-path');
        cy.get(`${outgoingCard} [data-cy="skillsSelector"] input`).type('{selectall}Shared Skill 2');
        cy.get(option(1, 2)).click();
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.enabled');
        cy.get(outgoingCard).should('not.contain', 'Could not check whether');
    });

    it('ignores an older failed lookup after a newer selection succeeds', () => {
        const held = holdNextShareLookup(true);
        visit();
        selectShare();
        cy.wrap(held).its('release').should('be.a', 'function');
        cy.get(`${outgoingCard} [data-cy="skillsSelector"] input`).type('{selectall}Shared Skill 2');
        cy.get(option(1, 2)).click();
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.enabled');
        cy.then(() => held.release());
        cy.wait('@heldShareLookup');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.enabled');
        cy.get(outgoingCard).should('not.contain', 'Could not check whether');
        cy.location('pathname').should('eq', '/administrator/projects/proj1/learning-path');
    });

    ['skill', 'destination'].forEach((selection) => {
        it(`invalidates a pending lookup when the ${selection} is cleared`, () => {
            cy.request('PUT', '/admin/projects/proj1/skills/skill1/shared/projects/proj3');
            const held = holdNextShareLookup();
            visit();
            selectShare();
            cy.wrap(held).its('release').should('be.a', 'function');
            if (selection === 'skill') {
                cy.get(`${outgoingCard} [data-cy="skillsSelector"] input`).clear();
            } else {
                cy.get(`${outgoingCard} [data-cy="projectSelector"] [data-pc-section="clearicon"]`).click();
            }
            cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.disabled');
            cy.then(() => held.release());
            cy.wait('@heldShareLookup');
            cy.get(outgoingCard).should('not.contain', 'already shared');
            cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.disabled');
            if (selection === 'skill') {
                cy.get(`${outgoingCard} [data-cy="skillsSelector"] input`).type('Shared Skill 2');
                cy.get(option(1, 2)).click();
            } else {
                cy.get(`${outgoingCard} [data-cy="projectSelector"]`).click();
                cy.get('[data-cy="projectSelector-projectName"]').contains('Project 3').click();
                cy.get(outgoingCard).should('contain', 'This skill is already shared with project Project 3.');
                cy.get(`${outgoingCard} [data-cy="skillsSelector"] input`).type('{selectall}Shared Skill 2');
                cy.get(option(1, 2)).click();
            }
            cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.enabled');
        });
    });

    it('revalidates the selected skill after its share is deleted', () => {
        visit();
        expectFirstSkill(outgoingCard, 'Shared Skill 6');
        selectShare(6, 2);
        cy.get(outgoingCard).should('contain', 'This skill is already shared with project Project 2.');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.disabled');
        cy.get(`${outgoingCard} ${rows}`).contains('Shared Skill 6').closest('tr')
            .find('[data-cy="sharedSkillsTable-removeBtn"]').click();
        cy.get(`${outgoingCard} ${table}`).should('not.contain', 'Shared Skill 6');
        cy.get(outgoingCard).should('not.contain', 'already shared');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.enabled');
    });

    it('ignores an older duplicate-share lookup after a different skill is selected', () => {
        let releaseLookup;
        cy.request('PUT', '/admin/projects/proj1/skills/skill1/shared/projects/proj3');
        cy.intercept('GET', '/admin/projects/proj1/isSkillShared?*', (request) => {
            if (request.query.skillId === 'skill1') {
                request.alias = 'oldLookup';
                return new Cypress.Promise((resolve) => {
                    releaseLookup = () => {
                        request.continue();
                        resolve();
                    };
                });
            }
        });
        visit();
        selectShare();
        cy.wrap({ ready: () => Boolean(releaseLookup) }).invoke('ready').should('eq', true);
        cy.get(`${outgoingCard} [data-cy="skillsSelector"] input`).type('{selectall}Shared Skill 2');
        cy.get(option(1, 2)).click();
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.enabled');
        cy.then(() => releaseLookup());
        cy.wait('@oldLookup');
        cy.get(`${outgoingCard} [data-cy="shareButton"]`).should('be.enabled');
        cy.get(outgoingCard).should('not.contain', 'already shared');
    });
});
