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

import { createCrossProjectContext, createSharedSkills, visitLearningPath as visit } from '../../support/cross-project-fixtures';

describe('Shared skills tables with an incompatible saved sort', () => {
    const sharedWithMeTableSelector = '[data-cy="skillsSharedWithMeCard"] [data-cy="sharedSkillsTable"]';

    beforeEach(() => {
        createCrossProjectContext();
        cy.createSubject(2, 1);
    });

    it('loads shared skills after an incompatible sort was saved', () => {
        cy.request('PUT', '/admin/projects/proj1/skills/skill1/shared/projects/proj2');

        cy.visit('/administrator/projects/proj1/learning-path', {
            onBeforeLoad(win) {
                win.localStorage.setItem('skillsTable-sort-sharedSkillsTable', JSON.stringify({
                    sortOrder: 1,
                    sortBy: 'projectName',
                }));
            },
        });

        cy.get('[data-cy="shareSkillsWithOtherProjectsCard"] [data-cy="sharedSkillsTable"]')
            .should('contain', 'Very Great Skill # 1');
        cy.window().then((win) => {
            expect(JSON.parse(win.localStorage.getItem('skillsTable-sort-sharedSkillsTable')))
                .to.deep.equal({ sortOrder: -1, sortBy: 'skill.name' });
        });

        cy.visit('/administrator/projects/proj2/learning-path');
        cy.get(sharedWithMeTableSelector).should('contain', 'Very Great Skill # 1');
        cy.window().then((win) => {
            expect(JSON.parse(win.localStorage.getItem('skillsTable-sort-sharedWithMeSkillsTable')))
                .to.deep.equal({ sortOrder: -1, sortBy: 'skill.skillId' });
        });
    });
});

