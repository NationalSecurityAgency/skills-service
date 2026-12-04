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
package skills.services

import skills.services.admin.UserAchievementExpirationService
import spock.lang.Specification

import java.sql.SQLException

class UserAchievementExpirationServiceUnitSpecs extends Specification {

    def "an unrelated deferred failure does not hide a later lock timeout"() {
        given:
        Exception firstFailure = new IllegalStateException('unrelated failure')
        firstFailure.addSuppressed(new RuntimeException('deferred failure', new SQLException('database failure', sqlState)))
        Exception sweepFailure = new RuntimeException('sweep failed', firstFailure)

        expect:
        UserAchievementExpirationService.isLockUnavailable(sweepFailure) == lockUnavailable

        where:
        sqlState | lockUnavailable
        '55P03'  | true
        '23505'  | false
    }

    def "lock timeout detection terminates when suppressed failures form a cycle"() {
        given:
        Exception firstFailure = new IllegalStateException('first failure')
        Exception laterFailure = new IllegalStateException('later failure')
        firstFailure.addSuppressed(laterFailure)
        laterFailure.addSuppressed(firstFailure)

        expect:
        !UserAchievementExpirationService.isLockUnavailable(firstFailure)
    }
}
