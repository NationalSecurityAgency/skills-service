/**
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
package skills.storage.repos


import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.CrudRepository
import org.springframework.data.repository.query.Param
import org.springframework.lang.Nullable
import skills.storage.model.Attachment

interface AttachmentRepo extends CrudRepository<Attachment, Integer> {

    @Nullable
    Attachment findByUuid(String uuid)

    // Authorize AI references without selecting or opening the document blob.
    @Nullable
    @Query('''select attachment.id as id, attachment.uuid as uuid, attachment.projectId as projectId,
        attachment.quizId as quizId, attachment.skillId as skillId, attachment.contentType as contentType
        from Attachment attachment where attachment.uuid = :uuid''')
    AiDocumentMetadata findAiDocumentMetadataByUuid(@Param('uuid') String uuid)

    interface AiDocumentMetadata {
        Integer getId()
        String getUuid()
        @Nullable
        String getProjectId()
        @Nullable
        String getQuizId()
        @Nullable
        String getSkillId()
        @Nullable
        String getContentType()
    }

    boolean existsByUuidAndProjectId(String uuid, String projectId)

    @Query(value = '''select exists (
            select 1
            from attachments attachment
            join skill_definition source on lower(source.project_id) = lower(attachment.project_id)
                and lower(source.skill_id) = lower(attachment.skill_id) and source.type = 'Skill'
            join skill_definition imported on imported.copied_from_skill_ref = source.id
                and imported.copied_from_project_id = source.project_id
            join skill_attributes_definition media on media.skill_ref_id = source.id
            where attachment.uuid = :uuid
                and imported.project_id = :projectId and imported.project_id <> source.project_id
                and imported.type = 'Skill' and imported.enabled = 'true'
                and media.attributes ->> 'internallyHostedAttachmentUuid' = attachment.uuid
                and ((media.type = 'Video' and media.attributes ->> 'videoUrl' = concat('/api/download/', attachment.uuid))
                    or (media.type = 'Slides' and media.attributes ->> 'url' = concat('/api/download/', attachment.uuid)))
            )''', nativeQuery = true)
    boolean existsByUuidForImportedSkillMedia(@Param('uuid') String uuid, @Param('projectId') String projectId)

    @Nullable
    @Query(value = '''select distinct source.id
            from attachments attachment
            join skill_definition source on lower(source.project_id) = lower(attachment.project_id)
                and lower(source.skill_id) = lower(attachment.skill_id) and source.type = 'Skill'
            join skill_attributes_definition slides on slides.skill_ref_id = source.id and slides.type = 'Slides'
            where attachment.uuid = :uuid
                and slides.attributes ->> 'internallyHostedAttachmentUuid' = attachment.uuid
                and slides.attributes ->> 'url' = concat('/api/download/', attachment.uuid)''', nativeQuery = true)
    Integer findSkillRefIdForConfiguredSlides(@Param('uuid') String uuid)

    @Query(value = '''select distinct skill.id
            from attachments attachment
            join skill_definition source on lower(source.project_id) = lower(attachment.project_id)
                and lower(source.skill_id) = lower(attachment.skill_id) and source.type = 'Skill'
            join skill_definition skill on (skill.id = source.id or skill.copied_from_skill_ref = source.id)
                and skill.type = 'Skill' and skill.enabled = 'true'
            where attachment.uuid = :uuid
                and (exists (
                    select 1 from skill_attributes_definition media
                    where media.skill_ref_id = coalesce(skill.copied_from_skill_ref, skill.id)
                        and media.attributes ->> 'internallyHostedAttachmentUuid' = attachment.uuid
                        and ((media.type = 'Video' and media.attributes ->> 'videoUrl' = concat('/api/download/', attachment.uuid))
                            or (media.type = 'Slides' and media.attributes ->> 'url' = concat('/api/download/', attachment.uuid)))
                ) or position(concat('(/api/download/', attachment.uuid, ')') in
                    convert_from(lo_get(cast(skill.description as oid)), 'UTF8')) > 0)''', nativeQuery = true)
    List<Integer> findSkillsShowingAttachment(@Param('uuid') String uuid)

    @Nullable
    @Query('select attachment.quizId from Attachment attachment where attachment.uuid = ?1 and attachment.projectId is null')
    String findQuizIdForAttachment(String uuid)

    List<Attachment> findByUuidIn(List<String> uuid)

    @Modifying
    Integer deleteByUuid(String uuid)

    @Modifying
    Integer deleteByUuidAndProjectIdAndSkillId(String uuid, String projectId, String skillId)

    @Modifying
    Integer deleteBySkillIdAndProjectIdIsNull(String skillId)

    @Query(value = '''SELECT lo_get(CAST(content AS oid), :start, CAST(:length AS integer)) 
            FROM attachments 
            WHERE uuid = :uuid''', nativeQuery = true)
    byte[] fetchFileChunk(@Param("uuid") String uuid,
                          @Param("start") long start,
                          @Param("length") long length)


    boolean existsByUuidAndProjectIdIgnoreCaseAndSkillIdNotNull(String uuid, String projectId)

    @Query(value = '''select count(id) > 0
            from project_definition
            where
                convert_from(lo_get(CAST(description as oid)), 'UTF8') like CONCAT('%(/api/download/', :uuid, ')%')
              ''', nativeQuery = true)
    Boolean isAttachmentUsedInProjDesc(@Param("uuid") String attachmentUUID)

    @Query(value = '''select count(id) > 0
            from quiz_question_definition
            where
                question like CONCAT('%(/api/download/', :uuid, ')%')
                and id <> :questionId
              ''', nativeQuery = true)
    Boolean isAttachmentUsedInAnotherQuestion(@Param("uuid") String attachmentUUID, @Param("questionId") Integer questionId)

    @Query(value = '''select count(id) > 0
            from quiz_definition
            where
                convert_from(lo_get(CAST(description as oid)), 'UTF8') like CONCAT('%(/api/download/', :uuid, ')%')
              ''', nativeQuery = true)
    Boolean isAttachmentInQuizDescription(@Param("uuid") String attachmentUUID)

    @Query(value = '''select count(id) > 0
            from user_quiz_answer_attempt
            where
               answer like CONCAT('%(/api/download/', :uuid, ')%')
               and id <> :answerId
              ''', nativeQuery = true)
    Boolean isAttachmentInAnotherQuizTextInputAnswer(@Param("uuid") String attachmentUUID, @Param("answerId") Integer answerId)

    @Modifying
    @Query("UPDATE Attachment u SET u.skillId = :newSkillId WHERE u.skillId = :oldSkillId and u.projectId is null")
    int updateAttachmentsSkillIdWhereProjectIsNull(@Param("oldSkillId")  String oldSkillId, @Param("newSkillId") String newSkillId)
}
