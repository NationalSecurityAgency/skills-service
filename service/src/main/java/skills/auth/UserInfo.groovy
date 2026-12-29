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
package skills.auth

import groovy.transform.AutoClone
import groovy.transform.Canonical
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.userdetails.UserDetails

@Canonical
@AutoClone
class UserInfo implements UserDetails {
    private static final long serialVersionUID = 1L

    String firstName
    String lastName
    String nickname
    String email
    String username
    String usernameForDisplay
    String userDn
    String password
    List<GrantedAuthority> authorities
    boolean accountNonExpired = true
    boolean accountNonLocked = true
    boolean credentialsNonExpired = true
    boolean enabled = true
    boolean proxied = false
    boolean learnerSessionToken = false
    boolean projectSecretToken = false
    boolean legacyProjectToken = false
    boolean emailVerified = false
    String proxyingSystemId
    // Null means the source did not supply tags; an empty map explicitly clears them.
    Map<String, Object> userTags

    // These tokens can take quizzes within their project scope, including eligible cross-project skills,
    // and view their own results in Skills Display.
    boolean canUseLinkedQuizzes() {
        return learnerSessionToken || projectSecretToken
    }
}
