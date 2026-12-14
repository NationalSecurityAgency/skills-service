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
describe('Save State Tests', () => {
  const descriptionInput = '[data-cy="markdownEditorInput"] .toastui-editor-ww-container [contenteditable="true"]';

  const pasteDescription = (description) => {
    cy.get(descriptionInput).should('be.visible').click().then(($editor) => {
      const editor = $editor[0];
      const win = editor.ownerDocument.defaultView;
      const clipboardData = new win.DataTransfer();
      clipboardData.setData('text/plain', description);
      editor.dispatchEvent(new win.ClipboardEvent('paste', { clipboardData, bubbles: true, cancelable: true }));
    });
  };

  const waitForDraftDescription = (draftId, description) => {
    // The editor can render text before its change handler persists the draft.
    cy.window().then((win) => {
      cy.waitUntil(() => new Cypress.Promise((resolve, reject) => {
        const open = win.indexedDB.open('keyval-store');
        open.onupgradeneeded = () => open.transaction.abort();
        open.onerror = () => open.error.name === 'AbortError' ? resolve(false) : reject(open.error);
        open.onsuccess = () => {
          const db = open.result;
          const read = db.transaction('keyval').objectStore('keyval').get(draftId);
          read.onerror = () => { db.close(); reject(read.error); };
          read.onsuccess = () => { db.close(); resolve(read.result?.description === description); };
        };
      }), { errorMsg: `Expected the complete description for ${draftId} to be saved before navigating` });
    });
  };

  beforeEach(() => {
    cy.createProject(1, { name: "proj1" })
    cy.createSubject(1, 1, { name: "Subject 1" })
  });

  it('Saves and discards new badge state', () => {
    cy.intercept('GET', '/admin/projects/proj1/badges').as('loadBadges');
    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');
    cy.get('[data-cy="btn_Badges"]').click()

    cy.get('[data-cy="name"]').type('New Badge');
    cy.get(descriptionInput).type('test description');
    cy.wait(2000)
    cy.get(descriptionInput).should('have.text', 'test description');

    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');
    cy.get('[data-cy="btn_Badges"]').click()

    cy.get('[data-cy="name"]').should('have.value', 'New Badge');
    cy.get(descriptionInput).should('have.text', 'test description');
    cy.get('[data-cy=closeDialogBtn]').click();
    cy.wait(250);

    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');
    cy.get('[data-cy="btn_Badges"]').click()

    cy.get('[data-cy="name"]').should('have.value', '');
    cy.get(descriptionInput).should('have.text', '');
  })

  it('Saves and discards edit badge state', () => {
    cy.intercept('GET', '/admin/projects/proj1/badges').as('loadBadges');
    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');
    cy.get('[data-cy="btn_Badges"]').click()

    cy.intercept('POST', '/admin/projects/proj1/badges/NewBadgeBadge').as('saveBadge');

    cy.get('[data-cy="name"]').type('New Badge');
    cy.get(descriptionInput).type('test description');
    cy.get('[data-cy=saveDialogBtn]').click();
    cy.wait('@saveBadge');

    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');

    cy.get('[data-cy="editBtn"]').click()
    cy.get('[data-cy="name"]').should('have.value', 'New Badge');
    cy.get('[data-cy="name"]').type(' Edit');
    cy.get(descriptionInput).should('have.text', 'test description');
    cy.get(descriptionInput).type('{moveToEnd} edit');
    cy.wait(250);

    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');

    cy.get('[data-cy="editBtn"]').click()
    cy.get('[data-cy="name"]').should('have.value', 'New Badge Edit');
    cy.get(descriptionInput).should('have.text', 'test description edit');
    cy.get('[data-cy=closeDialogBtn]').click();
    cy.wait(250);

    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');

    cy.get('[data-cy="editBtn"]').click()
    cy.get('[data-cy="name"]').should('have.value', 'New Badge');
    cy.get(descriptionInput).should('have.text', 'test description');
  })

  it('Saves and discards new project state', () => {
    const description = 'test description';
    cy.intercept('GET', '/app/projects')
       .as('loadProjects');
    cy.visit('/administrator/projects/');

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').type('Test Project')
    pasteDescription(description);
    cy.get(descriptionInput).should('have.text', description);
    waitForDraftDescription('newProjectDialog', description);

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'Test Project');
    cy.get(descriptionInput).should('have.text', description);
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', '');
    cy.get(descriptionInput).should('have.text', '');
  })

  it('Saves and discards edit project state', () => {
    cy.intercept('GET', '/app/projects')
       .as('loadProjects');
    cy.visit('/administrator/projects/');

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="editProjBtn"]').click();
    cy.get('[data-cy="projectName"]').type(' With Edits')
    cy.get(descriptionInput).type('description with edits');
    cy.get(descriptionInput).should('have.text', 'description with edits');

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="editProjBtn"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'proj1 With Edits');
    cy.get(descriptionInput).should('have.text', 'description with edits');
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy="editProjBtn"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'proj1');
    cy.get(descriptionInput).should('have.text', '');
  })

  it('Saves and discards copy project state', () => {
    cy.intercept('GET', '/app/projects')
       .as('loadProjects');
    cy.visit('/administrator/projects/');

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="projectCard_proj1"] [data-cy="copyProjBtn"]').click();
    cy.get('[data-cy="projectName"]').type('Copy Proj With Edits')
    cy.get('[data-cy="markdownEditorInput"]').should('not.exist')

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="projectCard_proj1"] [data-cy="copyProjBtn"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'Copy Proj With Edits');
    cy.get('[data-cy="markdownEditorInput"]').should('not.exist')
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy="projectCard_proj1"] [data-cy="copyProjBtn"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', '');
    cy.get('[data-cy="markdownEditorInput"]').should('not.exist')
  })

  it('Saves and discards new skill state', () => {
    cy.intercept({
      method: 'GET',
      url: '/admin/projects/proj1/subjects/subj1'
    }).as('loadSubject');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.openNewSkillDialog()
    cy.get('[data-cy="skillName"]').type('Skill One')
    cy.get(descriptionInput).type('test description');
    cy.get('[data-cy="pointIncrement"]').type('{selectall}11');
    cy.get('[data-cy="numPerformToCompletion"]').type('{selectall}11');
    cy.get('[data-cy="timeWindowInput"] [data-pc-section="togglebutton"]').click()
    cy.get('[data-cy=timeWindowCheckbox]').click()
    cy.get('[data-cy="pointIncrementIntervalHrs"] input').type('{selectall}11');
    cy.get('[data-cy="pointIncrementIntervalMins"] input').type('{selectall}11');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] input').type('{selectall}11');
    cy.get('[data-cy=selfReportEnableCheckbox]').click()

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.openNewSkillDialog();
    cy.get('[data-cy="skillName"]').should('have.value', 'Skill One');
    cy.get(descriptionInput).should('have.text', 'test description');
    cy.get('[data-cy="pointIncrement"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="numPerformToCompletion"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="pointIncrementIntervalHrs"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="pointIncrementIntervalMins"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="selfReportEnableCheckbox"] input').should('be.checked');
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.openNewSkillDialog();
    cy.get('[data-cy="skillName"]').should('have.value', '');
    cy.get(descriptionInput).should('have.text', '');
    cy.get('[data-cy="pointIncrement"] [data-pc-name="pcinputtext"]').should('have.value', '100');
    cy.get('[data-cy="numPerformToCompletion"] [data-pc-name="pcinputtext"]').should('have.value', '1');
    cy.get('[data-cy="pointIncrementIntervalHrs"] [data-pc-name="pcinputtext"]').should('have.value', '8');
    cy.get('[data-cy="pointIncrementIntervalMins"] [data-pc-name="pcinputtext"]').should('have.value', '0');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] [data-pc-name="pcinputtext"]').should('have.value', '1');
    cy.get('[data-cy="selfReportEnableCheckbox"]  input').should('not.be.checked');
  })

  it('Saves and discards edit skill state', () => {
    cy.intercept({
      method: 'GET',
      url: '/admin/projects/proj1/subjects/subj1'
    }).as('loadSubject');

    cy.intercept('POST', '/admin/projects/proj1/subjects/subj1/skills/SkillOneSkill').as('saveSkill');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.openNewSkillDialog();
    cy.get('[data-cy="skillName"]').type('Skill One')
    cy.get(descriptionInput).type('test description');
    cy.get('[data-cy="pointIncrement"]').type('{selectall}11');
    cy.get('[data-cy="numPerformToCompletion"]').type('{selectall}11');
    cy.get('[data-cy="timeWindowInput"] [data-pc-section="togglebutton"]').click()
    cy.get('[data-cy=timeWindowCheckbox').click()
    cy.get('[data-cy="pointIncrementIntervalHrs"]').type('{selectall}11');
    cy.get('[data-cy="pointIncrementIntervalMins"]').type('{selectall}11');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"]').type('{selectall}11');
    cy.get('[data-cy="selfReportEnableCheckbox"]').click();
    cy.get('[data-cy=saveDialogBtn]').click();
    cy.wait('@saveSkill');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=editSkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Skill One');
    cy.get('[data-cy="skillName"]').type(' Two Three')
    cy.get(descriptionInput).should('have.text', 'test description');
    cy.get(descriptionInput).type('{moveToEnd} for storage');
    cy.get('[data-cy="pointIncrement"]').type('22');
    cy.get('[data-cy="numPerformToCompletion"]').type('22');
    cy.get('[data-cy="pointIncrementIntervalHrs"]').type('22');
    cy.get('[data-cy="pointIncrementIntervalMins"]').type('22');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"]').type('22');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=editSkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Skill One Two Three');
    cy.get(descriptionInput).should('have.text', 'test description for storage');
    cy.get('[data-cy="pointIncrement"] input').should('have.value', '1,122');
    cy.get('[data-cy="numPerformToCompletion"] input').should('have.value', '1,122');
    cy.get('[data-cy="pointIncrementIntervalHrs"] input').should('have.value', '1,122');
    cy.get('[data-cy="pointIncrementIntervalMins"] input').should('have.value', '1,122');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] input').should('have.value', '1,122');

    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy=editSkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Skill One');
    cy.get(descriptionInput).should('have.text', 'test description');
    cy.get('[data-cy="pointIncrement"] input').should('have.value', '11');
    cy.get('[data-cy="numPerformToCompletion"] input').should('have.value', '11');
    cy.get('[data-cy="pointIncrementIntervalHrs"] input').should('have.value', '11');
    cy.get('[data-cy="pointIncrementIntervalMins"] input').should('have.value', '11');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] input').should('have.value', '11');
  })

  it('Saves and discards copy skill state', () => {
    cy.intercept({
      method: 'GET',
      url: '/admin/projects/proj1/subjects/subj1'
    }).as('loadSubject');

    cy.intercept('POST', '/admin/projects/proj1/subjects/subj1/skills/SkillOneSkill').as('saveSkill');
    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.openNewSkillDialog();
    cy.get('[data-cy="skillName"]').type('Skill One')
    cy.get(descriptionInput).type('test description');
    cy.get('[data-cy=saveDialogBtn]').click();
    cy.wait('@saveSkill');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=copySkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Copy of Skill One');
    cy.get('[data-cy="skillName"]').type(' Two Three')
    cy.get(descriptionInput).should('have.text', 'test description');
    cy.get(descriptionInput).type('{moveToEnd} for storage');
    cy.get(descriptionInput).should('have.text', 'test description for storage');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=copySkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Copy of Skill One Two Three');
    cy.get(descriptionInput).should('have.text', 'test description for storage');

    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy=copySkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Copy of Skill One');
    cy.get(descriptionInput).should('have.text', 'test description');
  })

  it('new skill state should not affect copy skill state', function () {
    cy.createQuizDef(1);
    cy.createSkill(1, 1, 1, { selfReportingType: 'Quiz', quizId: 'quiz1',  pointIncrement: '150', numPerformToCompletion: 1 });
    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.openNewSkillDialog()
    const valToType = 'Yckd'
    cy.get('[data-cy="skillName"]').type(valToType)
    cy.get('[data-cy="skillName"]').should('have.value', valToType)

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.get('[data-cy="copySkillButton_skill1"]').click()
    cy.get('[data-cy="skillName"]').should('not.have.value', valToType)
    cy.get('[data-cy="quizSelected-quiz1"]')
  });

  it('Saves and discards new subject state', () => {
    const description = 'test description';
    cy.visit('/administrator/projects/proj1/');

    cy.get('[data-cy=btn_Subjects]').click();
    cy.get('[data-cy="subjectName"]').type('Subject One')
    pasteDescription(description);
    cy.get(descriptionInput).should('have.text', description);
    waitForDraftDescription('newSubjectDialog', description);

    cy.visit('/administrator/projects/proj1/');

    cy.get('[data-cy=btn_Subjects]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', 'Subject One');
    cy.get(descriptionInput).should('have.text', description);
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy=btn_Subjects]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', '');
    cy.get(descriptionInput).should('have.text', '');
  })

  it('Saves and discards edit subject state', () => {
    cy.intercept({
      method: 'GET',
      url: '/admin/projects/proj1/subjects/subj1'
    }).as('loadSubject');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=btn_edit-subject]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', 'Subject 1');
    cy.get('[data-cy="subjectName"]').type(' Two Three')
    cy.get(descriptionInput).should('have.text', '');
    cy.get(descriptionInput).type('test description for storage');
    cy.wait(2000)
    cy.get(descriptionInput).should('have.text', 'test description for storage');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=btn_edit-subject]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', 'Subject 1 Two Three');
    cy.get(descriptionInput).should('have.text', 'test description for storage');

    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy=btn_edit-subject]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', 'Subject 1');
    cy.get(descriptionInput).should('have.text', '');
  })

  it('Redirect to error page does not show discard popup', () => {
    const description = 'test description';
    cy.intercept('GET', '/app/projects')
       .as('loadProjects');
    cy.visit('/administrator/projects/');

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').type('Test Project')
    pasteDescription(description);
    cy.get(descriptionInput).should('have.text', description);
    waitForDraftDescription('newProjectDialog', description);

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'Test Project');
    cy.get(descriptionInput).should('have.text', description);
    cy.visit('/error');

    cy.get('[data-cy="errorPage"]').should('be.visible');
    cy.contains('Discard Unsaved Changes').should('not.exist');
  })

  it('Saves and discards new quiz state', () => {
    cy.visit('/administrator/quizzes/')
    cy.get('[data-cy="noQuizzesYet"]')

    cy.get('[data-cy="btn_Quizzes And Surveys"]').click()
    cy.get('[data-cy="quizName"]').type('My First Quiz')
    cy.get('[data-cy="idInputValue"]').should('have.value', 'MyFirstQuiz')

    cy.get(descriptionInput).type('Some cool Description')
    cy.wait(2000)
    cy.get(descriptionInput).should('have.text', 'Some cool Description')

    cy.visit('/administrator/quizzes/')

    cy.get('[data-cy="btn_Quizzes And Surveys"]').click()

    cy.get('[data-cy="idInputValue"]').should('have.value', 'MyFirstQuiz')
    cy.get(descriptionInput).should('have.text', 'Some cool Description')

    cy.get('[data-cy="closeDialogBtn"]').click()
    cy.get('[data-cy="btn_Quizzes And Surveys"]').click()

    cy.get('[data-cy="idInputValue"]').should('have.value', '')
    cy.get(descriptionInput).should('have.text', '')
  })

  it('Saves and discards edit quiz state', () => {
    cy.createQuizDef(1);

    cy.visit('/administrator/quizzes/')

    cy.get('[data-cy="editQuizButton_quiz1"]').click()
    cy.get('[data-cy="quizName"]').should('have.value','This is quiz 1')
    cy.get('[data-cy="idInputValue"]').should('have.value', 'quiz1')
    cy.get(descriptionInput).should('have.text', 'What a cool quiz #1! Thank you for taking it!')
    cy.get('[data-cy="quizTypeSelector"]').contains('Quiz')
    cy.get('[data-cy="quizTypeSelector"]').should('have.class', 'p-disabled')
    cy.get('[data-cy="quizTypeSection"]').contains('Can only be modified for a new quiz/survey')

    cy.get('[data-cy="quizName"]').type(' with edits')
    cy.get(descriptionInput).type('{moveToEnd} with edits')
    cy.get(descriptionInput).should('have.text', 'What a cool quiz #1! Thank you for taking it! with edits')

    cy.visit('/administrator/quizzes/')
    cy.get('[data-cy="editQuizButton_quiz1"]').click()
    cy.get('[data-cy="quizName"]').should('have.value','This is quiz 1 with edits')
    cy.get(descriptionInput).should('have.text', 'What a cool quiz #1! Thank you for taking it! with edits')

    cy.get('[data-cy="closeDialogBtn"]').click()
    cy.get('[data-cy="editQuizButton_quiz1"]').click()

    cy.get('[data-cy="quizName"]').should('have.value','This is quiz 1')
    cy.get(descriptionInput).should('have.text', 'What a cool quiz #1! Thank you for taking it!')
  })

  it('Saves and discards new question state', () => {
    cy.createQuizDef(1);
    cy.visit('/administrator/quizzes/quiz1/')

    cy.get('[data-cy="btn_Questions"]').click()

    cy.typeInMarkdownEditor('[data-cy="questionText"]','My new quiz question')
    cy.get('[data-cy="answer-0"]').type('Answer One')
    cy.get('[data-cy="answer-1"]').type('Answer Two')

    cy.get('[data-cy="addNewAnswer"]').last().click();
    cy.get('[data-cy="answer-2"]').type('Answer Three')
    cy.get('[data-cy="addNewAnswer"]').last().click();

    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click();

    cy.visit('/administrator/quizzes/quiz1/')

    cy.get('[data-cy="btn_Questions"]').click()

    cy.get('[data-cy="questionText"]').contains('My new quiz question')
    cy.get('[data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Answer One')
    cy.get('[data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'Answer Two')
    cy.get('[data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'Answer Three')
    cy.get('[data-cy="answer-3"] [data-cy="answerText"]').should('have.value', '')
    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('exist');

    cy.get('[data-cy="closeDialogBtn"]').click()
    cy.get('[data-cy="btn_Questions"]').click()

    cy.get('[data-cy="questionText"]').should('have.value', '')
    cy.get('[data-cy="answer-0"] [data-cy="answerText"]').should('have.value', '')
    cy.get('[data-cy="answer-1"] [data-cy="answerText"]').should('have.value', '')
    cy.get('[data-cy="answer-2"] [data-cy="answerText"]').should('not.exist')
    cy.get('[data-cy="answer-3"] [data-cy="answerText"]').should('not.exist')
    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('not.exist');

  })

  it('Saves and discards edit question state', () => {
    cy.createQuizDef(1);
    cy.visit('/administrator/quizzes/quiz1/')

    cy.get('[data-cy="btn_Questions"]').click()
    cy.typeInMarkdownEditor('[data-cy="questionText"]', 'My new quiz question')
    cy.get('[data-cy="answerTypeSelector"]').click()
    cy.get('[data-cy="selectionItem_SingleChoice"]').click()
    cy.get('[data-cy="answer-0"]').type('Answer One')
    cy.get('[data-cy="answer-1"]').type('Answer Two')

    cy.get('[data-cy="addNewAnswer"]').last().click();
    cy.get('[data-cy="answer-2"]').type('Answer Three')
    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click();
    cy.clickSaveDialogBtn()
    cy.get('[data-cy="editQuestionButton_1"]')

    cy.visit('/administrator/quizzes/quiz1/')

    cy.get('[data-cy="editQuestionButton_1"]').click()

    cy.typeInMarkdownEditor('[data-cy="questionText"]',' with edit')
    cy.get('[data-cy="answer-0"]').type(' with edit')
    cy.get('[data-cy="answer-2"]').type(' with edit')
    cy.get('[data-cy="addNewAnswer"]').last().click();
    cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click();

    cy.visit('/administrator/quizzes/quiz1/')

    cy.get('[data-cy="editQuestionButton_1"]').click()
    cy.get('[data-cy="questionText"]').contains('My new quiz question with edit')
    cy.get('[data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Answer One with edit')
    cy.get('[data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'Answer Two')
    cy.get('[data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'Answer Three with edit')
    cy.get('[data-cy="answer-3"] [data-cy="answerText"]').should('have.value', '')
    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('not.exist');
    cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('exist');

    cy.get('[data-cy="closeDialogBtn"]').click()
    cy.get('[data-cy="editQuestionButton_1"]').click()

    cy.get('[data-cy="questionText"]').contains('My new quiz question')
    cy.get('[data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Answer One')
    cy.get('[data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'Answer Two')
    cy.get('[data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'Answer Three')
    cy.get('[data-cy="answer-3"] [data-cy="answerText"]').should('not.exist')
    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('exist');
    cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('not.exist');
  })
});
