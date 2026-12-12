package com.cp.agent.risk;

import com.cp.common.constant.Disclaimer;
import com.cp.common.enums.RiskLevel;
import com.cp.knowledge.StandardsLoader;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RiskGradingServiceTest {
    private static Path root;
    private static RiskGradingService service;
    private static RiskAgent agent;

    @BeforeAll
    static void loadFixture() throws IOException {
        root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("data/params.json"))) {
            root = root.getParent();
        }
        if (root == null) {
            throw new IOException("找不到 data/params.json");
        }
        var params = RiskParameters.load(root.resolve("data/params.json"));
        // 核验标记只在测试副本中打开，以便验证公式和边界。
        var dust = params.dustLimits();
        var silica = dust.silicaDust();
        var fixture = new RiskParameters(params.freeSilicaWeight(), params.gradeThresholds(),
                params.laborIntensityWeight(), params.managementByGrade(),
                new RiskParameters.DustLimits(new RiskParameters.SilicaLimits(silica.totalDustPcTwaMgPerM3(),
                        silica.respirableDustPcTwaMgPerM3(), silica.sourceClause(), silica.standardVersion(), true, true),
                        approved(dust.coalDust()), approved(dust.otherDust())));
        service = new RiskGradingService(fixture);
        agent = new RiskAgent(service, new StandardsLoader(root.resolve("data/standards")).load());
    }

    private static RiskParameters.DustLimit approved(RiskParameters.DustLimit limit) {
        return new RiskParameters.DustLimit(limit.totalDustPcTwaMgPerM3(), limit.respirableDustPcTwaMgPerM3(),
                limit.sourceClause(), limit.standardVersion(), true, true, limit.freeSilicaCondition(), limit.note());
    }

    static Stream<Arguments> scenarios() {
        return Stream.of(
                row("R01", "SILICA", 30.0, 1.5, "II", "III", 6.4285714286, "1年", List.of()),
                row("R02", "COAL", 5.0, 1.0, "I", "0", 0, "3年", List.of()),
                row("R03", "COAL", 5.0, 2.0, "I", "I", 0, "3年", List.of()),
                row("R04", "COAL", 5.0, 5.0, "I", "II", 2, "2年", List.of()),
                row("R05", "COAL", 12.0, 1.4, "I", "II", 4, "1年", List.of()),
                row("R06", "SILICA", null, 1.5, "I", "UNDETERMINED", -1, "1年", List.of("freeSilicaPercent")),
                row("R07", "SILICA", 30.0, null, "I", "UNDETERMINED", -1, "1年", List.of("measuredCtwa")),
                row("R08", "COAL", 5.0, 1.5, null, "UNDETERMINED", -1, "2年", List.of("laborIntensity")),
                row("R09", "COAL", null, null, null, "UNDETERMINED", -1, "",
                        List.of("freeSilicaPercent", "measuredCtwa", "laborIntensity")),
                row("R10", "SILICA", 90.0, 0.6, "I", "IV", 18, "1年", List.of()),
                row("R11", "SILICA", 30.0, 2.1, "I", "II", 6, "1年", List.of()),
                row("R12", "SILICA", 30.0, 5.6, "I", "III", 16, "1年", List.of()),
                row("R13", "OTHER", 5.0, 16.0, "I", "II", 2, "2～3年", List.of()),
                row("R14", "COAL", 5.0, 2.5, "I", "I", 0, "3年", List.of()),
                row("R15", "COAL", 10.0, 1.4, "I", "II", 4, "1年", List.of()),
                row("R16", "OTHER", 5.0, null, "I", "UNDETERMINED", -1, "2年", List.of("measuredCtwa")));
    }

    private static Arguments row(String id, String dust, Double silica, Double concentration, String intensity,
                                 String grade, double g, String interval, List<String> missing) {
        return Arguments.of(id, new RiskInput(dust, silica, concentration, intensity), grade, g, interval, missing);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarios")
    void gradesAndBuildsEnvelope(String id, RiskInput input, String expectedGrade, double expectedG, String interval,
                                 List<String> missing) {
        var result = service.grade(input);
        var envelope = agent.assess(input);
        assertEquals(expectedGrade, result.grade());
        assertEquals(expectedG, result.g(), 1e-9);
        assertEquals(missing, result.missingInputs());
        assertEquals(expectedGrade, envelope.facts().get("grade"));
        assertEquals(interval, envelope.facts().get("examInterval"));
        assertEquals(Disclaimer.of(), envelope.disclaimer());
        assertTrue(envelope.safetyFlags().contains("no_diagnosis"));
        assertEquals("UNDETERMINED".equals(expectedGrade), envelope.safetyFlags().contains("insufficient_input"));
        assertTrue(envelope.citations().size() >= 2 && envelope.citations().size() <= 4);
        // 未分级时 Wm/Wb/Wl/G 是哨兵值，信封不再携带这四项
        var expectedFacts = "UNDETERMINED".equals(expectedGrade)
                ? Set.of("grade", "gradeLabel", "pcTwa", "examInterval", "dustType")
                : Set.of("grade", "gradeLabel", "wm", "wb", "wl", "g", "pcTwa", "examInterval", "dustType");
        assertEquals(expectedFacts, envelope.facts().keySet());
        assertTrue(envelope.actions().stream().anyMatch(action -> "open_selfcheck".equals(action.type())));
        assertTrue(envelope.answer().contains("职业病诊断机构"));
        assertTrue(envelope.answer().chars().filter(character -> character == '。').count() <= 5);
        if ("R01".equals(id)) {
            assertEquals(2, result.wm());
            assertEquals(1.5, result.wl());
            assertEquals(1.5 / 0.7, result.wb(), 1e-9);
            assertEquals(RiskLevel.HIGH, result.riskLevel());
        }
        if ("R05".equals(id) || "R15".equals(id)) {
            assertEquals(new BigDecimal("0.7"), new BigDecimal(result.pcTwaUsed().split(" ")[0]));
            assertTrue(result.basisClauses().contains("GBZ 2.1-2019 4.2-注"));
        }
        if ("R07".equals(id)) {
            assertTrue(result.measures().get(0).contains("检测报告"));
            assertTrue(envelope.answer().contains("因未分级而从严"));
            System.out.println(envelope.answer());
        }
        System.out.printf(Locale.ROOT, "%s | %s | %.4f | %s%n", id, result.grade(), result.g(),
                interval.isBlank() ? "待确认" : interval);
    }

    @Test
    void refusesUnverifiedLimit(@TempDir Path directory) throws IOException {
        var json = new ObjectMapper();
        var fixture = json.readTree(root.resolve("data/params.json").toFile());
        var silica = (ObjectNode) fixture.at("/dustLimits/silicaDust");
        silica.put("verified", false);
        silica.put("amendmentChecked", false);
        var file = directory.resolve("params.json");
        json.writeValue(file.toFile(), fixture);
        var grading = new RiskGradingService(RiskParameters.load(file));
        var corpus = new StandardsLoader(root.resolve("data/standards")).load();
        var envelope = new RiskAgent(grading, corpus).assess(new RiskInput("COAL", 12.0, 1.4, "I"));
        assertEquals("UNDETERMINED", envelope.facts().get("grade"));
        assertEquals("", envelope.facts().get("pcTwa"));
        assertTrue(envelope.answer().contains("限值还需核对"));
        assertFalse(envelope.citations().stream().anyMatch(citation -> citation.std().equals("GBZ 2.1-2019")));
    }

    @Test
    void refusesInvalidNumbersAndOutOfScopeOtherDust() {
        assertEquals(List.of("freeSilicaPercent", "measuredCtwa"),
                service.grade(new RiskInput("COAL", 120.0, Double.NaN, "I")).missingInputs());
        assertEquals("UNDETERMINED", service.grade(new RiskInput("OTHER", 15.0, 16.0, "I")).grade());
    }

    @Test
    void sourceContainsNoConcentrationLimitLiterals() throws IOException {
        Pattern forbidden = Pattern.compile("(?<![\\d.])(?:1\\.0|0\\.7|0\\.3|0\\.5|0\\.2|2\\.5|4\\.0|8\\.0)"
                + "\\s*mg\\s*/\\s*m[³3]", Pattern.CASE_INSENSITIVE);
        try (var files = Files.walk(root)) {
            for (Path path : files.filter(Files::isRegularFile).filter(file -> file.toString().endsWith(".java"))
                    .filter(file -> !root.relativize(file).startsWith(".git")).toList()) {
                assertFalse(forbidden.matcher(Files.readString(path)).find(), () -> "发现写死的浓度限值 " + path);
            }
        }
    }
}
