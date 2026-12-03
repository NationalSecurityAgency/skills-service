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

describe('Metrics Tests - Achievements', () => {
    const exportedFileName = `cypress/downloads/proj1-achievements-${moment.utc().format('YYYY-MM-DD')}.xlsx`;

    before(() => {
        Cypress.Commands.add('addUserTag', (userId, tagKey, tags) => {
            cy.request('POST', `/root/users/${userId}/tags/${tagKey}`, { tags });
        });
    })

    beforeEach(() => {
        Cypress.Commands.add('filterNextMonth', () => {
            cy.get('[data-pc-section="panel"] [data-pc-section="calendar"] [data-pc-name="pcnextbutton"]').click()
            cy.wait(150);
        });
        Cypress.Commands.add('filterPrevMonth', () => {
            cy.get('[data-pc-section="panel"] [data-pc-section="calendar"] [data-pc-name="pcprevbutton"]').click()
            cy.wait(150);
        });
        Cypress.Commands.add('filterSetDay', (dayNum) => {
            cy.get('[data-pc-section="panel"] [data-pc-section="calendar"] [data-pc-section="day"]').contains(`${dayNum}`).click()
        });
        Cypress.Commands.add('filterSetYear', (yearNum) => {
            cy.get('[data-pc-section="panel"] [data-pc-section="calendar"] [data-pc-section="selectyear"]').click()
            cy.get('[data-pc-section="panel"] [data-pc-section="year"]').contains(yearNum).click()
        })
        Cypress.Commands.add('filterSetMonth', (month) => {
            cy.get('[data-pc-section="panel"] [data-pc-section="month"]').contains(month).click()
        })

        cy.request('POST', '/app/projects/proj1', {
            projectId: 'proj1',
            name: 'proj1'
        });
        cy.cleanupDownloadsDir()

        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.usersTableAdditionalUserTagKey = null;
                res.send(conf);
            });
        }).as('loadConfig');

    });

    it('overall levels - empty', () => {
        cy.intercept('**userAchievementsChartBuilder**').as('userAchievementsChartBuilder')
        cy.visit('/administrator/projects/proj1/metrics/achievements');
        cy.wait('@userAchievementsChartBuilder')

        cy.get('[data-cy=levelsChart] [data-pc-name="chart"]')

        cy.get('[data-cy=levelsChart]')
            .contains('No one reached Level 1 yet...');
    });

    it('overall levels - users in all levels', () => {
        cy.intercept('/admin/projects/proj1/metrics/numUsersPerLevelChartBuilder',
            {
                statusCode: 200,
                body: [{
                    'value': 'Level 1',
                    'count': 6251
                }, {
                    'value': 'Level 2',
                    'count': 4521
                }, {
                    'value': 'Level 3',
                    'count': 3525
                }, {
                    'value': 'Level 4',
                    'count': 1254
                }, {
                    'value': 'Level 5',
                    'count': 754
                }],
            })
            .as('getLevels');

        cy.intercept('**userAchievementsChartBuilder**').as('userAchievementsChartBuilder')
        visitMetricsSnapshotPage('/administrator/projects/proj1/metrics/achievements');
        cy.wait('@userAchievementsChartBuilder')

        cy.get('[data-cy=levelsChart] [data-pc-name="chart"]')

        matchMetricsSnapshot('[data-cy=levelsChart] [data-pc-name="chart"]')
    });

    it('achievements table - empty table', () => {
        cy.visit('/administrator/projects/proj1/metrics/achievements');

        cy.get('[data-cy=achievementsNavigator]')
            .contains('There are no records to show');
    });

    it('achievements table - few rows', () => {
        cy.viewport(1500, 750);

        cy.intercept('/admin/projects/proj1/metrics/userAchievementsChartBuilder?**')
            .as('userAchievementsChartBuilder');

        cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
            projectId: 'proj1',
            subjectId: 'subj1',
            name: 'Interesting Subject 1',
        });

        const numSkills = 5;
        for (let skillsCounter = 1; skillsCounter <= numSkills; skillsCounter += 1) {
            cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill${skillsCounter}`, {
                projectId: 'proj1',
                subjectId: 'subj1',
                skillId: `skill${skillsCounter}`,
                name: `Very Great Skill # ${skillsCounter}`,
                pointIncrement: '150',
                numPerformToCompletion: skillsCounter < 3 ? '1' : '200',
            });
        }
        cy.createSkillsGroup(1, 1, 6, { enabled: true});
        cy.addSkillToGroup(1, 1, 6, 7, {
            pointIncrement: '100',
            numPerformToCompletion: '1',
            pointIncrementInterval: 0
        });
        cy.addSkillToGroup(1, 1, 6, 8, {
            pointIncrement: '100',
            numPerformToCompletion: '1',
            pointIncrementInterval: 0
        });

        const m = moment.utc('2020-09-12 11', 'YYYY-MM-DD HH');
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(1, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill2`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(2, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill7`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(3, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill8`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(4, 'day')
                .format('x')
        });

        cy.visit('/administrator/projects/proj1/metrics/achievements');
        cy.wait('@userAchievementsChartBuilder');

        const tableSelector = '[data-cy=achievementsNavigator-table]';
        cy.validateTable(tableSelector, [
            [ { colIndex: 0, value: 'user0Good@skills.org' },
              { colIndex: 1, value: 'Skill' },
              { colIndex: 2, value: 'Very Great Skill # 1' },
              { colIndex: 3, value: 'N/A' }, { colIndex: 4, value: '2020-09-11 11:00' }
            ],
            [ { colIndex: 0, value: 'user0Good@skills.org' },
              { colIndex: 1, value: 'Skill' },
              { colIndex: 2, value: 'Very Great Skill # 2' },
              { colIndex: 3, value: 'N/A' }, { colIndex: 4, value: '2020-09-10 11:00' }
            ],
            [ { colIndex: 0, value: 'user0Good@skills.org' },
              { colIndex: 1, value: 'Group' },
              { colIndex: 2, value: 'Awesome Group 6 Subj1' },
              { colIndex: 3, value: 'N/A' }, { colIndex: 4, value: '2020-09-09 11:00' }
            ],
            [ { colIndex: 0, value: 'user0Good@skills.org' },
              { colIndex: 1, value: 'Skill' },
              { colIndex: 2, value: 'Very Great Skill 7' },
              { colIndex: 3, value: 'N/A' }, { colIndex: 4, value: '2020-09-09 11:00' }
            ],
            [ { colIndex: 0, value: 'user0Good@skills.org' },
              { colIndex: 1, value: 'Skill' },
              { colIndex: 2, value: 'Very Great Skill 8' },
              { colIndex: 3, value: 'N/A' }, { colIndex: 4, value: '2020-09-08 11:00' }
            ],
        ]);

        // export achievements and verify that the file exists
        cy.readFile(exportedFileName).should('not.exist');
        cy.get('[data-cy="exportAchievementsTableBtn"]').click();
        cy.readFile(exportedFileName).should('exist');
    });

    it('achievements table - validate the link to user client display', () => {
        cy.intercept('/admin/projects/proj1/metrics/userAchievementsChartBuilder?**')
            .as('userAchievementsChartBuilder');

        cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
            projectId: 'proj1',
            subjectId: 'subj1',
            name: 'Interesting Subject 1',
        });

        const numSkills = 5;
        for (let skillsCounter = 1; skillsCounter <= numSkills; skillsCounter += 1) {
            cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill${skillsCounter}`, {
                projectId: 'proj1',
                subjectId: 'subj1',
                skillId: `skill${skillsCounter}`,
                name: `Very Great Skill # ${skillsCounter}`,
                pointIncrement: '150',
                numPerformToCompletion: skillsCounter < 3 ? '1' : '200',
            });
        }
        ;

        const m = moment.utc('2020-09-12 11', 'YYYY-MM-DD HH');
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'user0good@skills.org',
            timestamp: m.clone()
                .subtract(1, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill2`, {
            userId: 'user0good@skills.org',
            timestamp: m.clone()
                .subtract(4, 'day')
                .format('x')
        });

        cy.visit('/administrator/projects/proj1/metrics/achievements');
        cy.wait('@userAchievementsChartBuilder');

        const tableSelector = '[data-cy=achievementsNavigator-table]';
        cy.validateTable(tableSelector, [
            [{
                colIndex: 0,
                value: 'user0good@skills.org'
            }, {
                colIndex: 1,
                value: 'Skill'
            }, {
                colIndex: 2,
                value: 'Very Great Skill # 1'
            }, {
                colIndex: 3,
                value: 'N/A'
            }, {
                colIndex: 4,
                value: '2020-09-11 11:00'
            }],
            [{
                colIndex: 0,
                value: 'user0good@skills.org'
            }, {
                colIndex: 1,
                value: 'Skill'
            }, {
                colIndex: 2,
                value: 'Very Great Skill # 2'
            }, {
                colIndex: 3,
                value: 'N/A'
            }, {
                colIndex: 4,
                value: '2020-09-08 11:00'
            }],
        ]);

        cy.get(`${tableSelector} tbody tr`)
            .should('have.length', 2)
            .as('cyRows');
        cy.get('@cyRows')
            .eq(0)
            .find('td')
            .as('row');
        cy.get('@row')
            .eq(0)
            .find('[data-cy=achievementsNavigator-clientDisplayBtn]')
            .click();

        cy.url()
            .should('include', '/users/user0good@skills.org');
        cy.get('[data-cy=subPageHeader]')
            .contains('User\'s Display');
        // userId has lowercase "g" while userIdForDisplay has uppercase "G"; this must be userId
        cy.get('[data-cy=pageHeader]')
            .contains('user0good@skills.org');
    });

    it('achievements table - sorting', () => {
        cy.intercept('/admin/projects/proj1/metrics/userAchievementsChartBuilder?**')
            .as('userAchievementsChartBuilder');

        cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
            projectId: 'proj1',
            subjectId: 'subj1',
            name: 'Interesting Subject 1',
        });

        const numSkills = 1;
        for (let skillsCounter = 1; skillsCounter <= numSkills; skillsCounter += 1) {
            cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill${skillsCounter}`, {
                projectId: 'proj1',
                subjectId: 'subj1',
                skillId: `skill${skillsCounter}`,
                name: `Very Great Skill # ${skillsCounter}`,
                pointIncrement: '150',
                numPerformToCompletion: '15',
            });
        }
        ;

        const m = moment.utc('2020-09-12 11', 'YYYY-MM-DD HH');

        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(1, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(2, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'another@skills.org',
            timestamp: m.clone()
                .subtract(3, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'another@skills.org',
            timestamp: m.clone()
                .subtract(4, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'another@skills.org',
            timestamp: m.clone()
                .subtract(5, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'thereYouGo@skills.org',
            timestamp: m.clone()
                .subtract(6, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'thereYouGo@skills.org',
            timestamp: m.clone()
                .subtract(7, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'thereYouGo@skills.org',
            timestamp: m.clone()
                .subtract(8, 'day')
                .format('x')
        });

        cy.visit('/administrator/projects/proj1/metrics/achievements');
        cy.wait('@userAchievementsChartBuilder');

        // default is descending by date
        const tableSelector = '[data-cy=achievementsNavigator-table]';
        const expected = [
            [{
                colIndex: 4,
                value: '2020-09-11 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-11 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-09 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-09 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-06 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-06 11:00'
            }],
        ];
        cy.validateTable(tableSelector, expected);

        cy.get('[data-cy=achievementsNavigator-table] th')
            .contains('Date')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        const expectedReversed = [...expected].reverse();
        cy.validateTable(tableSelector, expectedReversed);

        cy.get('[data-cy=achievementsNavigator-table] th')
            .contains('Username')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        const expectedUsers = [
            [{
                colIndex: 0,
                value: 'another@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'another@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'thereYouGo@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'thereYouGo@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
        ];
        cy.validateTable(tableSelector, expectedUsers);

        cy.get('[data-cy=achievementsNavigator-table] th')
            .contains('Username')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [...expectedUsers].reverse());
    });

    it('achievements table - filtering', () => {
        cy.viewport(1200, 1400)
        cy.intercept('/admin/projects/proj1/metrics/userAchievementsChartBuilder?**')
            .as('userAchievementsChartBuilder');

        cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
            projectId: 'proj1',
            subjectId: 'subj1',
            name: 'Interesting Subject 1',
        });

        cy.request('POST', '/admin/projects/proj1/subjects/subj2', {
            projectId: 'proj1',
            subjectId: 'subj2',
            name: 'Other Subject 2',
        });

        cy.request('POST', '/admin/projects/proj1/subjects/subj3', {
            projectId: 'proj1',
            subjectId: 'subj3',
            name: 'Other Subject 3',
        });

        const numSkills = 3;
        for (let skillsCounter = 1; skillsCounter <= numSkills; skillsCounter += 1) {
            cy.request('POST', `/admin/projects/proj1/subjects/subj${skillsCounter}/skills/skill${skillsCounter}`, {
                projectId: 'proj1',
                subjectId: `subj${skillsCounter}`,
                skillId: `skill${skillsCounter}`,
                name: `Very Great Skill # ${skillsCounter}`,
                pointIncrement: '150',
                numPerformToCompletion: 25,
            });
        }

        // const m = moment.utc(new Date(), 'YYYY-MM-DD'); //.format('YYYY-MM-DD HH');
        const m = moment.utc('2020-09-12 11', 'YYYY-MM-DD HH');

        for( let i = 1; i <= 8; i += 1 ) {
            cy.request('POST', `/api/projects/proj1/skills/skill1`, {
                userId: 'user0Good@skills.org',
                timestamp: m.clone()
                    .add(i, 'day')
                    .format('x')
            });
        }
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .add(5, 'day')
                .format('x')
        });

        for (let i = 1; i <= 10; i += 1) {
            cy.request('POST', `/api/projects/proj1/skills/skill2`, {
                userId: 'user0Good@skills.org',
                timestamp: m.clone()
                    .add(i, 'day')
                    .format('x')
            });
            cy.request('POST', `/api/projects/proj1/skills/skill3`, {
                userId: 'user0Good@skills.org',
                timestamp: m.clone()
                    .add(i, 'day')
                    .format('x')
            });
        }

        for( let i = 3; i <= 8; i += 1 ) {
            let skillNumber = (i % 2 === 0) ? '2' : '1';
            cy.request('POST', `/api/projects/proj1/skills/skill${skillNumber}`, {
                userId: 'another@skills.org',
                timestamp: m.clone()
                    .add(i, 'day')
                    .format('x')
            });
        }

        cy.request('POST', `/api/projects/proj1/skills/skill3`, {
            userId: 'another@skills.org',
            timestamp: m.clone()
                .add(15, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill3`, {
            userId: 'another@skills.org',
            timestamp: m.clone()
                .add(16, 'day')
                .format('x')
        });

        for( let i = 6; i <= 8; i += 1 ) {
            cy.request('POST', `/api/projects/proj1/skills/skill1`, {
                userId: 'thereYouGo@skills.org',
                timestamp: m.clone()
                    .add(i, 'day')
                    .format('x')
            });
        }

        cy.visit('/administrator/projects/proj1/metrics/achievements');
        cy.wait('@userAchievementsChartBuilder');

        //from date must come before to date
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .should('be.enabled');

        cy.wait(2000);
        cy.get('[data-cy=achievementsNavigator-fromDateInput] > input')
            .click();
        cy.wait(200);
        cy.filterNextMonth();
        cy.wait(100);
        cy.filterSetDay(15);
        cy.wait(500);
        cy.get('[data-cy=achievementsNavigator-toDateInput] > input')
            .click();
        cy.wait(200);
        cy.get('[data-pc-section="panel"] [data-pc-section="calendar"] [data-pc-section="day"]').contains('14').should('have.class', 'p-disabled')
        cy.wait(100);

        cy.get('[data-cy=achievementsNavigator-fromDateInput] > input').click();
        cy.wait(200);

        cy.filterPrevMonth();
        cy.filterSetDay(15);
        cy.wait(100);
        cy.get('[data-cy=achievementsNavigator-toDateInput] > input').click();
        cy.wait(200);
        cy.filterNextMonth();
        cy.filterSetDay(15);
        cy.wait(100);

        cy.get('[data-cy=achievementsNavigator-resetBtn]').click();
        cy.wait('@userAchievementsChartBuilder');

        // // default is descending by date
        const tableSelector = '[data-cy=achievementsNavigator-table]';

        cy.get('[data-cy=achievementsNavigator-usernameInput]')
            .type('another');
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 0,
                value: 'another@skills.org'
            }, {
                colIndex: 1,
                value: 'Overall'
            }],
            [{
                colIndex: 0,
                value: 'another@skills.org'
            }, {
                colIndex: 2,
                value: 'Other Subject 2'
            }],
            [{
                colIndex: 0,
                value: 'another@skills.org'
            }, {
                colIndex: 2,
                value: 'Interesting Subject 1'
            }],
        ]);

        cy.get('[data-cy=achievementsNavigator-nameInput]')
            .type('in');
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 0,
                value: 'another@skills.org'
            }, {
                colIndex: 1,
                value: 'Subject'
            }],
        ]);

        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Subject')
            .click();
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.get(tableSelector)
            .contains('There are no records to show');

        cy.get('[data-cy=achievementsNavigator-nameInput]')
            .clear();
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 0,
                value: 'another@skills.org'
            }, {
                colIndex: 1,
                value: 'Overall'
            }],
        ]);

        cy.get('[data-cy=achievementsNavigator-resetBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');

        cy.selectItem('[data-cy=achievementsNavigator-levelsInput]', 'Level 2');
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }, {
                colIndex: 3,
                value: 2
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }, {
                colIndex: 3,
                value: 2
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }, {
                colIndex: 3,
                value: 2
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }, {
                colIndex: 3,
                value: 2
            }],
        ]);

        cy.get('[data-cy=achievementsNavigator-nameInput]')
            .type('in');
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 1,
                value: 'Subject'
            }, {
                colIndex: 3,
                value: 2
            }],
        ]);

        cy.get('[data-cy=achievementsNavigator-nameInput]')
            .clear();
        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Subject')
            .click();
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 1,
                value: 'Overall'
            }, {
                colIndex: 3,
                value: 2
            }],
        ]);

        cy.get('[data-cy=achievementsNavigator-resetBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');

        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Subject')
            .click();
        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Overall')
            .click();
        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Badge')
            .click();
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.get(tableSelector)
            .contains('There are no records to show');

        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Subject')
            .click();
        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Skill')
            .click();
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 1,
                value: 'Subject'
            }],
            [{
                colIndex: 1,
                value: 'Subject'
            }],
            [{
                colIndex: 1,
                value: 'Subject'
            }],
            [{
                colIndex: 1,
                value: 'Subject'
            }],
            [{
                colIndex: 1,
                value: 'Subject'
            }],
            [{
                colIndex: 1,
                value: 'Subject'
            }],
            [{
                colIndex: 1,
                value: 'Subject'
            }],
            [{
                colIndex: 1,
                value: 'Subject'
            }],
            [{
                colIndex: 1,
                value: 'Subject'
            }],
        ]);

        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Subject')
            .click();
        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Overall')
            .click();
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 1,
                value: 'Overall'
            }],
            [{
                colIndex: 1,
                value: 'Overall'
            }],
            [{
                colIndex: 1,
                value: 'Overall'
            }],
        ]);

        cy.get('[data-cy=achievementsNavigator-resetBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');

        cy.get('[data-cy=achievementsNavigator-fromDateInput] > input').click()
        cy.filterSetYear(2020);
        cy.filterSetMonth('Sep');
        cy.filterSetDay(18);

        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 4,
                value: '2020-09-28 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-20 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-20 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-20 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-20 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-19 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-19 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-19 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-19 11:00'
            }],
        ]);

        cy.get('[data-cy=achievementsNavigator-toDateInput] > input').click()
        cy.filterSetYear(2020);
        cy.filterSetMonth('Sep');
        cy.filterSetDay(19);

        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 4,
                value: '2020-09-19 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-19 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-19 11:00'
            }],
            [{
                colIndex: 4,
                value: '2020-09-19 11:00'
            }],
        ]);

        //////////////////////////////
        // select all of the filters
        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Skill')
            .click();
        cy.get('[data-cy=achievementsNavigator-typeInput]')
            .contains('Badge')
            .click();
        cy.get('[data-cy=achievementsNavigator-nameInput]')
            .type('subject', {force: true});
        cy.selectItem('[data-cy=achievementsNavigator-levelsInput]', 'Level 1');
        cy.get('[data-cy=achievementsNavigator-usernameInput]')
            .type('another@skill');

        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.validateTable(tableSelector, [
            [{
                colIndex: 2,
                value: 'Interesting Subject 1'
            }, {
                colIndex: 4,
                value: '2020-09-19 11:00'
            }],
        ]);

        // unchecking all types should not result in an error
        cy.get('input[type=checkbox]')
            .uncheck('Overall', { force: true });
        cy.get('input[type=checkbox]')
            .uncheck('Skill', { force: true });
        cy.get('input[type=checkbox]')
            .uncheck('Badge', { force: true });
        cy.get('input[type=checkbox]')
            .uncheck('Subject', { force: true });
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();
        cy.wait('@userAchievementsChartBuilder');
        cy.get('[data-cy=emptyTable]')
            .should('be.visible');
    });

    it('achievements table - page sizes', () => {
        cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
            projectId: 'proj1',
            subjectId: 'subj1',
            name: 'Interesting Subject 1',
        });

        const numSkills = 3;
        for (let skillsCounter = 1; skillsCounter <= numSkills; skillsCounter += 1) {
            cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill${skillsCounter}`, {
                projectId: 'proj1',
                subjectId: 'subj1',
                skillId: `skill${skillsCounter}`,
                name: `Very Great Skill # ${skillsCounter}`,
                pointIncrement: '50',
                numPerformToCompletion: '1',
            });
        }
        ;

        const badge1 = {
            projectId: 'proj1',
            badgeId: 'badge1',
            name: 'This is a cool badge',
            'iconClass': 'fas fa-jedi',
        };
        cy.request('POST', '/admin/projects/proj1/badges/badge1', badge1);
        cy.request('POST', '/admin/projects/proj1/badge/badge1/skills/skill1');
        cy.enableBadge(1, 1, badge1);

        const m = moment.utc('2020-09-12 11', 'YYYY-MM-DD HH');

        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill2`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(1, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill3`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(2, 'day')
                .format('x')
        });

        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'user1Long0@skills.org',
            timestamp: m.clone()
                .subtract(3, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill2`, {
            userId: 'user1Long0@skills.org',
            timestamp: m.clone()
                .subtract(4, 'day')
                .format('x')
        });

        cy.request('POST', `/api/projects/proj1/skills/skill2`, {
            userId: 'user2Smith0@skills.org',
            timestamp: m.clone()
                .subtract(5, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill3`, {
            userId: 'user2Smith0@skills.org',
            timestamp: m.clone()
                .subtract(6, 'day')
                .format('x')
        });

        cy.visit('/administrator/projects/proj1/metrics/achievements');

        const tableSelector = '[data-cy=achievementsNavigator-table]';
        cy.validateTable(tableSelector, [
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
        ], 5, true, 35);

        cy.get('[data-pc-name="pcrowperpagedropdown"]').click().get('[data-pc-section="option"]').contains('15').click();
        cy.validateTable(tableSelector, [
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user0Good@skills.org'
            }],
            [{
                colIndex: 0,
                value: 'user1Long0@skills.org'
            }],
        ], 15, true, 35);
    });

    it('special characters in input fields', () => {
        cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
            projectId: 'proj1',
            subjectId: 'subj1',
            name: 'Interesting Subject 1',
        });

        const numSkills = 3;
        for (let skillsCounter = 1; skillsCounter <= numSkills; skillsCounter += 1) {
            cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill${skillsCounter}`, {
                projectId: 'proj1',
                subjectId: 'subj1',
                skillId: `skill${skillsCounter}`,
                name: `Very Great Skill # ${skillsCounter}`,
                pointIncrement: '50',
                numPerformToCompletion: '1',
            });
        }
        ;

        cy.request('POST', '/admin/projects/proj1/badges/badge1', {
            projectId: 'proj1',
            badgeId: 'badge1',
            name: 'This is a cool badge',
            'iconClass': 'fas fa-jedi',
        });
        cy.request('POST', '/admin/projects/proj1/badge/badge1/skills/skill1');

        cy.visit('/administrator/projects/proj1/metrics/achievements');
        cy.contains('User Name Filter');

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('!');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('@');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('#');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('$');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('%');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('^');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('&');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('*');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('(');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type(')');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('-');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('_');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('+');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('=');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('[');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type(']');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('{');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('}');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('|');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-usernameInput"]')
            .type('\\');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        //name input
        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('!');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('@');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('#');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('$');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('%');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('^');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('&');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('*');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('(');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type(')');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('-');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('_');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('+');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('=');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('[');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type(']');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('{');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('}');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('|');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();

        cy.get('[data-cy="achievementsNavigator-nameInput"]')
            .type('\\');
        cy.get('[data-cy="achievementsNavigator-filterBtn"]')
            .click();
        cy.contains('User Name Filter')
            .should('be.visible');
        cy.get('[data-cy="achievementsNavigator-resetBtn"]')
            .click();
    });

    it('achievements table - filter based on tags', () => {
        cy.viewport(1500, 750);

        cy.intercept('GET', '/public/config', (req) => {
            req.continue()
        }).as('loadConfig');

        cy.intercept('/admin/projects/proj1/metrics/userAchievementsChartBuilder?**')
            .as('userAchievementsChartBuilder');

        cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
            projectId: 'proj1',
            subjectId: 'subj1',
            name: 'Interesting Subject 1',
        });

        const numSkills = 5;
        for (let skillsCounter = 1; skillsCounter <= numSkills; skillsCounter += 1) {
            cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill${skillsCounter}`, {
                projectId: 'proj1',
                subjectId: 'subj1',
                skillId: `skill${skillsCounter}`,
                name: `Very Great Skill # ${skillsCounter}`,
                pointIncrement: '150',
                numPerformToCompletion: skillsCounter < 3 ? '1' : '200',
            });
        }
        cy.createSkillsGroup(1, 1, 6, { enabled: true});
        cy.addSkillToGroup(1, 1, 6, 7, {
            pointIncrement: '100',
            numPerformToCompletion: '1',
            pointIncrementInterval: 0
        });
        cy.addSkillToGroup(1, 1, 6, 8, {
            pointIncrement: '100',
            numPerformToCompletion: '1',
            pointIncrementInterval: 0
        });

        const m = moment.utc('2020-09-12 11', 'YYYY-MM-DD HH');
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(1, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill2`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(2, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill7`, {
            userId: 'user1Good@skills.org',
            timestamp: m.clone()
                .subtract(3, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill8`, {
            userId: 'user1Good@skills.org',
            timestamp: m.clone()
                .subtract(4, 'day')
                .format('x')
        });

        const tagKey = 'dutyOrganization'

        cy.logout()
        cy.fixture('vars.json')
            .then((vars) => {
                cy.login(vars.rootUser, vars.defaultPass);
            });

        cy.addUserTag('user0Good@skills.org', tagKey, ['tag1'])
        cy.addUserTag('user1Good@skills.org', tagKey, ['tag2'])

        cy.logout();
        cy.fixture('vars.json')
            .then((vars) => {
                if (!Cypress.expose('oauthMode')) {
                    cy.log('NOT in oauthMode, using form login');
                    cy.login(vars.defaultUser, vars.defaultPass);
                } else {
                    cy.log('oauthMode, using loginBySingleSignOn');
                    cy.loginBySingleSignOn();
                }
            });

        cy.visit('/administrator/projects/proj1/metrics/achievements');
        cy.wait('@userAchievementsChartBuilder');

        const tableSelector = '[data-cy=achievementsNavigator-table]';
        cy.validateTable(tableSelector, [
            [ { colIndex: 0, value: 'user0Good@skills.org' },
                { colIndex: 1, value: 'tag1' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill # 1' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-11 11:00' }
            ],
            [ { colIndex: 0, value: 'user0Good@skills.org' },
                { colIndex: 1, value: 'tag1' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill # 2' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-10 11:00' }
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Group' },
                { colIndex: 3, value: 'Awesome Group 6 Subj1' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-09 11:00' }
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill 7' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-09 11:00' }
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill 8' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-08 11:00' }
            ],
        ]);

        cy.get('[data-cy=users-userTagFilter]')
            .type('tag2');
        cy.get('[data-cy=achievementsNavigator-filterBtn]')
            .click();

        cy.validateTable(tableSelector, [
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Group' },
                { colIndex: 3, value: 'Awesome Group 6 Subj1' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-09 11:00' }
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill 7' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-09 11:00' }
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill 8' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-08 11:00' }
            ],
        ]);

        cy.get('[data-cy=achievementsNavigator-resetBtn]')
            .click();

        cy.validateTable(tableSelector, [
            [ { colIndex: 0, value: 'user0Good@skills.org' },
                { colIndex: 1, value: 'tag1' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill # 1' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-11 11:00' }
            ],
            [ { colIndex: 0, value: 'user0Good@skills.org' },
                { colIndex: 1, value: 'tag1' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill # 2' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-10 11:00' }
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Group' },
                { colIndex: 3, value: 'Awesome Group 6 Subj1' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-09 11:00' }
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill 7' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-09 11:00' }
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
                { colIndex: 3, value: 'Very Great Skill 8' },
                { colIndex: 4, value: 'N/A' },
                { colIndex: 5, value: '2020-09-08 11:00' }
            ],
        ]);
    });

    it('achievements table - sort based on tags', () => {
        cy.viewport(1500, 750);

        cy.intercept('GET', '/public/config', (req) => {
            req.continue()
        }).as('loadConfig');

        cy.intercept('/admin/projects/proj1/metrics/userAchievementsChartBuilder?**')
            .as('userAchievementsChartBuilder');

        cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
            projectId: 'proj1',
            subjectId: 'subj1',
            name: 'Interesting Subject 1',
        });

        const numSkills = 5;
        for (let skillsCounter = 1; skillsCounter <= numSkills; skillsCounter += 1) {
            cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill${skillsCounter}`, {
                projectId: 'proj1',
                subjectId: 'subj1',
                skillId: `skill${skillsCounter}`,
                name: `Very Great Skill # ${skillsCounter}`,
                pointIncrement: '150',
                numPerformToCompletion: skillsCounter < 3 ? '1' : '200',
            });
        }
        cy.createSkillsGroup(1, 1, 6, { enabled: true});
        cy.addSkillToGroup(1, 1, 6, 7, {
            pointIncrement: '100',
            numPerformToCompletion: '1',
            pointIncrementInterval: 0
        });
        cy.addSkillToGroup(1, 1, 6, 8, {
            pointIncrement: '100',
            numPerformToCompletion: '1',
            pointIncrementInterval: 0
        });

        const m = moment.utc('2020-09-12 11', 'YYYY-MM-DD HH');
        cy.request('POST', `/api/projects/proj1/skills/skill1`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(1, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill2`, {
            userId: 'user0Good@skills.org',
            timestamp: m.clone()
                .subtract(2, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill7`, {
            userId: 'user1Good@skills.org',
            timestamp: m.clone()
                .subtract(3, 'day')
                .format('x')
        });
        cy.request('POST', `/api/projects/proj1/skills/skill8`, {
            userId: 'user1Good@skills.org',
            timestamp: m.clone()
                .subtract(4, 'day')
                .format('x')
        });

        const tagKey = 'dutyOrganization'

        cy.logout()
        cy.fixture('vars.json')
            .then((vars) => {
                cy.login(vars.rootUser, vars.defaultPass);
            });

        cy.addUserTag('user0Good@skills.org', tagKey, ['tag1'])
        cy.addUserTag('user1Good@skills.org', tagKey, ['tag2'])

        cy.logout();
        cy.fixture('vars.json')
            .then((vars) => {
                if (!Cypress.expose('oauthMode')) {
                    cy.log('NOT in oauthMode, using form login');
                    cy.login(vars.defaultUser, vars.defaultPass);
                } else {
                    cy.log('oauthMode, using loginBySingleSignOn');
                    cy.loginBySingleSignOn();
                }
            });

        cy.visit('/administrator/projects/proj1/metrics/achievements');
        cy.wait('@userAchievementsChartBuilder');

        const tableSelector = '[data-cy=achievementsNavigator-table]';
        const expectedResults = [
            [ { colIndex: 0, value: 'user0Good@skills.org' },
                { colIndex: 1, value: 'tag1' },
                { colIndex: 2, value: 'Skill' },
            ],
            [ { colIndex: 0, value: 'user0Good@skills.org' },
                { colIndex: 1, value: 'tag1' },
                { colIndex: 2, value: 'Skill' },
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Group' },
            ],
        ]

        const resultsReversed = [
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Group' },
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
            ],
            [ { colIndex: 0, value: 'user1Good@skills.org' },
                { colIndex: 1, value: 'tag2' },
                { colIndex: 2, value: 'Skill' },
            ],
            [ { colIndex: 0, value: 'user0Good@skills.org' },
                { colIndex: 1, value: 'tag1' },
                { colIndex: 2, value: 'Skill' },
            ],
            [ { colIndex: 0, value: 'user0Good@skills.org' },
                { colIndex: 1, value: 'tag1' },
                { colIndex: 2, value: 'Skill' },
            ],
        ]

        cy.get('[data-cy=achievementsNavigator-table] th').contains('Org').realClick();
        cy.validateTable(tableSelector, expectedResults);

        cy.get('[data-cy=achievementsNavigator-table] th').contains('Org').realClick();
        cy.validateTable(tableSelector, resultsReversed);
    });
});
