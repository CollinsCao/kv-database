package com.cs6650.load;

import com.cs6650.kv.VersionedValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AttemptsCsvTest {

    private static final AttemptRecord FULL_READ = new AttemptRecord("run", 7, "hot-1", OpType.READ,
            "http://n2:8080", "n2", 1_700_000_000_000L, 100, 350, 200,
            new VersionedValue("hot-1", "r3", 3, "n1", "op-3"), new VersionedValue("hot-1", "r2", 2, "n1", "op-2"),
            Staleness.FRESH, OpType.WRITE, 40L, true, Outcome.OK, "");

    private static final AttemptRecord FIRST_WRITE_TIMED_OUT = new AttemptRecord("run", 0, "hot-1", OpType.WRITE,
            "http://n1:8080", null, 1, 10, 20, 0, null, null, null, null, null, false, Outcome.TIMEOUT,
            "timeout: x, \"y\"");

    @Test
    void headerIsExactlyTheContractHeader() throws Exception {
        Path contract = Path.of(System.getProperty("assignment.root"), "contracts", "attempts-header.csv");
        String expected = Files.readString(contract, StandardCharsets.UTF_8).strip();
        assertEquals(expected, String.join(",", AttemptsCsv.HEADER));
        assertEquals(22, AttemptsCsv.HEADER.size());
    }

    @Test
    void fullRowHasEveryColumnInOrder() {
        assertEquals("run,7,hot-1,read,http://n2:8080,n2,1700000000000,100,350,250,200,3,n1,op-3,2,n1,op-2,"
                + "false,write,40,true,", AttemptsCsv.row(FULL_READ));
    }

    @Test
    void absentValuesAreEmptyNotZero() {
        String expected = String.join(",", List.of(
                "run", "0", "hot-1", "write", "http://n1:8080", "", "1", "10", "20", "10",
                "", "", "", "", "", "", "", "", "", "",
                "false", "\"timeout: x, \"\"y\"\"\""));
        assertEquals(expected, AttemptsCsv.row(FIRST_WRITE_TIMED_OUT));
    }

    @Test
    void fieldsWithSeparatorsAreQuoted() {
        assertEquals("plain", AttemptsCsv.escape("plain"));
        assertEquals("\"a,b\"", AttemptsCsv.escape("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", AttemptsCsv.escape("say \"hi\""));
        assertEquals("\"line\nbreak\"", AttemptsCsv.escape("line\nbreak"));
        assertEquals("", AttemptsCsv.escape(""));
    }

    @Test
    void fileHasTheHeaderAndOneLinePerRecord(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("attempts.csv");
        AttemptsCsv.write(file, List.of(FIRST_WRITE_TIMED_OUT, FULL_READ));
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(3, lines.size());
        assertEquals(String.join(",", AttemptsCsv.HEADER), lines.get(0));
        assertEquals(AttemptsCsv.row(FULL_READ), lines.get(2));
    }
}
