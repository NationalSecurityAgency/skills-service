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
package skills.intTests

import jakarta.servlet.ServletOutputStream
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.bind.annotation.RestController

import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RestController
@RequestMapping("/public")
class ClientAbortExceptionController {

    volatile CountDownLatch resumeResponse

    @RequestMapping(value = "/longRunningEndpoint", method = [RequestMethod.GET], produces = "application/json")
    void longRunningEndpoint(HttpServletResponse response) {
        CountDownLatch resume = resumeResponse
        response.setContentType('application/json')
        ServletOutputStream output = response.outputStream
        output.write('['.getBytes(StandardCharsets.US_ASCII))
        response.flushBuffer()

        // Send the headers first, then wait for the test to reset the socket before writing more.
        if (resume != null && !resume.await(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException('Timed out waiting for the client to disconnect')
        }

        byte[] chunk = (' ' * 16_384).getBytes(StandardCharsets.US_ASCII)
        for (int i = 0; i < 64; i++) {
            output.write(chunk)
            output.flush()
        }
        output.write(']'.getBytes(StandardCharsets.US_ASCII))
    }
}
