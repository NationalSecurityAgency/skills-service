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
import org.springframework.lang.Nullable
import skills.storage.model.auth.User

interface UserRepo extends CrudRepository<User, Integer> {

    @Nullable
    User findByUserId(String userId)

    @Nullable
    User findByOidcIdentity(String oidcIdentity)

    boolean existsByUserIdAndOidcIdentity(String userId, String oidcIdentity)

    boolean existsByUserIdAndOidcIdentityIsNullAndPasswordIsNull(String userId)

    boolean existsByUserIdIgnoreCase(String userId)

    @Modifying
    @Query("update User u set u.password = ?2 where u.id = ?1 and u.oidcIdentity is null and trim(u.password) <> ''")
    int updateLocalPassword(Integer userRefId, String password)
}
