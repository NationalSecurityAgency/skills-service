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

import {
    newDescWelcomeMsg,
    chessGenValue,
    existingDescWelcomeMsg,
    completedMsg,
    gotStartedMsg
}
    from './openai_helper_commands'

describe('Generate Desc Tests', () => {

    describe('saved skill references', () => {
        const openSkillAssistant = () => {
            cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1')
            cy.get('[data-cy="editSkillButton_skill1"]').click()
            cy.get('[data-cy="aiButton"]').click()
            cy.get('[data-cy="aiContextLoading"]').should('not.exist')
            cy.get('[data-cy="aiSkillContext"]').should('be.visible')
        }
        beforeEach(() => {
            cy.intercept('GET', '/public/config', (req) => {
                req.reply((res) => {
                    res.body.enableOpenAIIntegration = true
                    res.send(res.body)
                })
            })
            cy.createProject(1)
            cy.createSubject(1, 1)
            cy.createSkill(1, 1, 1, { description: 'Practice using saved learning materials.' })
        })
        for (let selection = 0; selection < 8; selection++) {
            it(`sends independently selected skill references ${selection} on initial and follow-up requests`, () => {
                cy.saveSlidesAttrs(1, 1, { file: 'test-slides-1.pdf' })
                cy.saveVideoAttrs(1, 1, {
                    videoUrl: '/static/videos/create-quiz.mp4',
                    captions: 'WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nReference captions for learning.\n',
                    transcript: 'Reference transcript for learning.',
                })
                openSkillAssistant()
                const sources = ['pdf', 'captions', 'transcript']
                sources.forEach((source, index) => {
                    cy.get(`[data-cy="aiContext-${source}"] input`).should('be.enabled').and('not.be.checked')
                    if (selection & (1 << index)) cy.get(`[data-cy="aiContext-${source}"] input`).check()
                })
                const expected = `PDF=${selection & 1 ? 'yes' : 'no'}; captions=${selection & 2 ? 'yes' : 'no'}; transcript=${selection & 4 ? 'yes' : 'no'}.`
                cy.get('[data-cy="instructionsInput"]').type('AI skill reference selection - generate a description{enter}')
                cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').should('contain.text', expected)
                cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
                sources.forEach((source) => cy.get(`[data-cy="aiContext-${source}"] input`).should('be.disabled'))
                cy.get('[data-cy="instructionsInput"]').should('be.enabled').type('AI skill reference selection - refine the description{enter}')
                cy.get('[data-cy="aiMsg-4"] [data-cy="generatedSegment"]').should('contain.text', expected)
                cy.get('[data-cy="aiMsg-4"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
                cy.get('[data-cy="useGenValueBtn-4"]').click()
                cy.get('[data-cy="markdownEditorInput"] .toastui-editor-ww-container').should('contain.text', expected)
                cy.clickSaveDialogBtn()
                cy.get('[data-cy="skillOverviewDescription"]').should('contain.text', expected)
            })
        }
        it('explains unavailable references and unsupported external PDF links', () => {
            cy.saveSlidesAttrs(1, 1, { url: 'https://example.org/slides.pdf' })
            openSkillAssistant()
            cy.get('[data-cy="aiSkillContext"]').should('contain.text', 'External PDF links are not supported.')
                .and('contain.text', 'No saved video captions.').and('contain.text', 'No saved video transcript.')
            ;['pdf', 'captions', 'transcript'].forEach((source) => {
                cy.get(`[data-cy="aiContext-${source}"] input`).should('be.disabled').and('not.be.checked')
            })
            cy.get('[data-cy="instructionsInput"]').type('AI skill reference selection - no available sources{enter}')
            cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').should('contain.text', 'PDF=no; captions=no; transcript=no.')
        })
        it('keeps other references usable when video settings cannot be loaded', () => {
            cy.saveSlidesAttrs(1, 1, { file: 'test-slides-1.pdf' })
            cy.intercept('GET', '/admin/projects/proj1/skills/skill1/video', { statusCode: 500, body: {} })
            openSkillAssistant()
            cy.get('[data-cy="aiSkillContext"]').should('contain.text', 'Could not load video settings.')
            cy.get('[data-cy="aiContext-pdf"] input').should('be.enabled').check()
            cy.get('[data-cy="aiContext-captions"] input').should('be.disabled')
            cy.get('[data-cy="aiContext-transcript"] input').should('be.disabled')
            cy.get('[data-cy="instructionsInput"]').type('AI skill reference selection - available PDF only{enter}')
            cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').should('contain.text', 'PDF=yes; captions=no; transcript=no.')
        })
    })

    const imageDescriptionEditor = '[data-cy="markdownEditorInput"] .toastui-editor-ww-container'
    const assertDescriptionImages = (selector, expectedSources, allowUnmappedPlaceholders = false) => {
        cy.get(selector).scrollIntoView().should('be.visible')
        if (!allowUnmappedPlaceholders) {
            cy.get(selector).should('not.contain.text', 'IMG-')
        }
        // Ignore the editor's hidden separator images; verify the original image alt text too.
        const images = `${selector} .toastui-editor-contents img[alt$="diagram"]`
        cy.get(images).should('have.length', expectedSources.length)
        expectedSources.forEach((source, index) => {
            cy.get(images).eq(index).scrollIntoView().should('be.visible')
                .and('have.attr', 'src', source).should(($image) => {
                    expect($image[0].naturalWidth, `image ${index} loaded`).to.be.greaterThan(0)
                })
        })
    }
    const openImageDescription = () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                res.body.enableOpenAIIntegration = true
                res.send(res.body)
            })
        })
        cy.createProject(1)
        cy.createSubject(1, 1)
        return cy.fixture('valid_icon.png', 'base64').then((firstImage) => {
            return cy.fixture('icon_with_wrong_dimensions.png', 'base64').then((secondImage) => {
                const imageUrls = [firstImage, secondImage].map((image) => `data:image/png;base64,${image}`)
                cy.createSkill(1, 1, 1, {
                    description: `Original image description.\n\n![First diagram](${imageUrls[0]})\n\n![Second diagram](${imageUrls[1]})`,
                })
                cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1')
                assertDescriptionImages('[data-cy="skillOverviewDescription"]', imageUrls)
                cy.get('[data-cy="editSkillButton_skill1"]').click()
                assertDescriptionImages(imageDescriptionEditor, imageUrls)
                cy.get('[data-cy="aiButton"]').click()
                cy.get('[data-cy="aiMsg-0"]').should('contain.text', existingDescWelcomeMsg)
                return cy.wrap(imageUrls)
            })
        })
    }

    const imageDescriptionScenarios = [false, true]
    imageDescriptionScenarios.forEach((restoreAfterOmission) => {
        it(`preserves description images ${restoreAfterOmission ? 'when a follow-up restores omitted images' : 'with repeated and mixed escaped placeholders'}`, () => {
            openImageDescription().then((imageUrls) => {
                cy.get('[data-cy="instructionsInput"]').type('AI description image regression - improve the description and keep both diagrams{enter}')
                cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
                const firstPreview = '[data-cy="aiMsg-2"] [data-cy="generatedSegment"]'
                cy.get(firstPreview).should('contain.text', 'using these diagrams.')
                cy.get(`${firstPreview} strong`).should('have.text', 'Practice')
                const repeatedImageUrls = [0, 1, 0, 1, 0, 1].map((index) => imageUrls[index])
                assertDescriptionImages(firstPreview, repeatedImageUrls)

                let historyId = 2
                let expectedText = 'using these diagrams.'
                let expectedImages = repeatedImageUrls
                if (restoreAfterOmission) {
                    cy.get('[data-cy="instructionsInput"]').should('be.enabled')
                        .type('AI description image regression - omit the images for this draft{enter}')
                    cy.get('[data-cy="aiMsg-4"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
                    cy.get('[data-cy="aiMsg-4"] [data-cy="generatedSegment"]').should('contain.text', 'without pictures.')
                    cy.get('[data-cy="aiMsg-4"] [data-cy="generatedSegment"] img').should('not.exist')
                    cy.get('[data-cy="instructionsInput"]').should('be.enabled')
                        .type('AI description image regression - restore both original images{enter}')
                    cy.get('[data-cy="aiMsg-6"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
                    expectedText = 'Practice using the original diagrams again.'
                    expectedImages = [imageUrls[1], imageUrls[0]]
                    historyId = 6
                    cy.get('[data-cy="aiMsg-6"] [data-cy="generatedSegment"]').should('contain.text', expectedText)
                    assertDescriptionImages('[data-cy="aiMsg-6"] [data-cy="generatedSegment"]', expectedImages)
                }

                cy.intercept('POST', '/api/validation/description', (req) => {
                    if (req.body.value?.includes(expectedText)) {
                        req.alias = 'generatedDescriptionValidation'
                    }
                })
                cy.get(`[data-cy="useGenValueBtn-${historyId}"]`).should('be.enabled').click()
                cy.get('[data-cy="instructionsInput"]').should('not.exist')
                cy.get(imageDescriptionEditor).should('contain.text', expectedText)
                assertDescriptionImages(imageDescriptionEditor, expectedImages)
                // Synchronize debounced validation rather than sleeping before saving.
                cy.wait('@generatedDescriptionValidation')
                cy.get('[data-cy="saveDialogBtn"]').should('be.enabled').click()
                cy.get('[data-cy="saveDialogBtn"]').should('not.exist')
                cy.get('[data-cy="skillOverviewDescription"]').should('contain.text', expectedText)
                assertDescriptionImages('[data-cy="skillOverviewDescription"]', expectedImages)
                cy.reload()
                cy.get('[data-cy="skillOverviewDescription"]').should('contain.text', expectedText)
                assertDescriptionImages('[data-cy="skillOverviewDescription"]', expectedImages)
            })
        })
    })

    it('preserves embedded images across successive description refinements, saving and reloading', () => {
        openImageDescription().then((imageUrls) => {
            cy.get('[data-cy="instructionsInput"]').type('AI description image regression - improve the description and keep both diagrams{enter}')
            cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
            assertDescriptionImages('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]', [0, 1, 0, 1, 0, 1].map((index) => imageUrls[index]))

            cy.get('[data-cy="instructionsInput"]').should('be.enabled')
                .type('AI description image regression - simplify while keeping both diagrams{enter}')
            cy.get('[data-cy="aiMsg-4"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
            cy.get('[data-cy="aiMsg-4"] [data-cy="generatedSegment"]').should('contain.text', 'Study both diagrams step by step.')
            assertDescriptionImages('[data-cy="aiMsg-4"] [data-cy="generatedSegment"]', imageUrls)

            // The third fixture requires the second draft with raw placeholders in assistant history.
            cy.get('[data-cy="instructionsInput"]').should('be.enabled')
                .type('AI description image regression - reorder the diagrams in the simplified draft{enter}')
            const finalText = 'Compare the second diagram with the first diagram.'
            cy.get('[data-cy="aiMsg-6"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
            cy.get('[data-cy="aiMsg-6"] [data-cy="generatedSegment"]').should('contain.text', finalText)
            const reorderedImages = [imageUrls[1], imageUrls[0]]
            assertDescriptionImages('[data-cy="aiMsg-6"] [data-cy="generatedSegment"]', reorderedImages)
            cy.intercept('POST', '/api/validation/description', (req) => {
                if (req.body.value?.includes(finalText)) {
                    req.alias = 'refinedDescriptionValidation'
                }
            })
            cy.get('[data-cy="useGenValueBtn-6"]').should('be.enabled').click()
            cy.get(imageDescriptionEditor).should('contain.text', finalText)
            assertDescriptionImages(imageDescriptionEditor, reorderedImages)
            cy.wait('@refinedDescriptionValidation')
            cy.get('[data-cy="saveDialogBtn"]').should('be.enabled').click()
            cy.get('[data-cy="saveDialogBtn"]').should('not.exist')
            cy.get('[data-cy="skillOverviewDescription"]').should('contain.text', finalText)
            assertDescriptionImages('[data-cy="skillOverviewDescription"]', reorderedImages)
            cy.reload()
            cy.get('[data-cy="skillOverviewDescription"]').should('contain.text', finalText)
            assertDescriptionImages('[data-cy="skillOverviewDescription"]', reorderedImages)
        })
    })

    it('does not replace an unmapped image placeholder with a different image', () => {
        openImageDescription().then((imageUrls) => {
            cy.get('[data-cy="instructionsInput"]').type('AI description image regression - return an unmapped image reference{enter}')
            cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
            const preview = '[data-cy="aiMsg-2"] [data-cy="generatedSegment"]'
            assertDescriptionImages(preview, [imageUrls[0]], true)
            cy.get(preview).should(($preview) => {
                expect($preview.text().match(/---IMG-01/g)).to.have.length(2)
            })
        })
    })

    it('generate a new description for a skill', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createProject(1);
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1')
        cy.get('@getConfig')

        cy.get('[data-cy="editSkillButton_skill1"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newDescWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')
        cy.get('[data-cy="instructionsInput"]').type('Learn chess{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Learn chess')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(chessGenValue)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')
        cy.get('[data-cy="markdownEditorInput"]').contains(chessGenValue)
        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="saveDialogBtn"]').should('not.exist')
        cy.get('[data-cy="skillOverviewDescription"]').contains(chessGenValue)
    });

    it('update an existing skill description', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createProject(1);
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1, { description: 'existing description' })

        cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1')
        cy.get('@getConfig')

        cy.get('[data-cy="editSkillButton_skill1"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(existingDescWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')
        cy.get('[data-cy="generatedSegmentNotes"]').should('not.exist')
        let requestBody
        cy.intercept('POST', '/openai/chat', (req) => {
            requestBody = req.body;
            req.reply();
        }).as('genDescription1');
        cy.get('[data-cy="instructionsInput"]').type('Learn chess{enter}')
        cy.get('@genDescription1').then(() => {
            expect(requestBody.messages).to.have.length(1);
            expect(requestBody.messages[0].role).to.equal('User')
            expect(requestBody.messages[0].content).to.contain('Modify current descriptions based on the following user instructions:');
            expect(requestBody.messages[0].content).to.contain('Learn chess');
        });
        cy.get('[data-cy="userMsg-1"]').contains('Learn chess')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(chessGenValue)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegmentNotes"]').contains('Modified chess board!')
        cy.get('[data-cy="aiMsg-2"] [data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="aiMsg-2"] [data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')
        cy.validateMarkdownEditorText('[data-cy="markdownEditorInput"]', [chessGenValue])
        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="saveDialogBtn"]').should('not.exist')
        cy.get('[data-cy="skillOverviewDescription"]').contains(chessGenValue)
    });

    it('conversation to generate a new description for a skill', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createProject(1);
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1')
        cy.get('@getConfig')

        cy.get('[data-cy="editSkillButton_skill1"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newDescWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        let requestBody
        cy.intercept('POST', '/openai/chat', (req) => {
            requestBody = req.body;
            req.reply();
        }).as('genDescription1');
        cy.get('[data-cy="instructionsInput"]').type('Learn chess{enter}')
        cy.get('@genDescription1').then(() => {
            expect(requestBody.messages).to.have.length(1);
            expect(requestBody.messages[0].role).to.equal('User')
            expect(requestBody.messages[0].content).to.contain('Generate a detailed description for a skill based on this information:');
            expect(requestBody.messages[0].content).to.contain('Learn chess');
        });

        cy.get('[data-cy="userMsg-1"]').contains('Learn chess')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(chessGenValue)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')


        cy.intercept('POST', '/openai/chat', (req) => {
            requestBody = req.body;
            req.reply();
        }).as('genDescription2');
        cy.get('[data-cy="instructionsInput"]').type('Learn chess{enter}')
        cy.get('@genDescription2').then(() => {
            expect(requestBody.messages).to.have.length(3);
            expect(requestBody.messages[0].role).to.equal('User')
            expect(requestBody.messages[0].content).to.contain('Generate a detailed description for a skill based on this information:');
            expect(requestBody.messages[0].content).to.contain('Learn chess');

            expect(requestBody.messages[1].role).to.equal('Assistant')
            expect(requestBody.messages[1].content).to.contain('In order to learn chess you will need to get a chess board!')

            expect(requestBody.messages[2].role).to.equal('User')
            expect(requestBody.messages[2].content).to.contain('Apply the following instructions to this conversation')
        })
    });

    it('apply prefix after generating a new description for a skill', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                conf.addPrefixToInvalidParagraphsOptions = '(A) ,(B) ,(C) ,(D) ';
                res.send(conf);
            });
        }).as('getConfig');
        cy.createProject(1);
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1')
        cy.get('@getConfig')

        cy.get('[data-cy="editSkillButton_skill1"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newDescWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')
        cy.get('[data-cy="instructionsInput"]').type('jabberwocky{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('jabberwocky')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.validateMarkdownViewerText('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]', [
            'Has jabberwocky',
            'clean line',
            'jabberwocky again',
            'and nothing here'
        ])

        cy.get('[data-cy="aiMsg-2"] [data-cy="useGenValueBtn-2"]').should('be.enabled')
        cy.get(`[data-cy="aiMsg-2"] [data-cy="addPrefixBtn"]`).should('be.enabled')
        cy.get('[data-cy="instructionsInput"]').should('have.focus')

        cy.get(`[data-cy="aiMsg-2"] [data-cy="prefixSelect"]`).click()
        const options = ['A', 'B', 'C', 'D']
        options.forEach((val) => {
            cy.get(`[data-pc-section="overlay"] [data-pc-section="list"] [aria-label="(${val}) "]`)
        })

        cy.get(`[data-pc-section="overlay"] [data-pc-section="list"] [aria-label="(${options[2]}) "]`).click()
        cy.get(`[data-cy="aiMsg-2"] [data-cy="addPrefixBtn"]`).click()

        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')
        cy.get(`[data-cy="aiMsg-2"] [data-cy="addPrefixBtn"]`).should('not.exist')

        cy.validateMarkdownEditorText('[data-cy="markdownEditorInput"]', [
            '(C) Has jabberwocky',
            'clean line',
            '(C) jabberwocky again',
            'and nothing here'
        ])
    });

    it('ability to customize prefix button', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                conf.addPrefixToInvalidParagraphsOptions = '(A) ,(B) ,(C) ,(D) ';
                conf.addPrefixToGeneratedValueBtnLabel = 'Prefix Custom Label'
                res.send(conf);
            });
        }).as('getConfig');
        cy.createProject(1);
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1')
        cy.get('@getConfig')

        cy.get('[data-cy="editSkillButton_skill1"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newDescWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')
        cy.get('[data-cy="instructionsInput"]').type('Learn chess{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Learn chess')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(chessGenValue)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')
        cy.get(`[data-cy="aiMsg-2"] [data-cy="addPrefixBtn"]`).should('be.enabled')
        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get(`[data-cy="aiMsg-2"] [data-cy="addPrefixBtn"]`).contains('Prefix Custom Label')
    });

    it('handle if stream pauses periodically', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                conf.addPrefixToInvalidParagraphsOptions = '(A) ,(B) ,(C) ,(D) ';
                res.send(conf);
            });
        }).as('getConfig');


        cy.createProject(1);
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        // Set a longer timeout for this test since we're testing a timeout scenario
        Cypress.config('defaultCommandTimeout', 60000); // 40 seconds

        cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1')
        cy.get('@getConfig')

        cy.get('[data-cy="editSkillButton_skill1"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newDescWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')
        cy.get('[data-cy="instructionsInput"]').type('paragraphs{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('paragraphs')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)

        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains('Paragraph 1')
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains('Paragraph 2')
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains('Paragraph 3')
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)

        const expectedLines = [
            'Paragraph 1',
            'Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt ut labore et dolore magna aliqua. Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris nisi ut aliquip ex ea commodo consequat. Duis aute irure dolor in reprehenderit in voluptate velit esse cillum dolore eu fugiat nulla pariatur. Excepteur sint occaecat cupidatat non proident, sunt in culpa qui officia deserunt mollit anim id est laborum.',
            'Paragraph 2',
            'Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt ut labore et dolore magna aliqua. Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris nisi ut aliquip ex ea commodo consequat. Duis aute irure dolor in reprehenderit in voluptate velit esse cillum dolore eu fugiat nulla pariatur. Excepteur sint occaecat cupidatat non proident, sunt in culpa qui officia deserunt mollit anim id est laborum.',
            'Paragraph 3',
            'Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt ut labore et dolore magna aliqua. Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris nisi ut aliquip ex ea commodo consequat. Duis aute irure dolor in reprehenderit in voluptate velit esse cillum dolore eu fugiat nulla pariatur. Excepteur sint occaecat cupidatat non proident, sunt in culpa qui officia deserunt mollit anim id est laborum.'
        ]
        cy.validateMarkdownViewerText('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]', expectedLines)
    });

});
