package com.cp.business.archive;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface ArchiveMapper {
    @Insert("INSERT INTO cp_archive_event(session_id,kind,created_at) VALUES(#{sessionId},#{kind},#{createdAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertEvent(Event event);

    @Insert("""
            INSERT INTO cp_risk_record(id,session_id,dust_type,free_silica_percent,measured_ctwa,labor_intensity,grade,exam_interval,created_at)
            VALUES(#{id},#{sessionId},#{dustType},#{freeSilicaPercent},#{measuredCtwa},#{laborIntensity},#{grade},#{examInterval},#{createdAt})
            """)
    int insertRisk(Risk row);

    @Insert("""
            INSERT INTO cp_selfcheck_record(id,session_id,answers_json,advice_level,positive_count,created_at)
            VALUES(#{id},#{sessionId},#{answersJson},#{adviceLevel},#{positiveCount},#{createdAt})
            """)
    int insertSelfCheck(SelfCheck row);

    @Insert("""
            INSERT INTO cp_exam_record(id,session_id,score,total,passed,wrong_ids,created_at)
            VALUES(#{id},#{sessionId},#{score},#{total},#{passed},#{wrongIds},#{createdAt})
            """)
    int insertExam(Exam row);

    @Select("SELECT MAX(id) FROM cp_exam_record WHERE session_id = #{sessionId}")
    Long latestExam(String sessionId);

    @Update("UPDATE cp_exam_record SET score=#{score}, total=#{total}, passed=#{passed}, wrong_ids=#{wrongIds} WHERE id=#{id} AND session_id=#{sessionId}")
    int updateExam(Exam row);

    @Insert("""
            INSERT INTO cp_material_record(id,session_id,template_id,audience,tone,content,truncated,created_at)
            VALUES(#{id},#{sessionId},#{templateId},#{audience},#{tone},#{content},#{truncated},#{createdAt})
            """)
    int insertMaterial(Material row);

    @Select("""
            SELECT e.kind, r.dust_type, r.grade, r.exam_interval, s.advice_level, x.score, x.passed,
                   m.template_id, m.audience, e.created_at
            FROM cp_archive_event e
            LEFT JOIN cp_risk_record r ON r.id = e.id
            LEFT JOIN cp_selfcheck_record s ON s.id = e.id
            LEFT JOIN cp_exam_record x ON x.id = e.id
            LEFT JOIN cp_material_record m ON m.id = e.id
            WHERE e.session_id = #{sessionId}
            ORDER BY e.created_at DESC, e.id DESC
            """)
    List<Row> timeline(String sessionId);

    @Delete("DELETE FROM cp_archive_event WHERE session_id = #{sessionId}")
    int deleteSession(String sessionId);

    final class Event {
        public Long id;
        public final String sessionId;
        public final String kind;
        public final LocalDateTime createdAt;

        Event(String sessionId, String kind, LocalDateTime createdAt) {
            this.sessionId = sessionId;
            this.kind = kind;
            this.createdAt = createdAt;
        }
    }

    record Risk(long id, String sessionId, String dustType, BigDecimal freeSilicaPercent, BigDecimal measuredCtwa,
                String laborIntensity, String grade, String examInterval, LocalDateTime createdAt) {}
    record SelfCheck(long id, String sessionId, String answersJson, String adviceLevel, int positiveCount,
                     LocalDateTime createdAt) {}
    record Exam(long id, String sessionId, int score, int total, boolean passed, String wrongIds,
                LocalDateTime createdAt) {}
    record Material(long id, String sessionId, String templateId, String audience, String tone, String content,
                    boolean truncated, LocalDateTime createdAt) {}
    record Row(String kind, String dustType, String grade, String examInterval, String adviceLevel, Integer score,
               Boolean passed, String templateId, String audience, LocalDateTime createdAt) {}
}
