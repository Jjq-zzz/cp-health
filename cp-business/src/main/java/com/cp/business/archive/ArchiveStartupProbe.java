package com.cp.business.archive;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.SQLException;

@Component
public final class ArchiveStartupProbe {
    private static final Logger LOG = LoggerFactory.getLogger(ArchiveStartupProbe.class);
    private final DataSource dataSource;

    public ArchiveStartupProbe(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void check() {
        boolean readOnly = false;
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("SELECT 1")) {
                if (!result.next() || result.getInt(1) != 1) throw new SQLException("读探测未返回预期结果");
            }
            readOnly = connection.isReadOnly();
            connection.setAutoCommit(false);
            try {
                statement.executeUpdate("""
                        INSERT INTO cp_archive_event(session_id, kind, created_at)
                        VALUES ('__probe__', 'probe', CURRENT_TIMESTAMP)
                        """);
            } finally {
                connection.rollback();
            }
            if (readOnly) reportReadOnly();
            else LOG.info("档案库读写探测通过，探测记录已回滚。");
        } catch (SQLException exception) {
            if (readOnly || isReadOnlyFailure(exception)) {
                reportReadOnly();
            } else {
                LOG.error("档案库启动探测失败，档案可能无法读写。SQLState={}，错误码={}",
                        exception.getSQLState(), exception.getErrorCode());
            }
        }
    }

    private static boolean isReadOnlyFailure(SQLException exception) {
        for (SQLException error = exception; error != null; error = error.getNextException()) {
            int code = error.getErrorCode();
            if ("25006".equals(error.getSQLState()) || code == 90097 || code == 1290 || code == 1792 || code == 1836) {
                return true;
            }
        }
        return false;
    }

    private static void reportReadOnly() {
        LOG.error("档案库处于只读状态，档案写入会失败。常见原因：被外部工具打开过、磁盘满、文件权限异常。");
    }
}
