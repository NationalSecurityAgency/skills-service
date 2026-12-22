/**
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
package skills.services.attributes

import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.services.LockingService
import skills.storage.model.SkillAttributesDef.SkillAttributesType
import skills.storage.model.SkillDef
import skills.storage.repos.AttachmentRepo
import skills.storage.repos.SkillAttributesDefRepo
import skills.storage.repos.SkillDefRepo
import spock.lang.Specification

class SkillAttributeServiceSpec extends Specification {

    String projectId = 'project1'
    String skillId = 'skill1'
    SkillDefRepo skillDefRepo = Stub()
    SkillAttributesDefRepo skillAttributesDefRepo = Mock()
    AttachmentRepo attachmentRepo = Mock()
    LockingService lockingService = Stub()
    SkillAttributeService service = new SkillAttributeService(
            skillDefRepo: skillDefRepo,
            skillAttributesDefRepo: skillAttributesDefRepo,
            attachmentRepo: attachmentRepo,
            lockingService: lockingService,
    )

    def setup() {
        skillDefRepo.findByProjectIdAndSkillIdAndType(projectId, skillId, SkillDef.ContainerType.Skill) >>
                new SkillDef(id: 1, readOnly: true)
    }

    def "cannot delete #type attributes of a read-only skill"() {
        when:
        service.deleteAttrs(projectId, skillId, type)

        then:
        SkillException exception = thrown()
        exception.errorCode == ErrorCode.BadParam
        exception.message.contains('Cannot delete attributes of read-only skill')
        0 * skillAttributesDefRepo._
        0 * attachmentRepo._

        where:
        type << SkillAttributesType.values()
    }

    def "#deleteMethod rejects a read-only skill before accessing media"() {
        when:
        service."${deleteMethod}"(projectId, skillId)

        then:
        SkillException exception = thrown()
        exception.errorCode == ErrorCode.BadParam
        0 * skillAttributesDefRepo._
        0 * attachmentRepo._

        where:
        deleteMethod << ['deleteVideoAttrs', 'deleteSlidesAttrs']
    }
}
