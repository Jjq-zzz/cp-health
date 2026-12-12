package com.cp.agent;

import com.cp.agent.compliance.DustComplianceAgent;
import com.cp.agent.edu.EduAgent;
import com.cp.agent.material.MaterialAgent;
import com.cp.agent.training.TrainingAgent;
import com.cp.agent.selfcheck.SelfCheckAgent;
import com.cp.agent.extract.LlmSlotExtractor;
import com.cp.agent.extract.RiskSlots;
import com.cp.agent.extract.RuleBasedExtractor;
import com.cp.agent.extract.SlotExtractor;
import com.cp.agent.group.GroupReportAgent;
import com.cp.agent.llm.LlmClient;
import com.cp.agent.llm.LlmSettings;
import com.cp.agent.llm.OpenAiCompatibleClient;
import com.cp.agent.risk.RiskAgent;
import com.cp.agent.router.Router;
import com.cp.agent.safety.SafetyGuard;
import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.enums.Intent;
import com.cp.common.enums.RiskLevel;
import com.cp.knowledge.IntakeGate;

import java.util.List;
import java.util.Map;

public final class ChatOrchestrator implements AgentOperations {
    private final IntakeGate intake;
    private final SafetyGuard safety;
    private final RiskAgent riskAgent;
    private final Router router;
    private final SlotExtractor extractor;
    private final EduAgent edu;
    private final SelfCheckAgent selfcheck;
    private final TrainingAgent training;
    private final MaterialAgent material;
    private final GroupReportAgent group;
    private final DustComplianceAgent compliance;

    public ChatOrchestrator(RiskAgent riskAgent) {
        this(riskAgent, configuredClient());
    }

    public ChatOrchestrator(RiskAgent riskAgent, LlmClient client) {
        this(riskAgent, new Router(client),
                client == null ? new RuleBasedExtractor() : new LlmSlotExtractor(client, new RuleBasedExtractor()),
                new IntakeGate(), new SafetyGuard());
    }

    public ChatOrchestrator(RiskAgent riskAgent, Router router, SlotExtractor extractor, IntakeGate intake,
                            SafetyGuard safety) {
        this(riskAgent, router, extractor, intake, safety, null, null);
    }

    public ChatOrchestrator(RiskAgent riskAgent, Router router, SlotExtractor extractor, IntakeGate intake,
                            SafetyGuard safety, EduAgent edu, SelfCheckAgent selfcheck) {
        this(riskAgent, router, extractor, intake, safety, edu, selfcheck, null, null);
    }

    public ChatOrchestrator(RiskAgent riskAgent, Router router, SlotExtractor extractor, IntakeGate intake,
                            SafetyGuard safety, EduAgent edu, SelfCheckAgent selfcheck,
                            TrainingAgent training, MaterialAgent material) {
        this(riskAgent, router, extractor, intake, safety, edu, selfcheck, training, material, null);
    }

    public ChatOrchestrator(RiskAgent riskAgent, Router router, SlotExtractor extractor, IntakeGate intake,
                            SafetyGuard safety, EduAgent edu, SelfCheckAgent selfcheck,
                            TrainingAgent training, MaterialAgent material, GroupReportAgent group) {
        this(riskAgent, router, extractor, intake, safety, edu, selfcheck, training, material, group, null);
    }

    public ChatOrchestrator(RiskAgent riskAgent, Router router, SlotExtractor extractor, IntakeGate intake,
                            SafetyGuard safety, EduAgent edu, SelfCheckAgent selfcheck,
                            TrainingAgent training, MaterialAgent material, GroupReportAgent group,
                            DustComplianceAgent compliance) {
        this.training = training;
        this.material = material;
        this.group = group;
        this.compliance = compliance;
        this.edu = edu;
        this.selfcheck = selfcheck;
        this.riskAgent = riskAgent;
        this.router = router;
        this.extractor = extractor;
        this.intake = intake;
        this.safety = safety;
    }

    public AgentEnvelope handle(String userInput, String role) {
        Turn turn = prepare(userInput, role);
        return turn.envelope() == null ? assess(turn.slots()) : turn.envelope();
    }

    public AgentEnvelope checkInput(String userInput) {
        var verdict = intake.check(userInput);
        return verdict.blocked()
                ? safety.check(message("safety", verdict.reply(), List.of("blocked_input"))) : null;
    }

    public Turn prepare(String userInput, String role) {
        return prepare(userInput, role, null);
    }

