/**
 * Copyright 2025 SkillTree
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
package skills.services.webNotifications

import groovy.util.logging.Slf4j
import jakarta.annotation.PostConstruct
import jakarta.transaction.Transactional
import org.apache.commons.lang3.StringUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import skills.storage.model.WebNotification
import skills.storage.repos.WebNotificationsRepo

@Component
@Slf4j
class NewVersionsNotifCreator {

    @Value('#{"${skills.config.ui.docsHost}"}')
    String docsRootHost

    @Value('${skills.config.ui.enableOpenAIIntegration:#{false}}')
    Boolean enableOpenAIIntegration

    @Autowired
    WebNotificationsRepo webNotificationsRepo

    private static class WebNotifWrapper {
        WebNotification notif
        Date releaseNoLaterThan
    }

    @PostConstruct
    @Transactional
    void createNewVersionsNotification() {
        assert docsRootHost // must have it configured
        List<WebNotifWrapper> newVersionsNotifications = [
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2026-12-21'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2027-01-30'),
                                lookupId: "new-versions-13",
                                title: "Version 5.1 Released",
                                notification: """- **Learners:** Switch between **Compact** and **Expanded** views on project and subject progress pages
- **Learners:** Follow the **Up Next** link after completing a skill or project badge
- **Learners:** Your Skills Catalog progress carries over to projects you participate in.
- **Admins:** Project metrics and rankings now reflect only your training participants.
- **Admins:** Copy questions between quizzes or between surveys you administer
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html#_5-1)
""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2026-10-13'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2026-11-12'),
                                lookupId: "new-versions-12",
                                title: "Version 5.0 Released",
                                notification: """- Track acquired and upcoming skills with interactive learning paths
- Create fill-in-the-blank quiz questions with automatic grading
- Download video and audio directly from the player when enabled by an administrator
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)
""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2026-08-12'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2026-09-23'),
                                lookupId: "new-versions-11",
                                title: "Version 4.6 Released",
                                notification: """- Elevated Skill Tag support to the project level, introducing comprehensive tag management and interactive trainee overview displays across the application.
- Implemented admin project-wide search with direct navigation to skills, subjects, badges, groups, and tags
- Implemented ability to filter earned achievements using user tags
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)
""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2026-07-13'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2026-08-26'),
                                lookupId: "new-versions-10",
                                title: "Version 4.5 Released",
                                notification: """- Bulk-edit attributes across multiple skills simultaneously
- Ability to attach files to text input answers in quizzes and surveys
- Create and configure formatted tables within description fields
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)
""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2026-06-26'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2026-07-26'),
                                lookupId: "new-versions-9",
                                title: "Version 4.4 Released",
                                notification: """- Report multiple skills for multiple users at once
- Move an entire group within the same project
- New dedicated Skill Group page with search and direct navigation support
- Improved self-report approval requests table allowing admins to see all requests and the assigned approver
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)
""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2026-05-19'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2026-06-19'),
                                lookupId: "new-versions-8",
                                title: "Version 4.3 Released",
                                notification: """- Enhanced quiz experience with project association visibility and try again functionality for failed attempts
- Project users pages toggle to display only users with points from native (non-imported) skills
- Automated email notifications for skill expiration reminders and removal notifications
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)
""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2026-04-19'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2026-05-19'),
                                lookupId: "new-versions-7",
                                title: "Version 4.2 Released",
                                notification: """- Holistic User Progress Views across all projects, quizzes, and surveys that you administer
- Global Quiz Runs and Global Metrics Displays
- User Progress Display for Global Badges
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)
""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2026-03-12'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2026-04-12'),
                                lookupId: "new-versions-6",
                                title: "Version 4.1 Released",
                                notification:
                                        enableOpenAIIntegration ? """
### ✨ AI-Powered Grading for Input Text Questions
- Configure the AI grader with correct answers and confidence thresholds directly from question cards
- Automatic AI grading with transparency through confidence levels and detailed reasoning
- Manual grade-override functionality with optional user email notifications
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)""" : """
- **Grade Override for Text Input Questions** - Administrators can override grades for Text Input questions
- **Quiz Answer Visibility Control** - New quiz setting to hide answers on passed quiz attempts for better assessment integrity
- **Approval Queue Search** - Search by user and skill in the "Skills Requiring Approval" table
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2026-02-12'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2026-03-12'),
                                lookupId: "new-versions-5",
                                title: "Version 4.0 Released",
                                notification:
                                        enableOpenAIIntegration ? """
### ✨ AI-Powered Content Generation
- **AI Assistant Integration**: Streamline your content creation with our new AI Assistant, now available for generating high-quality skill descriptions and quiz questions
- **Smart Quiz Creation**: Automatically generate complete quizzes for skills based on their descriptions, complete with multiple-choice questions and answers
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)""" : """
- **Improved Learning Path Display**: Better handling of large skill sets with optimized rendering and navigation as well as full-screen display option
- **Improved Skill Navigation**: Quick access to adjacent skills with Previous and Next buttons in the Admin Skill Details page
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2025-10-12'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2025-11-01'),
                                lookupId: "new-versions-4",
                                title: "Version 3.9 Released",
                                notification: """- Support for PDF slide decks in quizzes and surveys
- Enhanced Metric Page with time range filters
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2025-09-12'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2025-10-01'),
                                lookupId: "new-versions-3",
                                title: "Version 3.8 Released",
                                notification: """- Upload PDF slide decks for skills to enhance training
- Create Global Badges with skills/levels from any admin-accessible project
- Customize skill icons, just like subjects and badges
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2025-07-12'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2025-09-01'),
                                lookupId: "new-versions-2",
                                title: "Version 3.7 Released",
                                notification: """- A training-wide search with a click or keyboard shortcut
- Ability to easily share non-catalog projects
- Unobtrusive alerts for updates and new features
- Filter quiz and survey results by completion date range
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)""")
                ),
                new WebNotifWrapper(
                        releaseNoLaterThan: Date.parse('yyyy-MM-dd', '2025-05-28'),
                        notif: new WebNotification(
                                notifiedOn: new Date(),
                                showUntil: Date.parse('yyyy-MM-dd', '2025-08-01'),
                                lookupId: "new-versions-1",
                                title: "Version 3.6 Released",
                                notification: """- Skill and Subject draft mode until fully configured
- Audio and video support for quiz and survey questions
- Context-aware contact process
- 1,000+ additional Font Awesome icons
- [Learn More]({{docsRootHost}}/release-notes/skills-service.html)""")
                )
        ]

        List<String> lookupIds = newVersionsNotifications.collect { it.notif.lookupId }
        boolean lookupIdsUnique = lookupIds.toSet().size() == lookupIds.size()
        if (!lookupIdsUnique) {
            throw new IllegalStateException("lookupIds must be unique: ${lookupIds}")
        }

        List<WebNotifWrapper> notificationsToAdd = newVersionsNotifications.findAll {
            !it.notif.showUntil || it.notif.showUntil > new Date()
        }
        notificationsToAdd.each {WebNotifWrapper wrap ->
            WebNotification webNotification = wrap.notif
            if (wrap.releaseNoLaterThan < wrap.notif.notifiedOn) {
                webNotification.notifiedOn = wrap.releaseNoLaterThan
            }
            webNotification.notification = webNotification.notification.replaceAll("\\{\\{docsRootHost\\}\\}", docsRootHost)
            List<WebNotification> existingNotifications = webNotificationsRepo.findAllByLookupId(webNotification.lookupId)
            if (!existingNotifications) {
                log.info("Adding new version notification: {}", webNotification)
                webNotificationsRepo.save(webNotification)
            }
        }
    }

}
