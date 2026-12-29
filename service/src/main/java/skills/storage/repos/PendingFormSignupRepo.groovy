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
package skills.storage.repos

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.CrudRepository
import org.springframework.lang.Nullable
import org.springframework.transaction.annotation.Transactional
import skills.storage.model.auth.PendingFormSignup

interface PendingFormSignupRepo extends CrudRepository<PendingFormSignup, String> {
    // A live link can be resent only to its originally bound mailbox.
    @Modifying
    @Query(value = '''
        INSERT INTO pending_form_signup (email, recipient, token, expires, last_sent) VALUES (?1, ?2, ?3, ?4, ?5)
        ON CONFLICT (email) DO UPDATE SET
            token = CASE WHEN pending_form_signup.recipient <> EXCLUDED.recipient OR pending_form_signup.expires <= EXCLUDED.last_sent
                THEN EXCLUDED.token ELSE pending_form_signup.token END,
            expires = CASE WHEN pending_form_signup.recipient <> EXCLUDED.recipient OR pending_form_signup.expires <= EXCLUDED.last_sent
                THEN EXCLUDED.expires ELSE pending_form_signup.expires END,
            recipient = EXCLUDED.recipient,
            last_sent = EXCLUDED.last_sent
        WHERE pending_form_signup.recipient <> EXCLUDED.recipient OR pending_form_signup.expires <= EXCLUDED.last_sent
            OR pending_form_signup.last_sent <= ?6
        ''', nativeQuery = true)
    int reserveNotification(String email, String recipient, String token, Date expires, Date now, Date resendCutoff)

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Nullable
    PendingFormSignup findByToken(String token)

    @Modifying
    @Transactional
    @Query('delete from PendingFormSignup signup where signup.expires < ?1')
    int deleteExpired(Date cutoff)
}
