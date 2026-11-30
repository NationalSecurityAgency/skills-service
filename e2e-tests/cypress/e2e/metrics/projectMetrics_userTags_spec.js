/*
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
import { matchMetricsSnapshot, visitMetricsSnapshotPage } from '../../support/metrics-snapshot-helpers';
var moment = require('moment-timezone');

describe('Metrics Using User Tags Tests', () => {

    const tableTagKey = 'dutyOrganization';
    const chartTagKey = 'adminOrganization';
    const userTagsTableSelector = `[data-cy="userTagsTable-${tableTagKey}"]`;
    const usersTableSelector = '[data-cy=usersTable]'

    const createTags = (numTags, tagKey, projectNum = 1, userPrefix = 'user') => {
        for (let i = 0; i < numTags; i += 1) {
            const userId = `${userPrefix}${i}`;
            cy.reportSkill(projectNum, 1, userId, 'now');

            const tags = [];
            for (let j = 0; j <= i; j += 1) {
                tags.push(`tag${j}`);
            }
            cy.addUserTag(userId, tagKey, tags);
        }
    };

    Cypress.Commands.add('prevMonth', () => {
        cy.get('[data-pc-section="panel"] [data-pc-section="calendar"] [data-pc-name="pcprevbutton"]').click()
        cy.wait(150);
    });
    Cypress.Commands.add('setDay', (dayNum) => {
        let re = new RegExp(String.raw`^${dayNum}$`)
        cy.get('[data-pc-section="panel"] [data-pc-section="calendar"] [data-pc-section="day"]').contains(re).click()
    });

    after(() => {
        Cypress.expose('disableResetDb', false);
    });

    before(() => {
        Cypress.expose('disableResetDb', true);
        cy.resetDb();

        cy.logout();
        cy.fixture('vars.json')
            .then((vars) => {
                cy.login(vars.defaultUser, vars.defaultPass);
            });

        cy.createProject(1);
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1);

        // Isolate the 17-row pagination fixture without configuring another tag key.
        cy.createProject(2);
        cy.createSubject(2, 1);
        cy.createSkill(2, 1, 1);

        cy.logout();
        cy.fixture('vars.json')
            .then((vars) => {
                cy.login(vars.rootUser, vars.defaultPass);
            });

        Cypress.Commands.add('addUserTag', (userId, tagKey, tags) => {
            cy.request('POST', `/root/users/${userId}/tags/${tagKey}`, { tags });
        });

        createTags(21, chartTagKey);
        createTags(25, tableTagKey);
        createTags(17, tableTagKey, 2, 'pagingUser');

        cy.logout();
        cy.fixture('vars.json')
            .then((vars) => {
                cy.login(vars.defaultUser, vars.defaultPass);
            });

    });

    beforeEach(() => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.maxIdLength = 50;
                res.send(conf);
            });
        })
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                // Override presentation, not the backend's configured disclosure keys.
                conf.projectMetricsTagCharts = JSON.stringify([
                    { key: tableTagKey, type: 'table', title: 'Many Values', tagLabel: 'Best Label' },
                    { key: chartTagKey, type: 'bar', title: 'Some Values' },
                ]);
                res.send(conf);
            });
        })
            .as('getConfig');
        cy.viewport(1200, 1000);
    });

    if (!Cypress.expose('oauthMode')) {
        it('user tag table', () => {
            cy.visit('/administrator/projects/proj1/');
            cy.wait('@getConfig');

            cy.clickNav('Metrics');
            cy.get('[data-cy="userTagTableCard"] [data-pc-section="header"]')
                .contains('Many Values');
            cy.get(`${userTagsTableSelector} th`)
                .contains('Best Label');
            cy.get(`${userTagsTableSelector} th`)
                .contains('# Users');

            const expected = [];
            for (let i = 0; i < 25; i += 1) {
                expected.push([
                    {
                        colIndex: 0,
                        value: `tag${i}`
                    },
                    {
                        colIndex: 1,
                        value: `${25 - i}`
                    }
                ]);
            }

            // test values and paging
            cy.validateTable(userTagsTableSelector, expected, 10);
        });

        it('user tag table - ability to sort by tag', () => {
            cy.visit('/administrator/projects/proj1/');
            cy.wait('@getConfig');

            cy.clickNav('Metrics');
            cy.get('[data-cy="userTagTableCard"] [data-pc-section="header"]')
              .contains('Many Values');

            cy.get(`${userTagsTableSelector} th`)
              .contains('# Users')
              .click();

            const expected = [];
            for (let i = 0; i < 10; i += 1) {
                expected.push([
                    {
                        colIndex: 1,
                        value: `${1 + i}`
                    }
                ]);
            }
            cy.validateTable(userTagsTableSelector, expected, 10, true, 25);

            cy.get(`${userTagsTableSelector} th`)
              .contains('Best Label')
              .click();
            const expected2 = [
                [{
                    colIndex: 0,
                    value: 'tag0'
                }],
                [{
                    colIndex: 0,
                    value: 'tag1'
                }],
                [{
                    colIndex: 0,
                    value: 'tag10'
                }],
                [{
                    colIndex: 0,
                    value: 'tag11'
                }],
                [{
                    colIndex: 0,
                    value: 'tag12'
                }],
                [{
                    colIndex: 0,
                    value: 'tag13'
                }],
                [{
                    colIndex: 0,
                    value: 'tag14'
                }],
                [{
                    colIndex: 0,
                    value: 'tag15'
                }],
                [{
                    colIndex: 0,
                    value: 'tag16'
                }],
                [{
                    colIndex: 0,
                    value: 'tag17'
                }],
            ];
            cy.validateTable(userTagsTableSelector, expected2, 10, true, 25);
        });

        it('user tag table - filter by tag - press button', () => {
            cy.visit('/administrator/projects/proj1/');
            cy.wait('@getConfig');

            cy.clickNav('Metrics');
            cy.get('[data-cy="userTagTableCard"] [data-pc-section="header"]')
                .contains('Many Values');
            cy.get(`[data-cy="userTagTable-${tableTagKey}-tagFilter"]`)
                .type('aG2');
            cy.get(`[data-cy="userTagTable-${tableTagKey}-filterBtn"]`)
                .click();

            const expected2 = [
                [{
                    colIndex: 0,
                    value: 'tag2'
                }],
                [{
                    colIndex: 0,
                    value: 'tag20'
                }],
                [{
                    colIndex: 0,
                    value: 'tag21'
                }],
                [{
                    colIndex: 0,
                    value: 'tag22'
                }],
                [{
                    colIndex: 0,
                    value: 'tag23'
                }],
                [{
                    colIndex: 0,
                    value: 'tag24'
                }],
            ];
            cy.validateTable(userTagsTableSelector, expected2, 10);
        });

        it('user tag table - filter by tag - press enter', () => {
            cy.visit('/administrator/projects/proj1/');
            cy.wait('@getConfig');

            cy.clickNav('Metrics');
            cy.get('[data-cy="userTagTableCard"] [data-pc-section="header"]')
                .contains('Many Values');
            cy.get(`[data-cy="userTagTable-${tableTagKey}-tagFilter"]`)
                .type('aG2{enter}');

            const expected2 = [
                [{
                    colIndex: 0,
                    value: 'tag2'
                }],
                [{
                    colIndex: 0,
                    value: 'tag20'
                }],
                [{
                    colIndex: 0,
                    value: 'tag21'
                }],
                [{
                    colIndex: 0,
                    value: 'tag22'
                }],
                [{
                    colIndex: 0,
                    value: 'tag23'
                }],
                [{
                    colIndex: 0,
                    value: 'tag24'
                }],
            ];
            cy.validateTable(userTagsTableSelector, expected2, 10);
        });

        it('user tag table - filter by date', () => {
            cy.visit('/administrator/projects/proj1/metrics');
            cy.wait('@getConfig');

            cy.get('[data-cy="userTagTableCard"] [data-pc-section="header"]').contains('Many Values');

            // The DatePicker wrapper can be clicked while its input is still disabled by the initial load.
            cy.get(`[data-cy="${tableTagKey}-metricsDateFilter"] input`).should('be.enabled').click()
            cy.get('[data-pc-section="panel"] [data-pc-section="calendar"]').should('be.visible')
            cy.prevMonth()
            cy.setDay(1)
            cy.setDay(1)

            cy.get(`[data-cy="userTagTable-${tableTagKey}-filterBtn"]`).click();

            cy.get(userTagsTableSelector).contains('There are no records to show');

            cy.get(`[data-cy="userTagTable-${tableTagKey}-clearBtn"]`).click();

            const expected = [];
            for (let i = 0; i < 25; i += 1) {
                expected.push([
                    {
                        colIndex: 0,
                        value: `tag${i}`
                    },
                    {
                        colIndex: 1,
                        value: `${25 - i}`
                    }
                ]);
            }

            // test values and paging
            cy.validateTable(userTagsTableSelector, expected, 10);
        });

        it('user tag table - clear filter', () => {
            cy.visit('/administrator/projects/proj1/metrics');
            cy.wait('@getConfig');

            cy.get('[data-cy="userTagTableCard"] [data-pc-section="header"]')
                .contains('Many Values');
            cy.get(`[data-cy="userTagTable-${tableTagKey}-tagFilter"]`)
                .type('aG2{enter}');
            cy.get(`${userTagsTableSelector}`)
                .contains('Total Rows: 6');

            cy.get(`[data-cy="userTagTable-${tableTagKey}-clearBtn"]`)
                .click();
            cy.get(`${userTagsTableSelector}`)
                .contains('Total Rows: 25');
        });

        it('bar chart', () => {
            visitMetricsSnapshotPage('/administrator/projects/proj1/metrics');
            cy.wait('@getConfig');

            cy.get('[data-cy="userTagChart"] [data-pc-section="header"]')
                .contains('Some Values (Top 20)');
            matchMetricsSnapshot('[data-cy="userTagChart"]')
        });

        it('navigate to user tag metrics', () => {
            cy.reportSkill(1, 1, 'notInMetrics1', 'now');
            cy.reportSkill(1, 1, 'notInMetrics2', 'now');
            cy.reportSkill(1, 1, 'notInMetrics3', 'now');

            cy.intercept('**distinctUsersOverTimeForProject**').as('distinctUsersOverTimeForProject');
            cy.intercept('**numUsersPerTagBuilder**').as('numUsersPerTagBuilder');
            visitMetricsSnapshotPage('/administrator/projects/proj1/metrics');

            cy.get('[data-cy="usersTimeChart_animationCompleted"]')
            cy.wait('@getConfig');
            cy.wait('@distinctUsersOverTimeForProject');
            cy.wait('@numUsersPerTagBuilder');
            cy.wait('@numUsersPerTagBuilder');
            cy.get('[data-cy="userTagTableCard"] [data-pc-section="header"]').contains('Many Values');
            cy.get(`${userTagsTableSelector} th`).contains('Best Label');
            cy.get(`${userTagsTableSelector} th`).contains('# Users');

            cy.intercept('**numUsersPerLevelChartBuilder**').as('numUsersPerLevelChartBuilder')
            cy.get(`${userTagsTableSelector} [data-cy="userTagTable-${tableTagKey}_viewMetricsLink"]`).first().click();
            cy.wait('@numUsersPerLevelChartBuilder')
            matchMetricsSnapshot('[data-cy="levelsChart"]')

            cy.intercept(`/admin/projects/proj1/userTags/${tableTagKey}/tag0/users*`).as('getUsers');
            cy.get(`${usersTableSelector}`).contains('User').click();
            cy.wait('@getUsers')

            cy.get('[data-cy="levelsChart"] [data-pc-section="header"]').contains('Overall Levels for Best Label: tag0')
            cy.get('[data-cy="usersTableMetric"] [data-pc-section="header"]').contains('Users for Best Label: tag0')

            cy.get('[data-cy="usr_progress-user0"] [data-cy="progressPercent"]').should('have.text', '50%')
            cy.get('[data-cy="usr_progress-user0"] [data-cy="progressCurrentPoints"]').should('have.text', '100')
            cy.get('[data-cy="usr_progress-user0"] [data-cy="progressTotalPoints"]').should('have.text', '200')
            cy.get('[data-cy="usersTable"] [data-cy="skillsBTableTotalRows"]').should('have.text', '25')

            cy.get('[data-cy="breadcrumb-Metrics"]').click()
            cy.get('[data-cy="usersTimeChart_animationCompleted"]')
            cy.wait('@distinctUsersOverTimeForProject');
            cy.wait('@numUsersPerTagBuilder');
            cy.wait('@numUsersPerTagBuilder');
            cy.get('[data-pc-name="progressspinner"]').should('not.exist')
            cy.get(`[data-cy="cell_tagValue-tag5"] [data-cy="userTagTable-${tableTagKey}_viewMetricsLink"]`).click()
            cy.get('[data-cy="usersTable"] [data-cy="skillsBTableTotalRows"]').should('have.text', '20')
            cy.get('[data-cy="users-userTagFilter"]').should('not.exist')
        });

        it('ensure user tag metrics table pages appropriately when second page has fewer results', () => {
            cy.intercept('GET', '/public/config', (req) => {
                req.reply((res) => {
                    const conf = res.body;
                    conf.projectMetricsTagCharts = JSON.stringify([
                        { key: tableTagKey, type: 'table', title: 'Some New Tag', tagLabel: 'New' },
                    ]);
                    res.send(conf);
                });
            }).as('getConfig');

            cy.visit('/administrator/projects/proj2/metrics');
            cy.wait('@getConfig');

            cy.get('[data-cy="userTagTableCard"] [data-pc-section="header"]').contains('Some New Tag');

            const newTagsTableSelector = userTagsTableSelector;
            const expectedPage1 = [
                    [{ colIndex: 0, value: `tag0` }, { colIndex: 1, value: `17` } ],
                    [{ colIndex: 0, value: `tag1` }, { colIndex: 1, value: `16` } ],
                    [{ colIndex: 0, value: `tag2` }, { colIndex: 1, value: `15` } ],
                    [{ colIndex: 0, value: `tag3` }, { colIndex: 1, value: `14` } ],
                    [{ colIndex: 0, value: `tag4` }, { colIndex: 1, value: `13` } ],
                    [{ colIndex: 0, value: `tag5` }, { colIndex: 1, value: `12` } ],
                    [{ colIndex: 0, value: `tag6` }, { colIndex: 1, value: `11` } ],
                    [{ colIndex: 0, value: `tag7` }, { colIndex: 1, value: `10` } ],
                    [{ colIndex: 0, value: `tag8` }, { colIndex: 1, value: `9` } ],
                    [{ colIndex: 0, value: `tag9` }, { colIndex: 1, value: `8` } ]
            ];

            const expectedPage2 = [
                [{ colIndex: 0, value: `tag10` }, { colIndex: 1, value: `7` } ],
                [{ colIndex: 0, value: `tag11` }, { colIndex: 1, value: `6` } ],
                [{ colIndex: 0, value: `tag12` }, { colIndex: 1, value: `5` } ],
                [{ colIndex: 0, value: `tag13` }, { colIndex: 1, value: `4` } ],
                [{ colIndex: 0, value: `tag14` }, { colIndex: 1, value: `3` } ],
                [{ colIndex: 0, value: `tag15` }, { colIndex: 1, value: `2` } ],
                [{ colIndex: 0, value: `tag16` }, { colIndex: 1, value: `1` } ],
            ];

            cy.validateTable(newTagsTableSelector, expectedPage1, 10, true, 17);

            cy.get(`${newTagsTableSelector} [data-pc-name="pcpaginator"] [aria-label="Page 2"]`).click();

            cy.validateTable(newTagsTableSelector, expectedPage2, 7, true, 17);

        });
    }
});
