--
-- Copyright 2026 SkillTree
--
-- Licensed under the Apache License, Version 2.0 (the "License");
-- you may not use this file except in compliance with the License.
-- You may obtain a copy of the License at
--
--     https://www.apache.org/licenses/LICENSE-2.0
--
-- Unless required by applicable law or agreed to in writing, software
-- distributed under the License is distributed on an "AS IS" BASIS,
-- WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
-- See the License for the specific language governing permissions and
-- limitations under the License.
--

CREATE TABLE pending_form_signup (
    email VARCHAR(254) PRIMARY KEY,
    token VARCHAR(36) NOT NULL UNIQUE,
    expires TIMESTAMP NOT NULL,
    last_sent TIMESTAMP NOT NULL
);

CREATE INDEX pending_form_signup_expiration_idx ON pending_form_signup (expires);

DELETE FROM user_token WHERE type = 'verify-email';
DELETE FROM notifications WHERE type = 'VerifyEmail';
