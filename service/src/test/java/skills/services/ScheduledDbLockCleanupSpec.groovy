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
package skills.services

import org.springframework.beans.factory.annotation.Autowired
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.TransactionHelper
import skills.storage.model.SkillsDBLock
import skills.storage.repos.SkillsDBLockRepo
import spock.lang.IgnoreIf

import java.sql.Timestamp

class ScheduledDbLockCleanupSpec extends DefaultIntSpec {

    @Autowired
    ScheduledDbLockCleanup scheduledDbLockCleanup

    @Autowired
    SkillsDBLockRepo skillsDBLockRepo

    @Autowired
    ScheduledUserTokenCleanup cleanup

    @Autowired
    TransactionHelper transactionHelper

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "test ScheduledDbLockCleanup will delete expired locks"() {
        SkillsDBLock lock = createLock(true, scheduledDbLockCleanup.databaseLockCleanupDays + 1)
        assert skillsDBLockRepo.findById(lock.id).isPresent()

        when:
        scheduledDbLockCleanup.cleanupExpiredLocks()

        then:
        !skillsDBLockRepo.findById(lock.id).isPresent()

        cleanup:
        if (lock) {
            skillsDBLockRepo.deleteById(lock.id)
        }
    }

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "test ScheduledDbLockCleanup will not delete non-expired locks"() {
        SkillsDBLock lock = createLock(true)
        assert skillsDBLockRepo.findById(lock.id).isPresent()

        when:
        scheduledDbLockCleanup.cleanupExpiredLocks()

        then:
        skillsDBLockRepo.findById(lock.id).isPresent()

        cleanup:
        if (lock) {
            skillsDBLockRepo.deleteById(lock.id)
        }
    }

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "scheduled cleanup preserves old locks that do not expire"() {
        SkillsDBLock lock = createLock(false, scheduledDbLockCleanup.databaseLockCleanupDays + 1)

        when:
        scheduledDbLockCleanup.cleanupExpiredLocks()

        then:
        skillsDBLockRepo.findById(lock.id).isPresent()

        cleanup:
        if (lock) {
            skillsDBLockRepo.deleteById(lock.id)
        }
    }

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "scheduled cleanup skips held expired locks and deletes them after release"() {
        int expiredAgeInDays = scheduledDbLockCleanup.databaseLockCleanupDays + 1
        SkillsDBLock heldLock = createLock(true, expiredAgeInDays)
        SkillsDBLock availableLock = createLock(true, expiredAgeInDays)

        when:
        transactionHelper.doInTransaction {
            assert skillsDBLockRepo.findByLock(heldLock.lock).id == heldLock.id

            // Use a separate database transaction while the first still holds the row lock.
            runInTransaction {
                jdbcTemplate.execute("set local lock_timeout = '5s'")
                scheduledDbLockCleanup.cleanupExpiredLocks()
            }
        }

        then:
        skillsDBLockRepo.findById(heldLock.id).isPresent()
        !skillsDBLockRepo.findById(availableLock.id).isPresent()

        when:
        scheduledDbLockCleanup.cleanupExpiredLocks()

        then:
        !skillsDBLockRepo.findById(heldLock.id).isPresent()

        cleanup:
        if (heldLock) {
            skillsDBLockRepo.deleteById(heldLock.id)
        }
        if (availableLock) {
            skillsDBLockRepo.deleteById(availableLock.id)
        }
    }

    private SkillsDBLock createLock(boolean expires, int ageInDays = 0) {
        return transactionHelper.doInTransaction {
            SkillsDBLock lock = skillsDBLockRepo.save(new SkillsDBLock(lock: UUID.randomUUID().toString(), expires: expires))
            if (ageInDays > 0) {
                jdbcTemplate.update('update skills_db_locks set created = ? where id = ?',
                        new Timestamp((new Date() - ageInDays).time), lock.id)
            }
            return lock
        }
    }
}
