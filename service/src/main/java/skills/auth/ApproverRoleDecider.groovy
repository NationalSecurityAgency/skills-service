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

import groovy.util.logging.Slf4j
import org.springframework.stereotype.Component
import skills.auth.AuthUtils.RequestAttributes
import skills.storage.model.auth.UserRole

@Slf4j
@Component
class ApproverRoleDecider {
    static boolean shouldGrantApproverRole(RequestAttributes requestAttributes, UserRole userRole) {
        return requestAttributes.isAllowedProject(userRole) &&
                !requestAttributes.isDashboardActionsEndpoint() &&
                (
                        requestAttributes.isSupportedHttpMethod()
                        || requestAttributes.isSelfReportAction()
                        || requestAttributes.isSelfReportEmailSubscriptionAction()
                        || requestAttributes.isApproverSelfRemovalAction()
                )
    }
}
