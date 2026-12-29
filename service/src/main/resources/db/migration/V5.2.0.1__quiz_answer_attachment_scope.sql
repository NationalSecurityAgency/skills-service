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

ALTER TABLE attachments ADD COLUMN quiz_attempt_id INTEGER;

-- Backfill files used by a single attempt. Keep legacy links that are also used
-- in authored quiz content or shared by multiple attempts accessible as before.
WITH answer_attachments AS (
    SELECT links.parts[1] AS uuid,
           attempt.quiz_definition_ref_id,
           min(attempt.id) AS attempt_id
    FROM user_quiz_answer_attempt answer
    JOIN user_quiz_attempt attempt ON attempt.id = answer.user_quiz_attempt_ref_id
    JOIN quiz_answer_definition answer_def ON answer_def.id = answer.quiz_answer_definition_ref_id
    JOIN quiz_question_definition question ON question.id = answer_def.question_ref_id
    CROSS JOIN LATERAL regexp_matches(answer.answer, '\]\(/api/download/([0-9a-f-]{36})\)', 'g') AS links(parts)
    WHERE question.type = 'TextInput'
    GROUP BY links.parts[1], attempt.quiz_definition_ref_id
    HAVING count(DISTINCT attempt.id) = 1
)
UPDATE attachments attachment
SET quiz_attempt_id = answer_attachment.attempt_id
FROM answer_attachments answer_attachment
JOIN quiz_definition quiz ON quiz.id = answer_attachment.quiz_definition_ref_id
WHERE attachment.uuid = answer_attachment.uuid
  AND attachment.quiz_id = quiz.quiz_id
  AND attachment.project_id IS NULL
  AND attachment.skill_id IS NULL
  AND position(attachment.uuid IN coalesce(convert_from(lo_get(cast(quiz.description AS oid)), 'UTF8'), '')) = 0
  AND position(attachment.uuid IN coalesce(quiz.attributes::text, '')) = 0
  AND NOT EXISTS (
      SELECT 1
      FROM quiz_question_definition question
      WHERE question.quiz_id = quiz.quiz_id
        AND (position(attachment.uuid IN question.question) > 0
             OR position(attachment.uuid IN coalesce(question.answer_hint, '')) > 0
             OR position(attachment.uuid IN coalesce(question.attributes::text, '')) > 0)
  );

ALTER TABLE attachments ADD CONSTRAINT fk_attachments_quiz_attempt_id
    FOREIGN KEY (quiz_attempt_id) REFERENCES user_quiz_attempt (id) ON DELETE CASCADE;

CREATE INDEX index_attachments_quiz_attempt_id ON attachments (quiz_attempt_id)
    WHERE quiz_attempt_id IS NOT NULL;
