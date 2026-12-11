/*
 * Copyright 2024 SkillTree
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
describe('Skills Display Config Loading in various scenarios', () => {

  describe('Project overview loading', () => {
    const loading = '[data-cy="projectOverviewLoading"]';
    const overview = '[data-cy="progressAndRankingOverview"]';
    const logo = '[data-cy="skillTreeLogo"]';
    const navigation = '[data-cy="breadcrumb-Progress And Rankings"]';
    const addButton = '[data-cy="addButton-proj2"]';
    let releases;

    const holdResponse = (alias, method, pathname, query) => {
      let received = false;
      let release;
      const gate = new Cypress.Promise((resolve) => { release = resolve; });
      releases.push(release);
      cy.intercept({ method, pathname, query, times: 1 }, (req) => {
        req.continue(() => {
          received = true;
          return gate;
        });
      }).as(alias);
      return { release, isReceived: () => received };
    };

    const waitForHeldResponse = (response, description) => {
      cy.wrap(null).should(() => expect(response.isReceived(), description).to.be.true);
    };

    beforeEach(() => {
      releases = [];
      cy.createProject(2, { name: 'Destination Project' });
      cy.enableProdMode(2);
      cy.addToMyProjects(2);
    });

    afterEach(() => releases.forEach((release) => release()));

    ['navigation from another project', 'direct project URL'].forEach((entry) => {
      it(`${entry} → one indicator until the project overview is ready`, () => {
        const direct = entry === 'direct project URL';
        let indicator;
        let dashboardLogo;
        const assertLoading = () => {
          cy.get(`#mainContent2 ${loading}`).should('have.length', 1).and('be.visible')
            .and('have.text', 'Loading…').then(($indicator) => {
              indicator ??= $indicator[0];
              expect($indicator[0], 'same loading indicator').to.equal(indicator);
            });
          cy.get(logo).should('be.visible').then(($logo) => {
            dashboardLogo ??= $logo[0];
            expect($logo[0], 'same dashboard header').to.equal(dashboardLogo);
          });
          cy.get(navigation).should('be.visible');
          cy.get(overview).should('not.exist');
        };

        const config = holdResponse('projectConfig', 'GET', '/public/clientDisplay/config', { projectId: 'proj2' });
        const initialize = holdResponse('initializeProgress', 'POST', '/api/projects/proj2/progress/initialize');
        const summary = holdResponse('projectSummary', 'GET', '/api/projects/proj2/summary');
        const rank = holdResponse('rank', 'GET', '/api/projects/proj2/rank');
        const history = holdResponse('history', 'GET', '/api/projects/proj2/pointHistory');
        const savedStatus = holdResponse('savedStatus', 'GET', '/api/myprojects/proj2/isMyProject');

        if (direct) {
          const session = holdResponse('restoreSession', 'GET', '/app/userInfo');
          cy.visit('/progress-and-rankings/projects/proj2');
          waitForHeldResponse(session, 'session response held');
          cy.contains('[role="main"] h1', /^Loading\.\.\.$/).should('exist');
          cy.get(loading).should('not.exist');
          cy.then(() => {
            expect(config.isReceived(), 'project configuration before session restoration').to.be.false;
            session.release();
          });
        } else {
          cy.createProject(1, { name: 'Previous Project' });
          cy.enableProdMode(1);
          cy.addToMyProjects(1);
          cy.visit('/progress-and-rankings');
          cy.get('[data-cy="project-link-proj1"]').click();
          cy.get('[data-cy="title"]').should('have.text', 'Project: Previous Project');
          cy.get(logo).should('be.visible').then(($logo) => { dashboardLogo = $logo[0]; });
          cy.get(navigation).click();
          cy.get('[data-cy="project-link-proj2"]').click();
        }

        waitForHeldResponse(config, 'configuration response held');
        assertLoading();
        cy.then(() => {
          expect(initialize.isReceived(), 'initialization before configuration').to.be.false;
          config.release();
        });

        waitForHeldResponse(initialize, 'initialization response held');
        assertLoading();
        cy.then(() => {
          expect(summary.isReceived(), 'summary before initialization').to.be.false;
          initialize.release();
        });

        waitForHeldResponse(summary, 'summary response held');
        assertLoading();
        cy.then(() => summary.release());

        waitForHeldResponse(rank, 'rank response held');
        waitForHeldResponse(history, 'point history response held');
        waitForHeldResponse(savedStatus, 'saved project status response held');
        cy.get(loading).should('not.exist');
        cy.get(overview).should('be.visible');
        cy.get('[data-cy="title"]').should('be.visible').and('have.text', 'Project: Destination Project');
        cy.get(navigation).should('be.visible');
        cy.get(addButton).should('not.exist');
        cy.get('[data-cy="myRank"] [role="progressbar"]').should('be.visible');
        cy.get('[data-cy="pointHistoryChart"] [data-metrics-loading="true"]').should('be.visible');

        cy.then(() => rank.release());
        cy.get('[data-cy="myRankPosition"]').should('be.visible');
        cy.get('[data-cy="pointHistoryChart"] [data-metrics-loading="true"]').should('be.visible');
        cy.then(() => history.release());
        cy.get('[data-cy="pointHistoryChart"]').contains('Your Progress Awaits!').should('be.visible');

        cy.then(() => savedStatus.release());
        cy.wait('@savedStatus');
        cy.get(addButton).should('not.exist');
      });
    });

    it('keeps the Contact dialog and its draft open while progress refreshes', () => {
      const contactButton = '[data-cy="contactOwnerBtn"]';
      const contactDialog = '[data-cy="contactProjectOwnerDialog"]';
      const messageInput = '[data-cy="contactOwnersMsgInput"]';
      const draft = 'I have a question about this training.';
      const summaryPath = '/api/projects/proj2/summary';
      let backfillPending = true;

      cy.intercept('POST', '/api/projects/proj2/progress/initialize', (req) => {
        req.continue((res) => {
          if (res.statusCode === 200 && backfillPending) {
            res.body = { ready: false, backfillStatus: 'PENDING' };
          }
        });
      });
      const initialSummary = holdResponse('initialSummary', 'GET', summaryPath);

      cy.visit('/progress-and-rankings/projects/proj2');
      waitForHeldResponse(initialSummary, 'initial summary response held');
      cy.get(loading).should('be.visible');
      cy.get(contactButton).should('not.exist');
      cy.then(() => initialSummary.release());

      cy.get(contactButton).should('be.visible').click();
      cy.get(messageInput).should('be.visible').fill(draft);

      // Let the next progress check finish only after the draft is in the dialog.
      const refreshedSummary = holdResponse('refreshedSummary', 'GET', summaryPath);
      cy.then(() => { backfillPending = false; });
      waitForHeldResponse(refreshedSummary, 'refreshed summary response held');
      cy.get(loading).should('exist');
      cy.get(contactDialog).should('be.visible');
      cy.get(messageInput).should('have.value', draft);

      cy.then(() => refreshedSummary.release());
      cy.get(loading).should('not.exist');
      cy.get(contactDialog).should('be.visible');
      cy.get(messageInput).should('have.value', draft);
    });
  });

  it('project settings are loaded when navigating through multiple projects via p&r pages', () => {
    cy.intercept('/public/clientDisplay/config?projectId=proj1').as('proj1Config');
    cy.intercept('/public/clientDisplay/config?projectId=proj2').as('proj2Config');
    cy.intercept('/public/clientDisplay/config?projectId=proj3').as('proj3Config');

    for (let i = 1; i <= 3; i++) {
      cy.createProject(i);
      cy.enableProdMode(i);
      cy.addToMyProjects(i);
    }
    cy.request('POST', '/admin/projects/proj1/settings', [
      {
        value: 'Stage',
        setting: 'level.displayName',
        projectId: 'proj1',
      },
    ]);
    cy.request('POST', '/admin/projects/proj2/settings', [
      {
        value: 'Achievement',
        setting: 'level.displayName',
        projectId: 'proj2',
      },
    ]);
    cy.request('POST', '/admin/projects/proj3/settings', [
      {
        value: 'Life',
        setting: 'level.displayName',
        projectId: 'proj3',
      },
    ]);

    cy.visit('/progress-and-rankings');

    cy.get('[data-cy="project-link-proj1"]').click();
    cy.wait('@proj1Config')
    cy.get('[data-cy="overallLevelTitle"]').contains('My Stage')

    cy.get('[data-cy="breadcrumb-Progress And Rankings"]').click()
    cy.get('[data-cy="project-link-proj2"]').click();
    cy.wait('@proj2Config')
    cy.get('[data-cy="overallLevelTitle"]').contains('My Achievement')

    cy.get('[data-cy="breadcrumb-Progress And Rankings"]').click()
    cy.get('[data-cy="project-link-proj3"]').click();
    cy.wait('@proj3Config')
    cy.get('[data-cy="overallLevelTitle"]').contains('My Life')
  })

  it('project settings are loaded when navigating directly to each project', () => {
    cy.intercept('/public/clientDisplay/config?projectId=proj1').as('proj1Config');
    cy.intercept('/public/clientDisplay/config?projectId=proj2').as('proj2Config');
    cy.intercept('/public/clientDisplay/config?projectId=proj3').as('proj3Config');

    for (let i = 1; i <= 3; i++) {
      cy.createProject(i);
      cy.enableProdMode(i);
      cy.addToMyProjects(i);
    }
    cy.request('POST', '/admin/projects/proj1/settings', [
      {
        value: 'Stage',
        setting: 'level.displayName',
        projectId: 'proj1',
      },
    ]);
    cy.request('POST', '/admin/projects/proj2/settings', [
      {
        value: 'Achievement',
        setting: 'level.displayName',
        projectId: 'proj2',
      },
    ]);
    cy.request('POST', '/admin/projects/proj3/settings', [
      {
        value: 'Life',
        setting: 'level.displayName',
        projectId: 'proj3',
      },
    ]);

    cy.visit('/progress-and-rankings/projects/proj1');
    cy.wait('@proj1Config')
    cy.get('[data-cy="overallLevelTitle"]').contains('My Stage')

    cy.visit('/progress-and-rankings/projects/proj2');
    cy.wait('@proj2Config')
    cy.get('[data-cy="overallLevelTitle"]').contains('My Achievement')

    cy.visit('/progress-and-rankings/projects/proj3');
    cy.wait('@proj3Config')
    cy.get('[data-cy="overallLevelTitle"]').contains('My Life')
  })

  it('project settings are loaded in iframe', () => {
    for (let i = 1; i <= 3; i++) {
      cy.createProject(i);
      cy.enableProdMode(i);
      cy.addToMyProjects(i);
    }
    cy.request('POST', '/admin/projects/proj1/settings', [
      {
        value: 'Stage',
        setting: 'level.displayName',
        projectId: 'proj1',
      },
    ]);
    cy.request('POST', '/admin/projects/proj2/settings', [
      {
        value: 'Achievement',
        setting: 'level.displayName',
        projectId: 'proj2',
      },
    ]);
    cy.request('POST', '/admin/projects/proj3/settings', [
      {
        value: 'Life',
        setting: 'level.displayName',
        projectId: 'proj3',
      },
    ]);
    cy.on('uncaught:exception', (err, runnable) => {
      return false
    })

    cy.intercept('/public/clientDisplay/config?projectId=proj1').as('proj1Config');
    cy.intercept('/static/clientPortal/index.html').as('skillsClient')
    cy.visit('/test-skills-client/proj1');
    cy.wait('@skillsClient')
    cy.wait('@proj1Config')
    cy.wrapIframe().find('[data-cy="overallLevelTitle"]').contains('My Stage')
  })

})
