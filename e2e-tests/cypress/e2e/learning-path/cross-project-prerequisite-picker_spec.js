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

describe('Cross-project prerequisite picker', () => {
    const fromInput = '[data-cy="learningPathFromSkillSelector"] input';
    const option = (project, skill) => `[data-cy="skillsSelectionItem-proj${project}-skill${skill}"]`;

    beforeEach(createSharedSkills);

    it('creates a learning path from a name search outside the initial 200 shared options', () => {
        cy.createSkill(1, 1, 1, { name: 'Nebula prerequisite' });
        cy.createSubject(1, 2);
        cy.createSubject(1, 3);
        for (let skill = 7; skill <= 201; skill += 1) {
            // Keep each subject within its 100-skill limit while preserving sortable IDs.
            cy.createSkill(1, Math.ceil(skill / 100), skill, { skillId: `skill${skill}`, name: `Shared Skill ${skill}` });
            cy.request('PUT', `/admin/projects/proj1/skills/skill${skill}/shared/projects/proj2`);
        }
        visit(2);
        cy.get('[data-cy="includeShared"]').click();
        cy.get(fromInput).click();
        // This option is included but below the visible portion of the scrollable list.
        cy.get(option(1, 2)).should('exist');
        cy.get(option(1, 1)).should('not.exist');
        cy.get(fromInput).type('nEbUlA');
        cy.get(option(1, 1)).should('be.visible').and('contain', 'Nebula prerequisite').click();
        cy.get('[data-cy="learningPathToSkillSelector"] input').click();
        cy.get(option(2, 1)).should('be.visible').click();
        cy.get('[data-cy="addLearningPathItemBtn"]').should('be.enabled').click();
        cy.get('[data-cy="learningPathTable"] [data-cy="fromNodeLink_skill1"]')
            .should('be.visible').and('have.text', 'Nebula prerequisite')
            .and('have.attr', 'href', '/administrator/projects/proj1/subjects/subj1/skills/skill1');
        cy.get('[data-cy="learningPathTable"]').should('contain', 'shared from Project 1');
        cy.get('[data-cy="learningPathTable"] [data-cy="toNodeLink_skill1"]')
            .should('be.visible').and('have.text', 'Local destination skill')
            .and('have.attr', 'href', '/administrator/projects/proj2/subjects/subj1/skills/skill1');
    });

    it('groups prerequisite options only when shared skills are included and hides empty groups', () => {
        const groups = '[data-pc-section="optiongroup"]';
        cy.createBadge(2, 1, { name: 'Local destination badge' });
        cy.assignSkillToBadge(2, 1, 1);
        cy.enableBadge(2, 1, { name: 'Local destination badge' });
        visit(2);
        cy.get(fromInput).click();
        cy.get(option(2, 1)).should('be.visible');
        cy.get('[data-cy="skillsSelectionItem-proj2-badge1"]').should('be.visible');
        cy.get(groups).should('not.exist');
        cy.get('[data-cy^="skillsSelectionItem-proj1-"]').should('not.exist');

        cy.get('[data-cy="includeShared"]').click();
        cy.get(fromInput).click();
        cy.get(option(1, 6)).scrollIntoView().should('be.visible');
        cy.get(groups).should('have.length', 2);
        cy.get(groups).eq(0).should('have.text', 'This Project');
        cy.get(groups).eq(1).should('have.text', 'Shared Skills');

        cy.get(fromInput).type('Local');
        cy.get('[data-cy^="skillsSelectionItem-proj1-"]').should('not.exist');
        cy.get(option(2, 1)).should('be.visible');
        cy.get('[data-cy="skillsSelectionItem-proj2-badge1"]').should('be.visible');
        cy.get(groups).should('have.length', 1).and('have.text', 'This Project');

        cy.get(fromInput).type('{selectall}skill2');
        cy.get(option(1, 2)).should('be.visible');
        cy.get(option(2, 1)).should('not.exist');
        cy.get(groups).should('have.length', 1).and('have.text', 'Shared Skills');

        cy.get('[data-cy="includeShared"]').click();
        cy.get(fromInput).type('{selectall}Local');
        cy.get(option(2, 1)).should('be.visible');
        cy.get('[data-cy="skillsSelectionItem-proj2-badge1"]').should('be.visible');
        cy.get(groups).should('not.exist');
        cy.get('[data-cy^="skillsSelectionItem-proj1-"]').should('not.exist');
    });

    [false, true].forEach((includeShared) => {
        it(`clears search loading for empty and repeated queries and restores options after no matches (shared=${includeShared})`, () => {
            visit(2);
            if (includeShared) {
                cy.get('[data-cy="includeShared"]').click();
            }
            cy.get(fromInput).click();
            cy.get(option(2, 1)).should('be.visible');
            if (includeShared) {
                cy.get(option(1, 6)).should('exist');
            }
            const spinner = '[data-cy="learningPathFromSkillSelector"] [data-pc-section="loader"]';
            cy.get(spinner).should('not.exist');
            // Advance the real autocomplete debounce deterministically, including
            // same-query completions that do not issue another HTTP request.
            cy.clock(Date.now(), ['setTimeout', 'clearTimeout']);
            cy.get(fromInput).type('Local');
            cy.tick(500);
            cy.get(option(2, 1)).should('be.visible');
            cy.get(spinner).should('not.exist');
            cy.get(fromInput).type('{selectall}Local');
            cy.tick(500);
            cy.get(option(2, 1)).should('be.visible');
            cy.get(spinner).should('not.exist');
            cy.get(fromInput).type('{selectall}no matching prerequisite');
            cy.tick(500);
            cy.get('[data-pc-section="emptymessage"]').should('be.visible')
                .and('contain', 'No results found. Consider changing the search query');
            cy.get('[data-cy^="skillsSelectionItem-"]').should('not.exist');
            cy.get(spinner).should('not.exist');
            cy.get(fromInput).clear();
            // Flush the autocomplete's deferred close before reopening the popup.
            cy.tick(0);
            // Clearing closes the popup; reopen it through the selector's dropdown.
            cy.get('[data-cy="learningPathFromSkillSelector"] button[aria-label="click to select a skill"]').click();
            cy.tick(500);
            cy.get(option(2, 1)).should('be.visible');
            if (includeShared) {
                cy.get(option(1, 6)).should('exist');
                cy.get('[data-pc-section="optiongroup"]').should('have.length', 2);
            } else {
                cy.get('[data-pc-section="optiongroup"]').should('not.exist');
            }
            cy.get(spinner).should('not.exist');
            cy.get(fromInput).blur().focus();
            cy.tick(500);
            cy.get(option(2, 1)).should('be.visible');
            cy.get(spinner).should('not.exist');
            cy.clock().invoke('restore');
            cy.get(option(2, 1)).click();
            cy.get('[data-cy="learningPathToSkillSelector"] input').should('be.enabled');
        });
    });

    it('ignores an older shared search after a newer search completes', () => {
        let releaseSearch;
        cy.intercept('GET', '/admin/projects/proj2/sharedWithMe?*', (request) => {
            if (request.query.filter === 'skill1') {
                request.alias = 'oldSearch';
                return new Cypress.Promise((resolve) => {
                    releaseSearch = () => {
                        request.continue();
                        resolve();
                    };
                });
            }
        });
        visit(2);
        cy.get('[data-cy="includeShared"]').click();
        cy.get(fromInput).type('skill1');
        cy.wrap({ ready: () => Boolean(releaseSearch) }).invoke('ready').should('eq', true);
        cy.get(fromInput).type('{selectall}skill2');
        cy.get(option(1, 2)).should('be.visible');
        cy.then(() => releaseSearch());
        cy.wait('@oldSearch');
        cy.get(option(1, 2)).should('be.visible');
        cy.get(option(1, 1)).should('not.exist');
    });

    it('ignores an older shared search failure after a newer search succeeds', () => {
        let releaseSearch;
        cy.intercept('GET', '/admin/projects/proj2/sharedWithMe?*', (request) => {
            if (request.query.filter === 'skill1') {
                request.alias = 'oldFailedSearch';
                return new Cypress.Promise((resolve) => {
                    releaseSearch = () => {
                        request.reply({ statusCode: 500, body: { explanation: 'Older search failed' } });
                        resolve();
                    };
                });
            }
        });
        visit(2);
        cy.get('[data-cy="includeShared"]').click();
        cy.get(fromInput).type('skill1');
        cy.wrap({ ready: () => Boolean(releaseSearch) }).invoke('ready').should('eq', true);
        cy.get(fromInput).type('{selectall}skill2');
        cy.get(option(1, 2)).should('be.visible');
        cy.then(() => releaseSearch());
        cy.wait('@oldFailedSearch');
        cy.location('pathname').should('eq', '/administrator/projects/proj2/learning-path');
        cy.get(option(1, 2)).should('be.visible');
        cy.get(option(1, 1)).should('not.exist');
        cy.get('[data-cy="sharedSkillsSearchError"]').should('not.exist');
        cy.get(option(1, 2)).click();
        cy.get('[data-cy="learningPathToSkillSelector"] input').should('be.enabled');
    });

    it('ignores a shared search failure after shared skills are toggled off', () => {
        let releaseSearch;
        cy.intercept('GET', '/admin/projects/proj2/sharedWithMe?*', (request) => {
            if (request.query.filter === 'skill1') {
                request.alias = 'disabledFailedSearch';
                return new Cypress.Promise((resolve) => {
                    releaseSearch = () => {
                        request.reply({ statusCode: 500, body: { explanation: 'Disabled search failed' } });
                        resolve();
                    };
                });
            }
        });
        visit(2);
        cy.get('[data-cy="includeShared"]').click();
        cy.get(fromInput).type('skill1');
        cy.wrap({ ready: () => Boolean(releaseSearch) }).invoke('ready').should('eq', true);
        cy.get('[data-cy="includeShared"]').click();
        cy.then(() => releaseSearch());
        cy.wait('@disabledFailedSearch');
        cy.location('pathname').should('eq', '/administrator/projects/proj2/learning-path');
        cy.get('[data-cy="includeShared"] input').should('not.be.checked');
        cy.get('[data-cy="sharedSkillsSearchError"]').should('not.exist');
        cy.get(fromInput).type('{selectall}Local');
        cy.get(option(2, 1)).should('be.visible');
        cy.get(option(1, 1)).should('not.exist');
        cy.get(option(2, 1)).click();
        cy.get('[data-cy="learningPathToSkillSelector"] input').should('be.enabled');
    });

    it('shows the current shared search failure inline and recovers on a new search', () => {
        cy.intercept('GET', '/admin/projects/proj2/sharedWithMe?*', (request) => {
            if (request.query.filter === 'Local') {
                request.reply({ statusCode: 500, body: { explanation: 'Current search failed' } });
            }
        });
        visit(2);
        cy.get('[data-cy="includeShared"]').click();
        cy.get(fromInput).type('Local');
        cy.get('[data-cy="sharedSkillsSearchError"]').should('be.visible')
            .and('contain', 'Could not load shared skills. Change the search to try again.');
        cy.location('pathname').should('eq', '/administrator/projects/proj2/learning-path');
        cy.get(option(2, 1)).should('be.visible');
        cy.get(fromInput).type('{selectall}skill2');
        cy.get(option(1, 2)).should('be.visible');
        cy.get('[data-cy="sharedSkillsSearchError"]').should('not.exist');
    });

    it('does not reintroduce shared options when sharing is toggled off during a search', () => {
        let releaseSearch;
        cy.intercept('GET', '/admin/projects/proj2/sharedWithMe?*', (request) => {
            if (request.query.filter === 'skill1') {
                request.alias = 'disabledSearch';
                return new Cypress.Promise((resolve) => {
                    releaseSearch = () => {
                        request.continue();
                        resolve();
                    };
                });
            }
        });
        visit(2);
        cy.get('[data-cy="includeShared"]').click();
        cy.get(fromInput).type('skill1');
        cy.wrap({ ready: () => Boolean(releaseSearch) }).invoke('ready').should('eq', true);
        cy.get('[data-cy="includeShared"]').click();
        cy.then(() => releaseSearch());
        cy.wait('@disabledSearch');
        cy.get(fromInput).click();
        cy.get(option(1, 1)).should('not.exist');
    });
});
