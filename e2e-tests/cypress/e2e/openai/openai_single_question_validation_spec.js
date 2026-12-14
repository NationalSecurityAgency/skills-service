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
import { completedMsg } from './openai_helper_commands';

describe('AI Single Question Parsing and Validation', () => {
    let aiLabel;

    before(() => {
        cy.request('/public/config').then(({ body }) => {
            aiLabel = body.aiLabel || 'AI';
        });
    });

    beforeEach(() => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                res.body.enableOpenAIIntegration = true;
                res.send(res.body);
            });
        });
        cy.createQuizDef(1);
    });

    const openQuestionGenerator = () => {
        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="btn_Questions"]').click();
        cy.get('[data-cy="aiButton"]').click();
        cy.get('[data-cy="genQuestionTypeSelector"]').click();
        cy.get('[data-cy="selectionItem_FillInTheBlank"]').click();
    };

    [false, true].forEach((fencedAnswers) => {
        it(`preserves Markdown and code with ${fencedAnswers ? 'fenced' : 'unfenced'} JSON answers`, () => {
            openQuestionGenerator();
            const answers = ['n // 2', '"https://example.org/*docs*/"'];
            cy.get('[data-cy="instructionsInput"]').type(`complex programming question with a code example - ${fencedAnswers ? 'fenced' : 'unfenced'} JSON answers{enter}`);
            cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').should('contain.text', completedMsg);
            answers.forEach((answer) => {
                cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').should('contain.text', answer);
            });
            cy.intercept('POST', '/api/validation/description', (req) => {
                if (req.body.value?.startsWith('Complete the Python expressions below.')) {
                    req.alias = 'generatedQuestionValidation';
                }
            });
            cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled').click();
            cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]')
                .should('contain.text', '## Code example')
                .and('contain.text', '# Use integer division and the documentation URL')
                .and('contain.text', 'half = ___')
                .and('contain.text', 'docs = ___')
                .and('contain.text', 'return half, docs')
                .and('contain.text', 'Keep both expressions intact.');
            answers.forEach((answer, index) => {
                cy.get(`[data-cy="answer-${index}"] [data-cy="answerText"]`).should('have.value', answer);
            });
            cy.get('[data-cy="answer-2"]').should('not.exist');
            // Applying AI content triggers debounced validation before saving.
            cy.wait('@generatedQuestionValidation');
            cy.get('[data-cy="saveDialogBtn"]').should('be.enabled').click();
            cy.get('[data-cy="markdownEditorInput"]').should('not.exist');
            cy.get('[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]')
                .should('contain.text', 'Code example')
                .and('contain.text', '# Use integer division and the documentation URL')
                .and('contain.text', 'return half, docs')
                .and('contain.text', 'Keep both expressions intact.');
            answers.forEach((answer) => {
                cy.get('[data-cy="questionDisplayCard-1"]').should('contain.text', answer);
            });
        });
    });

    [
        {
            prompt: 'AI blank validation - mismatched answers',
            error: (label) => `The generated question has 3 blank(s), but 2 answer(s). Please close and reopen the ${label} assistant to start a new conversation`
        },
        {
            prompt: 'AI blank validation - no blanks',
            error: (label) => `The generated question needs at least one blank (___). Please ask the ${label} to regenerate it.`
        }
    ].forEach(({ prompt, error }) => {
        it(`rejects generated questions: ${prompt}`, () => {
            openQuestionGenerator();
            cy.get('[data-cy="instructionsInput"]').type(`${prompt}{enter}`);
            cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').should('be.visible').and('contain.text', error(aiLabel));
            cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist');
            cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').should('not.exist');
            cy.get('[data-cy="questionDisplayCard-1"]').should('not.exist');
            cy.get('[data-cy="genQuestionTypeSelector"]').should('not.have.class', 'p-disabled');
            cy.get('[data-cy="instructionsInput"]').should('have.focus');
        });
    });

    ['*Labs*', '[Labs](https://example.org)'].forEach((label) => {
        it(`renders the display label literally in the title and generation errors: ${label}`, () => {
            cy.intercept('GET', '/public/config', (req) => {
                req.reply((res) => {
                    res.body.enableOpenAIIntegration = true;
                    res.body.aiLabel = label;
                    res.send(res.body);
                });
            });
            openQuestionGenerator();
            cy.contains('[data-pc-section="title"]', `${label} Assistant`)
                .should('be.visible').and('have.text', `${label} Assistant`);

            // Reuse the WireMock fixture through the backend streaming path.
            cy.get('[data-cy="instructionsInput"]').type('AI blank validation - no blanks{enter}');
            cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]')
                .should('be.visible')
                .and('have.text', `The generated question needs at least one blank (___). Please ask the ${label} to regenerate it.`);
            cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"] em, [data-cy="aiMsg-2"] [data-cy="finalSegment"] a')
                .should('not.exist');
            cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist');
        });
    });
});
