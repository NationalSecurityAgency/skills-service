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
package skills.auth.saml

import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.DeferredSecurityContext
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticatedPrincipal
import org.springframework.security.saml2.provider.service.authentication.Saml2Authentication
import org.springframework.security.web.context.HttpRequestResponseHolder
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.context.SupplierDeferredSecurityContext
import skills.auth.UserAuthService
import skills.auth.UserInfo

/**
 * Responsible for converting SAML2 authenticated principal's to UserInfo objects
 * and storing them in the SecurityContextHolder.  It also reloads the users granted_authorities
 * on each request.
 */
class Saml2HttpSessionSecurityContextRepository extends HttpSessionSecurityContextRepository {

    @Autowired
    UserAuthService userAuthService

    @Override
    SecurityContext loadContext(HttpRequestResponseHolder requestResponseHolder) {
        return refreshAuthentication(super.loadContext(requestResponseHolder))
    }

    @Override
    DeferredSecurityContext loadDeferredContext(HttpServletRequest request) {
        DeferredSecurityContext stored = super.loadDeferredContext(request)
        return new SupplierDeferredSecurityContext(() -> refreshAuthentication(stored.get()),
                SecurityContextHolder.getContextHolderStrategy())
    }

    private SecurityContext refreshAuthentication(SecurityContext stored) {
        Authentication auth = stored?.authentication
        SecurityContext context = SecurityContextHolder.createEmptyContext()
        if (auth?.authenticated && auth instanceof Saml2Authentication && auth.principal instanceof Saml2AuthenticatedPrincipal) {
            // Provision profiles at login. Session reads use the current database account and roles.
            UserInfo user = userAuthService.loadByUserId(auth.name)
            if (user) {
                context.authentication = new UsernamePasswordAuthenticationToken(user, auth, user.authorities)
            }
        } else if (auth?.authenticated && auth.principal instanceof UserInfo) {
            UserInfo user = auth.principal.clone()
            user.authorities = userAuthService.loadAuthorities(user)
            context.authentication = new UsernamePasswordAuthenticationToken(user, auth.credentials, user.authorities)
        } else {
            context.authentication = auth
        }
        return context
    }

}
