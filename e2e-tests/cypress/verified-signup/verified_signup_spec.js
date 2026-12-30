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

describe('Verified signup', () => {
    const password = 'verified-signup-password';
    const signupFields = [
        'completeSignupFirstName',
        'completeSignupLastName',
        'completeSignupPassword',
        'completeSignupPasswordConfirmation',
    ];

    const newEmail = () => `signup-${crypto.randomUUID()}@skills.org`;

    const requestSignupLink = (email, expectedMailCount = 1) => {
        cy.visit('/request-account');
        cy.get('[data-cy="requestAccountEmail"]').type(email);
        cy.get('[data-cy="createAccountButton"]').should('contain.text', 'Send Signup Link').click();
        cy.get('[data-cy="emailVerificationSentConfirmation"]').should('be.visible');

        return cy.getEmails(expectedMailCount).then((emails) => {
            const message = emails.find(({ to }) => to.some(({ address }) => address === email));
            expect(message, 'signup message for the requested address').to.exist;
            const emailDocument = new DOMParser().parseFromString(message.html, 'text/html');
            const href = emailDocument.querySelector('a[href*="/verify-email#"]')?.getAttribute('href');
            expect(href, 'signup link with a token fragment').to.be.a('string');
            const { pathname, hash } = new URL(href);
            return `${pathname}${hash}`;
        });
    };

    const openSignupLink = (link) => {
        cy.visit(link);
        cy.location('pathname').should('eq', '/verify-email');
        cy.location('hash').should('be.empty');
        cy.get('[data-cy="completeSignupFirstName"]').should('be.visible');
    };

    const completeSignup = () => {
        cy.get('[data-cy="completeSignupFirstName"]').type('Verified');
        cy.get('[data-cy="completeSignupLastName"]').type('Learner');
        cy.get('[data-cy="completeSignupPassword"]').type(password, { log: false });
        cy.get('[data-cy="completeSignupPasswordConfirmation"]').type(password, { log: false });
        cy.get('[data-cy="completeSignupButton"]').should('be.enabled').click();
    };

    const signIn = (email) => {
        cy.get('#username').clear().type(email);
        cy.get('#inputPassword').clear().type(password, { log: false });
        cy.get('[data-cy="login"]').click();
    };

    it('completes signup from the email and signs in with the chosen password', () => {
        const email = newEmail();
        requestSignupLink(email).then(openSignupLink);
        completeSignup();

        cy.get('[data-cy="emailConfirmation"]').should('be.visible');
        cy.get('[data-cy="loginPage"]').click();
        signIn(email);
        cy.get('[data-cy="manageMyProjsBtnInNoContent"]').should('be.visible');
    });

    it('offers a way to request a new signup link after expiration', () => {
        const email = newEmail();
        requestSignupLink(email).then((link) => {
            cy.execSql(`update pending_form_signup set expires = now() - interval '1 minute' where email = '${email}'`, true);
            openSignupLink(link);
        });
        completeSignup();

        cy.get('[data-cy="confirmEmailExplanation"]').should('contain.text', 'Your signup link has expired.');
        cy.contains('a', 'Request a new signup link').click();
        cy.get('[data-cy="requestAccountEmail"]').should('be.visible');
    });

    it('clears entered details and activates only the replacement registration in the same tab', () => {
        const firstEmail = newEmail();
        const secondEmail = newEmail();
        requestSignupLink(firstEmail).then((firstLink) => {
            return requestSignupLink(secondEmail, 2).then((secondLink) => {
                openSignupLink(firstLink);
                cy.get('[data-cy="completeSignupFirstName"]').type('Discarded');
                cy.get('[data-cy="completeSignupLastName"]').type('Details');
                cy.get('[data-cy="completeSignupPassword"]').type('discarded-password', { log: false });
                cy.get('[data-cy="completeSignupPasswordConfirmation"]').type('discarded-password', { log: false });

                cy.window().then((win) => {
                    // Change only the fragment so the original signup component stays mounted.
                    win.location.hash = new URL(secondLink, win.location.origin).hash;
                });
                cy.location('hash').should('be.empty');
                signupFields.forEach((field) => cy.get(`[data-cy="${field}"]`).should('have.value', ''));
            });
        });
        completeSignup();

        cy.get('[data-cy="emailConfirmation"]').should('be.visible');
        cy.get('[data-cy="loginPage"]').click();
        signIn(firstEmail);
        cy.get('[data-cy="loginFailed"]').should('be.visible');
        signIn(secondEmail);
        cy.get('[data-cy="manageMyProjsBtnInNoContent"]').should('be.visible');
    });
});
