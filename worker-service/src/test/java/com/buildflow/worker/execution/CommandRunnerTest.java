package com.buildflow.worker.execution;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommandRunnerTest {

    @TempDir
    Path dir;                                           // JUnit gives a fresh folder and deletes it afterwards

    private final CommandRunner runner = new CommandRunner(10, 100);   // keep only the last 100 chars

    @Test
    void invalidBytes_areReplaced_insteadOfFailingTheJob() throws Exception {   // fault 4
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write("done ".getBytes(StandardCharsets.UTF_8));
        bytes.write(new byte[] { (byte) 0xC3, (byte) 0x28 });   // not valid UTF-8
        bytes.write(" ok".getBytes(StandardCharsets.UTF_8));
        Path log = Files.write(dir.resolve("bad.log"), bytes.toByteArray());

        String out = runner.readTail(log);                       // used to throw MalformedInputException

        assertThat(out).startsWith("done").endsWith("ok");
    }

    @Test
    void nulCharacters_areRemoved() throws Exception {           // fault 3
        Path log = Files.write(dir.resolve("nul.log"), new byte[] { 'a', 0, 'b' });

        assertThat(runner.readTail(log)).isEqualTo("ab");
    }

    @Test
    void hugeOutput_keepsOnlyTheEnd() throws Exception {         // memory
        Path log = Files.writeString(dir.resolve("big.log"), "x".repeat(1_000_000) + "END");

        String out = runner.readTail(log);

        assertThat(out).startsWith("[buildflow] Output truncated");
        assertThat(out).endsWith("END");
        assertThat(out.length()).isLessThan(200);                // 100 chars + the notice line
    }
}
