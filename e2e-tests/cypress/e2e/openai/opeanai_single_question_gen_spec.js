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
    newSingleQuestionWelcomeMsg,
    gotStartedMsg,
    completedMsg,
    selectRockBandsQuestion,
    selectSingleRockBandQuestion,
    matchingQuestion,
    textInputQuestion, errMsg, existingQuestionWelcomeMsg
}
    from './openai_helper_commands'

describe('Generate Single Question Tests', () => {
    let aiLabel;

    before(() => {
        cy.request('/public/config').then(({ body }) => {
            aiLabel = body.aiLabel || 'AI';
        });
    });

    const validateAnswers = (expected, matching = false) => {
        expected.forEach((answer, index) => {
            if (matching) {
                cy.get(`[data-cy="termText-${index}"]`).should('have.value', answer.term)
                cy.get(`[data-cy="answerText-${index}"]`).should('have.value', answer.value)
            } else {
                cy.get(`[data-cy="answer-${index}"] [data-pc-name="inputtext"]`).should('have.value', answer.text)
                answer.isCorrect ? cy.get(`[data-cy="answer-${index}"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]`) : cy.get(`[data-cy="answer-${index}"] [data-cy="selectCorrectAnswer"] [data-cy="notSelected"]`)
            }
        })
    }
    const validateSavedAnswers = (expected, matching = false, questionNum = 1) => {
        expected.forEach((answer, index) => {
            if (matching) {
                cy.get(`[data-cy="questionDisplayCard-${questionNum}"] [data-cy="question-${questionNum}-answer-${index}-term"]`).should('have.text', answer.term)
                cy.get(`[data-cy="questionDisplayCard-${questionNum}"] [data-cy="question-${questionNum}-answer-${index}-value"]`).should('have.text', answer.value)
            } else {
                cy.get(`[data-cy="answer-${index}_displayText"]`).should('have.text', answer.text)
                answer.isCorrect ? cy.get(`[data-cy="answerDisplay-${index}"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]`) : cy.get(`[data-cy="answerDisplay-${index}"] [data-cy="selectCorrectAnswer"] [data-cy="notSelected"]`)
            }
        })
    }

    it('generate a new Multiple Answers question', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(selectRockBandsQuestion)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Led Zeppelin`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Norah Jones`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')

        cy.get('[data-cy="markdownEditorInput"]').contains(selectRockBandsQuestion)

        const expectedAnswers = [
            { text: 'Led Zeppelin', isCorrect: true },
            { text: 'Daft Punk', isCorrect: false },
            { text: 'Pink Floyd', isCorrect: true },
            { text: 'The Beatles', isCorrect: true },
            { text: 'Norah Jones', isCorrect: false },
        ]

        validateAnswers(expectedAnswers)

        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

        cy.get('[data-cy="questionDisplayCard-1"]').contains(selectRockBandsQuestion)
        validateSavedAnswers(expectedAnswers)
    });

    it('generate a new Multiple Choice question', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(selectSingleRockBandQuestion)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Led Zeppelin`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Bach`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')

        cy.get('[data-cy="markdownEditorInput"]').contains(selectSingleRockBandQuestion)

        cy.get('[data-cy="answerTypeSelector"] [data-cy="selectionItem_SingleChoice"]')
        const expectedAnswers = [
            { text: 'Led Zeppelin', isCorrect: true },
            { text: 'Mozart', isCorrect: false },
            { text: 'Eminem', isCorrect: false },
            { text: 'Bach', isCorrect: false },
        ]

        validateAnswers(expectedAnswers)

        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

        cy.get('[data-cy="questionDisplayCard-1"]').contains(selectSingleRockBandQuestion)
        validateSavedAnswers(expectedAnswers)
    })

    it('preserves generated answers and correctness in follow-up conversation history', () => {
        const refinedQuestion = 'Which of these performers is a rock band?'
        const expectedAnswers = [
            { text: 'Led Zeppelin', isCorrect: true },
            { text: 'Mozart', isCorrect: false },
            { text: 'Eminem', isCorrect: false },
            { text: 'Bach', isCorrect: false },
        ]
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                res.body.enableOpenAIIntegration = true
                res.send(res.body)
            })
        })
        cy.createQuizDef(1)
        cy.visit('/administrator/quizzes/quiz1')
        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="genQuestionTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="instructionsInput"]').type('AI answer history regression - generate a rock band question{enter}')
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').should('contain.text', selectSingleRockBandQuestion)
        expectedAnswers.forEach((answer) => {
            cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').should('contain.text', answer.text)
        })

        // This fixture only matches if the assistant history includes the complete original answers.
        cy.get('[data-cy="instructionsInput"]').should('be.enabled')
            .type('AI answer history regression - clarify the question but preserve every answer and its correctness{enter}')
        cy.get('[data-cy="aiMsg-4"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
        cy.get('[data-cy="aiMsg-4"] [data-cy="generatedSegment"]').should('contain.text', refinedQuestion)
        expectedAnswers.forEach((answer) => {
            cy.get('[data-cy="aiMsg-4"] [data-cy="generatedAnswers"]').should('contain.text', answer.text)
        })
        cy.get('[data-cy="useGenValueBtn-4"]').should('be.enabled').click()
        cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]').should('contain.text', refinedQuestion)
        validateAnswers(expectedAnswers)
        cy.get('[data-cy="answer-4"]').should('not.exist')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]').should('contain.text', refinedQuestion)
        validateSavedAnswers(expectedAnswers)
    })

    const imageGenerationScenarios = [false, true]
    imageGenerationScenarios.forEach((withFollowUp) => {
        it(`preserves an embedded quiz question image after ${withFollowUp ? 'a follow-up' : 'the first AI response'} and saving`, () => {
            const initialQuestion = 'Which shape is shown in the diagram?'
            const refinedQuestion = 'Which geometric shape is shown in the diagram?'
            const expectedQuestion = withFollowUp ? refinedQuestion : initialQuestion
            const expectedAnswers = [
                { text: 'Triangle', isCorrect: true },
                { text: 'Circle', isCorrect: false },
            ]
            cy.intercept('GET', '/public/config', (req) => {
                req.reply((res) => {
                    res.body.enableOpenAIIntegration = true
                    res.send(res.body)
                })
            })
            cy.createQuizDef(1)
            cy.fixture('skilltree_logo.png', 'base64').then((imageBase64) => {
                const imageUrl = `data:image/png;base64,${imageBase64}`
                const editor = '[data-cy="questionText"] [data-cy="markdownEditorInput"]'
                const savedQuestion = '[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]'
                const assertImage = (selector) => {
                    cy.get(selector).should('not.contain.text', 'IMG-0')
                    cy.get(`${selector} img`).filter(':visible').should('have.length', 1)
                        .and('be.visible').and('have.attr', 'src', imageUrl)
                        .should(($image) => {
                            expect($image[0].naturalWidth, 'original image loaded').to.be.greaterThan(0)
                        })
                }
                cy.createQuizQuestionDef(1, 1, {
                    question: `Identify the shape in this diagram.\n\n![Quiz diagram](${imageUrl})`,
                })
                cy.visit('/administrator/quizzes/quiz1')
                assertImage(savedQuestion)
                cy.get('[data-cy="editQuestionButton_1"]').click()
                assertImage(`${editor} .toastui-editor-ww-container`)
                cy.get('[data-cy="aiButton"]').click()
                cy.get('[data-cy="aiMsg-0"]').should('contain.text', existingQuestionWelcomeMsg)
                cy.get('[data-cy="instructionsInput"]').type('AI quiz image regression - improve the question and keep the diagram{enter}')
                cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
                cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').should('contain.text', initialQuestion)
                assertImage('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]')

                if (withFollowUp) {
                    cy.get('[data-cy="instructionsInput"]').should('be.enabled')
                        .type('AI quiz image regression - clarify the question and keep the diagram{enter}')
                    cy.get('[data-cy="aiMsg-4"] [data-cy="finalSegment"]').should('contain.text', completedMsg)
                    cy.get('[data-cy="aiMsg-4"] [data-cy="generatedSegment"]').should('contain.text', refinedQuestion)
                    assertImage('[data-cy="aiMsg-4"] [data-cy="generatedSegment"]')
                }

                cy.intercept('POST', '/api/validation/description', (req) => {
                    if (req.body.value?.startsWith(expectedQuestion)) {
                        req.alias = 'generatedQuestionValidation'
                    }
                })
                cy.get(`[data-cy="useGenValueBtn-${withFollowUp ? 4 : 2}"]`).should('be.enabled').click()
                cy.get('[data-cy="instructionsInput"]').should('not.exist')
                cy.get(editor).should('contain.text', expectedQuestion)
                assertImage(`${editor} .toastui-editor-ww-container`)
                validateAnswers(expectedAnswers)
                // Applying AI content triggers debounced validation; wait for it before submitting.
                cy.wait('@generatedQuestionValidation')
                cy.get('[data-cy="saveDialogBtn"]').should('be.enabled').click()
                cy.get(editor).should('not.exist')
                cy.get(savedQuestion).should('contain.text', expectedQuestion)
                assertImage(savedQuestion)
                validateSavedAnswers(expectedAnswers)

                cy.reload()
                cy.get(savedQuestion).should('contain.text', expectedQuestion)
                assertImage(savedQuestion)
                validateSavedAnswers(expectedAnswers)
            })
        })
    })

    it('generate a new Multiple Choice question and change answers before saving', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(selectSingleRockBandQuestion)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Led Zeppelin`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Bach`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')

        cy.get('[data-cy="markdownEditorInput"]').contains(selectSingleRockBandQuestion)

        cy.get('[data-cy="answerTypeSelector"] [data-cy="selectionItem_SingleChoice"]')

        validateAnswers([
            { text: 'Led Zeppelin', isCorrect: true },
            { text: 'Mozart', isCorrect: false },
            { text: 'Eminem', isCorrect: false },
            { text: 'Bach', isCorrect: false },
        ])

        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()
        validateAnswers([
            { text: 'Led Zeppelin', isCorrect: false },
            { text: 'Mozart', isCorrect: true },
            { text: 'Eminem', isCorrect: false },
            { text: 'Bach', isCorrect: false },
        ])

        cy.get('[data-cy="answer-3"] [data-cy="selectCorrectAnswer"]').click()
        validateAnswers([
            { text: 'Led Zeppelin', isCorrect: false },
            { text: 'Mozart', isCorrect: false },
            { text: 'Eminem', isCorrect: false },
            { text: 'Bach', isCorrect: true },
        ])

        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

        cy.get('[data-cy="questionDisplayCard-1"]').contains(selectSingleRockBandQuestion)
        validateSavedAnswers([
            { text: 'Led Zeppelin', isCorrect: false },
            { text: 'Mozart', isCorrect: false },
            { text: 'Eminem', isCorrect: false },
            { text: 'Bach', isCorrect: true },
        ])
    })

    it('generate a new Text Input question', () => {
        cy.viewport(1280, 1400)
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_TextInput"]').click()
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(textInputQuestion)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"] [data-cy="textAreaPlaceHolder"]')
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')

        cy.get('[data-cy="markdownEditorInput"]').contains(textInputQuestion)
        cy.get('[data-cy="answerTypeSelector"] [data-cy="selectionItem_TextInput"]')

        cy.wait(1000)
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

        cy.get('[data-cy="questionDisplayCard-1"]').contains(textInputQuestion)
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="textAreaPlaceHolder"]')
    })

    it('generates and applies a Fill In the Blank question', () => {
        const question = 'The rock bands behind Hey Jude and Bohemian Rhapsody are ___ and ___.';
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1');
        cy.get('@getConfig');
        cy.get('[data-cy="btn_Questions"]').click();
        cy.get('[data-cy="aiButton"]').click();
        cy.get('[data-cy="genQuestionTypeSelector"]').click();
        cy.get('[data-cy="selectionItem_FillInTheBlank"]').click();
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}');

        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').should('contain.text', question);
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').should('contain.text', 'The Beatles').and('contain.text', 'Queen');
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').should('contain.text', completedMsg);
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled').click();

        cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]').should('contain.text', question);
        cy.get('[data-cy="answerTypeSelector"] [data-cy="selectionItem_FillInTheBlank"]').should('exist');
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'The Beatles');
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'Queen');
        cy.get('[data-cy="answer-2"]').should('not.exist');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled').click();
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]').should('contain.text', question);
        cy.get('[data-cy="questionDisplayCard-1"]').should('contain.text', 'The Beatles').and('contain.text', 'Queen');
    });

    it('generate a new Matching question', () => {
        cy.viewport(1280, 1400)
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_Matching"]').click()
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(matchingQuestion)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`The Beatles`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Queen`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')
        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')

        cy.get('[data-cy="markdownEditorInput"]').contains(matchingQuestion)
        cy.get('[data-cy="answerTypeSelector"] [data-cy="selectionItem_Matching"]')
        const expectedAnswers = [
            { term: 'The Beatles', value: 'Hey Jude' },
            { term: 'Queen', value: 'Bohemian Rhapsody' },
            { term: 'Led Zeppelin', value: 'Stairway to Heaven' },
            { term: 'Pink Floyd', value: 'Another Brick in the Wall' },
        ]
        validateAnswers(expectedAnswers, true)

        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

        cy.get('[data-cy="questionDisplayCard-1"]').contains(matchingQuestion)
        validateSavedAnswers(expectedAnswers, true)
    })

    it('gracefully handle the error when answers are sent with bad json', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands - Bad JSON{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(selectRockBandsQuestion)
        cy.get('[data-cy="finalSegment"]').should('contain.text', `The ${aiLabel} returned answers in an invalid format. Please ask it to regenerate the question with a valid JSON array of answers.`)
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')
    });

    it('generate a new Multiple Choice question with a prefix', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.addPrefixToInvalidParagraphsOptions = '(A) ,(B) ,(C) ,(D) ';
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="instructionsInput"]').type('Great jabberwocky rock bands{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great jabberwocky rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains('Select jabberwocky rock bands?')
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Led Zeppelin`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Norah Jones`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')

        cy.get('[data-cy="prefixSelect"]').click()
        const letters = ['A', 'B', 'C', 'D'];
        for (const letter of letters) {
            cy.get(`[data-pc-section="overlay"] [data-pc-section="list"] [aria-label="(${letter}) "]`);
        }

        cy.get('[data-pc-section="overlay"] [data-pc-section="list"] [aria-label="(B) "]').click()

        cy.get('[data-cy="addPrefixBtn"]').click()

        cy.get('[data-cy="markdownEditorInput"]').contains('(B) Select jabberwocky rock bands?')

        const expectedAnswers = [
            { text: 'Led Zeppelin', isCorrect: true },
            { text: 'Daft Punk', isCorrect: false },
            { text: 'Pink Floyd', isCorrect: true },
            { text: 'The Beatles', isCorrect: true },
            { text: 'Norah Jones', isCorrect: false },
        ]

        validateAnswers(expectedAnswers)
    })

    it('edit existing Multiple Choice question', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="editQuestionButton_1"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(existingQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"] [data-cy="selectionItem_SingleChoice"]')

        cy.intercept('POST', '/openai/chat', (req) => {
            const requestBody = req.body;
            req.reply();

            req.on('response', (res) => {
                expect(requestBody).to.have.property('messages');
                const userInstructions = requestBody.messages[0].content.replace(/\s+/g, ' ').trim();

                // Validate question
                const expectedQuestion = '## Existing Question ### Question: This is a question # 1';
                expect(userInstructions).to.include(expectedQuestion.replace(/\s+/g, ' ').trim());

                const expectedAnswers = [
                    { answer: "Question 1 - First Answer", isCorrect: true },
                    { answer: "Question 1 - Second Answer", isCorrect: false },
                    { answer: "Question 1 - Third Answer", isCorrect: false }
                ];

                // Parse the userInstructions to get the answers section
                const answersMatch = userInstructions.match(/### Answers:\s*(\[.*?\])/s);
                expect(answersMatch).to.exist;

                const actualAnswers = JSON.parse(answersMatch[1]);
                expect(actualAnswers).to.have.length(expectedAnswers.length);

                expectedAnswers.forEach((expected, index) => {
                    const actual = actualAnswers[index];
                    expect(actual).to.include({
                        answer: expected.answer,
                        isCorrect: expected.isCorrect,
                    });
                    // validate that displayOrder and multiPartAnswer properties do not exist
                    expect(actual).to.not.have.property('displayOrder');
                    expect(actual).to.not.have.property('multiPartAnswer');
                });
            });
        }).as('genDescription');
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.wait('@genDescription')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(selectSingleRockBandQuestion)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Led Zeppelin`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Bach`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')

        cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]').should('be.visible')
        cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]').contains(selectSingleRockBandQuestion)

        cy.get('[data-cy="answerTypeSelector"] [data-cy="selectionItem_SingleChoice"]')
        const expectedAnswers = [
            { text: 'Led Zeppelin', isCorrect: true },
            { text: 'Mozart', isCorrect: false },
            { text: 'Eminem', isCorrect: false },
            { text: 'Bach', isCorrect: false },
        ]

        validateAnswers(expectedAnswers)

        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
        cy.wait(1000)
        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

        cy.get('[data-cy="questionDisplayCard-1"]').contains(selectSingleRockBandQuestion)
        validateSavedAnswers(expectedAnswers)
    })

    it('edit existing Multiple Answers question', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);
        cy.createQuizMultipleChoiceQuestionDef(1, 1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="editQuestionButton_1"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(existingQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"] [data-cy="selectionItem_MultipleChoice"]')

        cy.intercept('POST', '/openai/chat', (req) => {
            const requestBody = req.body;
            req.reply();

            req.on('response', (res) => {
                expect(requestBody).to.have.property('messages');
                const userInstructions = requestBody.messages[0].content.replace(/\s+/g, ' ').trim();

                // Validate question
                const expectedQuestion = '## Existing Question ### Question: This is a question # 1';
                expect(userInstructions).to.include(expectedQuestion.replace(/\s+/g, ' ').trim());

                const expectedAnswers = [
                    { answer: "First Answer", isCorrect: true },
                    { answer: "Second Answer", isCorrect: false },
                    { answer: "Third Answer", isCorrect: true },
                    { answer: "Fourth Answer", isCorrect: false },
                ];

                // Parse the userInstructions to get the answers section
                const answersMatch = userInstructions.match(/### Answers:\s*(\[.*?\])/s);
                expect(answersMatch).to.exist;

                const actualAnswers = JSON.parse(answersMatch[1]);
                expect(actualAnswers).to.have.length(expectedAnswers.length);

                expectedAnswers.forEach((expected, index) => {
                    const actual = actualAnswers[index];
                    expect(actual).to.include({
                        answer: expected.answer,
                        isCorrect: expected.isCorrect,
                    });
                    // validate that displayOrder and multiPartAnswer properties do not exist
                    expect(actual).to.not.have.property('displayOrder');
                    expect(actual).to.not.have.property('multiPartAnswer');
                });
            });
        }).as('genDescription');
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.wait('@genDescription')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(selectRockBandsQuestion)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Led Zeppelin`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Norah Jones`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="generatedSegmentNotes"]').contains("Here is what was changed")
        cy.get('[data-cy="generatedSegmentNotes"]').contains("Change 1")
        cy.get('[data-cy="generatedSegmentNotes"]').contains("Change 2")
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')

        cy.wait(1000)
        cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]').contains(selectRockBandsQuestion)

        cy.get('[data-cy="answerTypeSelector"] [data-cy="selectionItem_MultipleChoice"]')
        const expectedAnswers = [
            { text: 'Led Zeppelin', isCorrect: true },
            { text: 'Daft Punk', isCorrect: false },
            { text: 'Pink Floyd', isCorrect: true },
            { text: 'The Beatles', isCorrect: true },
            { text: 'Norah Jones', isCorrect: false },
        ]

        validateAnswers(expectedAnswers)

        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

        cy.get('[data-cy="questionDisplayCard-1"]').contains(selectRockBandsQuestion)
        validateSavedAnswers(expectedAnswers)
    })

    it('edit existing Text Input question', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);
        cy.createTextInputQuestionDef(1, 1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="editQuestionButton_1"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(existingQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"] [data-cy="selectionItem_TextInput"]')

        cy.intercept('POST', '/openai/chat', (req) => {
            const requestBody = req.body;
            req.reply();

            req.on('response', (res) => {
                expect(requestBody).to.have.property('messages');
                const userInstructions = requestBody.messages[0].content.replace(/\s+/g, ' ').trim();

                // Validate question
                const expectedQuestion = '## Existing Question ### Question: This is a question # 1';
                expect(userInstructions).to.include(expectedQuestion.replace(/\s+/g, ' ').trim());

                const expectedAnswers = [];

                // Parse the userInstructions to get the answers section
                const answersMatch = userInstructions.match(/### Answers:\s*(\[.*?\])/s);
                expect(answersMatch).to.exist;

                const actualAnswers = JSON.parse(answersMatch[1]);
                expect(actualAnswers).to.have.length(expectedAnswers.length);

                expectedAnswers.forEach((expected, index) => {
                    const actual = actualAnswers[index];
                    expect(actual).to.include({
                        answer: expected.answer,
                        isCorrect: expected.isCorrect,
                    });
                    // validate that displayOrder and multiPartAnswer properties do not exist
                    expect(actual).to.not.have.property('displayOrder');
                    expect(actual).to.not.have.property('multiPartAnswer');
                });
            });
        }).as('genDescription');
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.wait('@genDescription')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(textInputQuestion)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"] [data-cy="textAreaPlaceHolder"]')
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-2"]').click()
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')

        cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]').should('be.visible')
        cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]').contains(textInputQuestion)

        cy.get('[data-cy="answerTypeSelector"] [data-cy="selectionItem_TextInput"]')
        cy.wait(1000)
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

        cy.get('[data-cy="questionDisplayCard-1"]').contains(textInputQuestion)
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="textAreaPlaceHolder"]')
    })

    it('use any information that was already entered', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="markdownEditorInput"]').type('What is the capital of France?')

        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()

        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('Berlin')
        cy.get('[data-cy="answer-3"] [data-cy="answerText"]').type('Paris')

        cy.get('[data-cy="answer-3"] [data-cy="selectCorrectAnswer"]').click()

        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(existingQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"] [data-cy="selectionItem_SingleChoice"]')

        cy.intercept('POST', '/openai/chat', (req) => {
            const requestBody = req.body;
            req.reply();

            req.on('response', (res) => {
                expect(requestBody).to.have.property('messages');
                const userInstructions = requestBody.messages[0].content.replace(/\s+/g, ' ').trim();

                const expectedTask = '# Task: Update an existing SingleChoice Question Type'
                expect(userInstructions).to.include(expectedTask.replace(/\s+/g, ' ').trim());

                const expectedQuestion = '## Existing Question ### Question: What is the capital of France?';
                expect(userInstructions).to.include(expectedQuestion.replace(/\s+/g, ' ').trim());

                const expectedAnswers = [
                    { answer: "Berlin", isCorrect: false },
                    { answer: "Paris", isCorrect: true },
                ];

                // Parse the userInstructions to get the answers section
                const answersMatch = userInstructions.match(/### Answers:\s*(\[.*?\])/s);
                expect(answersMatch).to.exist;

                const actualAnswers = JSON.parse(answersMatch[1]);
                expect(actualAnswers).to.have.length(expectedAnswers.length);

                expectedAnswers.forEach((expected, index) => {
                    const actual = actualAnswers[index];
                    expect(actual).to.include({
                        answer: expected.answer,
                        isCorrect: expected.isCorrect,
                    });
                    // validate that displayOrder and multiPartAnswer properties do not exist
                    expect(actual).to.not.have.property('displayOrder');
                    expect(actual).to.not.have.property('multiPartAnswer');
                });
            });
        }).as('genDescription');
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.wait('@genDescription')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedSegment"]').contains(selectSingleRockBandQuestion)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Led Zeppelin`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="generatedAnswers"]').contains(`Bach`)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="instructionsInput"]').should('have.focus')
    })

    it('Cannot change question type after initial question generation when openAiDisableSingleQuestionTypeChange is true', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                conf.openAiDisableSingleQuestionTypeChange = true
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"]').should('not.have.class', 'p-disabled')
        cy.get('[data-cy="genQuestionTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="genQuestionTypeSelector"]').should('have.class', 'p-disabled')
    })

    it('Can change question type after initial question generation when openAiDisableSingleQuestionTypeChange is not true', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"]').should('not.have.class', 'p-disabled')
        cy.get('[data-cy="genQuestionTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="genQuestionTypeSelector"]').should('not.have.class', 'p-disabled')
    })

    it('Cannot change question type while question is being generated', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')

        cy.get('[data-cy="genQuestionTypeSelector"]').should('not.have.class', 'p-disabled')
        cy.get('[data-cy="genQuestionTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)

        cy.get('[data-cy="genQuestionTypeSelector"]').should('have.class', 'p-disabled')

        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('be.enabled')

        cy.get('[data-cy="genQuestionTypeSelector"]').should('not.have.class', 'p-disabled')
    })

    it('question generation can restart after a failure', () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                const conf = res.body;
                conf.enableOpenAIIntegration = true;
                res.send(conf);
            });
        }).as('getConfig');
        cy.createQuizDef(1);

        cy.visit('/administrator/quizzes/quiz1')
        cy.get('@getConfig')

        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="aiButton"]').click()
        cy.get('[data-cy="aiMsg-0"]').contains(newSingleQuestionWelcomeMsg)
        cy.get('[data-cy="userMsg-1"]').should('not.exist')
        cy.get('[data-cy="instructionsInput"]').type('will fail{enter}')
        cy.get('[data-cy="userMsg-1"]').contains('will fail')
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(errMsg)
        cy.get('[data-cy="useGenValueBtn-2"]').should('not.exist')
        cy.get(`[data-cy="addPrefixBtn"]`).should('not.exist')
        cy.get('[data-cy="instructionsInput"]').should('have.focus')


        cy.get('[data-cy="instructionsInput"]').type('Great rock bands{enter}')
        cy.get('[data-cy="userMsg-3"]').contains('Great rock bands')
        cy.get('[data-cy="aiMsg-4"] [data-cy="generatedSegment"]').contains(selectRockBandsQuestion)
        cy.get('[data-cy="aiMsg-4"] [data-cy="generatedAnswers"]').contains(`Led Zeppelin`)
        cy.get('[data-cy="aiMsg-4"] [data-cy="generatedAnswers"]').contains(`Norah Jones`)
        cy.get('[data-cy="aiMsg-4"] [data-cy="finalSegment"]').contains(completedMsg)
        cy.get('[data-cy="useGenValueBtn-4"]').should('be.enabled')

        // error must not go away
        cy.get('[data-cy="aiMsg-2"] [data-cy="origSegment"]').contains(gotStartedMsg)
        cy.get('[data-cy="aiMsg-2"] [data-cy="finalSegment"]').contains(errMsg)


        cy.get('[data-cy="instructionsInput"]').should('have.focus')
        cy.get('[data-cy="useGenValueBtn-4"]').click()
        cy.get('[data-cy="useGenValueBtn-4"]').should('not.exist')

        cy.get('[data-cy="markdownEditorInput"]').contains(selectRockBandsQuestion)

        const expectedAnswers = [
            { text: 'Led Zeppelin', isCorrect: true },
            { text: 'Daft Punk', isCorrect: false },
            { text: 'Pink Floyd', isCorrect: true },
            { text: 'The Beatles', isCorrect: true },
            { text: 'Norah Jones', isCorrect: false },
        ]

        validateAnswers(expectedAnswers)

        cy.get('[data-cy="saveDialogBtn"]').click()
        cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

        cy.get('[data-cy="questionDisplayCard-1"]').contains(selectRockBandsQuestion)
        validateSavedAnswers(expectedAnswers)
    });
});
