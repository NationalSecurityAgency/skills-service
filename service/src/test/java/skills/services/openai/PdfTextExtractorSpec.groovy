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
package skills.services.openai

import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PdfTextExtractorSpec extends Specification {

    def 'expired request deadline does not launch another worker'() {
        given:
        TestExtractor extractor = new TestExtractor()

        when:
        extractor.extract(new byte[0], 2, 200, System.nanoTime() - 1)

        then:
        PdfTextExtractor.ExtractionException failure = thrown()
        failure.failure == PdfTextExtractor.Failure.TIMEOUT
        extractor.directory == null
    }

    def 'timeout terminates and reaps the worker before deleting its files'() {
        given:
        Process worker = Mock()
        TestExtractor extractor = new TestExtractor(worker: worker)

        when:
        extractor.extract(new byte[0], 2, 200, deadline())

        then:
        1 * worker.waitFor(_ as long, TimeUnit.NANOSECONDS) >> false
        1 * worker.isAlive() >> true
        1 * worker.destroyForcibly() >> worker
        1 * worker.onExit() >> {
            assert Files.exists(extractor.directory.resolve('input.pdf'))
            CompletableFuture.completedFuture(worker)
        }
        PdfTextExtractor.ExtractionException failure = thrown()
        failure.failure == PdfTextExtractor.Failure.TIMEOUT
        !Files.exists(extractor.directory)
    }

    def 'worker failure is bounded and cleans up: exit #exitCode'() {
        given:
        Process worker = Stub() {
            waitFor(_ as long, TimeUnit.NANOSECONDS) >> true
            exitValue() >> exitCode
            isAlive() >> false
            onExit() >> CompletableFuture.completedFuture(null)
        }
        TestExtractor extractor = new TestExtractor(worker: worker)

        when:
        extractor.extract(new byte[0], 2, 200, deadline())

        then:
        PdfTextExtractor.ExtractionException failure = thrown()
        failure.failure == expectedFailure
        !Files.exists(extractor.directory)

        where:
        exitCode | expectedFailure
        10       | PdfTextExtractor.Failure.INVALID
        11       | PdfTextExtractor.Failure.RESTRICTED
        12       | PdfTextExtractor.Failure.PAGES
        13       | PdfTextExtractor.Failure.CHARACTERS
        14       | PdfTextExtractor.Failure.EMPTY
        3        | PdfTextExtractor.Failure.RESOURCES // HotSpot ExitOnOutOfMemoryError
        137      | PdfTextExtractor.Failure.RESOURCES
    }

    def 'interruption terminates the worker and preserves the interrupt flag'() {
        given:
        Process worker = Mock()
        TestExtractor extractor = new TestExtractor(worker: worker)

        when:
        extractor.extract(new byte[0], 2, 200, deadline())

        then:
        1 * worker.waitFor(_ as long, TimeUnit.NANOSECONDS) >> { throw new InterruptedException() }
        1 * worker.isAlive() >> true
        1 * worker.destroyForcibly() >> worker
        1 * worker.onExit() >> CompletableFuture.completedFuture(worker)
        thrown(IOException)
        Thread.currentThread().isInterrupted()
        !Files.exists(extractor.directory)

        cleanup:
        Thread.interrupted()
    }

    def 'worker capacity rejects immediately and is restored after failures'() {
        given:
        CountDownLatch started = new CountDownLatch(2)
        CountDownLatch release = new CountDownLatch(1)
        Process worker = Stub() {
            waitFor(_ as long, TimeUnit.NANOSECONDS) >> {
                started.countDown()
                assert release.await(10, TimeUnit.SECONDS)
                true
            }
            exitValue() >> 3
            isAlive() >> false
            onExit() >> CompletableFuture.completedFuture(null)
        }
        List<TestExtractor> extractors = (1..2).collect { new TestExtractor(worker: worker) }
        List<CompletableFuture<PdfTextExtractor.Failure>> jobs = extractors.collect { TestExtractor extractor ->
            CompletableFuture.supplyAsync {
                try {
                    extractor.extract(new byte[0], 2, 200, deadline())
                    return null
                } catch (PdfTextExtractor.ExtractionException failure) {
                    return failure.failure
                }
            }
        }
        assert started.await(10, TimeUnit.SECONDS)
        TestExtractor third = new TestExtractor(worker: worker)

        when:
        third.extract(new byte[0], 2, 200, deadline())

        then:
        PdfTextExtractor.ExtractionException busy = thrown()
        busy.failure == PdfTextExtractor.Failure.BUSY
        third.directory == null

        when:
        release.countDown()

        then:
        jobs.collect { it.get(10, TimeUnit.SECONDS) } == [PdfTextExtractor.Failure.RESOURCES] * 2
        extractors.every { !Files.exists(it.directory) }

        when:
        third.extract(new byte[0], 2, 200, deadline())

        then:
        PdfTextExtractor.ExtractionException retried = thrown()
        retried.failure == PdfTextExtractor.Failure.RESOURCES
        !Files.exists(third.directory)

        cleanup:
        release.countDown()
        jobs.each { it.get(10, TimeUnit.SECONDS) }
    }

    def 'successful worker output is independently bounded and cleaned up: #text'() {
        given:
        Process worker = Stub() {
            waitFor(_ as long, TimeUnit.NANOSECONDS) >> true
            exitValue() >> 0
            isAlive() >> false
            onExit() >> CompletableFuture.completedFuture(null)
        }
        TestExtractor extractor = new TestExtractor(worker: worker, output: text)

        when:
        String result = extractor.extract(new byte[0], 2, 10, deadline())

        then:
        result == text
        !Files.exists(extractor.directory)

        where:
        text << ['training', '\u4e2d' * 10]
    }

    def 'reject invalid worker output and clean up'() {
        given:
        Process worker = Stub() {
            waitFor(_ as long, TimeUnit.NANOSECONDS) >> true
            exitValue() >> 0
            isAlive() >> false
            onExit() >> CompletableFuture.completedFuture(null)
        }
        TestExtractor extractor = new TestExtractor(worker: worker, output: text)

        when:
        extractor.extract(new byte[0], 2, 10, deadline())

        then:
        PdfTextExtractor.ExtractionException failure = thrown()
        failure.failure == PdfTextExtractor.Failure.RESOURCES
        !Files.exists(extractor.directory)

        where:
        text << ['X' * 31, 'X' * 11, '   ']
    }

    private static long deadline() {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
    }

    private static class TestExtractor extends PdfTextExtractor {
        Process worker
        Path directory
        String output

        @Override
        protected Process startWorker(Path directory, int maxPages, int maxCharacters) {
            this.directory = directory
            if (output != null) {
                Files.writeString(directory.resolve('text.txt'), output)
            }
            return worker
        }
    }
}
