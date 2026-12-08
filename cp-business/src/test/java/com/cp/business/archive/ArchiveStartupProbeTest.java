package com.cp.business.archive;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class ArchiveStartupProbeTest {
    private static final String TABLE = """
            CREATE TABLE cp_archive_event(session_id VARCHAR(64), kind VARCHAR(16), created_at TIMESTAMP)
            """;

    @Test
    void rollsBackProbeRow(@TempDir Path folder, CapturedOutput output) throws Exception {
        var source = inMemoryDatabase();
        createTable(source);
        new ArchiveStartupProbe(source).check();
        try (var connection = source.getConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM cp_archive_event")) {
            assertTrue(rows.next());
            assertEquals(0, rows.getInt(1));
        }
        assertTrue(output.getAll().contains("探测记录已回滚"));
    }

    @Test
    void logsReadOnlyWithoutThrowing(@TempDir Path folder, CapturedOutput output) throws Exception {
        var source = database(folder);
        createTable(source);
        source.setURL(source.getURL() + ";ACCESS_MODE_DATA=r;IFEXISTS=TRUE");
        assertDoesNotThrow(() -> new ArchiveStartupProbe(source).check());
        assertTrue(output.getAll().contains("档案库处于只读状态，档案写入会失败"));
    }

    @Test
    void missingSchemaIsReportedWithoutThrowing(@TempDir Path folder, CapturedOutput output) {
        assertDoesNotThrow(() -> new ArchiveStartupProbe(inMemoryDatabase()).check());
        assertTrue(output.getAll().contains("档案库启动探测失败"));
        assertFalse(output.getAll().contains("档案库处于只读状态"));
    }

    private static void createTable(JdbcDataSource source) throws Exception {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute(TABLE);
        }
    }

    /** 内存库：避免把文件系统（临时目录权限、二次连接写权限）的不确定性混进探测逻辑本身的测试。 */
    private static JdbcDataSource inMemoryDatabase() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:probe_" + java.util.UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
        source.setUser("sa");
        return source;
    }

    private static JdbcDataSource database(Path directory) {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:file:" + directory.resolve("probe"));
        source.setUser("sa");
        return source;
    }
}
