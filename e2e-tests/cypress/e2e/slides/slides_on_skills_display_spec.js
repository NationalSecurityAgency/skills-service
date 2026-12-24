/*
 * Copyright 2025 SkillTree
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
import './slides-commands';
import { authenticateIframeWithProjectSecret, useIframeParentFixture } from '../../support/iframe-tests';

describe('Slides Resize Tests', () => {

    describe('slides in an embedded Skills Display', () => {
        useIframeParentFixture();

        it('renders and downloads the PDF from an explicitly shared prerequisite without a SkillTree session', () => {
            cy.createProject(1);
            cy.createSubject(1, 1);
            cy.createSkill(1, 1, 1);
            cy.createProject(2);
            cy.createSubject(2, 1);
            cy.createSkill(2, 1, 1);
            cy.saveSlidesAttrs(2, 1, { file: 'test-slides-1.pdf' });
            cy.addCrossProjectLearningPathItem(2, 1, 1, 1);

            authenticateIframeWithProjectSecret('proj1', 'embedded-slides-learner');
            cy.visit('/__e2e/skills-display-parent?delegatedAuth=true');
            cy.wrapIframe().find('[data-cy="subjectTile-subj1"] [data-cy="subjectTileBtn"]').click();
            cy.wrapIframe().find('[data-cy="skillProgress_index-0"] [data-cy="skillProgressTitle"]').click();
            cy.wrapIframe().find('[data-cy="skillLink-proj2-skill1"]').click();
            cy.wrapIframe().find('#text-layer').contains('Sample slides').should('be.visible');
            cy.wrapIframe().find('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 5');

            cy.intercept({ method: 'GET', pathname: '/api/download/*', query: { alwaysReturnContentDispositionForPdf: 'true' } }).as('sharedPdfDownload');
            cy.wrapIframe().find('[data-cy="slidesDownloadPdfBtn"]').should('be.enabled').click();
            cy.wait('@sharedPdfDownload').then(({ response }) => {
                expect(response.statusCode).to.eq(200);
                expect(response.headers['content-disposition']).to.include('attachment; filename="test-slides-1.pdf"');
            });
        });

        it('renders and downloads the PDF from a cross-project global badge requirement without a SkillTree session', () => {
            cy.createProject(1);
            cy.createSubject(1, 1);
            cy.createSkill(1, 1, 1);
            cy.createProject(2);
            cy.createSubject(2, 1);
            cy.createSkill(2, 1, 2);
            cy.saveSlidesAttrs(2, 2, { file: 'test-slides-2.pdf' });

            cy.loginAsRootUser();
            cy.createGlobalBadge(1);
            cy.assignSkillToGlobalBadge(1, 1, 1);
            cy.assignSkillToGlobalBadge(1, 2, 2);
            cy.enableGlobalBadge(1);

            authenticateIframeWithProjectSecret('proj1', 'embedded-badge-slides-learner');
            cy.visit('/__e2e/skills-display-parent?delegatedAuth=true');
            cy.wrapIframe().find('[data-cy="myBadgesBtn"]').click();
            cy.wrapIframe().find('[data-cy="badgeDetailsLink_globalBadge1"]').click();
            cy.wrapIframe().find('[data-cy="skillProgressTitle-skill2=globalBadge1"] [data-cy="skillProgressTitle"]').click();
            cy.wrapIframe().find('#text-layer').contains('Two Slides').should('be.visible');
            cy.wrapIframe().find('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 2');

            cy.wrapIframe().find('[data-cy="slidesDownloadPdfBtn"]').should('be.enabled').click();
            cy.fixture('test-slides-2.pdf', 'base64').then((expectedPdf) => {
                cy.readFile('cypress/downloads/test-slides-2.pdf', 'base64').should('eq', expectedPdf);
            });
        });
    });

    it('display slides on skill page', () => {
        cy.viewport(1500, 1600);
        cy.createProject(1)
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)
        cy.saveSlidesAttrs(1, 1, { file: 'test-slides-1.pdf' })

        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1')
        cy.navThroughSlides(true, '#proj1-skill1-slidesContainer')
    });

    it('display slides on skill page and navigate in full screen mode', () => {
        cy.viewport(1500, 1600);
        cy.createProject(1)
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)
        cy.saveSlidesAttrs(1, 1, { file: 'test-slides-1.pdf' })

        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1')

        const containerId = '#proj1-skill1-slidesContainer'
        cy.get('#pdfCanvasId').should('be.visible')
        cy.get('[data-cy="slidesFullscreenBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesDownloadPdfBtn"]').should('be.enabled')

        cy.get('[data-cy="slidesFullscreenBtn"]').realClick()
        cy.get('[data-cy="slidesFullscreenMsg"]').should('exist')
        cy.waitForSlideRender()

        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.disabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 5')
        cy.get(`${containerId}  #text-layer`).contains('Sample slides')

        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get(`${containerId}  #text-layer`).contains('First cool slide')

        cy.get('[data-cy="slidesFullscreenMsg"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 3 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get(`${containerId}  #text-layer`).contains('Second slide')

        cy.get('[data-cy="slidesFullscreenMsg"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 4 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get(`${containerId}  #text-layer`).contains('Third Slide')

        cy.get('[data-cy="slidesFullscreenMsg"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 5 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.disabled')
        cy.get(`${containerId}  #text-layer`).contains('Fourth Slide')

        cy.get('[data-cy="slidesFullscreenMsg"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 4 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get(`${containerId}  #text-layer`).contains('Third Slide')

        cy.get('[data-cy="slidesFullscreenMsg"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 3 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get(`${containerId}  #text-layer`).contains('Second slide')

        cy.get('[data-cy="slidesFullscreenMsg"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get(`${containerId}  #text-layer`).contains('First cool slide')

        cy.get('[data-cy="slidesFullscreenMsg"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.disabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get(`${containerId}  #text-layer`).contains('Sample slides')

        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="slidesExitFullscreenBtn"]').realPress('Escape')
        cy.get('[data-cy="slidesFullscreenMsg"]').should('not.exist')
    });

    it('enter and exit fullscreen', () => {
        cy.viewport(1500, 1600);
        cy.createProject(1)
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)
        cy.saveSlidesAttrs(1, 1, { file: 'test-slides-1.pdf' })

        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1')

        const containerId = '#proj1-skill1-slidesContainer'
        cy.get('#pdfCanvasId').should('be.visible')
        cy.get('[data-cy="slidesFullscreenBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesDownloadPdfBtn"]').should('be.enabled')

        cy.get('[data-cy="slidesFullscreenBtn"]').realClick()
        cy.get('[data-cy="slidesFullscreenMsg"]').should('exist')
        cy.waitForSlideRender()

        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.disabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 5')
        cy.get(`${containerId}  #text-layer`).contains('Sample slides')

        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get(`${containerId}  #text-layer`).contains('First cool slide')

        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="slidesExitFullscreenBtn"]').realPress('Escape')
        cy.get('[data-cy="slidesFullscreenMsg"]').should('not.exist')
        cy.waitForSlideRender()
        cy.get('[data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 5')
        cy.get(`${containerId}  #text-layer`).contains('First cool slide')

        cy.get('[data-cy="slidesFullscreenBtn"]').realClick()
        cy.get('[data-cy="slidesFullscreenMsg"]').should('exist')
        cy.waitForSlideRender()

        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 5')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get(`${containerId}  #text-layer`).contains('First cool slide')

        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="slidesExitFullscreenBtn"]').realHover()
        cy.get('[data-cy="slidesFullscreenMsg"] [data-cy="slidesExitFullscreenBtn"]').click()
        cy.get('[data-cy="slidesFullscreenMsg"]').should('not.exist')
        cy.waitForSlideRender()
        cy.get('[data-cy="prevSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="nextSlideBtn"]').should('be.enabled')
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 5')
        cy.get(`${containerId}  #text-layer`).contains('First cool slide')
    });

    it('download slides', () => {
        cy.viewport(1500, 1600);
        cy.createProject(1)
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)
        cy.saveSlidesAttrs(1, 1, { file: 'test-slides-1.pdf' })

        cy.visit('/progress-and-rankings/projects/proj1/subjects/subj1/skills/skill1')
        cy.get('#pdfCanvasId').should('be.visible')
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 5')
        cy.get('#proj1-skill1-slidesContainer #text-layer').contains('Sample slides')

        cy.get('[data-cy="slidesDownloadPdfBtn"]').click()

        // a bug to watch out for: https://github.com/cypress-io/cypress/issues/25443
        cy.fixture('test-slides-1.pdf').then(fixture => {
            cy.readFile('cypress/downloads/test-slides-1.pdf').then(download => {
                // expect(fixture).to.eq(download)
                assert(fixture === download, 'files are matching')
            })
        })

    });

});