    public Turn prepare(String userInput, String role, TrainingAgent.Progress progress) {
        var blocked = checkInput(userInput);
        if (blocked != null) {
            return new Turn(Intent.UNKNOWN, role, null, blocked);
        }
        try {
            var route = router.route(userInput, role);
            if (route.intent() == Intent.RISK_ASSESS) {
                return new Turn(route.intent(), route.role(), extractor.extract(userInput), null);
            }
            if (route.intent() == Intent.TRAINING && training != null) {
                var result = training.respond(userInput, progress);
                return new Turn(route.intent(), route.role(), null, safety.check(result.envelope()), result.progress(), null);
            }
            if (route.intent() == Intent.MATERIAL && material != null) {
                return continueMaterial(userInput, route.role(), MaterialAgent.Request.empty());
            }
            if (route.intent() == Intent.GROUP_REPORT && group != null) {
                var result = group.respond(userInput, GroupReportAgent.Data.empty());
                return new Turn(route.intent(), route.role(), null, safety.check(result.envelope()),
                        null, null, result.data());
            }
            if (route.intent() == Intent.EDU && edu != null) {
                return new Turn(route.intent(), route.role(), null, safety.check(edu.answer(userInput)));
            }
            if (route.intent() == Intent.COMPLIANCE && compliance != null) {
                return new Turn(route.intent(), route.role(), null, safety.check(compliance.answer(userInput)));
            }
            if (route.intent() == Intent.SELF_CHECK && selfcheck != null) {
                var answer = SelfCheckAgent.looksLikeAnswers(userInput)
                        ? selfcheck.submit(userInput) : selfcheck.questionnaire();
                return new Turn(route.intent(), route.role(), null, safety.check(answer));
            }
            return new Turn(route.intent(), route.role(), null, safety.check(message("router",
                    "该能力建设中。你也可以描述粉尘作业岗位，了解岗位风险。", List.of())));
        } catch (SafetyGuard.BlockedOutput exception) {
            return new Turn(Intent.UNKNOWN, role, null, safety.blockedEnvelope());
        }
    }

    public Turn continueMaterial(String input, String role, MaterialAgent.Request request) {
        var blocked = checkInput(input);
        if (blocked != null) return new Turn(Intent.UNKNOWN, role, null, blocked);
        var result = material.respond(input, request);
        return new Turn(Intent.MATERIAL, role, null, safety.check(result.envelope()), null, result.request());
    }

    @Override
    public AgentEnvelope generateMaterial(MaterialAgent.Request request) {
        return safety.check(material.complete(request));
    }

    public AgentEnvelope submitSelfCheck(String input) {
        var blocked = checkInput(input);
        return blocked == null ? safety.check(selfcheck.submit(input)) : blocked;
    }

    public Turn continueGroup(String input, String role, GroupReportAgent.Data previous) {
        var blocked = checkInput(input);
        if (blocked != null) return new Turn(Intent.UNKNOWN, role, null, blocked);
        var result = group.respond(input, previous);
        return new Turn(Intent.GROUP_REPORT, role, null, safety.check(result.envelope()),
                null, null, result.data());
    }

    public AgentEnvelope assess(RiskSlots slots) {
        return safety.check(riskAgent.assess(slots.toRiskInput()));
    }

    private static LlmClient configuredClient() {
        LlmSettings settings = LlmSettings.load();
        return settings.baseUrl().isBlank() ? null : new OpenAiCompatibleClient(settings);
    }

    private static AgentEnvelope message(String agent, String answer, List<String> flags) {
        return new AgentEnvelope(agent, answer, List.of(), List.of(), RiskLevel.UNKNOWN,
                Disclaimer.of(), flags, Map.of());
    }

    public record Turn(Intent intent, String role, RiskSlots slots, AgentEnvelope envelope,
                       TrainingAgent.Progress trainingProgress, MaterialAgent.Request materialRequest,
                       GroupReportAgent.Data groupData) {
        public Turn(Intent intent, String role, RiskSlots slots, AgentEnvelope envelope) {
            this(intent, role, slots, envelope, null, null, null);
        }

        public Turn(Intent intent, String role, RiskSlots slots, AgentEnvelope envelope,
                    TrainingAgent.Progress trainingProgress, MaterialAgent.Request materialRequest) {
            this(intent, role, slots, envelope, trainingProgress, materialRequest, null);
        }
    }
}
