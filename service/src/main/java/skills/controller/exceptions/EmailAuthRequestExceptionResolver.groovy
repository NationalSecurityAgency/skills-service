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
package skills.controller.exceptions

import groovy.util.logging.Slf4j
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.MethodParameter
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.stereotype.Component
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerExceptionResolver
import org.springframework.web.servlet.ModelAndView
import skills.auth.form.EmailVerification
import skills.auth.form.PasswordReset
import skills.controller.exceptions.RestExceptionHandler.BasicErrBody
import tools.jackson.databind.ObjectMapper

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@Slf4j
class EmailAuthRequestExceptionResolver implements HandlerExceptionResolver {

    private final ObjectMapper objectMapper

    EmailAuthRequestExceptionResolver(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper
    }

    @Override
    ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler, Exception exception) {
        if (!(exception instanceof HttpMessageNotReadableException) || !(handler instanceof HandlerMethod)) {
            return null
        }
        boolean emailAuthRequest = handler.methodParameters.any { MethodParameter parameter ->
            parameter.parameterType == EmailVerification || parameter.parameterType == PasswordReset
        }
        if (!emailAuthRequest) {
            return null
        }

        // The standard MVC resolver logs the original parse exception even when the advice redacts it.
        log.warn('Invalid email authentication request body')
        response.status = HttpServletResponse.SC_BAD_REQUEST
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.setHeader(HttpHeaders.CACHE_CONTROL, 'no-store')
        objectMapper.writeValue(response.outputStream, new BasicErrBody(explanation: 'Invalid request body', errorCode: ErrorCode.BadParam))
        return new ModelAndView()
    }
}
