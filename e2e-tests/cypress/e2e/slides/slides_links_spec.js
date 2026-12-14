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
import './slides-commands';

describe('Slide hyperlinks', () => {
    const links = '[data-cy="slidesAnnotationLayer"] a';
    const internalLink = '[data-cy="slidesAnnotationLayer"] [data-internal-link] a';

    const stubFullscreen = () => {
        // Chrome disallows native fullscreen inside Cypress's runner iframe.
        cy.document().then((doc) => {
            let fullscreenElement = null;
            Object.defineProperty(doc, 'fullscreenElement', {
                configurable: true,
                get: () => fullscreenElement,
            });
            cy.stub(doc.getElementById('proj1-skill1Container'), 'requestFullscreen').callsFake(function () {
                fullscreenElement = this;
                doc.dispatchEvent(new Event('fullscreenchange'));
                return Promise.resolve();
            });
            cy.stub(doc, 'exitFullscreen').callsFake(() => {
                fullscreenElement = null;
                doc.dispatchEvent(new Event('fullscreenchange'));
                return Promise.resolve();
            });
        });
    };

    const loadActionSlides = () => {
        const url = `${Cypress.config('baseUrl')}/static/link-tests/slides/deck.pdf`;
        cy.intercept('GET', '**/static/link-tests/slides/deck.pdf', {
            fixture: 'slides-link-actions.pdf,null',
            headers: { 'Content-Type': 'application/pdf' },
        });
        cy.saveSlidesAttrs(1, 1, { url });
        cy.visitSlidesConfPage();
        cy.get('#text-layer').should('contain.text', 'Link actions slide 1');
    };

    const assertAbsoluteLinkAlignment = () => {
        cy.get(`${links}[href="https://skilltreeplatform.dev/"]`).should(($link) => {
            const linkRect = $link[0].getBoundingClientRect();
            const canvasRect = $link[0].ownerDocument.getElementById('pdfCanvasId').getBoundingClientRect();
            const scale = canvasRect.width / 600;
            expect(linkRect.left - canvasRect.left).to.be.closeTo(40 * scale, 1);
            expect(linkRect.top - canvasRect.top).to.be.closeTo(100 * scale, 1);
            expect(linkRect.width).to.be.closeTo(180 * scale, 1);
            expect(linkRect.height).to.be.closeTo(24 * scale, 1);
        });
    };

    beforeEach(() => {
        cy.createProject(1);
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1);
        cy.saveSlidesAttrs(1, 1, { file: 'slides-with-links.pdf' });
        cy.visitSlidesConfPage();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 3');
    });

    it('renders safe external links and navigates internal destinations without stale links', () => {
        cy.get('[data-cy="slidesAnnotationLayer"] section:not([data-internal-link]) a')
            .should('be.visible')
            .and('have.attr', 'href', 'https://skilltreeplatform.dev/')
            .and('have.attr', 'target', '_blank')
            .and('have.attr', 'rel', 'noopener noreferrer');
        cy.get(internalLink).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 3 of 3');
        cy.get('#text-layer').should('contain.text', 'Last slide');
        cy.get(links).should('have.length', 1);
        cy.get(internalLink).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 3');
        cy.get('[data-cy="nextSlideBtn"]').click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 3');
        cy.get(links).should('not.exist');
    });

    it('keeps links aligned after resizing and preserves keyboard activation in fullscreen', () => {
        loadActionSlides();
        assertAbsoluteLinkAlignment();
        cy.get(internalLink).then(($link) => {
            const originalWidth = $link[0].getBoundingClientRect().width;
            cy.get('[data-cy="slidesResizeHandle"]').trigger('keyup', { key: 'ArrowRight' });
            cy.get(internalLink).should(($resized) => {
                expect($resized[0].getBoundingClientRect().width).to.be.greaterThan(originalWidth);
            });
        });
        cy.waitForSlideRender();
        assertAbsoluteLinkAlignment();
        stubFullscreen();
        cy.get('[data-cy="slidesFullscreenBtn"]').click();
        cy.get('[data-cy="slidesExitFullscreenBtn"]').should('be.visible');
        // Wait for the fullscreen viewport, not just the fullscreen controls.
        cy.get('#pdfCanvasId').should(($canvas) => {
            const win = $canvas[0].ownerDocument.defaultView;
            expect($canvas[0].getBoundingClientRect().width)
                .to.be.closeTo(Math.min(win.innerWidth, win.innerHeight * 600 / 400), 1);
        });
        cy.waitForSlideRender();
        assertAbsoluteLinkAlignment();
        cy.get(internalLink).eq(3).focus();
        cy.realPress('Enter');
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 3 of 3');
        assertAbsoluteLinkAlignment();
        cy.get('[data-cy="slidesExitFullscreenBtn"]').click();
        cy.get('[data-cy="slidesFullscreenBtn"]').should('be.visible');
        cy.waitForSlideRender();
        assertAbsoluteLinkAlignment();
        cy.get(internalLink).eq(2).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 3');
    });

    it('clips oversized and negative-coordinate links without intercepting surrounding controls', () => {
        // A wide viewport leaves space outside the slide in fullscreen as well.
        cy.viewport(1200, 600);
        const fullscreenWidth = 900;
        const url = `${Cypress.config('baseUrl')}/static/link-tests/slides/out-of-bounds.pdf`;
        cy.intercept('GET', '**/static/link-tests/slides/out-of-bounds.pdf', {
            fixture: 'slides-out-of-bounds-links.pdf,null',
            headers: { 'Content-Type': 'application/pdf' },
        });
        cy.saveSlidesAttrs(1, 1, { url });
        cy.visitSlidesConfPage();
        const assertClipping = () => {
            cy.get(links).should('have.length', 2);
            cy.get('[data-cy="slidesAnnotationLayer"]').should(($layer) => {
                const layer = $layer[0];
                const doc = layer.ownerDocument;
                const rect = layer.getBoundingClientRect();
                const canvasRect = doc.getElementById('pdfCanvasId').getBoundingClientRect();
                expect(doc.defaultView.getComputedStyle(layer).overflow).to.equal('hidden');
                expect(rect.width).to.be.closeTo(canvasRect.width, 1);
                expect(rect.height).to.be.closeTo(canvasRect.height, 1);
                // Hit-test just beyond the viewport, including fullscreen's unused
                // right-hand margin. No document-controlled link may receive hits.
                const x = rect.right + 2;
                const y = rect.top + rect.height / 2;
                expect(x).to.be.lessThan(doc.defaultView.innerWidth);
                expect(doc.elementFromPoint(x, y)?.closest('[data-cy="slidesAnnotationLayer"]')).to.not.exist;
            });
        };
        assertClipping();
        cy.get('[data-cy="nextSlideBtn"]').click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 2');
        cy.get('[data-cy="slidesResizeHandle"]').then(($handle) => {
            const originalWidth = $handle[0].ownerDocument.getElementById('pdfCanvasId').getBoundingClientRect().width;
            cy.wrap($handle).trigger('keyup', { key: 'ArrowRight' });
            cy.get('#pdfCanvasId').should(($canvas) => {
                expect($canvas[0].getBoundingClientRect().width).to.be.greaterThan(originalWidth);
            });
        });
        cy.waitForSlideRender();
        assertClipping();
        stubFullscreen();
        cy.get('[data-cy="slidesFullscreenBtn"]').click();
        cy.get('#pdfCanvasId').should(($canvas) => {
            expect($canvas[0].getBoundingClientRect().width).to.be.closeTo(fullscreenWidth, 1);
        });
        cy.waitForSlideRender();
        cy.get('#proj1-skill1Container').scrollIntoView();
        assertClipping();
        // These trusted controls overlap the slide. Clipping alone cannot protect
        // them: the toolbar must also stack above document-controlled links.
        ['prevSlideBtn', 'nextSlideBtn', 'slidesExitFullscreenBtn'].forEach((control) => {
            cy.get(`[data-cy="${control}"]`).should(($button) => {
                const button = $button[0];
                const doc = button.ownerDocument;
                const buttonRect = button.getBoundingClientRect();
                const layerRect = doc.querySelector('[data-cy="slidesAnnotationLayer"]').getBoundingClientRect();
                const x = buttonRect.left + buttonRect.width / 2;
                const y = buttonRect.top + buttonRect.height / 2;
                expect(x).to.be.within(layerRect.left, layerRect.right);
                expect(y).to.be.within(layerRect.top, layerRect.bottom);
                expect(button.contains(doc.elementFromPoint(x, y)), `${control} receives clicks`).to.equal(true);
            });
        });
        cy.get('[data-cy="prevSlideBtn"]').should('be.enabled').click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 2');
        // The fullscreen toolbar can auto-hide once we leave the last slide.
        cy.get('[data-cy="nextSlideBtn"]').realHover();
        cy.get('[data-cy="nextSlideBtn"]').should('be.enabled').click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 2');
        cy.get('[data-cy="slidesExitFullscreenBtn"]').click();
        cy.get('[data-cy="slidesFullscreenBtn"]').should('be.visible');
        // The windowed controls can return before the fullscreen canvas and links are replaced.
        cy.get('#pdfCanvasId').should(($canvas) => {
            expect($canvas[0].getBoundingClientRect().width).to.be.lessThan(fullscreenWidth);
        });
        cy.waitForSlideRender();
        assertClipping();
        cy.get('[data-cy="prevSlideBtn"]').click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 2');
    });

    it('activates named destinations with native Enter and focuses the destination text', () => {
        stubFullscreen();
        cy.get('[data-cy="slidesFullscreenBtn"]').click();
        cy.get('[data-cy="slidesExitFullscreenBtn"]').should('be.visible');
        cy.waitForSlideRender();
        cy.get(internalLink).focus();
        cy.realPress('Enter');
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 3 of 3');
        cy.get('#text-layer').should('be.focused').and('contain.text', 'Last slide');
    });

    it('supports standard named page actions including document boundaries', () => {
        loadActionSlides();
        cy.get(internalLink).eq(1).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 3');
        cy.get(internalLink).eq(0).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 3');
        cy.get(internalLink).eq(1).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 3');
        cy.get(internalLink).eq(3).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 3 of 3');
        cy.get(internalLink).eq(0).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 3 of 3');
        cy.get(internalLink).eq(2).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 1 of 3');
    });

    it('resolves relative links against the PDF location and excludes unsafe URIs and unsupported fixture actions', () => {
        loadActionSlides();
        cy.get(`${links}[href$="/slides/docs/intro.html"]`)
            .should('be.visible')
            .and('have.attr', 'href', `${Cypress.config('baseUrl')}/static/link-tests/slides/docs/intro.html`)
            .and('have.attr', 'target', '_blank')
            .and('have.attr', 'rel', 'noopener noreferrer');
        // Four supported named actions and two safe external links only.
        // The fixture's arbitrary JavaScript, file Launch and unsupported layer-toggle
        // actions add no anchors. PDF.js may normalize launchURL and HTTP(S) Launch
        // actions into safe ordinary links; scripting remains disabled.
        cy.get(links).should('have.length', 6);
        cy.get(`${links}[href^="javascript:"], ${links}[href^="data:"], ${links}[href^="file:"]`).should('not.exist');
        cy.window().its('pdfScriptExecuted').should('not.exist');
    });

    it('does not expose unsupported optional-content layer actions as clickable links', () => {
        loadActionSlides();
        cy.get('#text-layer').should('contain.text', 'Unsupported layer toggle');
        cy.get(links).should('have.length', 6);
        cy.get('[data-cy="slidesAnnotationLayer"] [data-internal-link] a').should('have.length', 4);
        cy.get(internalLink).eq(0).click();
        cy.get('[data-cy="currentSlideMsg"]').should('have.text', 'Slide 2 of 3');
        cy.get(links).should('have.length', 6);
    });
});
