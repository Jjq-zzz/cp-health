package com.cp.business.material;

import com.cp.agent.AgentOperations;
import com.cp.agent.material.MaterialAgent;
import com.cp.business.web.ApiException;
import com.cp.common.envelope.AgentEnvelope;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@Profile("distributed")
public class MaterialJobs {
    static final String TOPIC = "cp.material.generate.v1";

    private final MongoTemplate mongo;
    private final KafkaTemplate<String, String> kafka;
    private final AgentOperations agent;

    public MaterialJobs(MongoTemplate mongo, KafkaTemplate<String, String> kafka, AgentOperations agent) {
        this.mongo = mongo;
        this.kafka = kafka;
        this.agent = agent;
    }

    public View submit(String session, MaterialAgent.Request request) {
        String requestId = UUID.randomUUID().toString();
        String id = session + ":" + requestId;
        Query idQuery = Query.query(Criteria.where("_id").is(id));
        Instant now = Instant.now();
        mongo.upsert(idQuery, new Update().setOnInsert("session", session)
                .setOnInsert("request", request).setOnInsert("status", "QUEUED")
                .setOnInsert("createdAt", now).setOnInsert("nextAttemptAt", now).setOnInsert("attempts", 0), Job.class);
        return new View(requestId, "QUEUED", null);
    }

    public View get(String session, String requestId) {
        Job job = mongo.findById(session + ":" + requestId, Job.class);
        if (job == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MATERIAL_NOT_FOUND", "找不到该物料任务。");
        }
        return view(job, requestId);
    }

    private static View view(Job job, String requestId) {
        return new View(requestId, job.status(), job.result());
    }

    @Scheduled(fixedDelay = 1000)
    public void publishDue() {
        Instant now = Instant.now();
        var due = new Query(Criteria.where("status").in("QUEUED", "RUNNING").and("nextAttemptAt").lte(now)).limit(20);
        for (Job job : mongo.find(due, Job.class)) {
            var claim = Query.query(Criteria.where("_id").is(job.id()).and("nextAttemptAt").lte(now)
                    .and("status").in("QUEUED", "RUNNING"));
            if (mongo.updateFirst(claim, new Update().set("nextAttemptAt", now.plusSeconds(90)), Job.class)
                    .getModifiedCount() != 1) continue;
            try {
                kafka.send(TOPIC, job.id(), job.id()).get(10, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | org.springframework.kafka.KafkaException exception) {
                // 投递结果不确定时保留任务，后续可以安全重新投递同一编号。
                mongo.updateFirst(Query.query(Criteria.where("_id").is(job.id()).and("status").is("QUEUED")),
                        new Update().set("nextAttemptAt", now.plusSeconds(10)), Job.class);
            }
        }
    }

    @KafkaListener(topics = TOPIC)
    public void generate(String id) {
        Job job = mongo.findById(id, Job.class);
        if (job == null || "DONE".equals(job.status()) || "FAILED".equals(job.status())) return;
        var current = Query.query(Criteria.where("_id").is(id).and("attempts").is(job.attempts())
                .and("status").in("QUEUED", "RUNNING"));
        if (job.attempts() >= 3) {
            mongo.updateFirst(current, new Update().set("status", "FAILED"), Job.class);
            return;
        }
        if (mongo.updateFirst(current, new Update().set("status", "RUNNING")
                .set("nextAttemptAt", Instant.now().plusSeconds(90)).inc("attempts", 1), Job.class)
                .getModifiedCount() != 1) return;
        var started = Query.query(Criteria.where("_id").is(id).and("status").is("RUNNING")
                .and("attempts").is(job.attempts() + 1));
        AgentEnvelope result;
        try {
            result = agent.generateMaterial(job.request());
        } catch (RuntimeException exception) {
            retry(started, job);
            return;
        }
        if (!"material".equals(result.agent()) || result.facts().containsKey("pendingField")) {
            mongo.updateFirst(started, new Update().set("status", "FAILED"), Job.class);
            return;
        }
        mongo.updateFirst(started, new Update().set("status", "DONE").set("result", result), Job.class);
    }

    private void retry(Query started, Job job) {
        boolean exhausted = job.attempts() + 1 >= 3;
        mongo.updateFirst(started, new Update().set("status", exhausted ? "FAILED" : "QUEUED")
                .set("nextAttemptAt", Instant.now().plusSeconds(5L * (job.attempts() + 1))), Job.class);
    }

    public java.util.List<Summary> completed(String session) {
        var query = Query.query(Criteria.where("session").is(session).and("status").is("DONE"));
        query.fields().exclude("result");
        return mongo.find(query, Job.class).stream()
                .map(job -> new Summary(job.request().templateId(), job.request().audience(), job.createdAt())).toList();
    }

    public int delete(String session) {
        return Math.toIntExact(mongo.remove(Query.query(Criteria.where("session").is(session)), Job.class).getDeletedCount());
    }

    public record Summary(String template, String audience, Instant createdAt) {
    }

    @Document("material_jobs")
    record Job(@Id String id, String session, MaterialAgent.Request request, String status, Instant createdAt,
               Instant nextAttemptAt, int attempts, AgentEnvelope result) {
    }

    public record View(String requestId, String status, AgentEnvelope result) {
    }

    @Configuration
    @Profile("distributed")
    @EnableScheduling
    static class QueueConfiguration {
        @Bean
        NewTopic materialTopic() {
            return TopicBuilder.name(TOPIC).partitions(1).replicas(1).build();
        }
    }
}
