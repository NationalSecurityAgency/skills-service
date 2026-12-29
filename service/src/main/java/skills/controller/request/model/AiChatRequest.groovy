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
package skills.controller.request.model

class AiChatRequest {

    static enum Role {
        User,
        Assistant
    }

    static class ChatMessage {
        Role role
        String content
    }

    static class SkillContext {
        String projectId
        String skillId
        // Viewing project remains projectId when referencing a shared skill in another project.
        String crossProjectId
        Boolean includeVideoCaptions = false
        Boolean includeVideoTranscript = false
    }

    List<ChatMessage> messages
    List<String> attachmentUuids = []
    SkillContext skillContext

    String model
    Double modelTemperature
}
