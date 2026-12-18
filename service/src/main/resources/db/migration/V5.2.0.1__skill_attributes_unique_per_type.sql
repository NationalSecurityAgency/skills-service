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

-- Block writes between deduplication and index creation while allowing reads.
LOCK TABLE skill_attributes_definition IN SHARE ROW EXCLUSIVE MODE;

WITH ranked_attributes AS (
    SELECT id,
           ROW_NUMBER() OVER (PARTITION BY skill_ref_id, type ORDER BY updated DESC, id DESC) AS row_num
    FROM skill_attributes_definition
)
DELETE FROM skill_attributes_definition AS attributes
USING ranked_attributes
WHERE attributes.id = ranked_attributes.id
  AND ranked_attributes.row_num > 1;

CREATE UNIQUE INDEX index_skill_attributes_definition_skill_ref_id_type
    ON skill_attributes_definition (skill_ref_id, type);