describe('Shared skills table pagination and request recovery', () => {
    const outgoingCard = '[data-cy="shareSkillsWithOtherProjectsCard"]';
    const incomingCard = '[data-cy="skillsSharedWithMeCard"]';
    const table = '[data-cy="sharedSkillsTable"]';
    const rows = '[data-pc-section="bodyrow"]';
    const outgoingSortKey = 'skillsTable-sort-sharedSkillsTable';
    const incomingSortKey = 'skillsTable-sort-sharedWithMeSkillsTable';

    const expectFirstSkill = (card, name, rowCount = 5) => {
        cy.get(`${card} ${table} ${rows}`).should('have.length', rowCount)
            .first().should('contain', name);
    };

    const pagingNames = (first, last) => Array.from({ length: Math.abs(last - first) + 1 }, (_, index) =>
        `Paging Skill ${String(first + index * (last >= first ? 1 : -1)).padStart(2, '0')}`);

    const createTwelveShares = () => {
        for (let skill = 1; skill <= 12; skill += 1) {
            cy.createSkill(1, 1, skill, { name: `Paging Skill ${String(skill).padStart(2, '0')}` });
            if (skill > 6) {
                cy.request('PUT', `/admin/projects/proj1/skills/skill${skill}/shared/projects/proj2`);
            }
        }
    };

    const expectSkills = (card, expected, page) => {
        cy.get(`${card} ${rows} td:first-child`).should(($skills) => {
            expect([...$skills].map((skill) => skill.textContent.trim())).to.deep.equal(expected);
        });
        cy.get(`${card} [aria-label="Page ${page}"]`).should('have.attr', 'aria-current', 'page');
    };

    const changePageSize = (card, size) => {
        cy.get(`${card} [aria-label="Rows per page"]`).click();
        cy.get('[role="option"]').contains(new RegExp(`^${size}$`)).click();
    };

    const expectProjects = (card, expected) => {
        cy.get(`${card} ${rows} td:nth-child(2) .flex.flex-col > div:first-child`).should(($projects) => {
            expect([...$projects].map((project) => project.textContent.trim())).to.deep.equal(expected);
        });
    };

    beforeEach(() => {
        createSharedSkills();
        cy.createProject(3, { name: 'Project 3' });
    });

    ['skillName', 'notAField'].forEach((sortBy) => {
        it(`recovers from legacy or invalid outgoing sort ${sortBy}`, () => {
            visit(1, { [outgoingSortKey]: { sortOrder: 1, sortBy } });
            expectFirstSkill(outgoingCard, 'Shared Skill 6');
            cy.reload();
            expectFirstSkill(outgoingCard, 'Shared Skill 6');
        });
    });

    it('recovers from an outgoing query alias saved for the incoming table', () => {
        visit(2, { [incomingSortKey]: { sortOrder: 1, sortBy: 'sharedProject.name' } });
        expectFirstSkill(incomingCard, 'Shared Skill 6');
        cy.reload();
        expectFirstSkill(incomingCard, 'Shared Skill 6');
    });

    it('retains independent valid sort preferences across reloads', () => {
        // Make name ordering differ from ID ordering so the incoming request
        // cannot pass by accidentally using its default skill.skillId sort.
        cy.createSkill(1, 1, 6, { name: 'Aardvark Shared Skill 6' });
        const sorts = {
            [outgoingSortKey]: { sortOrder: 1, sortBy: 'skill.name' },
            [incomingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
        };
        visit(1, sorts);
        expectFirstSkill(outgoingCard, 'Aardvark Shared Skill 6');
        cy.reload();
        expectFirstSkill(outgoingCard, 'Aardvark Shared Skill 6');
        visit(2);
        expectFirstSkill(incomingCard, 'Shared Skill 5');
        cy.reload();
        expectFirstSkill(incomingCard, 'Shared Skill 5');
    });

    [
        { project: 1, card: outgoingCard },
        { project: 2, card: incomingCard },
    ].forEach(({ project, card }) => {
        it(`recovers the ${project === 1 ? 'outgoing' : 'incoming'} table when another session removes the last page`, () => {
            visit(project);
            expectFirstSkill(card, 'Shared Skill 6');
            // Change the dataset without refreshing the current session's paginator.
            cy.request('DELETE', '/admin/projects/proj1/skills/skill1/shared/projects/proj2');
            cy.get(`${card} [aria-label="Page 2"]`).click();
            expectFirstSkill(card, 'Shared Skill 6');
            cy.get(`${card} ${table}`).should('be.visible').and('not.contain', 'Shared Skill 1');
            cy.get(`${card} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
            cy.get(`${card} [aria-label="Page 2"]`).should('not.exist');
            cy.get(`${card} [data-cy="skillsBTableTotalRows"]`).should('have.text', '5');
            cy.get(card).should('not.contain', 'No Skills Available Yet...')
                .and('not.contain', 'Not Selected Yet...');
        });

        it(`shows the empty state when all ${project === 1 ? 'outgoing' : 'incoming'} shares disappear before paging`, () => {
            visit(project);
            expectFirstSkill(card, 'Shared Skill 6');
            for (let skill = 1; skill <= 6; skill += 1) {
                cy.request('DELETE', `/admin/projects/proj1/skills/skill${skill}/shared/projects/proj2`);
            }
            cy.get(`${card} [aria-label="Page 2"]`).click();
            cy.get(card).should('contain', project === 1 ? 'Not Selected Yet...' : 'No Skills Available Yet...');
            cy.get(`${card} ${table}`).should('not.exist');
            cy.get(`${card} [aria-label="Page 1"]`).should('not.exist');
            cy.get(card).should('not.contain', 'Could not load shared skills');
        });

        it(`resets the ${project === 1 ? 'outgoing' : 'incoming'} table to page one when sorting`, () => {
            visit(project);
            expectFirstSkill(card, 'Shared Skill 6');
            cy.get(`${card} [aria-label="Page 2"]`).click();
            expectFirstSkill(card, 'Shared Skill 1', 1);
            cy.get(`${card} th`).contains('Shared Skill').click();
            expectFirstSkill(card, 'Shared Skill 1');
            cy.get(`${card} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
        });

        ['page', 'sort', 'failed page'].forEach((olderRequest) => {
            it(`ignores an older ${olderRequest} response in the ${project === 1 ? 'outgoing' : 'incoming'} table`, () => {
                const endpoint = project === 1 ? 'shared' : 'sharedWithMe';
                let releaseRequest;
                visit(project);
                expectFirstSkill(card, 'Shared Skill 6');

                cy.intercept('GET', `/admin/projects/proj${project}/${endpoint}?*`, (request) => {
                    const isOlderRequest = olderRequest === 'sort'
                        ? request.query.ascending === 'true'
                        : request.query.page === '2';
                    if (isOlderRequest) {
                        request.alias = 'olderTableRequest';
                        return new Cypress.Promise((resolve) => {
                            releaseRequest = () => {
                                if (olderRequest === 'failed page') {
                                    request.reply({ statusCode: 500, body: { explanation: 'Older request failed' } });
                                } else {
                                    request.continue();
                                }
                                resolve();
                            };
                        });
                    }
                    request.alias = 'newerTableRequest';
                });

                if (olderRequest === 'sort') {
                    cy.get(`${card} th`).contains('Shared Skill').click();
                } else {
                    cy.get(`${card} [aria-label="Page 2"]`).click();
                }
                cy.wrap({ ready: () => Boolean(releaseRequest) }).invoke('ready').should('eq', true);

                if (olderRequest === 'sort') {
                    cy.get(`${card} th`).contains('Shared Skill').click();
                    cy.get(`${card} th`).contains('Shared Skill').closest('th')
                        .should('have.attr', 'aria-sort', 'descending');
                } else {
                    cy.get(`${card} [aria-label="Page 1"]`).click();
                }
                cy.wait('@newerTableRequest');
                expectFirstSkill(card, 'Shared Skill 6');
                cy.then(() => releaseRequest());
                cy.wait('@olderTableRequest');
                expectFirstSkill(card, 'Shared Skill 6');
                cy.get(`${card} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
                cy.get(card).should('not.contain', 'Could not load shared skills');
            });
        });

        it(`recovers after the latest ${project === 1 ? 'outgoing' : 'incoming'} table request fails`, () => {
            const endpoint = project === 1 ? 'shared' : 'sharedWithMe';
            let failNextPage = true;
            visit(project, {
                [outgoingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
                [incomingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
            });
            expectFirstSkill(card, 'Shared Skill 6');
            cy.intercept('GET', `/admin/projects/proj${project}/${endpoint}?*`, (request) => {
                if (failNextPage && request.query.page === '2') {
                    failNextPage = false;
                    request.reply({ statusCode: 500, body: { explanation: 'Latest request failed' } });
                }
            });
            cy.get(`${card} [aria-label="Page 2"]`).click();
            cy.get(card).should('contain', 'Could not load shared skills. Please try again.');
            expectFirstSkill(card, 'Shared Skill 6');
            cy.get(`${card} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
            cy.get(`${card} [aria-label="Rows per page"]`).should('have.text', '5');
            cy.get(`${card} th`).contains('Shared Skill').closest('th')
                .should('have.attr', 'aria-sort', 'descending');

            cy.get(`${card} [aria-label="Page 2"]`).click();
            expectFirstSkill(card, 'Shared Skill 1', 1);
            cy.get(`${card} [aria-label="Page 2"]`).should('have.attr', 'aria-current', 'page');
            cy.get(card).should('not.contain', 'Could not load shared skills');
        });

        it(`restores the latest successful page and sort after a failed ${project === 1 ? 'outgoing' : 'incoming'} sort`, () => {
            const endpoint = project === 1 ? 'shared' : 'sharedWithMe';
            let failNextSort = true;
            visit(project, {
                [outgoingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
                [incomingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
            });
            expectFirstSkill(card, 'Shared Skill 6');
            cy.get(`${card} [aria-label="Page 2"]`).click();
            expectFirstSkill(card, 'Shared Skill 1', 1);
            cy.intercept('GET', `/admin/projects/proj${project}/${endpoint}?*`, (request) => {
                if (failNextSort && request.query.ascending === 'true') {
                    failNextSort = false;
                    request.reply({ statusCode: 500, body: { explanation: 'Sort request failed' } });
                }
            });

            cy.get(`${card} th`).contains('Shared Skill').click();
            cy.get(card).should('contain', 'Could not load shared skills. Please try again.');
            expectFirstSkill(card, 'Shared Skill 1', 1);
            cy.get(`${card} [aria-label="Page 2"]`).should('have.attr', 'aria-current', 'page');
            cy.get(`${card} [aria-label="Rows per page"]`).should('have.text', '5');
            cy.get(`${card} th`).contains('Shared Skill').closest('th')
                .should('have.attr', 'aria-sort', 'descending');

            cy.get(`${card} th`).contains('Shared Skill').click();
            expectFirstSkill(card, 'Shared Skill 1');
            cy.get(`${card} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
            cy.get(`${card} th`).contains('Shared Skill').closest('th')
                .should('have.attr', 'aria-sort', 'ascending');
            cy.get(card).should('not.contain', 'Could not load shared skills');
        });

        it(`restores the latest successful page and size after a failed ${project === 1 ? 'outgoing' : 'incoming'} page-size change`, () => {
            const endpoint = project === 1 ? 'shared' : 'sharedWithMe';
            let failNextSizeChange = true;
            visit(project, {
                [outgoingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
                [incomingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
            });
            expectFirstSkill(card, 'Shared Skill 6');
            cy.get(`${card} [aria-label="Page 2"]`).click();
            expectFirstSkill(card, 'Shared Skill 1', 1);
            cy.intercept('GET', `/admin/projects/proj${project}/${endpoint}?*`, (request) => {
                if (failNextSizeChange && request.query.limit === '10') {
                    failNextSizeChange = false;
                    request.reply({ statusCode: 500, body: { explanation: 'Page-size request failed' } });
                }
            });

            changePageSize(card, 10);
            cy.get(card).should('contain', 'Could not load shared skills. Please try again.');
            expectFirstSkill(card, 'Shared Skill 1', 1);
            cy.get(`${card} [aria-label="Rows per page"]`).should('have.text', '5');
            cy.get(`${card} [aria-label="Page 2"]`).should('have.attr', 'aria-current', 'page');
            cy.get(`${card} th`).contains('Shared Skill').closest('th')
                .should('have.attr', 'aria-sort', 'descending');

            changePageSize(card, 10);
            expectFirstSkill(card, 'Shared Skill 6', 6);
            cy.get(`${card} [aria-label="Rows per page"]`).should('have.text', '10');
            cy.get(`${card} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
            cy.get(card).should('not.contain', 'Could not load shared skills');
        });
    });

    it('keeps incoming and outgoing page sizes independent across reloads', () => {
        for (let skill = 1; skill <= 6; skill += 1) {
            cy.createSkill(2, 1, skill, { name: `Incoming Skill ${skill}` });
            cy.request('PUT', `/admin/projects/proj2/skills/skill${skill}/shared/projects/proj1`);
        }

        visit();
        expectFirstSkill(outgoingCard, 'Shared Skill 6');
        expectFirstSkill(incomingCard, 'Incoming Skill 6');

        cy.get(`${outgoingCard} [aria-label="Rows per page"]`).click();
        cy.get('[role="option"]').contains(/^10$/).click();
        expectFirstSkill(outgoingCard, 'Shared Skill 6', 6);
        cy.get(`${incomingCard} [aria-label="Rows per page"]`).should('have.text', '5');
        expectFirstSkill(incomingCard, 'Incoming Skill 6');
        cy.get(`${incomingCard} [aria-label="Page 2"]`).click();
        expectFirstSkill(incomingCard, 'Incoming Skill 1', 1);

        cy.reload();
        cy.get(`${outgoingCard} [aria-label="Rows per page"]`).should('have.text', '10');
        expectFirstSkill(outgoingCard, 'Shared Skill 6', 6);
        cy.get(`${incomingCard} [aria-label="Rows per page"]`).should('have.text', '5');
        expectFirstSkill(incomingCard, 'Incoming Skill 6');
    });

    it('returns to page one after deleting the last row on page two', () => {
        visit();
        expectFirstSkill(outgoingCard, 'Shared Skill 6');
        cy.get(`${outgoingCard} [aria-label="Page 2"]`).click();
        expectFirstSkill(outgoingCard, 'Shared Skill 1', 1);
        cy.get(`${outgoingCard} [data-cy="sharedSkillsTable-removeBtn"]`).click();
        expectFirstSkill(outgoingCard, 'Shared Skill 6');
        cy.get(`${outgoingCard} ${table}`).should('not.contain', 'Shared Skill 1');
        cy.get(`${outgoingCard} [aria-label="Page 2"]`).should('not.exist');
    });

    [
        { project: 1, card: outgoingCard },
        { project: 2, card: incomingCard },
    ].forEach(({ project, card }) => {
        it(`keeps all ${project === 1 ? 'outgoing' : 'incoming'} rows and the active page aligned after later-page sorting`, () => {
            createTwelveShares();
            visit(project, {
                [outgoingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
                [incomingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
            });
            expectSkills(card, pagingNames(12, 8), 1);
            cy.get(`${card} [aria-label="Page 3"]`).click();
            expectSkills(card, pagingNames(2, 1), 3);
            cy.get(`${card} th`).contains('Shared Skill').click();
            expectSkills(card, pagingNames(1, 5), 1);
            cy.get(`${card} [aria-label="Page 2"]`).click();
            expectSkills(card, pagingNames(6, 10), 2);
            cy.get(`${card} th`).contains('Shared Skill').click();
            expectSkills(card, pagingNames(12, 8), 1);
            cy.get(`${card} [aria-label="Page 2"]`).click();
            expectSkills(card, pagingNames(7, 3), 2);
        });

        it(`recovers a removed ${project === 1 ? 'outgoing' : 'incoming'} final page while multiple pages remain`, () => {
            createTwelveShares();
            visit(project, {
                [outgoingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
                [incomingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
            });
            expectSkills(card, pagingNames(12, 8), 1);
            // Simulate another session changing the dataset without refreshing this paginator.
            cy.request('DELETE', '/admin/projects/proj1/skills/skill1/shared/projects/proj2');
            cy.request('DELETE', '/admin/projects/proj1/skills/skill2/shared/projects/proj2');
            cy.get(`${card} [aria-label="Page 3"]`).click();
            expectSkills(card, pagingNames(7, 3), 2);
            cy.get(`${card} [data-cy="skillsBTableTotalRows"]`).should('have.text', '10');
            cy.get(`${card} [aria-label="Page 3"]`).should('not.exist');
            cy.get(`${card} [aria-label="Page 1"]`).click();
            expectSkills(card, pagingNames(12, 8), 1);
        });
    });

    it('aligns outgoing rows and the active page after deleting on a later page with multiple pages remaining', () => {
        createTwelveShares();
        visit(1, { [outgoingSortKey]: { sortOrder: -1, sortBy: 'skill.name' } });
        expectSkills(outgoingCard, pagingNames(12, 8), 1);
        cy.get(`${outgoingCard} [aria-label="Page 3"]`).click();
        expectSkills(outgoingCard, pagingNames(2, 1), 3);
        cy.get(`${outgoingCard} ${rows}`).contains('Paging Skill 01').closest('tr')
            .find('[data-cy="sharedSkillsTable-removeBtn"]').click();
        expectSkills(outgoingCard, pagingNames(12, 8), 1);
        cy.get(`${outgoingCard} [data-cy="skillsBTableTotalRows"]`).should('have.text', '11');
        cy.get(`${outgoingCard} [aria-label="Page 3"]`).click();
        expectSkills(outgoingCard, ['Paging Skill 02'], 3);
        cy.get(`${outgoingCard} [data-cy="sharedSkillsTable-removeBtn"]`).click();
        expectSkills(outgoingCard, pagingNames(12, 8), 1);
        cy.get(`${outgoingCard} [aria-label="Page 3"]`).should('not.exist');
        cy.get(`${outgoingCard} [aria-label="Page 2"]`).click();
        expectSkills(outgoingCard, pagingNames(7, 3), 2);
    });

    it('retains the incoming total across pages and page sizes with count left and controls right below the rows', () => {
        createTwelveShares();
        visit(2, { [incomingSortKey]: { sortOrder: -1, sortBy: 'skill.name' } });
        const count = `${incomingCard} [data-cy="skillsBTableTotalRows"]`;
        expectSkills(incomingCard, pagingNames(12, 8), 1);
        cy.get(count).should('be.visible').and('have.text', '12');
        cy.get(`${incomingCard} [aria-label="Page 3"]`).click();
        expectSkills(incomingCard, pagingNames(2, 1), 3);
        cy.get(count).should('have.text', '12');
        changePageSize(incomingCard, 10);
        expectSkills(incomingCard, pagingNames(2, 1), 2);
        cy.get(count).should('have.text', '12');
        cy.get(`${incomingCard} [aria-label="Page 1"]`).click();
        expectSkills(incomingCard, pagingNames(12, 3), 1);
        cy.get(count).should('have.text', '12');
        cy.get(`${incomingCard} ${table}`).should(($table) => {
            const countRect = $table[0].querySelector('[data-pc-section="contentstart"]').getBoundingClientRect();
            const controlsRect = $table[0].querySelector('[aria-label="Pagination Controls for table with id of sharedWithMeSkillsTable"] [data-pc-section="content"]').getBoundingClientRect();
            const tableRect = $table[0].getBoundingClientRect();
            const bodyRect = $table[0].querySelector('tbody').getBoundingClientRect();
            expect(countRect.top).to.be.at.least(bodyRect.bottom);
            expect(controlsRect.top).to.be.at.least(bodyRect.bottom);
            expect(countRect.right).to.be.lessThan(controlsRect.left);
            expect(countRect.left - tableRect.left).to.be.lessThan(32);
            expect(tableRect.right - controlsRect.right).to.be.lessThan(32);
        });
    });

    [
        { project: 1, card: outgoingCard, otherCard: incomingCard },
        { project: 2, card: incomingCard, otherCard: outgoingCard },
    ].forEach(({ project, card, otherCard }) => {
        it(`changes the ${project === 1 ? 'outgoing' : 'incoming'} page size on a later page without affecting the other table`, () => {
            for (let skill = 1; skill <= 12; skill += 1) {
                cy.createSkill(1, 1, skill, { name: `Paging Skill ${String(skill).padStart(2, '0')}` });
                if (skill > 6) {
                    cy.request('PUT', `/admin/projects/proj1/skills/skill${skill}/shared/projects/proj2`);
                }
            }
            for (let skill = 1; skill <= 6; skill += 1) {
                cy.createSkill(2, 1, skill, { name: `Reverse Skill ${skill}` });
                cy.request('PUT', `/admin/projects/proj2/skills/skill${skill}/shared/projects/proj1`);
            }
            visit(project, {
                [outgoingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
                [incomingSortKey]: { sortOrder: -1, sortBy: 'skill.name' },
            });
            expectFirstSkill(card, 'Paging Skill 12');
            expectFirstSkill(otherCard, 'Reverse Skill 6');
            cy.get(`${card} [aria-label="Page 3"]`).click();
            expectFirstSkill(card, 'Paging Skill 02', 2);
            changePageSize(card, 10);
            cy.get(`${card} [aria-label="Rows per page"]`).should('have.text', '10');
            expectFirstSkill(card, 'Paging Skill 02', 2);
            cy.get(`${card} [aria-label="Page 2"]`).should('have.attr', 'aria-current', 'page');
            cy.get(`${card} [aria-label="Page 3"]`).should('not.exist');
            cy.get(`${card} [aria-label="Page 1"]`).click();
            expectFirstSkill(card, 'Paging Skill 12', 10);
            cy.get(`${otherCard} [aria-label="Rows per page"]`).should('have.text', '5');
            cy.get(`${otherCard} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
            expectFirstSkill(otherCard, 'Reverse Skill 6');
        });
    });

    it('sorts outgoing projects in both directions including All Projects and resets the page', () => {
        cy.updateProject(2, { name: 'Zulu Project' });
        cy.updateProject(3, { name: 'Alpha Project' });
        cy.request('PUT', '/admin/projects/proj1/skills/skill6/shared/projects/proj3');
        cy.createSkill(1, 1, 7, { name: 'Shared Skill 7' });
        cy.request('PUT', '/admin/projects/proj1/skills/skill7/shared/projects/ALL_SKILLS_PROJECTS');
        visit();
        cy.get(`${outgoingCard} [aria-label="Page 2"]`).click();
        cy.get(`${outgoingCard} ${rows}`).should('have.length', 3);
        cy.get(`${outgoingCard} th`).contains(/^Project$/).click();
        cy.get(`${outgoingCard} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
        expectProjects(outgoingCard, ['Alpha Project', ...Array(4).fill('Zulu Project')]);
        changePageSize(outgoingCard, 10);
        expectProjects(outgoingCard, ['Alpha Project', ...Array(6).fill('Zulu Project'), 'All Projects']);
        cy.get(`${outgoingCard} th`).contains(/^Project$/).click();
        expectProjects(outgoingCard, ['All Projects', ...Array(6).fill('Zulu Project'), 'Alpha Project']);
    });

    it('sorts incoming source projects in both directions and resets the page', () => {
        cy.updateProject(1, { name: 'Zulu Project' });
        cy.updateProject(3, { name: 'Alpha Project' });
        cy.createSubject(3, 1);
        cy.createSkill(3, 1, 1, { name: 'Alpha source skill' });
        cy.request('PUT', '/admin/projects/proj3/skills/skill1/shared/projects/proj2');
        visit(2);
        cy.get(`${incomingCard} [aria-label="Page 2"]`).click();
        cy.get(`${incomingCard} ${rows}`).should('have.length', 2);
        cy.get(`${incomingCard} th`).contains(/^Project$/).click();
        cy.get(`${incomingCard} [aria-label="Page 1"]`).should('have.attr', 'aria-current', 'page');
        expectProjects(incomingCard, ['Alpha Project', ...Array(4).fill('Zulu Project')]);
        changePageSize(incomingCard, 10);
        expectProjects(incomingCard, ['Alpha Project', ...Array(6).fill('Zulu Project')]);
        cy.get(`${incomingCard} th`).contains(/^Project$/).click();
        expectProjects(incomingCard, [...Array(6).fill('Zulu Project'), 'Alpha Project']);
    });
});
