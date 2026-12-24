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
package skills.skillLoading

import skills.controller.exceptions.SkillException
import skills.services.DependencyValidator
import skills.services.GlobalBadgesService
import skills.services.admin.SkillsDepsService
import skills.storage.model.SkillDef
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.SkillRelDefRepo
import skills.storage.repos.SkillRelDefRepo.AccessEdge
import skills.storage.repos.SkillRelDefRepo.AccessNode
import spock.lang.Specification

class SharedSkillAccessTraversalSpec extends Specification {
    SkillRelDefRepo relationships = Mock()
    SkillDefRepo definitions = Mock()
    SkillsDepsService projectAccess = Mock()
    DependencyValidator sharing = Mock()
    GlobalBadgesService badges = Mock()
    SharedSkillAccessService access = new SharedSkillAccessService(skillRelDefRepo: relationships,
            skillDefRepo: definitions, skillsDepsService: projectAccess, dependencyValidator: sharing, globalBadgesService: badges)

    def setup() {
        definitions.findByProjectIdAndSkillIdIgnoreCaseAndTypeIn('source', 'target', _) >>
                new SkillDef(projectId: 'source', skillId: 'target', type: SkillDef.ContainerType.Skill, id: 99)
    }

    def "shared badge branches are batched and each adjacency is expanded only once"() {
        AccessNode first = node(10, 'middle', 'first')
        AccessNode second = node(11, 'middle', 'second')

        when:
        boolean inherited = access.validateReadAccess('view', 'source', 'target')

        then:
        inherited
        1 * relationships.findCrossProjectPrerequisitesForAccess('view') >> [first, second]
        1 * projectAccess.canReadLearningPathProject('middle') >> true
        1 * projectAccess.canReadLearningPathProject('source') >> true
        1 * relationships.findContainingBadgesForAccess([10, 11]) >> [edge(10, 20, 'middle', 'badge'), edge(11, 20, 'middle', 'badge')]
        1 * relationships.findContainingBadgesForAccess([20]) >> []
        1 * relationships.findPrerequisiteEdgesForAccess([20]) >> [edge(20, 99, 'source', 'target')]
        0 * relationships.findContainingBadgesForAccess(_)
        0 * relationships.findPrerequisiteEdgesForAccess(_)
    }

    def "inaccessible nodes are not expanded"() {
        when:
        access.validateReadAccess('view', 'source', 'target')

        then:
        thrown(SkillException)
        1 * relationships.findCrossProjectPrerequisitesForAccess('view') >> [node(10, 'private', 'hidden')]
        1 * projectAccess.canReadLearningPathProject('private') >> false
        0 * relationships.findContainingBadgesForAccess(_)
        0 * relationships.findPrerequisiteEdgesForAccess(_)
    }

    def "a stale direct relationship cannot authorize a read with different skill ID casing"() {
        given:
        definitions.findByProjectIdAndSkillIdIgnoreCaseAndTypeIn('source', 'TARGET', _) >>
                new SkillDef(projectId: 'source', skillId: 'target', type: SkillDef.ContainerType.Skill, id: 99)

        when:
        access.validateReadAccess('view', 'source', 'TARGET')

        then:
        thrown(SkillException)
        1 * projectAccess.checkIfSkillInAnotherProjectPartOfLearningPath('view', 'source', 'target') >> true
        0 * relationships.findCrossProjectPrerequisitesForAccess(_)
    }

    def "cross-project skills do not expand their native prerequisite graph"() {
        when:
        access.validateReadAccess('view', 'source', 'target')

        then:
        thrown(SkillException)
        1 * relationships.findCrossProjectPrerequisitesForAccess('view') >> [node(10, 'middle', 'shared')]
        1 * projectAccess.canReadLearningPathProject('middle') >> true
        1 * relationships.findContainingBadgesForAccess([10]) >> []
        0 * relationships.findPrerequisiteEdgesForAccess(_)
    }

    def "corrupt cyclic metadata terminates instead of repeatedly traversing the same edges"() {
        when:
        access.validateReadAccess('view', 'source', 'target')

        then:
        thrown(SkillException)
        1 * relationships.findCrossProjectPrerequisitesForAccess('view') >> [node(10, 'middle', 'shared')]
        1 * projectAccess.canReadLearningPathProject('middle') >> true
        1 * relationships.findContainingBadgesForAccess([10]) >> [edge(10, 20, 'middle', 'badge')]
        1 * relationships.findContainingBadgesForAccess([20]) >> []
        1 * relationships.findPrerequisiteEdgesForAccess([20]) >> [edge(20, 10, 'middle', 'shared')]
        1 * relationships.findPrerequisiteEdgesForAccess([10]) >> [edge(10, 20, 'middle', 'badge')]
        0 * relationships.findContainingBadgesForAccess(_)
        0 * relationships.findPrerequisiteEdgesForAccess(_)
    }

    private AccessNode node(Integer id, String project, String skill) {
        return Stub(AccessNode) {
            getId() >> id
            getProjectId() >> project
            getSkillId() >> skill
            getType() >> SkillDef.ContainerType.Skill
        }
    }

    private AccessEdge edge(Integer from, Integer id, String project, String skill) {
        return Stub(AccessEdge) {
            getFromId() >> from
            getId() >> id
            getProjectId() >> project
            getSkillId() >> skill
            getType() >> SkillDef.ContainerType.Badge
        }
    }
}
