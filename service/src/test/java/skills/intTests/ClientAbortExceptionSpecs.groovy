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

import ch.qos.logback.classic.Level
import org.springframework.beans.factory.annotation.Autowired
import skills.controller.exceptions.RestExceptionHandler
import skills.intTests.utils.DefaultIntSpec
import skills.utils.LoggerHelper
import skills.utils.WaitFor

import javax.net.ssl.HttpsURLConnection
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch

class ClientAbortExceptionSpecs extends DefaultIntSpec {

    @Autowired
    ClientAbortExceptionController abortController

    def "client disconnects causing clientAbortException"() {
        setup:
        LoggerHelper loggerHelper = new LoggerHelper(RestExceptionHandler.class)
        String expectedMessage = "GET uri=/public/longRunningEndpoint, ClientAbortException - client prematurely closed the connection"
        CountDownLatch resumeResponse = new CountDownLatch(1)
        abortController.resumeResponse = resumeResponse

        when:
        String statusLine = disconnectEarly('/public/longRunningEndpoint')
        resumeResponse.countDown()

        then:
        statusLine ==~ /HTTP\/1\.1 200( .*)?/
        WaitFor.wait { loggerHelper.logEvents.any { it.level == Level.WARN && it.message == expectedMessage } }

        cleanup:
        resumeResponse?.countDown()
        abortController.resumeResponse = null
        loggerHelper?.stop()
    }

    private String disconnectEarly(String path) throws IOException {
        try (Socket transport = new Socket()) {
            transport.connect(new InetSocketAddress('localhost', localPort), 10_000)
            transport.setSoTimeout(10_000)
            transport.setSoLinger(true, 0)
            try (Socket connection = isPkiMode
                    ? HttpsURLConnection.getDefaultSSLSocketFactory().createSocket(transport, 'localhost', localPort, false)
                    : transport) {
                String request = "GET ${path} HTTP/1.1\r\nHost: localhost:${localPort}\r\nConnection: close\r\n\r\n"
                connection.outputStream.write(request.getBytes(StandardCharsets.US_ASCII))
                connection.outputStream.flush()
                BufferedReader response = new BufferedReader(new InputStreamReader(connection.inputStream, StandardCharsets.US_ASCII))
                String statusLine = response.readLine()

                // Reset TCP before closing the TLS wrapper, which would otherwise shut down TLS gracefully.
                transport.close()
                return statusLine
            }
        }
    }
}
