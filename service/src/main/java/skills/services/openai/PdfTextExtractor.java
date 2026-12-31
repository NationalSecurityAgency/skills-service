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
package skills.services.openai;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.boot.system.ApplicationHome;

import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** PDFBox runs only in a disposable JVM, never on the application's heap. */
public class PdfTextExtractor {
    // Independent of the much larger AI streaming limit: at most 256 MiB of worker heap per instance.
    private static final Semaphore WORKERS = new Semaphore(2);

    public enum Failure {
        INVALID, RESTRICTED, PAGES, CHARACTERS, EMPTY, RESOURCES, TIMEOUT, BUSY
    }

    public static class ExtractionException extends IOException {
        private final Failure failure;

        ExtractionException(Failure failure) {
            super("PDF extraction failed: " + failure);
            this.failure = failure;
        }

        public Failure getFailure() {
            return failure;
        }
    }

    public String extract(byte[] bytes, int maxPages, int maxCharacters, long deadlineNanos) throws IOException {
        if (!WORKERS.tryAcquire()) {
            throw new ExtractionException(Failure.BUSY);
        }
        try {
            return extractInWorker(bytes, maxPages, maxCharacters, deadlineNanos);
        } finally {
            WORKERS.release();
        }
    }

    private String extractInWorker(byte[] bytes, int maxPages, int maxCharacters, long deadlineNanos) throws IOException {
        Path directory = Files.createTempDirectory("skilltree-pdf-");
        Process process = null;
        try {
            Files.write(directory.resolve("input.pdf"), bytes);
            if (deadlineNanos - System.nanoTime() <= 0) {
                throw new ExtractionException(Failure.TIMEOUT);
            }
            process = startWorker(directory, maxPages, maxCharacters);
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0 || !process.waitFor(remaining, TimeUnit.NANOSECONDS)) {
                throw new ExtractionException(Failure.TIMEOUT);
            }
            int exit = process.exitValue();
            if (exit != 0) {
                // Known validation failures use small exit codes. OOM, JVM errors,
                // and external termination are all controlled resource failures.
                Failure failure = exit >= 10 && exit <= 14 ? Failure.values()[exit - 10] : Failure.RESOURCES;
                throw new ExtractionException(failure);
            }
            Path output = directory.resolve("text.txt");
            // UTF-8 uses at most three bytes per UTF-16 code unit. Check before allocation.
            if (Files.size(output) > 3L * maxCharacters) {
                throw new ExtractionException(Failure.RESOURCES);
            }
            String text = Files.readString(output, StandardCharsets.UTF_8);
            if (text.isBlank() || text.length() > maxCharacters) {
                throw new ExtractionException(Failure.RESOURCES);
            }
            return text;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("PDF extraction was interrupted", interrupted);
        } finally {
            if (process != null) {
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
                // Do not return admission capacity or remove files while the worker is alive.
                process.onExit().join();
            }
            try (Stream<Path> paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    protected Process startWorker(Path directory, int maxPages, int maxCharacters) throws IOException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx128m", "-XX:MaxDirectMemorySize=16m", "-XX:+ExitOnOutOfMemoryError",
                "-XX:-HeapDumpOnOutOfMemoryError", "-XX:-CreateCoredumpOnCrash",
                "-XX:ErrorFile=" + directory.resolve("jvm-error.log"),
                "-Djava.io.tmpdir=" + directory, "-Duser.home=" + directory));
        File source = new ApplicationHome(PdfTextExtractor.class).getSource();
        if (source != null && source.isFile()) {
            // Boot's launcher resolves nested dependencies without starting Spring.
            command.addAll(List.of("-Dloader.main=" + PdfTextExtractor.class.getName(),
                    "-cp", source.getAbsolutePath(), "org.springframework.boot.loader.launch.PropertiesLauncher"));
        } else {
            command.addAll(List.of("-cp", System.getProperty("surefire.test.class.path",
                    System.getProperty("java.class.path")), PdfTextExtractor.class.getName()));
        }
        command.addAll(List.of(directory.toString(), Integer.toString(maxPages), Integer.toString(maxCharacters)));
        ProcessBuilder builder = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        // In particular, do not inherit application secrets or JVM-option environment variables.
        builder.environment().clear();
        return builder.start();
    }

    /** Worker entry point. Only this process loads and parses the PDF. */
    public static void main(String[] args) throws IOException {
        Path directory = Path.of(args[0]);
        int maxPages = Integer.parseInt(args[1]);
        int maxCharacters = Integer.parseInt(args[2]);
        try (PDDocument document = Loader.loadPDF(directory.resolve("input.pdf").toFile())) {
            if (document.isEncrypted() || !document.getCurrentAccessPermission().canExtractContent()) {
                System.exit(11);
            }
            if (document.getNumberOfPages() > maxPages) {
                System.exit(12);
            }
            BoundedTextWriter writer = new BoundedTextWriter(maxCharacters);
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setLineSeparator("\n");
            stripper.writeText(document, writer);
            String text = writer.toString();
            if (text.isEmpty()) {
                System.exit(14);
            }
            Files.writeString(directory.resolve("text.txt"), text, StandardCharsets.UTF_8);
        } catch (TextLimitException ignored) {
            System.exit(13);
        } catch (IOException ignored) {
            System.exit(10);
        }
    }

    private static class TextLimitException extends IOException { }

    private static class BoundedTextWriter extends Writer {
        private final int limit;
        private final StringBuilder text = new StringBuilder();
        private int trimmedLength;

        BoundedTextWriter(int limit) {
            this.limit = limit;
        }

        @Override
        public void write(char[] buffer, int offset, int length) throws IOException {
            // Match String.trim(): ignore leading/trailing whitespace, but count and
            // preserve internal separators. Never buffer more than the character limit.
            for (int i = offset; i < offset + length; i++) {
                char character = buffer[i];
                if (character <= ' ') {
                    if (!text.isEmpty() && text.length() < limit) {
                        text.append(character);
                    }
                } else {
                    if (text.length() >= limit) {
                        throw new TextLimitException();
                    }
                    text.append(character);
                    trimmedLength = text.length();
                }
            }
        }

        @Override
        public void flush() { }

        @Override
        public void close() { }

        @Override
        public String toString() {
            return text.substring(0, trimmedLength);
        }
    }
}
