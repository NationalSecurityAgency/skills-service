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
import dayjs from 'dayjs';
import utcPlugin from 'dayjs/plugin/utc';

dayjs.extend(utcPlugin);

describe('Quiz Question CRUD Tests', () => {
    let releaseValidationResponse;

    afterEach(() => {
        if (releaseValidationResponse) {
            releaseValidationResponse();
            releaseValidationResponse = undefined;
        }
    });

    beforeEach(() => {
        Cypress.Commands.add('validateDisplayAnswer', (qNum, aNum, selected, isSingleChoice) => {
            const correctAnswerCheck = `[data-cy="questionDisplayCard-${qNum}"] [data-cy="answerDisplay-${aNum}"] [data-cy="selectCorrectAnswer"]`;
            if (selected) {
                cy.get(`${correctAnswerCheck} [data-cy="notSelected"]`)
                    .should('not.exist');
                cy.get(`${correctAnswerCheck} [data-cy="selected"]`);

                if (isSingleChoice) {
                    cy.get(`${correctAnswerCheck}  .fa-check-circle`)
                } else {
                    cy.get(`${correctAnswerCheck}  .fa-check-square`)
                }
            } else {
                cy.get(`${correctAnswerCheck} [data-cy="notSelected"]`)
                cy.get(`${correctAnswerCheck} [data-cy="selected"]`) .should('not.exist');

                if (isSingleChoice) {
                    cy.get(`${correctAnswerCheck} .fa-circle`)
                } else {
                    cy.get(`${correctAnswerCheck} .fa-square`)
                }
            }
        });
    });

    it('create single choice questions', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="noQuestionsYet"]')
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="pageHeaderStat_Questions"] [data-cy="statValue"]').should('have.text', '0')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'What is 2 + 2?')
        cy.get('[data-cy="answerHintEnableCheckbox"]').click()
        cy.get('[data-cy="answerHint"]').type('Trying counting with your fingers :)')
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('1')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('4')
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()

        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="answer-2"] [data-cy="answerText"]').type('3')

        cy.clickSaveDialogBtn()

        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]').contains('What is 2 + 2?')
        cy.validateDisplayAnswer(1, 0, false, true)
        cy.validateDisplayAnswer(1, 1, true, true)
        cy.validateDisplayAnswer(1, 2, false, true)
        cy.get('[data-cy="pageHeaderStat_Questions"] [data-cy="statValue"]').should('have.text', '1')
        cy.get('[data-cy="btn_Questions"]').should('have.focus')

        cy.openDialog('[data-cy="newQuestionOnBottomBtn"]', true)
        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'What is 1 + 2?')
        cy.get('[data-cy="answerHintEnableCheckbox"]').click()
        cy.get('[data-cy="answerHint"]').type('Trying counting with your fingers for this one too :)')
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('3')
        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('1')

        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()

        cy.get('[data-cy="answer-2"] [data-cy="answerText"]').type('three')
        cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-3"] [data-cy="answerText"]').type('4')

        cy.clickSaveDialogBtn()

        // q2
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="questionDisplayText"]').contains('What is 1 + 2?')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-0_displayText"]').should('have.text', '3')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-1_displayText"]').should('have.text', '1')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-2_displayText"]').should('have.text', 'three')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-3_displayText"]').should('have.text', '4')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-4_displayText"]').should('not.exist')
        cy.validateDisplayAnswer(2, 0, true, false)
        cy.validateDisplayAnswer(2, 1, false, false)
        cy.validateDisplayAnswer(2, 2, true, false)
        cy.validateDisplayAnswer(2, 3, false, false)
        // q1
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]').contains('What is 2 + 2?')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-0_displayText"]').should('have.text', '1')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-1_displayText"]').should('have.text', '4')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-2_displayText"]').should('have.text', '3')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-3_displayText"]').should('not.exist')
        cy.validateDisplayAnswer(1, 0, false, true)
        cy.validateDisplayAnswer(1, 1, true, true)
        cy.validateDisplayAnswer(1, 2, false, true)
        cy.get('[data-cy="pageHeaderStat_Questions"] [data-cy="statValue"]').should('have.text', '2')
        cy.get('[data-cy="newQuestionOnBottomBtn"]').should('have.focus')

        cy.visit('/administrator/quizzes/quiz1');
        // q2
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="questionDisplayText"]').contains('What is 1 + 2?')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-0_displayText"]').should('have.text', '3')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-1_displayText"]').should('have.text', '1')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-2_displayText"]').should('have.text', 'three')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-3_displayText"]').should('have.text', '4')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-4_displayText"]').should('not.exist')
        cy.validateDisplayAnswer(2, 0, true, false)
        cy.validateDisplayAnswer(2, 1, false, false)
        cy.validateDisplayAnswer(2, 2, true, false)
        cy.validateDisplayAnswer(2, 3, false, false)
        // q1
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]').contains('What is 2 + 2?')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-0_displayText"]').should('have.text', '1')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-1_displayText"]').should('have.text', '4')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-2_displayText"]').should('have.text', '3')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-3_displayText"]').should('not.exist')
        cy.validateDisplayAnswer(1, 0, false, true)
        cy.validateDisplayAnswer(1, 1, true, true)
        cy.validateDisplayAnswer(1, 2, false, true)
        cy.get('[data-cy="pageHeaderStat_Questions"] [data-cy="statValue"]').should('have.text', '2')
    });

    it('focus on new question button after cancel', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="noQuestionsYet"]')

        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="closeDialogBtn"]').click()
        cy.get('[data-cy="noQuestionsYet"]')
        cy.get('[data-cy="btn_Questions"]').should('have.focus')

        // initiate via bottom btn
        cy.openDialog('[data-cy="newQuestionOnBottomBtn"]', true)
        cy.get('[data-cy="closeDialogBtn"]').click()
        cy.get('[data-cy="noQuestionsYet"]')
        cy.get('[data-cy="newQuestionOnBottomBtn"]').should('have.focus')

        // using modal X on the top right
        cy.openDialog('[data-cy="newQuestionOnBottomBtn"]', true)
        cy.get('.p-dialog-header [aria-label="Close"]').click()
        cy.get('[data-cy="noQuestionsYet"]')
        cy.get('[data-cy="newQuestionOnBottomBtn"]').should('have.focus')
    });

    it('modal validation: question text', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'What is jabberwocky?')
        cy.get('[data-cy="descriptionError"]').contains('Question - paragraphs may not contain jabberwocky')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', '{selectall}{backspace}')
        cy.get('[data-cy="descriptionError"]').contains('Question is a required field')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')
    });

    it('modal validation: answer hint text', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="answerHintEnableCheckbox"]').click()
        cy.get('[data-cy="answerHintError"]').should('not.be.visible')

        cy.get('[data-cy="answerHint"]').type('What is jabberwocky?')
        cy.get('[data-cy="answerHintError"]').contains('Answer Hint - paragraphs may not contain jabberwocky')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        cy.get('[data-cy="answerHint"]').clear().type('a hint')
        cy.get('[data-cy="answerHintError"]').should('not.be.visible')
    });

    it('modal validation: answer hint text is required when enabled', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="btn_Questions"]').click()
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'a')

        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('1')
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()

        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.clickSaveDialogBtn()
        cy.get('[data-cy="answersError"]').contains('Must have at least 2 answers')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('2')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="answerHint"]').should('not.exist')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="answerHintEnableCheckbox"]').click()
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')
        cy.get('[data-cy="answerHintError"]').should('not.be.visible')

        cy.get('[data-cy="answerHint"]').type('This is a hint')
        cy.get('[data-cy="answerHintError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="answerHint"]').clear()
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        cy.get('[data-cy="answerHintEnableCheckbox"]').click()
        cy.get('[data-cy="answerHint"]').should('not.exist')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
    });

    it('modal validation: at least 2 answers are required', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'a')

        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('1')
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()

        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.clickSaveDialogBtn()
        cy.get('[data-cy="answersError"]').contains('Must have at least 2 answers')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('2')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
    });

    it('modal validation: multiple choice must have 2 correct answers', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'a')

        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('1')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('2')

        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.clickSaveDialogBtn()
        cy.get('[data-cy="answersError"]').contains('Multiple Answers Question must have at least 2 correct answers')
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answersError"]').should('not.be.visible')
    });

    it('modal validation: single choice must have at least 1 correct answer is selected', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'a')
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('1')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('2')

        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.clickSaveDialogBtn()
        cy.get('[data-cy="answersError"]').contains('Must have at least 1 correct answer selected')
        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answersError"]').should('not.be.visible')
    });

    it('modal validation: correct answer must have text filled in', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'a')
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()

        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('1')
        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-2"] [data-cy="answerText"]').type('3')

        cy.get('[data-cy="answersError"]').contains('Answers labeled as correct must have text')
        cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answersError"]').should('not.be.visible')
    });

    ['SingleChoice', 'MultipleChoice', 'FillInTheBlank'].forEach((questionType) => {
        it(`modal validation: ${questionType} answers cannot exceed maxQuizTextAnswerLength`, function () {
            cy.createQuizDef(1);
            cy.visit('/administrator/quizzes/quiz1');
            cy.openDialog('[data-cy="btn_Questions"]', true)
            cy.get('[data-cy="answerTypeSelector"]').click()
            cy.get(`[role="option"] [data-cy="selectionItem_${questionType}"]`).click()
            cy.typeInMarkdownEditor('[data-cy="questionText"]', questionType === 'FillInTheBlank' ? 'First ___ and second ___' : 'Choose an answer')
            cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('First answer')
            if (questionType !== 'FillInTheBlank') {
                cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
                if (questionType === 'MultipleChoice') {
                    cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()
                }
            }

            cy.request('/public/config').its('body.maxQuizTextAnswerLength').then((configuredMaximum) => {
                const maxLength = Number(configuredMaximum)
                const answer = 'a'.repeat(maxLength)
                const inputSelector = '[data-cy="answer-1"] [data-cy="answerText"]'
                const errorSelector = '[data-cy="answers[1].answerError"]'

                cy.get(inputSelector).type(answer, { delay: 0 })
                cy.get(errorSelector).should('not.be.visible')
                cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

                cy.get(inputSelector).type('x').should('have.value', `${answer}x`)
                cy.get(errorSelector).should('be.visible')
                    .and('contain.text', `Answer must be at most ${maxLength} characters`)
                cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

                cy.get(inputSelector).type('{backspace}').should('have.value', answer)
                cy.get(errorSelector).should('not.be.visible')
                cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
                cy.clickSaveDialogBtn()
                if (questionType === 'FillInTheBlank') {
                    cy.get('[data-cy="questionDisplayCard-1"]').should('contain.text', answer)
                } else {
                    cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-1_displayText"]').should('have.text', answer)
                }

                cy.reload()
                cy.get('[data-cy="editQuestionButton_1"]').click()
                cy.get(inputSelector).should('have.value', answer)
            });
        });
    });

    it('modal validation: add remove questions button enable/disable state', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.get('[data-cy="answer-0"] [data-cy="removeAnswer"]').should('be.disabled')
        cy.get('[data-cy="answer-1"] [data-cy="removeAnswer"]').should('be.disabled')
        cy.get('[data-cy="answer-0"] [data-cy="addNewAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-2"]').should('not.exist')

        cy.get('[data-cy="answer-0"] [data-cy="addNewAnswer"]').click()

        cy.get('[data-cy="answer-0"] [data-cy="removeAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-1"] [data-cy="removeAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-2"] [data-cy="removeAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-0"] [data-cy="addNewAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-2"] [data-cy="addNewAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-3"]').should('not.exist')

        cy.get('[data-cy="answer-0"] [data-cy="removeAnswer"]').click()
        cy.get('[data-cy="answer-0"] [data-cy="removeAnswer"]').should('be.disabled')
        cy.get('[data-cy="answer-1"] [data-cy="removeAnswer"]').should('be.disabled')
        cy.get('[data-cy="answer-0"] [data-cy="addNewAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-2"]').should('not.exist')
    });

    it('modal validation: once maximum of 10 is reached disable add buttons', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        for (let i = 0; i < 7; i++) {
            cy.get(`[data-cy="answer-${i}"] [data-cy="addNewAnswer"]`).click()
        }
        for (let i = 0; i < 9; i++) {
            cy.get(`[data-cy="answer-${i}"] [data-cy="addNewAnswer"]`).should('be.enabled')
            cy.get(`[data-cy="answer-${i}"] [data-cy="removeAnswer"]`).should('be.enabled')
        }
        cy.get(`[data-cy="answer-0"] [data-cy="addNewAnswer"]`).click()
        for (let i = 0; i < 10; i++) {
            cy.get(`[data-cy="answer-${i}"] [data-cy="addNewAnswer"]`).should('be.disabled')
            cy.get(`[data-cy="answer-${i}"] [data-cy="removeAnswer"]`).should('be.enabled')
        }
    });

    it('empty non-correct answers are ignored', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'What is 2 + 2?')
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()

        cy.get(`[data-cy="answer-0"] [data-cy="addNewAnswer"]`).click()
        cy.get(`[data-cy="answer-2"] [data-cy="addNewAnswer"]`).click()
        cy.get(`[data-cy="answer-1"] [data-cy="addNewAnswer"]`).click()

        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('1')
        cy.get('[data-cy="answer-2"] [data-cy="answerText"]').type('4')
        cy.get('[data-cy="answer-4"] [data-cy="answerText"]').type('5')

        cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click()

        cy.clickSaveDialogBtn()
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]').contains('What is 2 + 2?')
        cy.validateDisplayAnswer(1, 0, false, true)
        cy.validateDisplayAnswer(1, 1, true, true)
        cy.validateDisplayAnswer(1, 2, false, true)
    });

    it('question and answers are changed in various ways before saved', function () {
        cy.viewport(1000, 1400)
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'What is 2 + 2?')
        cy.get('[data-cy="answerHintEnableCheckbox"]').click()
        cy.get('[data-cy="answerHint"]').type('Trying counting with your fingers :)')

        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('1')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('2')

        cy.get(`[data-cy="answer-0"] [data-cy="addNewAnswer"]`).click()
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('1a')


        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click()

        cy.get(`[data-cy="answer-1"] [data-cy="addNewAnswer"]`).click()
        cy.get('[data-cy="answer-2"] [data-cy="answerText"]').type('1b')

        cy.get(`[data-cy="answer-3"] [data-cy="addNewAnswer"]`).click()
        cy.get('[data-cy="answer-4"] [data-cy="answerText"]').type('2a')
        cy.get(`[data-cy="answer-4"] [data-cy="addNewAnswer"]`).click()
        cy.get('[data-cy="answer-5"] [data-cy="answerText"]').type('2b')

        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-5"] [data-cy="selectCorrectAnswer"]').click()

        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('-1')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('-2')
        cy.get('[data-cy="answer-2"] [data-cy="answerText"]').type('-3')
        cy.get('[data-cy="answer-3"] [data-cy="answerText"]').type('-4')
        cy.get('[data-cy="answer-4"] [data-cy="answerText"]').type('-5')
        cy.get('[data-cy="answer-5"] [data-cy="answerText"]').type('-6')

        cy.get('[data-cy="answer-4"] [data-cy="removeAnswer"]').click()
        cy.get('[data-cy="answer-4"] [data-cy="removeAnswer"]').click()
        cy.get('[data-cy="answer-0"] [data-cy="removeAnswer"]').click()

        cy.typeInMarkdownEditor('[data-cy="questionText"]', '{selectall}{backspace}All diff?')
        cy.get('[data-cy="answerHint"]').clear().type('This hint is totally different\nthis is a new line')

        cy.clickSaveDialogBtn()
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]').contains('All diff?')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-0_displayText"]').should('have.text', '1a-2')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-1_displayText"]').should('have.text', '1b-3')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-2_displayText"]').should('have.text', '2-4')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-3_displayText"]').should('not.exist')
        cy.validateDisplayAnswer(1, 0, false, false)
        cy.validateDisplayAnswer(1, 1, true, false)
        cy.validateDisplayAnswer(1, 2, true, false)
        cy.get('[data-cy="answerHintMsgContent"]').should('contains.html', 'This hint is totally different\nthis is a new line')
    });

    it('edit a question', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="editQuestionButton_2"]').click();
        cy.get('[data-cy="editQuestionModal"] [data-cy="markdownEditorInput"]').contains('This is a question # 2')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Question 2 - First Answer')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="notSelected"]')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'Question 2 - Second Answer')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selected"]')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="notSelected"]').should('not.exist')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'Question 2 - Third Answer')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="notSelected"]')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="answerText"]').type('-more')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="answerText"]').clear().type('b')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="answerText"]').clear().type('c')
        cy.get('[data-cy="editQuestionModal"] [data-cy="markdownEditorInput"]').type('-more')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()

        cy.clickSaveDialogBtn()
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="questionDisplayText"]').contains('This is a question # 2-more')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-0_displayText"]').should('have.text', 'Question 2 - First Answer-more')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-1_displayText"]').should('have.text', 'b')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-2_displayText"]').should('have.text', 'c')
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="answer-3_displayText"]').should('not.exist')
        cy.validateDisplayAnswer(2, 0, false, true)
        cy.validateDisplayAnswer(2, 1, true, true)
        cy.validateDisplayAnswer(2, 2, false, true)

        cy.get('[data-cy="editQuestionButton_2"]').should('have.focus')
        cy.get('[data-cy="questionDisplayCard-1"]')
        cy.get('[data-cy="questionDisplayCard-3"]')
        cy.get('[data-cy="questionDisplayCard-4"]').should('not.exist')

        cy.get('[data-cy="editQuestionButton_2"]').click();
        cy.get('[data-cy="editQuestionModal"] [data-cy="markdownEditorInput"]').contains('This is a question # 2-more')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Question 2 - First Answer-more')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="notSelected"]')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selected"]').should('not.exist')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'b')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selected"]').should('exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="notSelected"]').should('not.exist')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'c')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="notSelected"]')
    });

    it('edit a question - will change question type', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="editQuestionButton_2"]').click();

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="notSelected"]').should('exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selected"]').should('exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="notSelected"]').should('exist')
        // previous type
        cy.get('[data-cy="answerTypeSelector"] [data-cy="selectionItem_SingleChoice"]')
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_MultipleChoice"]').click()

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="notSelected"]').should('exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="notSelected"]').should('exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="notSelected"]').should('exist')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selected"]').should('exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selected"]').should('exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="notSelected"]').should('exist')

        cy.clickSaveDialogBtn()
        cy.validateDisplayAnswer(2, 0, true, false)
        cy.validateDisplayAnswer(2, 1, true, false)
        cy.validateDisplayAnswer(2, 2, false, false)
    });

    it('edit a question - add an answer', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="editQuestionButton_3"]').click();
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="answerText"]').type( 'new')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click()

        cy.clickSaveDialogBtn()
        cy.validateDisplayAnswer(3, 0, true, false)
        cy.validateDisplayAnswer(3, 1, false, false)
        cy.validateDisplayAnswer(3, 2, true, false)
        cy.validateDisplayAnswer(3, 3, true, false)
        cy.validateDisplayAnswer(3, 4, false, false)

        cy.get('[data-cy="questionDisplayCard-3"] [data-cy="answer-0_displayText"]').should('have.text', 'First Answer')
        cy.get('[data-cy="questionDisplayCard-3"] [data-cy="answer-1_displayText"]').should('have.text', 'Second Answer')
        cy.get('[data-cy="questionDisplayCard-3"] [data-cy="answer-2_displayText"]').should('have.text', 'new')
        cy.get('[data-cy="questionDisplayCard-3"] [data-cy="answer-3_displayText"]').should('have.text', 'Third Answer')
        cy.get('[data-cy="questionDisplayCard-3"] [data-cy="answer-4_displayText"]').should('have.text', 'Fourth Answer')
    });

    it('edit a question - remove answer', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="editQuestionButton_3"]').click();
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="removeAnswer"]').click()
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="removeAnswer"]').click()
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()

        cy.clickSaveDialogBtn()
        cy.get('[data-cy="questionDisplayCard-3"] [data-cy="answer-0_displayText"]').should('have.text', 'Third Answer')
        cy.get('[data-cy="questionDisplayCard-3"] [data-cy="answer-1_displayText"]').should('have.text', 'Fourth Answer')
        cy.get('[data-cy="questionDisplayCard-3"] [data-cy="answer-2_displayText"]').should('not.exist')
    });

    it('return focus to the edit button if edit is closed or cancelled', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="pageHeaderStat_Type"] [data-cy="statPreformatted"]').should('have.text', 'Quiz')
        cy.get('[data-cy="editQuestionButton_1"]').should('be.visible')
        cy.get('[data-cy="editQuestionButton_2"]').should('be.visible')
        cy.get('[data-cy="editQuestionButton_3"]').should('be.visible')

        // initiate via bottom btn
        cy.get('[data-cy="editQuestionButton_2"]').click();
        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'This is a question # 2')
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').should('exist')
        cy.get('[data-cy="closeDialogBtn"]').click()
        cy.get('[data-cy="closeDialogBtn"]').should('not.exist')
        cy.get('[data-cy="editQuestionButton_2"]').should('have.focus')

        // using modal X on the top right
        cy.get('[data-cy="editQuestionButton_1"]').click();
        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'This is a question # 1')
        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').should('exist')
        cy.get('.p-dialog-header [aria-label="Close"]').click()
        cy.get('.p-dialog-header [aria-label="Close"]').should('not.exist')
        cy.get('[data-cy="editQuestionButton_1"]').should('have.focus')
    });

    it('delete questions', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizMultipleChoiceQuestionDef(1, 2)
        cy.visit('/administrator/quizzes/quiz1');

        cy.openDialog('[data-cy="deleteQuestionButton_2"]')
        cy.get('[data-cy="currentValidationText"]').fill('Delete Me')
        cy.clickSaveDialogBtn()

        cy.get('[data-cy="deleteQuestionButton_2"]').should('not.exist')
        cy.get('[data-cy="pageHeaderStat_Questions"] [data-cy="statValue"]').should('have.text', '1')
        cy.get('[data-cy="btn_Questions"]').should('have.focus')

        cy.get('[data-cy="noQuestionsYet"]').should('not.exist')
        cy.openDialog('[data-cy="deleteQuestionButton_1"]')
        cy.get('[data-cy="currentValidationText"]').fill('Delete Me')
        cy.clickSaveDialogBtn()

        cy.get('[data-cy="deleteQuestionButton_2"]').should('not.exist')
        cy.get('[data-cy="deleteQuestionButton_1"]').should('not.exist')
        cy.get('[data-cy="pageHeaderStat_Questions"] [data-cy="statValue"]').should('have.text', '0')
        cy.get('[data-cy="btn_Questions"]').should('have.focus')
        cy.get('[data-cy="noQuestionsYet"]')
    });

    it('drag and drop to sort questions', function () {
        cy.intercept('PATCH', '/admin/quiz-definitions/quiz1/questions/*').as('saveQuestionOrder');
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        const q1Card = '[data-cy="questionDisplayCard-1"] [data-cy="sortControlHandle"]';
        const q2Card = '[data-cy="questionDisplayCard-2"] [data-cy="sortControlHandle"]';
        const q3Card = '[data-cy="questionDisplayCard-3"] [data-cy="sortControlHandle"]';

        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 1', 'question # 2', 'question # 3']);
        cy.get(q1Card).dragAndDrop(q2Card, { sortableContainer: '#questionsCard' });
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 2', 'question # 1', 'question # 3']);
        cy.wait('@saveQuestionOrder').its('response.statusCode').should('eq', 200);
        cy.get('[data-cy="updatingSortMsg"]').should('not.exist');
        cy.get(q3Card).dragAndDrop(q2Card, { sortableContainer: '#questionsCard' });
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 3', 'question # 2', 'question # 1']);

        cy.wait('@saveQuestionOrder').its('response.statusCode').should('eq', 200);
        cy.visit('/administrator/quizzes/quiz1');
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 3', 'question # 2', 'question # 1']);
    });

    it('creating 2nd question enables drag-and-drop', function () {
        cy.viewport(1000, 1400)
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');

        cy.openDialog('[data-cy="newQuestionOnBottomBtn"]', true)
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'question # 1')
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('3')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('4')
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
        cy.clickSaveDialogBtn()

        cy.openDialog('[data-cy="newQuestionOnBottomBtn"]', true)
        cy.typeInMarkdownEditor('[data-cy="questionText"]', 'question # 2')
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('a')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('b')
        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
        cy.clickSaveDialogBtn()

        const q1Card = '[data-cy="questionDisplayCard-1"] [data-cy="sortControlHandle"]';
        const q2Card = '[data-cy="questionDisplayCard-2"] [data-cy="sortControlHandle"]';

        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 1', 'question # 2']);
        cy.get(q1Card).dragAndDrop(q2Card, { sortableContainer: '#questionsCard' });
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 2', 'question # 1']);
        cy.get('[data-cy="updatingSortMsg"]').should('not.exist');
    });

    it('user keyboard to sort questions', function () {
        cy.intercept('PATCH', '/admin/quiz-definitions/quiz1/questions/*').as('patchQuestion');
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 1', 'question # 2', 'question # 3']);
        cy.log("Operation: 1")
        cy.get('[data-cy="btn_Questions"]')
            .tab()
            .type('{downArrow}');
        cy.wait('@patchQuestion').its('response.statusCode').should('eq', 200)
        cy.get('[data-pc-name="blockui"][aria-busy="true"]').should('not.exist')
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 2', 'question # 1', 'question # 3']);
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="sortControlHandle"]').should('have.focus');
        cy.log("Operation: 2")
        cy.get('[data-cy="deleteQuestionButton_1"]')
            .tab()
            .type('{downArrow}');
        cy.wait('@patchQuestion').its('response.statusCode').should('eq', 200)
        cy.get('[data-pc-name="blockui"][aria-busy="true"]').should('not.exist')
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 2', 'question # 3', 'question # 1']);

        // attempt to move the lowest item - should not change anything
        cy.log("Operation: 3")
        cy.get('[data-cy="deleteQuestionButton_2"]')
            .tab()
            .type('{downArrow}');
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 2', 'question # 3', 'question # 1']);

        cy.log("Operation: 4")
        cy.get('[data-cy="deleteQuestionButton_1"]')
            .tab()
            .type('{upArrow}');
        cy.wait('@patchQuestion').its('response.statusCode').should('eq', 200)
        cy.get('[data-pc-name="blockui"][aria-busy="true"]').should('not.exist')
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 3', 'question # 2', 'question # 1']);

        // attempt to move the top item - should not change anything
        cy.log("Operation: 5")
        cy.get('[data-cy="btn_Questions"]')
            .tab()
            .type('{upArrow}');
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 3', 'question # 2', 'question # 1']);

        cy.log("Reload")
        cy.visit('/administrator/quizzes/quiz1');
        cy.validateElementsOrder('[data-cy="questionDisplayCard"]', ['question # 3', 'question # 2', 'question # 1']);
    });

