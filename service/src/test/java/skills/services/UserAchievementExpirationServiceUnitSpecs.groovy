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

import org.springframework.test.util.ReflectionTestUtils
import skills.services.admin.UserAchievementExpirationService
import skills.services.attributes.ExpirationAttrs
import spock.lang.Specification

import java.sql.SQLException
import java.time.LocalDateTime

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

    def "calendar expiration finds the first future boundary when #scenario"() {
        given:
        UserAchievementExpirationService service = new UserAchievementExpirationService()
        ExpirationAttrs attrs = new ExpirationAttrs(expirationType: type, every: every, monthlyDay: monthlyDay,
                nextExpirationDate: LocalDateTime.parse(due).toDate())

        expect:
        ReflectionTestUtils.invokeMethod(service, 'getNextExpirationDate', attrs, LocalDateTime.parse(completedAt)) ==
                LocalDateTime.parse(expected)

        where:
        scenario                                   | type                    | every | monthlyDay                         | due                | completedAt        | expected
        'this month is still ahead'                | ExpirationAttrs.MONTHLY | 1     | '31'                               | '2025-01-31T12:00' | '2025-03-31T11:59' | '2025-03-31T12:00'
        'completion is on the boundary'            | ExpirationAttrs.MONTHLY | 1     | '31'                               | '2025-01-31T12:00' | '2025-03-31T12:00' | '2025-04-30T12:00'
        'the first locally is January 31 in UTC'   | ExpirationAttrs.MONTHLY | 1     | ExpirationAttrs.FIRST_DAY_OF_MONTH | '2025-01-31T23:00' | '2025-02-01T01:00' | '2025-02-28T23:00'
        'missed months include a shorter month'    | ExpirationAttrs.MONTHLY | 1     | '31'                               | '2025-01-31T12:00' | '2025-04-30T12:00' | '2025-05-31T12:00'
        'the next month is shorter'                | ExpirationAttrs.MONTHLY | 1     | '31'                               | '2025-01-31T12:34' | '2025-01-31T12:35' | '2025-02-28T12:34'
        'the 31st was clamped in February'         | ExpirationAttrs.MONTHLY | 1     | '31'                               | '2025-02-28T12:34' | '2025-02-28T12:35' | '2025-03-31T12:34'
        'the browser-local 15th is the 14th in UTC' | ExpirationAttrs.MONTHLY | 1     | '15'                               | '2025-02-14T23:00' | '2025-02-15T00:00' | '2025-03-14T23:00'
        'the configured day is not month end'      | ExpirationAttrs.MONTHLY | 1     | '30'                               | '2025-02-28T12:34' | '2025-03-30T12:33' | '2025-03-30T12:34'
        'a clamped deadline anchors the interval'  | ExpirationAttrs.MONTHLY | 2     | '31'                               | '2025-02-28T12:34' | '2025-04-30T12:34' | '2025-06-30T12:34'
        'several month-end intervals were missed'  | ExpirationAttrs.MONTHLY | 2     | ExpirationAttrs.LAST_DAY_OF_MONTH  | '2025-02-28T23:59' | '2025-06-30T23:59' | '2025-08-31T23:59'
        'many yearly intervals elapsed'            | ExpirationAttrs.YEARLY  | 3     | null                               | '1800-06-20T12:00' | '2026-06-21T12:00' | '2028-06-20T12:00'
    }
}
