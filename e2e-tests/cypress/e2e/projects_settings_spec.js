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

describe('Project Settings Tests', () => {
    beforeEach(() => {
        cy.intercept('GET', '/app/projects')
            .as('getProjects');
        cy.intercept('GET', '/api/icons/customIconCss')
            .as('getProjectsCustomIcons');
        cy.intercept('GET', '/app/userInfo')
            .as('getUserInfo');
        cy.intercept('/admin/projects/proj1/users/root@skills.org/roles*')
            .as('getRolesForRoot');
    });

    it('project-level settings: rank opt-out for all admins', () => {
        let leaderboardSwitch = '[data-cy="rankAndLeaderboardOptOutSwitch"] [data-pc-section="input"]'
        cy.createProject(1);
        cy.visit('/administrator/projects/proj1/settings');

        cy.get(leaderboardSwitch)
            .should('not.be.checked');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');

        cy.get(leaderboardSwitch)
            .click();

        cy.get(leaderboardSwitch)
            .should('be.checked');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .contains('Unsaved Changes');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');

        cy.get(leaderboardSwitch)
            .click();

        cy.get(leaderboardSwitch)
            .should('not.be.checked');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');

        cy.get(leaderboardSwitch)
            .click();

        cy.get(leaderboardSwitch)
            .should('be.checked');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .contains('Unsaved Changes');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');

        cy.get('[data-cy="saveSettingsBtn"]')
            .click();
        cy.get('[data-cy="settingsSavedAlert"]')
            .contains('Settings Updated');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');

        // refresh
        cy.visit('/administrator/projects/proj1/settings');
        cy.get(leaderboardSwitch)
            .should('be.checked');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');

        cy.get(leaderboardSwitch)
            .click();

        cy.get(leaderboardSwitch)
            .should('not.be.checked');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .contains('Unsaved Changes');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');

        cy.get(leaderboardSwitch)
            .click();
        cy.get(leaderboardSwitch)
            .should('be.checked');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');
    });

    it('project-level settings: save and reload a multiline invitation signature', () => {
        const signatureInput = '[data-cy="invitationSignatureTextInput"]';
        const saveButton = '[data-cy="saveSettingsBtn"]';
        const restoreButton = '[data-cy="restoreDefaultInvitationSignature"]';
        const defaultSignature = 'Always yours,\nSkillTree Bot';
        const customSignature = 'Best regards,\n\nThe Training Team';
        cy.createProject(1);
        cy.visit('/administrator/projects/proj1/settings');

        cy.get(signatureInput).should('be.visible').and('match', 'textarea').and('have.value', defaultSignature);
        cy.get(saveButton).should('be.disabled');
        cy.get(restoreButton).should('be.visible').and('be.disabled');

        cy.get(signatureInput).clear().type(customSignature);
        cy.get('[data-cy="customLabelsSwitch"] input').check();
        cy.get(signatureInput).should('have.value', customSignature);
        cy.get(saveButton).should('be.enabled').click();
        cy.get('[data-cy="settingsSavedAlert"]').should('be.visible');
        cy.get(saveButton).should('be.disabled');

        cy.reload();
        cy.get(signatureInput).should('have.value', customSignature);
        cy.get(saveButton).should('be.disabled');

        cy.get(signatureInput).clear().type('Another signature');
        cy.get(saveButton).should('be.enabled');
        cy.get(signatureInput).clear().type(customSignature);
        cy.get('[data-cy="unsavedChangesAlert"]').should('not.exist');
        cy.get(saveButton).should('be.disabled');

        cy.get(restoreButton).should('be.enabled').click();
        cy.get(signatureInput).should('have.value', defaultSignature);
        cy.get(restoreButton).should('be.disabled');
        cy.get('[data-cy="unsavedChangesAlert"]').should('be.visible');
        cy.get(saveButton).should('be.enabled');

        cy.reload();
        cy.get(signatureInput).should('have.value', customSignature);
        cy.get(saveButton).should('be.disabled');
        cy.get(restoreButton).should('be.enabled').click();
        cy.get(saveButton).should('be.enabled').click();
        cy.get('[data-cy="settingsSavedAlert"]').should('be.visible');

        cy.reload();
        cy.get(signatureInput).should('have.value', defaultSignature);
        cy.get(restoreButton).should('be.disabled');
        cy.get(saveButton).should('be.disabled');

        cy.get(signatureInput).clear().type('Unsaved signature');
        cy.get(saveButton).should('be.enabled');
        cy.get(restoreButton).should('be.enabled').click();
        cy.get(signatureInput).should('have.value', defaultSignature);
        cy.get(restoreButton).should('be.disabled');
        cy.get('[data-cy="unsavedChangesAlert"]').should('not.exist');
        cy.get(saveButton).should('be.disabled');
    });

    it('project-level settings: require a non-empty invitation signature', () => {
        const signatureInput = '[data-cy="invitationSignatureTextInput"]';
        const signatureError = '[data-cy="invitationSignatureError"]';
        const saveButton = '[data-cy="saveSettingsBtn"]';
        const defaultSignature = 'Always yours,\nSkillTree Bot';
        cy.createProject(1);
        cy.visit('/administrator/projects/proj1/settings');

        cy.get(signatureInput).should('be.visible');
        cy.get('[data-cy="projectDeletionProtectionSwitch"] input').check();
        cy.get(saveButton).should('be.enabled');

        cy.get(signatureInput).clear().blur();
        cy.get(signatureError).should('be.visible').and('contain.text', 'Project Invitation Signature is a required field');
        cy.get(saveButton).should('be.disabled');

        cy.get(signatureInput).type(' \n \n ').blur();
        cy.get(signatureError).should('be.visible');
        cy.get(saveButton).should('be.disabled');

        cy.get('[data-cy="restoreDefaultInvitationSignature"]').should('be.enabled').click();
        cy.get(signatureInput).should('have.value', defaultSignature);
        cy.get(signatureError).should('not.exist');
        cy.get(saveButton).should('be.enabled');
    });

    it('project-level settings: deliver invitations and reminders with the current multiline signature', () => {
        const signatureInput = '[data-cy="invitationSignatureTextInput"]';
        const customSignature = 'Best regards,\n\nTraining & Support <team>';
        const reminderSignature = 'Thank you,\n\nLearning & Development <team>';
        const recipient = 'signature-learner@example.com';
        cy.createProject(1);
        cy.visit('/administrator/projects/proj1/settings');

        cy.get('[data-cy="projectVisibilitySelector"]').click();
        cy.get('[data-pc-section="overlay"] [aria-label="Private Invite Only"]').click();
        cy.get('[data-pc-name="dialog"] [data-pc-section="message"]')
            .should('be.visible')
            .and('contain.text', 'Changing this Project to Invite Only');
        cy.get('[data-pc-name="dialog"] [data-pc-name="pcacceptbutton"]').click();
        cy.get(signatureInput).clear().type(customSignature);
        cy.get('[data-cy="saveSettingsBtn"]').should('be.enabled').click();
        cy.get('[data-cy="settingsSavedAlert"]').should('be.visible');

        cy.reload();
        cy.get(signatureInput).should('have.value', customSignature);
        cy.get('[data-cy="projectVisibilitySelector"]').should('contain.text', 'Private Invite Only');
        cy.get('[data-cy="nav-Access"]').click();
        cy.get('[data-cy="inviteEmailInput"]').should('be.visible').type(recipient);
        cy.get('[data-cy="addEmails"]').should('be.enabled').click();
        cy.get('[data-cy="inviteRecipient"]').should('contain.text', recipient);
        cy.get('[data-cy="sendInvites-btn"]').should('be.enabled').click();
        cy.get('[data-cy="invitationsSentAlert"]').should('be.visible').and('contain.text', 'Successfully sent 1 project invite(s)');
        cy.get('[data-cy="projectInviteStatusTable"]').should('contain.text', recipient);
        cy.get('[data-cy="failedEmails"]').should('not.exist');

        cy.getEmails().then((emails) => {
            expect(emails).to.have.length(1);
            const email = emails[0];
            expect(email.subject).to.equal('SkillTree Project Invitation');
            expect(email.to.map((to) => to.address)).to.deep.equal([recipient]);
            expect(email.text).to.contain('You have been invited to join the This is project 1 project.');
            expect(email.text.replace(/\r\n/g, '\n')).to.contain(customSignature);
            expect(email.html).to.contain('<p>Best regards,<br/><br/>Training &amp; Support &lt;team&gt;</p>');
            expect(email.html).to.contain('/join-project/proj1/');
            expect(email.html).not.to.contain('<team>');
            expect(email.html).not.to.contain('SkillTree Bot');
            expect(email.text).not.to.contain('SkillTree Bot');
        });

        cy.visit('/administrator/projects/proj1/settings');
        cy.get(signatureInput).should('have.value', customSignature).clear().type(reminderSignature);
        cy.get('[data-cy="saveSettingsBtn"]').should('be.enabled').click();
        cy.get('[data-cy="settingsSavedAlert"]').should('be.visible');
        cy.reload();
        cy.get(signatureInput).should('have.value', reminderSignature);
        cy.get('[data-cy="nav-Access"]').click();
        cy.get(`[data-cy="remindUser-${recipient}"]`).should('be.enabled').click();

        cy.getEmails(2).then((emails) => {
            expect(emails).to.have.length(2);
            const reminder = emails.find((email) => email.subject === 'SkillTree Project Invitation Reminder');
            expect(reminder, 'delivered invitation reminder').to.exist;
            expect(reminder.to.map((to) => to.address)).to.deep.equal([recipient]);
            expect(reminder.text).to.contain('This is a friendly reminder that you have been invited to join the This is project 1 project.');
            expect(reminder.text.replace(/\r\n/g, '\n')).to.contain(reminderSignature);
            expect(reminder.html).to.contain('<p>Thank you,<br/><br/>Learning &amp; Development &lt;team&gt;</p>');
            expect(reminder.html).to.contain('/join-project/proj1/');
            expect(reminder.html).not.to.contain('<team>');
            expect(reminder.html).not.to.contain('SkillTree Bot');
            expect(reminder.text).not.to.contain('SkillTree Bot');
            expect(reminder.text).not.to.contain(customSignature);
        });
    });

    it('project-level settings: set custom labels', () => {
        let labelsSwitch = '[data-cy="customLabelsSwitch"] [data-pc-section="input"]';
        cy.createProject(1);
        cy.visit('/administrator/projects/proj1/settings');

        cy.get(labelsSwitch)
            .should('not.be.checked');
        cy.get(labelsSwitch)
            .click({ force: true });
        cy.get(labelsSwitch)
            .should('be.checked');
        cy.get('[data-cy="projectDisplayNameTextInput"]')
            .should('have.value', 'Project');
        cy.get('[data-cy="subjectDisplayNameTextInput"]')
            .should('have.value', 'Subject');
        cy.get('[data-cy="groupDisplayNameTextInput"]')
            .should('have.value', 'Group');
        cy.get('[data-cy="skillDisplayNameTextInput"]')
            .should('have.value', 'Skill');
        cy.get('[data-cy="levelDisplayNameTextInput"]')
            .should('have.value', 'Level');
        cy.get('[data-cy="pointDisplayNameTextInput"]')
            .should('have.value', 'Point');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');

        cy.get('[data-cy=projectDisplayNameTextInput]')
            .clear()
            .type('Work Role');
        cy.get('[data-cy=subjectDisplayNameTextInput]')
            .clear()
            .type('Competency');
        cy.get('[data-cy=groupDisplayNameTextInput]')
            .clear()
            .type('KSA');
        cy.get('[data-cy=skillDisplayNameTextInput]')
            .clear()
            .type('Course');
        cy.get('[data-cy=levelDisplayNameTextInput]')
            .clear()
            .type('Stage');
        cy.get('[data-cy=pointDisplayNameTextInput]')
            .clear()
            .type('Hour');

        cy.get('[data-cy="projectDisplayNameTextInput"]')
            .should('have.value', 'Work Role');
        cy.get('[data-cy="subjectDisplayNameTextInput"]')
            .should('have.value', 'Competency');
        cy.get('[data-cy="groupDisplayNameTextInput"]')
            .should('have.value', 'KSA');
        cy.get('[data-cy="skillDisplayNameTextInput"]')
            .should('have.value', 'Course');
        cy.get('[data-cy="levelDisplayNameTextInput"]')
            .should('have.value', 'Stage');
        cy.get('[data-cy="pointDisplayNameTextInput"]')
            .should('have.value', 'Hour');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .contains('Unsaved Changes');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');

        cy.get('[data-cy="saveSettingsBtn"]')
            .click();
        cy.get('[data-cy="settingsSavedAlert"]')
            .contains('Settings Updated');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');

        // refresh
        cy.visit('/administrator/projects/proj1/settings');

        cy.get(labelsSwitch)
            .should('be.checked');
        cy.get('[data-cy="projectDisplayNameTextInput"]')
            .should('have.value', 'Work Role');
        cy.get('[data-cy="subjectDisplayNameTextInput"]')
            .should('have.value', 'Competency');
        cy.get('[data-cy="groupDisplayNameTextInput"]')
            .should('have.value', 'KSA');
        cy.get('[data-cy="skillDisplayNameTextInput"]')
            .should('have.value', 'Course');
        cy.get('[data-cy="levelDisplayNameTextInput"]')
            .should('have.value', 'Stage');
        cy.get('[data-cy="pointDisplayNameTextInput"]')
            .should('have.value', 'Hour');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');

        // set back to default
        cy.get('[data-cy=projectDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=subjectDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=groupDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=skillDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=levelDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy="pointDisplayNameTextInput"]')
            .clear();

        cy.get('[data-cy="projectDisplayNameTextInput"]')
            .should('have.value', '');
        cy.get('[data-cy="subjectDisplayNameTextInput"]')
            .should('have.value', '');
        cy.get('[data-cy="groupDisplayNameTextInput"]')
            .should('have.value', '');
        cy.get('[data-cy="skillDisplayNameTextInput"]')
            .should('have.value', '');
        cy.get('[data-cy="levelDisplayNameTextInput"]')
            .should('have.value', '');
        cy.get('[data-cy="pointDisplayNameTextInput"]')
            .should('have.value', '');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .contains('Unsaved Changes');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');

        cy.get('[data-cy="saveSettingsBtn"]')
            .click();
        cy.get('[data-cy="settingsSavedAlert"]')
            .contains('Settings Updated');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');

        // refresh, validate default is back
        cy.visit('/administrator/projects/proj1/settings');

        cy.get(labelsSwitch)
            .should('not.be.checked');
        cy.get(labelsSwitch)
            .click({ force: true });
        cy.get(labelsSwitch)
            .should('be.checked');
        cy.get('[data-cy="projectDisplayNameTextInput"]')
            .should('have.value', 'Project');
        cy.get('[data-cy="subjectDisplayNameTextInput"]')
            .should('have.value', 'Subject');
        cy.get('[data-cy="groupDisplayNameTextInput"]')
            .should('have.value', 'Group');
        cy.get('[data-cy="skillDisplayNameTextInput"]')
            .should('have.value', 'Skill');
        cy.get('[data-cy="levelDisplayNameTextInput"]')
            .should('have.value', 'Level');
        cy.get('[data-cy="pointDisplayNameTextInput"]')
            .should('have.value', 'Point');
        cy.get('[data-cy="unsavedChangesAlert"]')
            .should('not.exist');
        cy.get('[data-cy="settingsSavedAlert"]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');

        cy.get('[data-cy=projectDisplayNameTextInput]')
            .clear()
            .type('123456789012345678901234567890123456789012345678901');
        cy.get('[data-cy=projectDisplayNameError]')
            .contains('Project Display Text must be at most 20 characters')
            .should('be.visible');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');
        cy.get('[data-cy=projectDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=projectDisplayNameError]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');
        cy.get('[data-cy=subjectDisplayNameTextInput]')
            .clear()
            .type('123456789012345678901234567890123456789012345678901');
        cy.get('[data-cy=subjectDisplayNameError]')
            .contains('Subject Display Text must be at most 20 characters')
            .should('be.visible');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');
        cy.get('[data-cy=subjectDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=subjectDisplayNameError]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');
        cy.get('[data-cy=groupDisplayNameTextInput]')
            .clear()
            .type('123456789012345678901234567890123456789012345678901');
        cy.get('[data-cy=groupDisplayNameError]')
            .contains('Group Display Text must be at most 20 characters')
            .should('be.visible');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');
        cy.get('[data-cy=groupDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=groupDisplayNameError]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');
        cy.get('[data-cy=skillDisplayNameTextInput]')
            .clear()
            .type('123456789012345678901234567890123456789012345678901');
        cy.get('[data-cy=skillDisplayNameError]')
            .contains('Skill Display Text must be at most 20 characters')
            .should('be.visible');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');
        cy.get('[data-cy=skillDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=skillDisplayNameError]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');
        cy.get('[data-cy=levelDisplayNameTextInput]')
            .clear()
            .type('123456789012345678901234567890123456789012345678901');
        cy.get('[data-cy=levelDisplayNameError]')
            .contains('Level Display Text must be at most 20 characters')
            .should('be.visible');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');
        cy.get('[data-cy=levelDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=levelDisplayNameError]')
            .should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.enabled');
        cy.get('[data-cy=pointDisplayNameTextInput]')
            .clear()
            .type('123456789012345678901234567890123456789012345678901');
        cy.get('[data-cy=pointDisplayNameError]')
            .contains('Point Display Text must be at most 20 characters')
            .should('be.visible');
        cy.get('[data-cy="saveSettingsBtn"]')
            .should('be.disabled');
        cy.get('[data-cy=pointDisplayNameTextInput]')
            .clear();
        cy.get('[data-cy=pointDisplayNameError]')
            .should('not.exist');
    });

    it('project-level settings do not allowe tags', () => {
        let labelsSwitch = '[data-cy="customLabelsSwitch"] [data-pc-section="input"]';
        cy.createProject(1);
        cy.visit('/administrator/projects/proj1/settings');
        cy.get(labelsSwitch).should('not.be.checked');
        cy.get(labelsSwitch).click({ force: true });
        cy.get(labelsSwitch).should('be.checked');

        cy.get('[data-cy="projectDeletionProtectionSwitch"]').click()
        cy.get('[data-cy="saveSettingsBtn"]').should('be.enabled')

        const validateNotTagsInField = (name) => {
            cy.get(`[data-cy="${name}Error"]`).should('not.exist')
            cy.get(`[data-cy="${name}TextInput"]`).type('{selectAll}<sCriPt>');
            cy.get(`[data-cy="${name}Error"]`).should('exist')
            cy.get('[data-cy="saveSettingsBtn"]').should('be.disabled')
            cy.get(`[data-cy="${name}TextInput"]`).type('{selectAll}Valid');
            cy.get(`[data-cy="${name}Error"]`).should('not.exist')
            cy.get('[data-cy="saveSettingsBtn"]').should('be.enabled')
        }
        validateNotTagsInField('projectDisplayName')
        validateNotTagsInField('subjectDisplayName')
        validateNotTagsInField('groupDisplayName')
        validateNotTagsInField('skillDisplayName')
        validateNotTagsInField('levelDisplayName')
        validateNotTagsInField('pointDisplayName')
    });


    it('project-level settings: custom labels can be turned off without resetting values', () => {
        let labelsSwitch = '[data-cy="customLabelsSwitch"] [data-pc-section="input"]';
        cy.createProject(1);
        cy.visit('/administrator/projects/proj1/settings');

        cy.get(labelsSwitch).should('not.be.checked');
        cy.get(labelsSwitch).click({ force: true });
        cy.get(labelsSwitch).should('be.checked');
        cy.get('[data-cy="projectDisplayNameTextInput"]').should('have.value', 'Project');
        cy.get('[data-cy="subjectDisplayNameTextInput"]').should('have.value', 'Subject');
        cy.get('[data-cy="groupDisplayNameTextInput"]').should('have.value', 'Group');
        cy.get('[data-cy="skillDisplayNameTextInput"]').should('have.value', 'Skill');
        cy.get('[data-cy="levelDisplayNameTextInput"]').should('have.value', 'Level');
        cy.get('[data-cy="pointDisplayNameTextInput"]').should('have.value', 'Point');
        cy.get('[data-cy="unsavedChangesAlert"]').should('not.exist');
        cy.get('[data-cy="settingsSavedAlert"]').should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]').should('be.disabled');

        cy.get('[data-cy=projectDisplayNameTextInput]').clear().type('Work Role');
        cy.get('[data-cy=subjectDisplayNameTextInput]').clear().type('Competency');
        cy.get('[data-cy=groupDisplayNameTextInput]').clear().type('KSA');
        cy.get('[data-cy=skillDisplayNameTextInput]').clear().type('Course');
        cy.get('[data-cy=levelDisplayNameTextInput]').clear().type('Stage');
        cy.get('[data-cy=pointDisplayNameTextInput]').clear().type('Hour');

        cy.get('[data-cy="projectDisplayNameTextInput"]').should('have.value', 'Work Role');
        cy.get('[data-cy="subjectDisplayNameTextInput"]').should('have.value', 'Competency');
        cy.get('[data-cy="groupDisplayNameTextInput"]').should('have.value', 'KSA');
        cy.get('[data-cy="skillDisplayNameTextInput"]').should('have.value', 'Course');
        cy.get('[data-cy="levelDisplayNameTextInput"]').should('have.value', 'Stage');
        cy.get('[data-cy="pointDisplayNameTextInput"]').should('have.value', 'Hour');
        cy.get('[data-cy="unsavedChangesAlert"]').contains('Unsaved Changes');
        cy.get('[data-cy="settingsSavedAlert"]').should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]').should('be.enabled');

        cy.get('[data-cy="saveSettingsBtn"]').click();
        cy.get('[data-cy="settingsSavedAlert"]').contains('Settings Updated');
        cy.get('[data-cy="unsavedChangesAlert"]').should('not.exist');
        cy.get('[data-cy="saveSettingsBtn"]').should('be.disabled');

        cy.get(labelsSwitch).should('be.checked');
        cy.get(labelsSwitch).click();
        cy.get(labelsSwitch).should('not.be.checked');
        cy.get('[data-cy="saveSettingsBtn"]').should('be.enabled');
        cy.get('[data-cy="saveSettingsBtn"]').click();
        cy.get('[data-cy="settingsSavedAlert"]').contains('Settings Updated');

        cy.get(labelsSwitch).should('not.be.checked');
        cy.get(labelsSwitch).click();
        cy.get(labelsSwitch).should('be.checked');
        cy.get('[data-cy="projectDisplayNameTextInput"]').should('have.value', 'Project');
        cy.get('[data-cy="subjectDisplayNameTextInput"]').should('have.value', 'Subject');
        cy.get('[data-cy="groupDisplayNameTextInput"]').should('have.value', 'Group');
        cy.get('[data-cy="skillDisplayNameTextInput"]').should('have.value', 'Skill');
        cy.get('[data-cy="levelDisplayNameTextInput"]').should('have.value', 'Level');
        cy.get('[data-cy="pointDisplayNameTextInput"]').should('have.value', 'Point');

    });

    it('project-level settings: project visibility', () => {

        cy.createProject(1);
        cy.intercept('GET', '/admin/projects/proj1/settings')
            .as('getSettings');
        cy.intercept('POST', '/admin/projects/proj1/settings')
            .as('saveSettings');
        cy.visit('/administrator/projects/proj1/settings');
        cy.wait('@getSettings');
        cy.get('[data-cy="pageHeaderStat"]')
            .eq(0)
            .should('include.text', 'Project Catalog');
        cy.get('[data-cy="pageHeaderStat"]')
            .eq(0)
            .should('include.text', 'Hidden');

        cy.selectItem('[data-cy="projectVisibilitySelector"]', 'Add to the Project Catalog');
        // cy.get('[data-cy="projectVisibilitySelector"]')
        //     .select('dpr');
        cy.get('[data-cy="saveSettingsBtn"]')
            .click();
        cy.wait('@saveSettings');
        cy.wait('@getSettings');
        cy.get('[data-cy="pageHeaderStat"]')
            .eq(0)
            .should('include.text', 'Project Catalog');
        cy.get('[data-cy="pageHeaderStat"]')
            .eq(0)
            .should('include.text', 'Discoverable');
        cy.get('[data-cy="pageHeaderStat"]')
            .eq(0)
            .should('not.include.text', 'Hidden');

        cy.selectItem('[data-cy="projectVisibilitySelector"]', 'Private Invite Only');
        // cy.get('[data-cy="projectVisibilitySelector"]')
        //     .select('pio');
        cy.get('[data-pc-name="dialog"]')
            .should('be.visible')
            .should('include.text', 'Changing to Invite Only')
            .should('include.text', 'Changing this Project to Invite Only will restrict access to the training profile and skill reporting to only invited users.');
        cy.clickButton('Ok');
        cy.get('[data-cy="saveSettingsBtn"]')
            .click({ force: true });
        cy.wait('@saveSettings');
        cy.wait('@getSettings');
        cy.get('[data-cy="pageHeaderStat_Protection"]')
            .contains('PRIVATE');
        cy.get('[data-cy="pageHeaderStatSecondaryLabel_Protection"]')
            .contains('Invite Only');
    });

    it('project-level settings: project description', () => {
        cy.createProject(1, { description: 'Lorem ipsum dolor sit amet, consectetur adipiscing elit. Quisque vitae tellus.'});

        cy.createProject(2, { description: '' });

        cy.createProject(3, { description: 'Lorem ipsum dolor sit amet' });

        cy.request('POST', '/admin/projects/proj2/settings', [{
            setting: 'production.mode.enabled',
            value: 'true',
            projectId: 'proj2'
        }]);
        cy.request('POST', '/admin/projects/proj2/settings', [{
            setting: 'show_project_description_everywhere',
            value: 'true',
            projectId: 'proj2'
        }]);

        cy.request('POST', '/admin/projects/proj3/settings', [{
            setting: 'production.mode.enabled',
            value: 'true',
            projectId: 'proj3'
        }]);

        cy.intercept('GET', '/admin/projects/proj1/settings')
            .as('p1GetSettings');
        cy.intercept('POST', '/admin/projects/proj1/settings')
            .as('p1SaveSettings');
        cy.intercept('GET', '/admin/projects/proj2/settings')
            .as('p2GetSettings');
        cy.intercept('POST', '/admin/projects/proj2/settings')
            .as('p2SaveSettings');

        cy.intercept('GET', '/api/availableForMyProjects').as('loadMyProjects');
        cy.intercept('GET', '/app/projects/proj1/description').as('loadProj1Description');

        cy.visit('/administrator/projects/proj1/settings');
        cy.wait('@p1GetSettings');
        cy.selectItem('[data-cy="projectVisibilitySelector"]', 'Add to the Project Catalog');

        cy.get('[data-cy="showProjectDescriptionSelector"]').should('have.text', 'Only show Description in Project Catalog');
        cy.selectItem('[data-cy="showProjectDescriptionSelector"]', 'Show Project Description everywhere');
        cy.get('[data-cy="saveSettingsBtn"')
            .click();
        cy.wait('@p1SaveSettings');

        //make sure that the setting persisted
        cy.get('[data-cy="nav-Access"]').click();
        cy.contains('Access Management').should('be.visible');
        cy.get('[data-cy="nav-Settings"]').click();
        cy.wait('@p1GetSettings');
        cy.get('[data-cy="showProjectDescriptionSelector"]').should('have.text', 'Show Project Description everywhere');
        //validate that changed value for description display persisted


        //validate that the project description expander is only present for proj1 as proj2 has no description defined, proj3 should not have an expander as while it does
        cy.fixture('vars.json')
          .then((vars) => {
              cy.request('POST', '/logout');
              cy.register(Cypress.expose('proxyUser'), vars.defaultPass, false);
              cy.loginAsProxyUser();
          });
        cy.loginAsProxyUser();
        cy.visit('/progress-and-rankings/manage-my-projects');
        cy.wait('@loadMyProjects');
        cy.get('[data-pc-section="rowtogglebutton"]').should('have.length', 3);
        cy.get('[data-pc-section="rowtogglebutton"]').first().click();
        cy.wait('@loadProj1Description');
        cy.get('[data-cy="projectDescriptionRow_proj1"]').should('exist');
        cy.get('[data-cy="projectDescriptionRow_proj1"]').should('contain.text', 'Lorem ipsum dolor sit amet, consectetur adipiscing elit. Quisque vitae tellus.');


        cy.intercept('/progress-and-rankings/projects/proj1** ')
            .as('loadP1Cd');
        cy.visit('/progress-and-rankings/projects/proj1');
        cy.wait('@loadP1Cd');
        cy.get('[data-cy="projectDescription"]').should('be.visible');
        cy.get('[data-cy="projectDescription"]').should('contain.text', 'Lorem ipsum dolor sit amet, consectetur adipiscing elit. Quisque vitae tellus.')

        // proj2 has no description defined so it shouldn't be displayed
        cy.intercept('/progress-and-rankings/projects/proj2** ')
            .as('loadP2Cd');
        cy.visit('/progress-and-rankings/projects/proj2');
        cy.wait('@loadP2Cd');
        cy.get('[data-cy="projectDescription"]').should('not.exist');

        // proj3 has a description but is using the default configuration which hides it from display in the client-display
        cy.intercept('/progress-and-rankings/projects/proj3** ')
            .as('loadP3Cd');
        cy.visit('/progress-and-rankings/projects/proj3');
        cy.wait('@loadP3Cd');
        cy.get('[data-cy="projectDescription"]').should('not.exist');
    });

    it('project-level settings: toggle project deletion protection', () => {
        cy.createProject(1, { description: 'Lorem ipsum dolor sit amet, consectetur adipiscing elit. Quisque vitae tellus.'});
        cy.createProject(2, { description: '' });
        cy.createProject(3, { description: 'Lorem ipsum dolor sit amet' });

        cy.visit('/administrator');
        cy.get('#deleteProjBtnproj1').should('exist');

        cy.visit('/administrator/projects/proj1/settings');
        cy.get('[data-cy="projectDeletionProtectionSwitch"]').click()
        cy.get('[data-cy="saveSettingsBtn"').click();

        cy.visit('/administrator');
        cy.get('#deleteProjBtnproj1').should('not.exist');
        cy.get('#deleteProjBtnproj2').should('exist');
        cy.get('#deleteProjBtnproj3').should('exist');

        cy.visit('/administrator/projects/proj3/settings');
        cy.get('[data-cy="projectDeletionProtectionSwitch"]').click()
        cy.get('[data-cy="saveSettingsBtn"').click();

        cy.visit('/administrator');
        cy.get('#deleteProjBtnproj1').should('not.exist');
        cy.get('#deleteProjBtnproj2').should('exist');
        cy.get('#deleteProjBtnproj3').should('not.exist');

        cy.visit('/administrator/projects/proj1/settings');
        cy.get('[data-cy="projectDeletionProtectionSwitch"]').click()
        cy.get('[data-cy="saveSettingsBtn"').click();

        cy.visit('/administrator');
        cy.get('#deleteProjBtnproj1').should('exist');
        cy.get('#deleteProjBtnproj2').should('exist');
        cy.get('#deleteProjBtnproj3').should('not.exist');
    });

    it('project-level settings: project visibility cannot be change to invite-only if project participates in a global badge', () => {

        cy.createGlobalBadge(1);
        cy.createProject(1);
        cy.assignProjectToGlobalBadge(1, 1);
        cy.intercept('GET', '/admin/projects/proj1/settings')
          .as('getSettings');
        cy.intercept('POST', '/admin/projects/proj1/settings')
          .as('saveSettings');
        cy.visit('/administrator/projects/proj1/settings');
        cy.wait('@getSettings');
        cy.get('[data-cy="pageHeaderStat"]')
          .eq(0)
          .should('include.text', 'Project Catalog');
        cy.get('[data-cy="pageHeaderStat"]')
          .eq(0)
          .should('include.text', 'Hidden');

        cy.selectItem('[data-cy="projectVisibilitySelector"]', 'Private Invite Only');
        cy.get('[data-pc-name="dialog"]')
          .should('be.visible')
          .should('include.text', 'Unable to change to Invite Only')
          .should('include.text', 'This project participates in one or more global badges.  All project levels and skills must be removed from all global badges before this project can be made invite only.');
        cy.clickButton('Ok');

        cy.get('[data-cy="pageHeaderStat"]')
          .eq(0)
          .should('include.text', 'Project Catalog');
        cy.get('[data-cy="pageHeaderStat"]')
          .eq(0)
          .should('include.text', 'Hidden');
    });
});