// copy
    it('copy a question with answer edits', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="copyQuestionButton_2"]').click();
        cy.get('[data-cy="editQuestionModal"] [data-cy="markdownEditorInput"]').contains('This is a question # 2')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Question 2 - First Answer')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="notSelected"]')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'Question 2 - Second Answer')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selected"]')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="notSelected"]').should('not.exist')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'Question 2 - Third Answer')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="notSelected"]')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="answerText"]').type('-more')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="answerText"]').clear().type('b')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="answerText"]').clear().type('c')
        cy.get('[data-cy="editQuestionModal"] [data-cy="markdownEditorInput"]').type('-more')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()

        cy.clickSaveDialogBtn()
        cy.get('[data-cy="questionDisplayCard-4"]').should('exist')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="questionDisplayText"]').contains('This is a question # 2-more')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-0_displayText"]').should('have.text', 'Question 2 - First Answer-more')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-1_displayText"]').should('have.text', 'b')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-2_displayText"]').should('have.text', 'c')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-3_displayText"]').should('not.exist')
        cy.validateDisplayAnswer(4, 0, false, true)
        cy.validateDisplayAnswer(4, 1, true, true)
        cy.validateDisplayAnswer(4, 2, false, true)

        cy.get('[data-cy="copyQuestionButton_2"]').should('have.focus')
        cy.get('[data-cy="questionDisplayCard-1"]')
        cy.get('[data-cy="questionDisplayCard-3"]')
        cy.get('[data-cy="questionDisplayCard-5"]').should('not.exist')

        cy.get('[data-cy="copyQuestionButton_4"]').click();
        cy.get('[data-cy="editQuestionModal"] [data-cy="markdownEditorInput"]').contains('This is a question # 2-more')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Question 2 - First Answer-more')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="notSelected"]')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'b')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selected"]')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="notSelected"]').should('not.exist')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'c')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="notSelected"]')
    });

    it('copy a question - will change question type', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="copyQuestionButton_2"]').click();
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_MultipleChoice"]').click()

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="selected"]').should('not.exist')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').click()

        cy.clickSaveDialogBtn()
        cy.validateDisplayAnswer(4, 0, true, false)
        cy.validateDisplayAnswer(4, 1, true, false)
        cy.validateDisplayAnswer(4, 2, false, false)
    });

    it('copy a question - add an answer', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="copyQuestionButton_3"]').click();
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="answerText"]').type( 'new')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click()

        cy.clickSaveDialogBtn()
        cy.validateDisplayAnswer(4, 0, true, false)
        cy.validateDisplayAnswer(4, 1, false, false)
        cy.validateDisplayAnswer(4, 2, true, false)
        cy.validateDisplayAnswer(4, 3, true, false)
        cy.validateDisplayAnswer(4, 4, false, false)

        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-0_displayText"]').should('have.text', 'First Answer')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-1_displayText"]').should('have.text', 'Second Answer')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-2_displayText"]').should('have.text', 'new')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-3_displayText"]').should('have.text', 'Third Answer')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-4_displayText"]').should('have.text', 'Fourth Answer')
    });

    it('copy a question - remove answer', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="copyQuestionButton_3"]').click();
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="removeAnswer"]').click()
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="removeAnswer"]').click()
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()

        cy.clickSaveDialogBtn()
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-0_displayText"]').should('have.text', 'Third Answer')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-1_displayText"]').should('have.text', 'Fourth Answer')
        cy.get('[data-cy="questionDisplayCard-4"] [data-cy="answer-2_displayText"]').should('not.exist')
    });

    it('return focus to the copy button if copy is closed or cancelled', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="pageHeaderStat_Type"] [data-cy="statPreformatted"]').should('have.text', 'Quiz')
        cy.get('[data-cy="copyQuestionButton_1"]').should('be.visible')
        cy.get('[data-cy="copyQuestionButton_2"]').should('be.visible')
        cy.get('[data-cy="copyQuestionButton_3"]').should('be.visible')

        // initiate via bottom btn
        cy.get('[data-cy="copyQuestionButton_2"]').click();
        cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]').contains('This is a question # 2')
        cy.get('[data-cy="answer-1"] [data-cy="selectCorrectAnswer"]').should('exist')
        cy.get('[data-cy="closeDialogBtn"]').click()
        cy.get('[data-cy="closeDialogBtn"]').should('not.exist')
        cy.get('[data-cy="copyQuestionButton_2"]').should('have.focus')

        // using modal X on the top right
        cy.get('[data-cy="copyQuestionButton_1"]').click();
        cy.get('[data-cy="questionText"] [data-cy="markdownEditorInput"]').contains('This is a question # 1')
        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').should('exist')
        cy.get('.p-dialog-header [aria-label="Close"]').click()
        cy.get('.p-dialog-header [aria-label="Close"]').should('not.exist')
        cy.get('[data-cy="copyQuestionButton_1"]').should('have.focus')
    });

    it('add a video to a question', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1)
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="add-video-question-1"]').contains("Add Audio/Video");
        cy.get('[data-cy="add-video-question-1"]').click()

        cy.get('[data-pc-name="blockui"][aria-busy="true"]').should('not.exist')
        cy.get('[data-cy="videoFileUpload"] input[type=file]').should('be.enabled')
        cy.get('[data-cy="saveVideoSettingsBtn"]').should('be.disabled')
        const videoFile = 'create-subject.webm';
        cy.fixture(videoFile, null).as('videoFile');
        cy.get('[data-cy="videoFileUpload"] input[type=file]').selectFile('@videoFile',  { force: true })
        cy.get('[data-cy="saveVideoSettingsBtn"]').click()
        cy.get('[data-cy="savedMsg"]')

        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="add-video-question-1"]').contains("Edit Audio/Video");
        cy.get('[data-cy="add-video-question-1"]').click();

        cy.get('[data-cy="videoFileInput"] input[type=text]').should('have.value', videoFile)
        cy.get('[data-cy="videoCaptions"]').should('have.value', '')
        cy.get('[data-cy="videoTranscript"]').should('have.value','')
        cy.get('[data-cy="videoPreviewCard"] [data-cy="videoTotalDuration"]').should('have.text', '7 seconds')
    });

    it('remove a video from a question', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1,  {}, { videoUrl: '/static/videos/create-quiz.mp4', captions: 'some', transcript: 'another' })
        cy.createQuizQuestionDef(1, 2)
        cy.createQuizMultipleChoiceQuestionDef(1, 3)
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="add-video-question-1"]').contains("Edit Audio/Video");
        cy.get('[data-cy="add-video-question-1"]').click()

        cy.get('[data-cy="clearVideoSettingsBtn"]').click()
        cy.get('.p-dialog-footer').contains('Yes, Do clear').click()

        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="add-video-question-1"]').contains("Add Audio/Video");
    });

    it('modal state: state of the question modal is correctly restored', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)

        cy.get('[data-cy="questionText"]').type('a')
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_SingleChoice"]').click()
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('1')
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('2')
        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="answer-2"] [data-cy="answerText"]').type('3')
        cy.get('[data-cy="answer-3"] [data-cy="answerText"]').type('4')

        cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click()

        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)

        cy.get('[data-cy="contentRestoredMessage"]').should('exist')
        cy.get('[data-cy="questionText"]').contains('a')
        cy.get('[data-cy="answerTypeSelector"]').contains('Multiple Choice')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"]  [data-cy="answerText"]').should('have.value', '1')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"]  [data-cy="answerText"]').should('have.value', '2')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"]  [data-cy="answerText"]').should('have.value', '3')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-3"]  [data-cy="answerText"]').should('have.value', '4')

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-2"]  [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('exist');

        cy.clickSaveDialogBtn()
        cy.get('[data-cy="questionDisplayCard-1"]').should('exist')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]').contains('a')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-0_displayText"]').should('have.text', '1')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-1_displayText"]').should('have.text', '2')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-2_displayText"]').should('have.text', '3')
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="answer-3_displayText"]').should('have.text', '4')
    });

    it('Create a matching type question', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')

        cy.get('[data-cy="questionText"]').type('a')
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_Matching"]').click()

        cy.get('[data-cy="termText-0"]').type('term1')
        cy.get('[data-cy="answerText-0"]').type('answer1')
        cy.get('[data-cy="termText-1"]').type('term2')
        cy.get('[data-cy="answerText-1"]').type('answer2')

        cy.get('[data-cy="answer-0"] [data-cy="removeAnswer"]').should('be.disabled')
        cy.get('[data-cy="answer-1"] [data-cy="removeAnswer"]').should('be.disabled')
        cy.get('[data-cy="answer-0"] [data-cy="addNewAnswer"]').should('be.enabled')
        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').should('be.enabled')

        cy.get('[data-cy="answer-0"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="termText-1"]').type('new-term')

        cy.get('[data-cy="answersError"]').should('be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')
        cy.get('[data-cy="answersError"]').contains('Answers must include both a term and a value')
        cy.get('[data-cy="answerText-1"]').type('answer2')
        cy.get('[data-cy="answersError"]').contains('Answers can not contain duplicate terms or values')

        cy.get('[data-cy="answerText-1"]').should('have.value', 'answer2').clear()
        cy.get('[data-cy="answerText-1"]').type('new-answer')
        cy.get('[data-cy="answerText-1"]').should('have.value', 'new-answer')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('not.be.disabled')

        cy.get('[data-cy="termText-2"]').should('have.value', 'term2')
        cy.get('[data-cy="answerText-2"]').should('have.value', 'answer2')

        cy.clickSaveDialogBtn()

        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'term1')
        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'answer1')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'new-term')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'new-answer')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'term2')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'answer2')

    });

    ['term', 'value'].forEach((field) => {
        it(`matching question rejects HTML in ${field}s before backend sanitization can introduce duplicates`, function () {
            cy.createQuizDef(1);
            cy.visit('/administrator/quizzes/quiz1');
            cy.openDialog('[data-cy="btn_Questions"]', true)
            cy.get('[data-cy="questionText"]').type('Match sanitized text')
            cy.get('[data-cy="answerTypeSelector"]').click()
            cy.get('[data-cy="selectionItem_Matching"]').click()

            cy.get('[data-cy="termText-0"]').type('First Term')
            cy.get('[data-cy="answerText-0"]').type('First Answer')
            cy.get('[data-cy="termText-1"]').type(field === 'term' ? '<b>First Term</b>' : 'Second Term')
            cy.get('[data-cy="answerText-1"]').type(field === 'value' ? '<b>First Answer</b>' : 'Second Answer')

            // Reject HTML before the backend strips tags and makes the two entries identical.
            const errorSelector = `[data-cy="answers[1].multiPartAnswer.${field}Error"]`
            cy.get(errorSelector).should('be.visible').and('contain.text', 'HTML tags are not allowed')
            cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

            // Distinct plain text clears the field error and can be saved.
            const inputSelector = field === 'term' ? '[data-cy="termText-1"]' : '[data-cy="answerText-1"]'
            cy.get(inputSelector).clear().type(field === 'term' ? 'Second Term' : 'Second Answer')
            cy.get(errorSelector).should('not.be.visible')
            cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
            cy.clickSaveDialogBtn()
            cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'Second Term')
                .and('contain.text', 'Second Answer')
        });
    });

    ['term', 'value'].forEach((field) => {
        it(`modal validation: matching ${field}s cannot exceed maxQuizTextAnswerLength`, function () {
            cy.createQuizDef(1);
            cy.visit('/administrator/quizzes/quiz1');
            cy.openDialog('[data-cy="btn_Questions"]', true)
            cy.typeInMarkdownEditor('[data-cy="questionText"]', 'Match terms to answers')
            cy.get('[data-cy="answerTypeSelector"]').click()
            cy.get('[data-cy="selectionItem_Matching"]').click()
            cy.get('[data-cy="termText-0"]').type('First term')
            cy.get('[data-cy="answerText-0"]').type('First answer')
            cy.get(field === 'term' ? '[data-cy="answerText-1"]' : '[data-cy="termText-1"]').type('Second pair')

            cy.request('/public/config').its('body.maxQuizTextAnswerLength').then((configuredMaximum) => {
                const maxLength = Number(configuredMaximum)
                const answer = 'a'.repeat(maxLength)
                const inputSelector = field === 'term' ? '[data-cy="termText-1"]' : '[data-cy="answerText-1"]'
                const errorSelector = `[data-cy="answers[1].multiPartAnswer.${field}Error"]`

                cy.get(inputSelector).type(answer, { delay: 0 })
                cy.get(errorSelector).should('not.be.visible')
                cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

                cy.get(inputSelector).type('x').should('have.value', `${answer}x`)
                cy.get(errorSelector).should('be.visible')
                    .and('contain.text', `must be at most ${maxLength} characters`)
                cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

                cy.get(inputSelector).type('{backspace}').should('have.value', answer)
                cy.get(errorSelector).should('not.be.visible')
                cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
                cy.clickSaveDialogBtn()
                cy.get('[data-cy="question-1-answer-1"]').should('contain.text', answer)
                    .and('contain.text', 'Second pair')

                cy.reload()
                cy.get('[data-cy="editQuestionButton_1"]').click()
                cy.get(inputSelector).should('have.value', answer)
            });
        });
    });

    it('matching question rejects duplicate terms and values regardless of case or surrounding whitespace', function () {
        cy.createQuizDef(1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.openDialog('[data-cy="btn_Questions"]', true)
        cy.get('[data-cy="questionText"]').type('Match case-sensitive terms')
        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_Matching"]').click()

        cy.get('[data-cy="termText-0"]').type('a')
        cy.get('[data-cy="answerText-0"]').type('b')
        cy.get('[data-cy="termText-1"]').type('a')
        cy.get('[data-cy="answerText-1"]').type('c')
        cy.get('[data-cy="answersError"]').should('be.visible')
            .and('contain.text', 'Answers can not contain duplicate terms or values')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        // Reset to a valid term before checking case-insensitive term validation.
        cy.get('[data-cy="termText-1"]').clear().type('d')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="termText-1"]').clear().type('A')
        cy.get('[data-cy="answersError"]').should('be.visible')
            .and('contain.text', 'Answers can not contain duplicate terms or values')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        // Reset to a valid term before checking that surrounding whitespace is ignored.
        cy.get('[data-cy="termText-1"]').clear().type('d')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="termText-1"]').clear().type('   a    ')
        cy.get('[data-cy="answersError"]').should('be.visible')
            .and('contain.text', 'Answers can not contain duplicate terms or values')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        // Clear the previous error before checking a case variant padded with nonbreaking spaces.
        cy.get('[data-cy="termText-1"]').clear().type('d')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="termText-1"]').clear().type('\u00A0A\u00A0')
        cy.get('[data-cy="termText-1"]').should('have.value', '\u00A0A\u00A0')
        cy.get('[data-cy="answersError"]').should('be.visible')
            .and('contain.text', 'Answers can not contain duplicate terms or values')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        // Decode named whitespace entities for comparison without rewriting the entered text.
        cy.get('[data-cy="termText-1"]').clear().type('d')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="termText-1"]').clear().type('&nbsp;A&nbsp;')
        cy.get('[data-cy="termText-1"]').should('have.value', '&nbsp;A&nbsp;')
        cy.get('[data-cy="answersError"]').should('be.visible')
            .and('contain.text', 'Answers can not contain duplicate terms or values')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        // Keep terms distinct and clear the previous error before checking case-insensitive value validation.
        cy.get('[data-cy="termText-1"]').clear().type('d')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="answerText-1"]').clear().type('B')
        cy.get('[data-cy="answersError"]').should('be.visible')
            .and('contain.text', 'Answers can not contain duplicate terms or values')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        // Reset to a valid value before checking that surrounding whitespace is ignored.
        cy.get('[data-cy="answerText-1"]').clear().type('c')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="answerText-1"]').clear().type('  b   ')
        cy.get('[data-cy="answersError"]').should('be.visible')
            .and('contain.text', 'Answers can not contain duplicate terms or values')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        // Clear the previous error before checking a case variant padded with narrow nonbreaking spaces.
        cy.get('[data-cy="answerText-1"]').clear().type('c')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="answerText-1"]').clear().type('\u202FB\u202F')
        cy.get('[data-cy="answerText-1"]').should('have.value', '\u202FB\u202F')
        cy.get('[data-cy="answersError"]').should('be.visible')
            .and('contain.text', 'Answers can not contain duplicate terms or values')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        // Decode decimal and hexadecimal whitespace entities before comparing values.
        cy.get('[data-cy="answerText-1"]').clear().type('c')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="answerText-1"]').clear().type('&#160;B&#x202F;')
        cy.get('[data-cy="answerText-1"]').should('have.value', '&#160;B&#x202F;')
        cy.get('[data-cy="answersError"]').should('be.visible')
            .and('contain.text', 'Answers can not contain duplicate terms or values')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        // Required-field validation must also reject Unicode and encoded whitespace-only text.
        const whitespaceOnlyInputs = [
            { selector: '[data-cy="termText-1"]', text: '\u00A0\uFEFF' },
            { selector: '[data-cy="termText-1"]', text: '&nbsp;' },
            { selector: '[data-cy="answerText-1"]', text: '\u202F' },
            { selector: '[data-cy="answerText-1"]', text: '&#160;&#x202F;' }
        ];
        whitespaceOnlyInputs.forEach(({ selector, text }) => {
            // Observe a valid state first so a stale error cannot satisfy the next assertion.
            cy.get('[data-cy="termText-1"]').clear().type('d')
            cy.get('[data-cy="answerText-1"]').clear().type('c')
            cy.get('[data-cy="answersError"]').should('not.be.visible')
            cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

            cy.get(selector).clear().type(text)
            cy.get(selector).should('have.value', text)
            cy.get('[data-cy="answersError"]').should('be.visible')
                .and('contain.text', 'Answers must include both a term and a value')
            cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')
        })

        // Distinct nonblank pairs resolve validation errors and allow the question to be saved.
        cy.get('[data-cy="termText-1"]').clear().type('d')
        cy.get('[data-cy="answerText-1"]').clear().type('c')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')
        cy.clickSaveDialogBtn()

        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'a')
            .and('contain.text', 'b')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'd')
            .and('contain.text', 'c')

        // Reload and reopen to confirm only the valid pairs were saved.
        cy.reload()
        cy.get('[data-cy="editQuestionButton_1"]').click()
        cy.get('[data-cy="termText-0"]').should('have.value', 'a')
        cy.get('[data-cy="answerText-0"]').should('have.value', 'b')
        cy.get('[data-cy="termText-1"]').should('have.value', 'd')
        cy.get('[data-cy="answerText-1"]').should('have.value', 'c')
    });

    it('Edit a matching question', function () {
        cy.createQuizDef(1);
        cy.createQuizMatchingQuestionDef(1, 1)

        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="editQuestionButton_1"]').click()
        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'First Term')
        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'First Answer')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'Second Term')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'Second Answer')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Term')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Answer')

        cy.get('[data-cy="termText-0"]').should('have.value', 'First Term').clear()
        cy.get('[data-cy="termText-0"]').type('term1')
        cy.get('[data-cy="termText-0"]').should('have.value', 'term1')
        cy.get('[data-cy="answerText-0"]').should('have.value', 'First Answer').clear()
        cy.get('[data-cy="answerText-0"]').type('answer1')
        cy.get('[data-cy="answerText-0"]').should('have.value', 'answer1')
        cy.get('[data-cy="termText-1"]').should('have.value', 'Second Term').clear()
        cy.get('[data-cy="termText-1"]').type('term2')
        cy.get('[data-cy="termText-1"]').should('have.value', 'term2')
        cy.get('[data-cy="answerText-1"]').should('have.value', 'Second Answer').clear()
        cy.get('[data-cy="answerText-1"]').should('have.value', '')

        cy.get('[data-cy="answersError"]').should('be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')
        cy.get('[data-cy="answersError"]').contains('Answers must include both a term and a value')
        cy.get('[data-cy="answerText-1"]').type('answer1')
        cy.get('[data-cy="answerText-1"]').should('have.value', 'answer1')
        cy.get('[data-cy="answersError"]').contains('Answers can not contain duplicate terms or values')

        cy.get('[data-cy="answerText-1"]').clear()
        cy.get('[data-cy="answerText-1"]').type('answer2')
        cy.get('[data-cy="answerText-1"]').should('have.value', 'answer2')
        cy.get('[data-cy="answersError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('not.be.disabled')

        cy.clickSaveDialogBtn()

        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'term1')
        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'answer1')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'term2')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'answer2')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Term')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Answer')
    })

    it('Copy a matching question', function () {
        cy.createQuizDef(1);
        cy.createQuizMatchingQuestionDef(1, 1)

        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="copyQuestionButton_1"]').click()
        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'First Term')
        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'First Answer')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'Second Term')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'Second Answer')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Term')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Answer')

        cy.get('[data-cy="termText-0"]').should('have.value', 'First Term').clear()
        cy.get('[data-cy="termText-0"]').type('term1')
        cy.get('[data-cy="termText-0"]').should('have.value', 'term1')
        cy.get('[data-cy="answerText-0"]').should('have.value', 'First Answer').clear()
        cy.get('[data-cy="answerText-0"]').type('answer1')
        cy.get('[data-cy="answerText-0"]').should('have.value', 'answer1')
        cy.get('[data-cy="termText-1"]').should('have.value', 'Second Term').clear()
        cy.get('[data-cy="termText-1"]').type('term2')
        cy.get('[data-cy="termText-1"]').should('have.value', 'term2')
        cy.get('[data-cy="answerText-1"]').should('have.value', 'Second Answer').clear()
        cy.get('[data-cy="answerText-1"]').type('answer2')
        cy.get('[data-cy="answerText-1"]').should('have.value', 'answer2')
        cy.get('[data-cy="answer-0"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="termText-1"]').type('new-term')
        cy.get('[data-cy="answerText-1"]').type('new-answer')

        cy.clickSaveDialogBtn()

        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'First Term')
        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'First Answer')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'Second Term')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'Second Answer')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Term')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Answer')

        cy.get('[data-cy="question-2-answer-0"]').should('contain.text', 'term1')
        cy.get('[data-cy="question-2-answer-0"]').should('contain.text', 'answer1')
        cy.get('[data-cy="question-2-answer-1"]').should('contain.text', 'new-term')
        cy.get('[data-cy="question-2-answer-1"]').should('contain.text', 'new-answer')
        cy.get('[data-cy="question-2-answer-2"]').should('contain.text', 'term2')
        cy.get('[data-cy="question-2-answer-2"]').should('contain.text', 'answer2')
        cy.get('[data-cy="question-2-answer-3"]').should('contain.text', 'Third Term')
        cy.get('[data-cy="question-2-answer-3"]').should('contain.text', 'Third Answer')
    })

    it('Can change question type from matching question to another and back', function () {
        cy.createQuizDef(1);
        cy.createQuizMatchingQuestionDef(1, 1)

        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="editQuestionButton_1"]').click()
        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'First Term')
        cy.get('[data-cy="question-1-answer-0"]').should('contain.text', 'First Answer')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'Second Term')
        cy.get('[data-cy="question-1-answer-1"]').should('contain.text', 'Second Answer')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Term')
        cy.get('[data-cy="question-1-answer-2"]').should('contain.text', 'Third Answer')

        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_MultipleChoice"]').click()

        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="selected"]').should('not.exist')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-0"] [data-cy="answerText"]').should('be.empty')
        cy.get('[data-cy="editQuestionModal"] [data-cy="answer-1"] [data-cy="answerText"]').should('be.empty')

        cy.get('[data-cy="answerTypeSelector"]').click()
        cy.get('[data-cy="selectionItem_Matching"]').click()

        cy.get('[data-cy="termText-0"]').should('be.empty')
        cy.get('[data-cy="answerText-0"]').should('be.empty')
        cy.get('[data-cy="termText-1"]').should('be.empty')
        cy.get('[data-cy="answerText-1"]').should('be.empty')

    })

    it('can expand and collapse question content', function () {
        const q1text = "This is a question with a fairly long question text to verify truncation in the interface"
        const q2text = "This is a question\nwith multiple lines\nto verify\nthe truncation of\nmulti line\nquestions."
        const q3text = "This is short"
        const q4text = "This is a new question"
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1, { question: q1text})
        cy.createQuizQuestionDef(1, 2, { question: q2text})
        cy.createQuizQuestionDef(1, 3, { question: q3text})
        cy.visit('/administrator/quizzes/quiz1');

        const q1Card = '[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]';
        const q2Card = '[data-cy="questionDisplayCard-2"] [data-cy="questionDisplayText"]';
        const q3Card = '[data-cy="questionDisplayCard-3"] [data-cy="questionDisplayText"]';
        const q1CardToggle = '[data-cy="questionDisplayCard-1"] [data-cy="collapseQuestionButton"]';
        const q2CardToggle = '[data-cy="questionDisplayCard-2"] [data-cy="collapseQuestionButton"]';
        const q3CardToggle = '[data-cy="questionDisplayCard-3"] [data-cy="collapseQuestionButton"]';

        cy.get(q1Card).should('contain', q1text)
        cy.get(q2Card).should('contain', q2text)
        cy.get(q3Card).should('contain', q3text)

        cy.get(q1CardToggle).click()
        cy.get(q1Card).should('contain', "This is a question with a...")
        cy.get(q2CardToggle).click()
        cy.get(q2Card).should('contain', "This is a question...")
        cy.get(q3CardToggle).click()
        cy.get(q3Card).should('contain', "This is short")

        cy.get(q2CardToggle).click()
        cy.get(q2Card).should('contain', q2text)

        cy.visit('/administrator/quizzes/quiz1');

        cy.get(q1Card).should('contain', "This is a question with a...")
        cy.get(q2Card).should('contain', q2text)
        cy.get(q3Card).should('contain', "This is short")

        cy.openDialog('[data-cy="newQuestionOnBottomBtn"]', true)
        cy.typeInMarkdownEditor('[data-cy="questionText"]', q4text)
        cy.get('[data-cy="answer-0"] [data-cy="answerText"]').type('3')
        cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="answerText"]').type('1')

        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()
        cy.get('[data-cy="answer-1"] [data-cy="addNewAnswer"]').click()

        cy.get('[data-cy="answer-2"] [data-cy="answerText"]').type('three')
        cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click()
        cy.get('[data-cy="answer-3"] [data-cy="answerText"]').type('4')

        cy.clickSaveDialogBtn()

        const q4Card = '[data-cy="questionDisplayCard-4"] [data-cy="questionDisplayText"]';
        const q4CardToggle = '[data-cy="questionDisplayCard-4"] [data-cy="collapseQuestionButton"]';

        cy.get(q4Card).should('contain', q4text)

        cy.openDialog('[data-cy="deleteQuestionButton_2"]')
        cy.get('[data-cy="currentValidationText"]').fill('Delete Me')
        cy.clickSaveDialogBtn()

        cy.get(q1Card).should('contain', "This is a question with a...")
        cy.get(q2Card).should('contain', "This is short")
        cy.get(q3Card).should('contain', q4text)
    });

    it('expand and collapse all question content', function () {
        const q1text = "This is a question with a fairly long question text to verify truncation in the interface"
        const q2text = "This is a question\nwith multiple lines\nto verify\nthe truncation of\nmulti line\nquestions."
        const q3text = "This is short"
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1, { question: q1text})
        cy.createQuizQuestionDef(1, 2, { question: q2text})
        cy.createQuizQuestionDef(1, 3, { question: q3text})
        cy.visit('/administrator/quizzes/quiz1');

        const q1Card = '[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]';
        const q2Card = '[data-cy="questionDisplayCard-2"] [data-cy="questionDisplayText"]';
        const q3Card = '[data-cy="questionDisplayCard-3"] [data-cy="questionDisplayText"]';
        const questionToggle = '[data-cy="expandAllQuestions"]';

        cy.get(q1Card).should('contain', q1text)
        cy.get(q2Card).should('contain', q2text)
        cy.get(q3Card).should('contain', q3text)

        cy.get(questionToggle).click()
        cy.get(q1Card).should('contain', "This is a question with a...")
        cy.get(q2Card).should('contain', "This is a question...")
        cy.get(q3Card).should('contain', "This is short")

        cy.get(questionToggle).click()
        cy.get(q1Card).should('contain', q1text)
        cy.get(q2Card).should('contain', q2text)
        cy.get(q3Card).should('contain', q3text)
    });


    it('deleting a question removes its related state', function () {
        const q1text = "This is a question with a fairly long question text to verify truncation in the interface"
        const q2text = "This is a question\nwith multiple lines\nto verify\nthe truncation of\nmulti line\nquestions."
        const q3text = "This is short"
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1, { question: q1text})
        cy.createQuizQuestionDef(1, 2, { question: q2text})
        cy.createQuizQuestionDef(1, 3, { question: q3text})
        cy.visit('/administrator/quizzes/quiz1');

        const q1Card = '[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]';
        const q2Card = '[data-cy="questionDisplayCard-2"] [data-cy="questionDisplayText"]';
        const q3Card = '[data-cy="questionDisplayCard-3"] [data-cy="questionDisplayText"]';
        const q1CardToggle = '[data-cy="questionDisplayCard-1"] [data-cy="collapseQuestionButton"]';
        const q2CardToggle = '[data-cy="questionDisplayCard-2"] [data-cy="collapseQuestionButton"]';
        const q3CardToggle = '[data-cy="questionDisplayCard-3"] [data-cy="collapseQuestionButton"]';

        cy.get(q1Card).should('contain', q1text)
        cy.get(q2Card).should('contain', q2text)
        cy.get(q3Card).should('contain', q3text)

        cy.get(q1CardToggle).click()
        cy.get(q1Card).should('contain', "This is a question with a...")
        cy.get(q2CardToggle).click()
        cy.get(q2Card).should('contain', "This is a question...")
        cy.get(q3CardToggle).click()
        cy.get(q3Card).should('contain', "This is short")

        cy.window().then((win) => {
            const storage = win.localStorage.getItem('questionStates-quiz1');
            const parsed = JSON.parse(storage);
            const numberOfItems = Object.keys(parsed).length;
            expect(numberOfItems).to.equal(3);
        })

        cy.openDialog('[data-cy="deleteQuestionButton_2"]')
        cy.get('[data-cy="currentValidationText"]').fill('Delete Me')
        cy.clickSaveDialogBtn()

        cy.window().then((win) => {
            const storage = win.localStorage.getItem('questionStates-quiz1');
            const parsed = JSON.parse(storage);
            const numberOfItems = Object.keys(parsed).length;
            expect(numberOfItems).to.equal(2);
        })
    });

    it('deleting a quiz removes its related state', function () {
        const q1text = "This is a question with a fairly long question text to verify truncation in the interface"
        const q2text = "This is a question\nwith multiple lines\nto verify\nthe truncation of\nmulti line\nquestions."
        const q3text = "This is short"
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1, { question: q1text})
        cy.createQuizQuestionDef(1, 2, { question: q2text})
        cy.createQuizQuestionDef(1, 3, { question: q3text})
        cy.visit('/administrator/quizzes/quiz1');

        const q1Card = '[data-cy="questionDisplayCard-1"] [data-cy="questionDisplayText"]';
        const q2Card = '[data-cy="questionDisplayCard-2"] [data-cy="questionDisplayText"]';
        const q3Card = '[data-cy="questionDisplayCard-3"] [data-cy="questionDisplayText"]';
        const q1CardToggle = '[data-cy="questionDisplayCard-1"] [data-cy="collapseQuestionButton"]';
        const q2CardToggle = '[data-cy="questionDisplayCard-2"] [data-cy="collapseQuestionButton"]';
        const q3CardToggle = '[data-cy="questionDisplayCard-3"] [data-cy="collapseQuestionButton"]';

        cy.get(q1Card).should('contain', q1text)
        cy.get(q2Card).should('contain', q2text)
        cy.get(q3Card).should('contain', q3text)

        cy.get(q1CardToggle).click()
        cy.get(q1Card).should('contain', "This is a question with a...")
        cy.get(q2CardToggle).click()
        cy.get(q2Card).should('contain', "This is a question...")
        cy.get(q3CardToggle).click()
        cy.get(q3Card).should('contain', "This is short")

        cy.window().then((win) => {
            const storage = win.localStorage.getItem('questionStates-quiz1');
            const parsed = JSON.parse(storage);
            const numberOfItems = Object.keys(parsed).length;
            expect(numberOfItems).to.equal(3);
        })

        cy.visit('/administrator/quizzes/');

        cy.openDialog('[data-cy="deleteQuizButton_quiz1"]')
        cy.get('[data-cy="currentValidationText"]').fill('Delete Me')
        cy.clickSaveDialogBtn()

        cy.window().then((win) => {
            const storage = win.localStorage.getItem('questionStates-quiz1');
            expect(storage).to.be.null;
        })
    });

    it('keeps individual and bulk question selections in sync', function () {
        cy.createQuizDef(1);
        cy.createQuizQuestionDef(1, 1);
        cy.createQuizQuestionDef(1, 2);
        cy.visit('/administrator/quizzes/quiz1');

        cy.get('[data-cy="questionDisplayCard-2"]').should('be.visible');
        cy.get('[data-cy="toggleSelectionMode"]').click();
        cy.get('[data-cy="questionActionsBtn"]').should('be.disabled');

        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"]').click();
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"] input').should('be.checked');
        cy.get('[data-cy="questionActionsBtn"]').should('be.enabled');

        cy.get('[data-cy="selectAllQuestionsBtn"]').click();
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"] input').should('be.checked');
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="selectSkillCheckbox"] input').should('be.checked');

        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"]').click();
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"] input').should('not.be.checked');
        cy.get('[data-cy="questionActionsBtn"]').should('be.enabled');

        cy.get('[data-cy="deselectAllQuestionsBtn"]').click();
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"] input').should('not.be.checked');
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="selectSkillCheckbox"] input').should('not.be.checked');
        cy.get('[data-cy="questionActionsBtn"]').should('be.disabled');

        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"]').click();
        cy.get('[data-cy="questionActionsBtn"]').should('be.enabled');
        cy.get('[data-cy="toggleSelectionMode"]').click();
        cy.get('[data-cy="questionActionsBtn"]').should('not.exist');
        cy.get('[data-cy="toggleSelectionMode"]').click();
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"] input').should('not.be.checked');
        cy.get('[data-cy="questionDisplayCard-2"] [data-cy="selectSkillCheckbox"] input').should('not.be.checked');
        cy.get('[data-cy="questionActionsBtn"]').should('be.disabled');
    });

    it('recovers when bulk-copy destinations fail to load', function () {
        cy.createQuizDef(1);
        cy.createQuizDef(2);
        cy.createQuizQuestionDef(1, 1);
        cy.visit('/administrator/quizzes/quiz1');
        cy.get('[data-cy="questionDisplayCard-1"]').should('be.visible');

        let destinationRequests = 0;
        cy.intercept('GET', '/app/quiz-definitions', (req) => {
            destinationRequests += 1;
            if (destinationRequests === 1) {
                req.reply({ statusCode: 503, body: { explanation: 'Destinations temporarily unavailable' } });
            } else {
                req.continue();
            }
        });

        cy.get('[data-cy="toggleSelectionMode"]').click();
        cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"]').click();
        cy.get('[data-cy="questionActionsBtn"]').click();
        cy.contains('.p-menu-item-link', 'Copy to Another Quiz').click();

        cy.get('[data-cy="quizDestinationsLoadError"]').should('contain.text', 'Destinations temporarily unavailable');
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled');
        cy.get('[data-cy="quizzes-to-copy"]').should('not.exist');
        cy.get('[data-cy="retryQuizDestinationsBtn"]').click();
        cy.get('[data-cy="quizDestinationsLoadError"]').should('not.exist');
        cy.get('[data-cy="quizzes-to-copy"]').should('be.visible');
        cy.get('[data-cy="quizzes-to-copy"]').click();
        cy.contains('.p-select-option', 'This is quiz 2').click();
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');
        cy.get('[data-cy="closeDialogBtn"]').click();
        cy.get('[data-cy="quizzes-to-copy"]').should('not.exist');
    });

    [true, false].forEach((oldApproval) => {
        it(`ignores an old ${oldApproval ? 'approval' : 'denial'} after validating the current destination`, function () {
            cy.createQuizDef(1);
            cy.createQuizDef(2);
            cy.createQuizDef(3);
            cy.createQuizQuestionDef(1, 1);
            cy.visit('/administrator/quizzes/quiz1');
            cy.get('[data-cy="questionDisplayCard-1"]').should('be.visible');
            cy.get('[data-cy="toggleSelectionMode"]').click();
            cy.get('[data-cy="questionDisplayCard-1"] [data-cy="selectSkillCheckbox"]').click();
            cy.get('[data-cy="questionActionsBtn"]').click();
            cy.contains('.p-menu-item-link', 'Copy to Another Quiz').click();
            cy.get('[data-cy="quizzes-to-copy"]').should('be.visible');

            let oldRequestStarted = false;
            const oldResponseReady = new Cypress.Promise((resolve) => { releaseValidationResponse = resolve; });
            cy.intercept('POST', '/admin/quiz-definitions/quiz1/questions/validateCopy', (req) => {
                if (req.body.destinationQuizId === 'quiz2') {
                    req.alias = 'oldDestinationValidation';
                    oldRequestStarted = true;
                    return oldResponseReady.then(() => req.reply({
                        isAllowed: oldApproval,
                        validationErrors: oldApproval ? [] : ['Old destination is rejected']
                    }));
                }
                req.alias = 'currentDestinationValidation';
                req.reply({
                    isAllowed: !oldApproval,
                    validationErrors: oldApproval ? ['Current destination is rejected'] : []
                });
            });

            cy.get('[data-cy="quizzes-to-copy"]').click();
            cy.contains('.p-select-option', 'This is quiz 2').click();
            cy.get('[data-cy="saveDialogBtn"]').should('be.disabled');
            cy.wrap(null).should(() => { expect(oldRequestStarted).to.equal(true); });
            cy.get('[data-cy="quizzes-to-copy"]').click();
            cy.contains('.p-select-option', 'This is quiz 3').click();
            cy.wait('@currentDestinationValidation');
            cy.get('[data-cy="saveDialogBtn"]').should(oldApproval ? 'be.disabled' : 'be.enabled');
            if (oldApproval) {
                cy.get('[data-cy="validationFailedMsg"]').should('contain.text', 'Current destination is rejected');
            } else {
                cy.get('[data-cy="validationFailedMsg"]').should('not.exist');
            }

            cy.then(() => {
                releaseValidationResponse();
                releaseValidationResponse = undefined;
            });
            cy.wait('@oldDestinationValidation');
            cy.get('[data-cy="quizzes-to-copy"]').should('contain.text', 'This is quiz 3');
            cy.get('[data-cy="saveDialogBtn"]').should(oldApproval ? 'be.disabled' : 'be.enabled');
            if (oldApproval) {
                cy.get('[data-cy="validationFailedMsg"]').should('contain.text', 'Current destination is rejected');
            } else {
                cy.get('[data-cy="validationFailedMsg"]').should('not.exist');
            }
            cy.get('[data-cy="closeDialogBtn"]').click();
        });
    });

});
